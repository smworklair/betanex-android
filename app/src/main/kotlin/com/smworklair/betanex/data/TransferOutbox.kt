package com.smworklair.betanex.data

import com.smworklair.betanex.domain.Account
import com.smworklair.betanex.domain.EntryLine
import com.smworklair.betanex.domain.validateDoubleEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import retrofit2.HttpException
import java.io.IOException
import java.util.UUID

enum class OutboxStatus { PENDING, SYNCED, FAILED }

data class OutboxTransfer(
    val idempotencyKey: String,
    val memo: String,
    val lines: List<EntryLine>,
    val status: OutboxStatus = OutboxStatus.PENDING,
    val attempts: Int = 0,
    val lastError: String? = null
)

/**
 * Offline-first Outbox (Store-and-Forward) для нестабильной сети:
 * 1) Сохраняет операцию локально в Room (переживает перезапуск приложения) с фиксированным Idempotency-Key.
 * 2) При обрыве сети (IOException / 5xx) оставляет в PENDING и повторяет позже с ТЕМ ЖЕ ключом —
 *    сервер betaNEX гарантирует отсутствие двойного списания.
 * 3) Бизнес-ошибки 4xx (например, 422) помечает FAILED без бесконечных ретраев.
 */
class TransferOutbox(
    private val api: NexApi,
    private val outboxDao: OutboxDao? = null
) {
    private val _memoryQueue = MutableStateFlow<List<OutboxTransfer>>(emptyList())
    val queue: Flow<List<OutboxTransfer>> =
        outboxDao?.observeAll()?.map { rows -> rows.map { it.toModel() } }
            ?: _memoryQueue.asStateFlow()

    suspend fun enqueueAndTrySend(
        memo: String,
        lines: List<EntryLine>,
        knownAccounts: List<Account>,
        localDelivery: (suspend (OutboxTransfer) -> Unit)? = null
    ): Result<OutboxTransfer> {
        val validationError = validateDoubleEntry(lines, knownAccounts)
        if (validationError != null) {
            return Result.failure(IllegalArgumentException(validationError))
        }

        val item = OutboxTransfer(
            idempotencyKey = UUID.randomUUID().toString(),
            memo = memo.trim().ifEmpty { "Перевод" },
            lines = lines
        )
        saveItem(item)
        return Result.success(trySend(item, localDelivery))
    }

    /** Вызывается при восстановлении сети — доотправляет все PENDING с прежним Idempotency-Key. */
    suspend fun flushPending(
        localDelivery: (suspend (OutboxTransfer) -> Unit)? = null
    ): Int {
        var syncedCount = 0
        val pending = outboxDao?.getPending()?.map { it.toModel() }
            ?: _memoryQueue.value.filter { it.status == OutboxStatus.PENDING }

        for (item in pending) {
            val updated = trySend(item, localDelivery)
            if (updated.status == OutboxStatus.SYNCED) syncedCount++
        }
        return syncedCount
    }

    suspend fun clear() {
        _memoryQueue.value = emptyList()
        outboxDao?.clearAll()
    }

    private suspend fun trySend(
        item: OutboxTransfer,
        localDelivery: (suspend (OutboxTransfer) -> Unit)?
    ): OutboxTransfer {
        val nextAttempt = item.attempts + 1
        val updated = try {
            if (localDelivery != null) {
                localDelivery(item)
            } else {
                api.postEntry(
                    request = PostEntryRequest(
                        memo = item.memo,
                        lines = item.lines.map { EntryLineDto(it.accountId, it.side.wire, it.amountMinor) }
                    ),
                    idempotencyKey = item.idempotencyKey
                )
            }
            item.copy(status = OutboxStatus.SYNCED, attempts = nextAttempt, lastError = null)
        } catch (ce: CancellationException) {
            throw ce
        } catch (io: IOException) {
            item.copy(
                status = OutboxStatus.PENDING,
                attempts = nextAttempt,
                lastError = io.message ?: "Нет подключения к серверу"
            )
        } catch (http: HttpException) {
            val isServerTemporary = http.code() >= 500 || http.code() == 429
            item.copy(
                status = if (isServerTemporary) OutboxStatus.PENDING else OutboxStatus.FAILED,
                attempts = nextAttempt,
                lastError = NexClientFactory.parseHttpError(http)
            )
        }
        saveItem(updated)
        return updated
    }

    private suspend fun saveItem(item: OutboxTransfer) {
        outboxDao?.upsert(OutboxEntity.fromModel(item))
        _memoryQueue.update { list ->
            val exists = list.any { it.idempotencyKey == item.idempotencyKey }
            if (exists) list.map { if (it.idempotencyKey == item.idempotencyKey) item else it }
            else listOf(item) + list
        }
    }
}
