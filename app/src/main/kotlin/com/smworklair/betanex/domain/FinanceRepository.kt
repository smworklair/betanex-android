package com.smworklair.betanex.domain

import kotlinx.coroutines.flow.Flow

interface FinanceRepository {
    val accounts: Flow<List<Account>>
    val entries: Flow<List<JournalEntry>>

    suspend fun login(tenant: String, email: String, password: String): Result<SessionUser>
    suspend fun enterLocalMode(): SessionUser
    suspend fun logout()
    suspend fun syncAccounts(): Result<List<Account>>
    suspend fun syncEntries(): Result<List<JournalEntry>>
    suspend fun postEntry(memo: String, lines: List<EntryLine>): Result<Unit>
    suspend fun applyLocalEntry(memo: String, lines: List<EntryLine>)
}
