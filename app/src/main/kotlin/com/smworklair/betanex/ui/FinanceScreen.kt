package com.smworklair.betanex.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smworklair.betanex.data.OutboxStatus
import com.smworklair.betanex.domain.Account
import com.smworklair.betanex.domain.EntrySide
import com.smworklair.betanex.domain.formatMinorUnits
import org.koin.androidx.compose.koinViewModel

@Composable
fun FinanceScreen(viewModel: FinanceViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var showTransferDialog by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            if (effect is FinanceEffect.Message) snackbar.showSnackbar(effect.text)
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("betaNEX", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    state.userLabel?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (state.isAuthenticated) {
                    TextButton(onClick = { viewModel.onIntent(FinanceIntent.Logout) }) {
                        Text("Выйти")
                    }
                }
            }

            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            if (!state.isAuthenticated) {
                LoginSection(
                    initialServerUrl = state.serverUrl,
                    isLoading = state.isLoading,
                    onEnterLocalDemo = { viewModel.onIntent(FinanceIntent.EnterLocalDemo) },
                    onLogin = { url, tenant, email, pass ->
                        viewModel.onIntent(FinanceIntent.Login(url, tenant, email, pass))
                    }
                )
                return@Column
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { showTransferDialog = true },
                    enabled = state.accounts.size >= 2
                ) { Text("+ Проводка") }
                if (state.isLocalDemo) {
                    FilterChip(
                        selected = state.simulateOffline,
                        onClick = { viewModel.onIntent(FinanceIntent.ToggleSimulateOffline) },
                        label = { Text(if (state.simulateOffline) "Офлайн" else "Онлайн") }
                    )
                } else {
                    OutlinedButton(
                        onClick = { viewModel.onIntent(FinanceIntent.Sync) },
                        enabled = !state.isLoading
                    ) { Text(if (state.isLoading) "…" else "Обновить") }
                }
                if (state.pendingCount > 0) {
                    OutlinedButton(onClick = { viewModel.onIntent(FinanceIntent.FlushOutbox) }) {
                        Text("Повтор (${state.pendingCount})")
                    }
                }
            }

            PrimaryTabRow(selectedTabIndex = state.activeTab.ordinal) {
                FinanceTab.entries.forEach { tab ->
                    val label = if (tab == FinanceTab.OUTBOX && state.pendingCount > 0) {
                        "${tab.title} (${state.pendingCount})"
                    } else tab.title
                    Tab(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.onIntent(FinanceIntent.SelectTab(tab)) },
                        text = { Text(label) }
                    )
                }
            }

            when (state.activeTab) {
                FinanceTab.ACCOUNTS -> AccountsList(state)
                FinanceTab.ENTRIES -> EntriesList(state)
                FinanceTab.OUTBOX -> OutboxList(state)
            }
        }
    }

    if (showTransferDialog && state.accounts.size >= 2) {
        PostTransferDialog(
            accounts = state.accounts,
            onDismiss = { showTransferDialog = false },
            onConfirm = { memo, debitId, creditId, amount ->
                showTransferDialog = false
                viewModel.onIntent(FinanceIntent.PostTransfer(memo, debitId, creditId, amount))
            }
        )
    }
}

@Composable
private fun LoginSection(
    initialServerUrl: String,
    isLoading: Boolean,
    onEnterLocalDemo: () -> Unit,
    onLogin: (url: String, tenant: String, email: String, pass: String) -> Unit
) {
    var serverUrl by remember { mutableStateOf(initialServerUrl) }
    var tenant by remember { mutableStateOf("demo") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = onEnterLocalDemo,
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Открыть демо без сервера (Room)")
        }
        Text(
            "Можно сразу посмотреть счета, провести двойную запись и проверить офлайн-очередь без запуска бэкенда.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        Text("Или подключиться к своему cmd/nexd:", style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(serverUrl, { serverUrl = it }, label = { Text("Сервер betaNEX (cmd/nexd)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(tenant, { tenant = it }, label = { Text("Организация (tenant)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Пароль") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedButton(
            onClick = { onLogin(serverUrl, tenant, email, password) },
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (isLoading) "Подключение…" else "Войти по API (nex_session)")
        }
    }
}

@Composable
private fun AccountsList(state: FinanceState) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.accounts, key = { it.id }) { acc ->
            val pendingDelta = state.pendingDeltaFor(acc)
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${acc.code} · ${acc.name}", fontWeight = FontWeight.Medium)
                        Text(acc.type.wire, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(formatMinorUnits(acc.balanceMinor, acc.currency), fontWeight = FontWeight.SemiBold)
                        if (pendingDelta != 0L) {
                            Text(
                                "с очередью: ${formatMinorUnits(acc.balanceMinor + pendingDelta, acc.currency)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun EntriesList(state: FinanceState) {
    val byId = remember(state.accounts) { state.accounts.associateBy { it.id } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(state.entries, key = { it.id }) { entry ->
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(entry.memo.ifBlank { "Проводка" }, fontWeight = FontWeight.Medium)
                Text(entry.postedAt.take(16), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                entry.lines.forEach { line ->
                    val acc = byId[line.accountId]
                    val prefix = if (line.side == EntrySide.DEBIT) "Дт" else "Кт"
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("$prefix ${acc?.code ?: line.accountId} ${acc?.name.orEmpty()}", style = MaterialTheme.typography.bodySmall)
                        Text(formatMinorUnits(line.amountMinor, acc?.currency ?: "RUB"), style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun OutboxList(state: FinanceState) {
    if (state.outbox.isEmpty()) {
        Text("Очередь пуста. При обрыве сети проводки сохраняются в Room с Idempotency-Key.", style = MaterialTheme.typography.bodySmall)
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.outbox, key = { it.idempotencyKey }) { item ->
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(item.memo, fontWeight = FontWeight.Medium)
                    Text(
                        text = item.status.name,
                        color = when (item.status) {
                            OutboxStatus.SYNCED -> MaterialTheme.colorScheme.primary
                            OutboxStatus.PENDING -> MaterialTheme.colorScheme.tertiary
                            OutboxStatus.FAILED -> MaterialTheme.colorScheme.error
                        },
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                Text(
                    "key: ${item.idempotencyKey.take(8)} · попыток: ${item.attempts}" +
                        (item.lastError?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PostTransferDialog(
    accounts: List<Account>,
    onDismiss: () -> Unit,
    onConfirm: (memo: String, debitId: String, creditId: String, rawAmount: String) -> Unit
) {
    var memo by remember { mutableStateOf("") }
    var rawAmount by remember { mutableStateOf("") }
    var debit by remember { mutableStateOf(accounts[0]) }
    var credit by remember { mutableStateOf(accounts[1]) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Двойная запись (Дт = Кт)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(memo, { memo = it }, label = { Text("Назначение") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                AccountDropdown("Дебет (Дт)", debit, accounts) { debit = it }
                AccountDropdown("Кредит (Кт)", credit, accounts) { credit = it }
                OutlinedTextField(
                    value = rawAmount,
                    onValueChange = { rawAmount = it },
                    label = { Text("Сумма (${debit.currency})") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(memo, debit.id, credit.id, rawAmount) }) { Text("Провести") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountDropdown(
    label: String,
    selected: Account,
    accounts: List<Account>,
    onSelect: (Account) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
        OutlinedTextField(
            value = "${selected.code} · ${selected.name} (${selected.currency})",
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            accounts.forEach { acc ->
                DropdownMenuItem(
                    text = { Text("${acc.code} · ${acc.name} (${acc.currency})") },
                    onClick = {
                        onSelect(acc)
                        expanded = false
                    }
                )
            }
        }
    }
}
