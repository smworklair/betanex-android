package com.smworklair.betanex.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smworklair.betanex.data.BaseUrlHolder
import com.smworklair.betanex.data.OutboxStatus
import com.smworklair.betanex.data.OutboxTransfer
import com.smworklair.betanex.data.TransferOutbox
import com.smworklair.betanex.domain.Account
import com.smworklair.betanex.domain.EntryLine
import com.smworklair.betanex.domain.EntrySide
import com.smworklair.betanex.domain.FinanceRepository
import com.smworklair.betanex.domain.JournalEntry
import com.smworklair.betanex.domain.parseMinorUnits
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

enum class FinanceTab(val title: String) {
    ACCOUNTS("Счета"),
    ENTRIES("Проводки"),
    OUTBOX("Очередь")
}

data class FinanceState(
    val serverUrl: String = "http://10.0.2.2:8080/",
    val accounts: List<Account> = emptyList(),
    val entries: List<JournalEntry> = emptyList(),
    val outbox: List<OutboxTransfer> = emptyList(),
    val activeTab: FinanceTab = FinanceTab.ACCOUNTS,
    val isAuthenticated: Boolean = false,
    val isLocalDemo: Boolean = false,
    val simulateOffline: Boolean = false,
    val userLabel: String? = null,
    val isLoading: Boolean = false,
    val error: String? = null
) {
    val pendingCount: Int
        get() = outbox.count { it.status == OutboxStatus.PENDING }

    /** Локальная дельта по неподтверждённым (PENDING) операциям в очереди для конкретного счёта. */
    fun pendingDeltaFor(account: Account): Long = outbox
        .filter { it.status == OutboxStatus.PENDING }
        .flatMap { it.lines }
        .filter { it.accountId == account.id }
        .sumOf { line -> account.type.signFor(line.side) * line.amountMinor }
}

sealed interface FinanceIntent {
    data class Login(
        val serverUrl: String,
        val tenant: String,
        val email: String,
        val password: String
    ) : FinanceIntent
    data object EnterLocalDemo : FinanceIntent
    data object ToggleSimulateOffline : FinanceIntent
    data object Logout : FinanceIntent
    data object Sync : FinanceIntent
    data class SelectTab(val tab: FinanceTab) : FinanceIntent
    data class PostTransfer(
        val memo: String,
        val debitAccountId: String,
        val creditAccountId: String,
        val rawAmount: String
    ) : FinanceIntent
    data object FlushOutbox : FinanceIntent
}

sealed interface FinanceEffect {
    data class Message(val text: String) : FinanceEffect
}

class FinanceViewModel(
    private val repository: FinanceRepository,
    private val outbox: TransferOutbox,
    private val baseUrlHolder: BaseUrlHolder
) : ViewModel() {

    private val _state = MutableStateFlow(FinanceState(serverUrl = baseUrlHolder.get()))
    val state: StateFlow<FinanceState> = _state.asStateFlow()

    private val _effects = Channel<FinanceEffect>(Channel.BUFFERED)
    val effects: Flow<FinanceEffect> = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            combine(repository.accounts, repository.entries, outbox.queue) { accs, ents, queue ->
                Triple(accs, ents, queue)
            }.collect { (accs, ents, queue) ->
                _state.update { it.copy(accounts = accs, entries = ents, outbox = queue) }
            }
        }
    }

    fun onIntent(intent: FinanceIntent) {
        when (intent) {
            is FinanceIntent.Login -> login(intent)
            FinanceIntent.EnterLocalDemo -> enterLocalDemo()
            FinanceIntent.ToggleSimulateOffline -> _state.update { it.copy(simulateOffline = !it.simulateOffline) }
            FinanceIntent.Logout -> logout()
            FinanceIntent.Sync -> sync()
            is FinanceIntent.SelectTab -> _state.update { it.copy(activeTab = intent.tab) }
            is FinanceIntent.PostTransfer -> postTransfer(intent)
            FinanceIntent.FlushOutbox -> flushOutbox()
        }
    }

    private fun enterLocalDemo() {
        viewModelScope.launch {
            outbox.clear()
            val user = repository.enterLocalMode()
            _state.update {
                it.copy(
                    isAuthenticated = true,
                    isLocalDemo = true,
                    simulateOffline = false,
                    userLabel = user.displayName,
                    error = null
                )
            }
        }
    }

    private fun login(intent: FinanceIntent.Login) {
        if (!baseUrlHolder.set(intent.serverUrl)) {
            _state.update { it.copy(error = "Некорректный адрес сервера (нужен http:// или https://)") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(serverUrl = baseUrlHolder.get(), isLoading = true, error = null) }
            repository.login(intent.tenant.trim(), intent.email.trim(), intent.password)
                .onSuccess { user ->
                    _state.update {
                        it.copy(
                            isAuthenticated = true,
                            isLocalDemo = false,
                            userLabel = user.displayName,
                            isLoading = false
                        )
                    }
                    sync()
                }
                .onFailure { err ->
                    _state.update { it.copy(isLoading = false, error = err.message ?: "Ошибка входа") }
                }
        }
    }

    private fun logout() {
        viewModelScope.launch {
            repository.logout()
            outbox.clear()
            _state.update {
                it.copy(
                    isAuthenticated = false,
                    isLocalDemo = false,
                    simulateOffline = false,
                    userLabel = null,
                    activeTab = FinanceTab.ACCOUNTS,
                    error = null
                )
            }
        }
    }

    private fun sync() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, error = null) }
            val accRes = repository.syncAccounts()
            val entRes = repository.syncEntries()
            val errorMsg = accRes.exceptionOrNull()?.message ?: entRes.exceptionOrNull()?.message
            _state.update { it.copy(isLoading = false, error = errorMsg) }
        }
    }

    private fun localDeliveryOrNull(): (suspend (OutboxTransfer) -> Unit)? {
        val snap = _state.value
        if (!snap.isLocalDemo) return null
        return { transfer ->
            if (_state.value.simulateOffline) {
                throw IOException("Офлайн-режим (симуляция обрыва связи)")
            }
            repository.applyLocalEntry(transfer.memo, transfer.lines)
        }
    }

    private fun postTransfer(intent: FinanceIntent.PostTransfer) {
        val amountMinor = parseMinorUnits(intent.rawAmount)
        if (amountMinor == null) {
            _state.update { it.copy(error = "Введите корректную положительную сумму (например, 250,50)") }
            return
        }
        if (intent.debitAccountId == intent.creditAccountId) {
            _state.update { it.copy(error = "Счета Дт и Кт должны отличаться") }
            return
        }
        viewModelScope.launch {
            val lines = listOf(
                EntryLine(intent.debitAccountId, EntrySide.DEBIT, amountMinor),
                EntryLine(intent.creditAccountId, EntrySide.CREDIT, amountMinor)
            )
            outbox.enqueueAndTrySend(
                memo = intent.memo,
                lines = lines,
                knownAccounts = _state.value.accounts,
                localDelivery = localDeliveryOrNull()
            )
                .onSuccess { item ->
                    val statusText = when (item.status) {
                        OutboxStatus.SYNCED -> "Проводка проведена"
                        OutboxStatus.PENDING -> "Нет связи — сохранено в очередь (${item.idempotencyKey.take(8)})"
                        OutboxStatus.FAILED -> "Отклонено сервером: ${item.lastError}"
                    }
                    _state.update { it.copy(error = null) }
                    _effects.send(FinanceEffect.Message(statusText))
                    if (item.status == OutboxStatus.SYNCED && !_state.value.isLocalDemo) sync()
                }
                .onFailure { err ->
                    _state.update { it.copy(error = err.message) }
                }
        }
    }

    private fun flushOutbox() {
        viewModelScope.launch {
            val count = outbox.flushPending(localDelivery = localDeliveryOrNull())
            _effects.send(FinanceEffect.Message("Отправлено из очереди: $count"))
            if (count > 0 && !_state.value.isLocalDemo) sync()
        }
    }
}
