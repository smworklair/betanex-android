package com.smworklair.betanex.domain

enum class AccountType(val wire: String) {
    ASSET("asset"),
    LIABILITY("liability"),
    EQUITY("equity"),
    INCOME("income"),
    EXPENSE("expense");

    /** Дебет увеличивает активы/расходы; кредит — пассивы/капитал/доходы (как в betaNEX ledger.go). */
    fun signFor(side: EntrySide): Long {
        val debitPositive = this == ASSET || this == EXPENSE
        return if ((side == EntrySide.DEBIT) == debitPositive) 1L else -1L
    }

    companion object {
        fun fromWire(value: String): AccountType =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: ASSET
    }
}

enum class EntrySide(val wire: String) {
    DEBIT("debit"),
    CREDIT("credit");

    companion object {
        fun fromWire(value: String): EntrySide =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: DEBIT
    }
}

data class SessionUser(
    val id: String,
    val email: String,
    val displayName: String,
    val roles: List<String>,
    val tenant: String
)

/** Суммы хранятся в Long (копейки/дирамы), без Float/Double. */
data class Account(
    val id: String,
    val code: String,
    val name: String,
    val type: AccountType,
    val currency: String,
    val balanceMinor: Long
)

data class EntryLine(
    val accountId: String,
    val side: EntrySide,
    val amountMinor: Long
)

data class JournalEntry(
    val id: String,
    val memo: String,
    val lines: List<EntryLine>,
    val postedAt: String
)

/**
 * Проверка инвариантов двойной записи до отправки в betaNEX:
 * минимум 2 строки, суммы > 0, одна валюта, сумма Дт == сумма Кт.
 */
fun validateDoubleEntry(lines: List<EntryLine>, accounts: List<Account>): String? {
    if (lines.size < 2) return "Проводка должна содержать минимум 2 строки"
    val byId = accounts.associateBy { it.id }

    var debit = 0L
    var credit = 0L
    var currency: String? = null

    for (line in lines) {
        if (line.amountMinor <= 0L) return "Сумма строки должна быть больше 0"
        val account = byId[line.accountId] ?: return "Счёт ${line.accountId} не найден"
        if (currency == null) {
            currency = account.currency.uppercase()
        } else if (!currency.equals(account.currency, ignoreCase = true)) {
            return "Разные валюты в одной проводке: $currency и ${account.currency}"
        }
        when (line.side) {
            EntrySide.DEBIT -> debit = Math.addExact(debit, line.amountMinor)
            EntrySide.CREDIT -> credit = Math.addExact(credit, line.amountMinor)
        }
    }

    return if (debit == credit) null else "Дт ($debit) != Кт ($credit)"
}

fun formatMinorUnits(minor: Long, currency: String): String {
    val sign = if (minor < 0) "−" else ""
    val abs = kotlin.math.abs(minor)
    val major = (abs / 100).toString().reversed().chunked(3).joinToString(" ").reversed()
    val frac = (abs % 100).toString().padStart(2, '0')
    return "$sign$major,$frac $currency"
}

/** Разбирает ввод ("1250,50", "500.5", "100") в Long (копейки/дирамы). null при ошибке. */
fun parseMinorUnits(raw: String): Long? {
    val clean = raw.trim().replace(" ", "").replace(',', '.')
    if (!Regex("^\\d+(\\.\\d{1,2})?$").matches(clean)) return null
    val parts = clean.split('.')
    val major = parts[0].toLongOrNull() ?: return null
    val frac = when {
        parts.size == 1 -> 0L
        parts[1].length == 1 -> (parts[1].toLongOrNull() ?: return null) * 10L
        else -> parts[1].toLongOrNull() ?: return null
    }
    val total = runCatching { Math.addExact(Math.multiplyExact(major, 100L), frac) }.getOrNull() ?: return null
    return total.takeIf { it > 0L }
}
