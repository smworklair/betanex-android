package com.smworklair.betanex.data

import com.smworklair.betanex.domain.Account
import com.smworklair.betanex.domain.AccountType
import com.smworklair.betanex.domain.EntryLine
import com.smworklair.betanex.domain.EntrySide
import com.smworklair.betanex.domain.FinanceRepository
import com.smworklair.betanex.domain.JournalEntry
import com.smworklair.betanex.domain.SessionUser
import com.smworklair.betanex.domain.validateDoubleEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import retrofit2.HttpException
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * Репозиторий: работает с реальным betaNEX API (через Retrofit + Room-кэш)
 * либо в автономном локальном режиме (Room) для просмотра APK без запуска cmd/nexd.
 */
class FinanceRepositoryImpl(
    private val api: NexApi,
    private val accountDao: AccountDao? = null,
    private val cookieJar: InMemoryCookieJar? = null
) : FinanceRepository {

    private var localMode: Boolean = false

    private val _accounts = MutableStateFlow<List<Account>>(emptyList())
    override val accounts: Flow<List<Account>> =
        accountDao?.observeAll()?.map { rows -> rows.map { it.toDomain() } }
            ?: _accounts.asStateFlow()

    private val _entries = MutableStateFlow<List<JournalEntry>>(emptyList())
    override val entries: Flow<List<JournalEntry>> = _entries.asStateFlow()

    override suspend fun login(
        tenant: String,
        email: String,
        password: String
    ): Result<SessionUser> = runSafe {
        localMode = false
        val dto = api.login(LoginRequest(tenant, email, password))
        SessionUser(dto.id, dto.email, dto.displayName.ifBlank { dto.email }, dto.roles, dto.tenant)
    }

    override suspend fun enterLocalMode(): SessionUser {
        localMode = true
        val seedAccounts = listOf(
            Account("a1", "50", "Касса", AccountType.ASSET, "RUB", 125_000_00L),
            Account("a2", "51", "Расчётный счёт", AccountType.ASSET, "RUB", 480_000_00L),
            Account("a3", "90.1", "Выручка", AccountType.INCOME, "RUB", 645_000_00L),
            Account("a4", "26", "Хозрасходы", AccountType.EXPENSE, "RUB", 40_000_00L)
        )
        val seedEntries = listOf(
            JournalEntry(
                id = "e1",
                memo = "Оплата аренды офиса",
                lines = listOf(
                    EntryLine("a4", EntrySide.DEBIT, 40_000_00L),
                    EntryLine("a2", EntrySide.CREDIT, 40_000_00L)
                ),
                postedAt = "2026-12-23T11:20:00Z"
            ),
            JournalEntry(
                id = "e0",
                memo = "Поступление оплаты от клиента",
                lines = listOf(
                    EntryLine("a1", EntrySide.DEBIT, 125_000_00L),
                    EntryLine("a3", EntrySide.CREDIT, 125_000_00L)
                ),
                postedAt = "2026-12-22T09:15:00Z"
            )
        )
        _accounts.value = seedAccounts
        _entries.value = seedEntries
        accountDao?.replaceAll(seedAccounts.map(AccountEntity::fromDomain))
        return SessionUser("local-1", "demo@betanex.local", "Демо (Room, без сервера)", listOf("demo"), "local")
    }

    override suspend fun logout() {
        if (!localMode) runCatching { api.logout() }
        localMode = false
        cookieJar?.clear()
        _accounts.value = emptyList()
        _entries.value = emptyList()
        accountDao?.clearAll()
    }

    override suspend fun syncAccounts(): Result<List<Account>> {
        if (localMode) return Result.success(_accounts.value)
        return runSafe {
            val list = api.listAccounts().map { dto ->
                Account(
                    id = dto.id,
                    code = dto.code,
                    name = dto.name,
                    type = AccountType.fromWire(dto.type),
                    currency = dto.currency,
                    balanceMinor = dto.balance
                )
            }
            _accounts.value = list
            accountDao?.replaceAll(list.map(AccountEntity::fromDomain))
            list
        }
    }

    override suspend fun syncEntries(): Result<List<JournalEntry>> {
        if (localMode) return Result.success(_entries.value)
        return runSafe {
            val list = api.listEntries().map { dto ->
                JournalEntry(
                    id = dto.id,
                    memo = dto.memo,
                    lines = dto.lines.map {
                        EntryLine(it.accountId, EntrySide.fromWire(it.side), it.amount)
                    },
                    postedAt = dto.postedAt
                )
            }
            _entries.value = list
            list
        }
    }

    override suspend fun postEntry(memo: String, lines: List<EntryLine>): Result<Unit> {
        val error = validateDoubleEntry(lines, _accounts.value)
        if (error != null) return Result.failure(IllegalArgumentException(error))

        if (localMode) {
            applyLocalEntry(memo, lines)
            return Result.success(Unit)
        }

        return runSafe {
            api.postEntry(
                request = PostEntryRequest(
                    memo = memo,
                    lines = lines.map { EntryLineDto(it.accountId, it.side.wire, it.amountMinor) }
                ),
                idempotencyKey = UUID.randomUUID().toString()
            )
            syncAccounts()
            syncEntries()
            Unit
        }
    }

    override suspend fun applyLocalEntry(memo: String, lines: List<EntryLine>) {
        val updatedAccounts = _accounts.value.map { acc ->
            val delta = lines
                .filter { it.accountId == acc.id }
                .sumOf { line -> acc.type.signFor(line.side) * line.amountMinor }
            if (delta == 0L) acc else acc.copy(balanceMinor = acc.balanceMinor + delta)
        }
        val newEntry = JournalEntry(
            id = "e-${UUID.randomUUID().toString().take(8)}",
            memo = memo.ifBlank { "Проводка" },
            lines = lines,
            postedAt = Instant.now().toString()
        )
        _accounts.value = updatedAccounts
        _entries.value = listOf(newEntry) + _entries.value
        accountDao?.replaceAll(updatedAccounts.map(AccountEntity::fromDomain))
    }

    private suspend inline fun <T> runSafe(crossinline block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (http: HttpException) {
        Result.failure(IllegalStateException(NexClientFactory.parseHttpError(http), http))
    } catch (io: IOException) {
        Result.failure(IOException("Нет связи с сервером betaNEX", io))
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
