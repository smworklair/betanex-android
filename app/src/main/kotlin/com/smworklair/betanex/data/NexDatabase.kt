package com.smworklair.betanex.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import com.smworklair.betanex.domain.Account
import com.smworklair.betanex.domain.AccountType
import com.smworklair.betanex.domain.EntryLine
import com.smworklair.betanex.domain.EntrySide
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val code: String,
    val name: String,
    val type: String,
    val currency: String,
    val balanceMinor: Long
) {
    fun toDomain(): Account = Account(
        id = id,
        code = code,
        name = name,
        type = AccountType.fromWire(type),
        currency = currency,
        balanceMinor = balanceMinor
    )

    companion object {
        fun fromDomain(account: Account): AccountEntity = AccountEntity(
            id = account.id,
            code = account.code,
            name = account.name,
            type = account.type.wire,
            currency = account.currency,
            balanceMinor = account.balanceMinor
        )
    }
}

@Entity(tableName = "outbox_transfers")
data class OutboxEntity(
    @PrimaryKey val idempotencyKey: String,
    val memo: String,
    val linesJson: String,
    val status: String,
    val attempts: Int,
    val lastError: String?,
    val createdAtMillis: Long
) {
    fun toModel(): OutboxTransfer {
        val dtos = runCatching {
            NexClientFactory.json.decodeFromString<List<EntryLineDto>>(linesJson)
        }.getOrDefault(emptyList())
        return OutboxTransfer(
            idempotencyKey = idempotencyKey,
            memo = memo,
            lines = dtos.map { EntryLine(it.accountId, EntrySide.fromWire(it.side), it.amount) },
            status = OutboxStatus.valueOf(status),
            attempts = attempts,
            lastError = lastError
        )
    }

    companion object {
        fun fromModel(item: OutboxTransfer, createdAtMillis: Long = System.currentTimeMillis()): OutboxEntity {
            val dtos = item.lines.map { EntryLineDto(it.accountId, it.side.wire, it.amountMinor) }
            return OutboxEntity(
                idempotencyKey = item.idempotencyKey,
                memo = item.memo,
                linesJson = NexClientFactory.json.encodeToString(dtos),
                status = item.status.name,
                attempts = item.attempts,
                lastError = item.lastError,
                createdAtMillis = createdAtMillis
            )
        }
    }
}

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY code ASC")
    fun observeAll(): Flow<List<AccountEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<AccountEntity>)

    @Query("DELETE FROM accounts")
    suspend fun clearAll()

    @Transaction
    suspend fun replaceAll(items: List<AccountEntity>) {
        clearAll()
        if (items.isNotEmpty()) upsertAll(items)
    }
}

@Dao
interface OutboxDao {
    @Query("SELECT * FROM outbox_transfers ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<OutboxEntity>>

    @Query("SELECT * FROM outbox_transfers WHERE status = 'PENDING' ORDER BY createdAtMillis ASC")
    suspend fun getPending(): List<OutboxEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: OutboxEntity)

    @Query("DELETE FROM outbox_transfers")
    suspend fun clearAll()
}

@Database(
    entities = [AccountEntity::class, OutboxEntity::class],
    version = 1,
    exportSchema = false
)
abstract class NexDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun outboxDao(): OutboxDao
}
