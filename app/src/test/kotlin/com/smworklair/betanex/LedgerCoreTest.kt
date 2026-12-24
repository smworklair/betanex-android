package com.smworklair.betanex

import com.smworklair.betanex.data.FinanceRepositoryImpl
import com.smworklair.betanex.data.NexClientFactory
import com.smworklair.betanex.data.OutboxStatus
import com.smworklair.betanex.data.TransferOutbox
import com.smworklair.betanex.domain.Account
import com.smworklair.betanex.domain.AccountType
import com.smworklair.betanex.domain.EntryLine
import com.smworklair.betanex.domain.EntrySide
import com.smworklair.betanex.domain.formatMinorUnits
import com.smworklair.betanex.domain.parseMinorUnits
import com.smworklair.betanex.domain.validateDoubleEntry
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerCoreTest {

    private val accounts = listOf(
        Account("a1", "50", "Касса", AccountType.ASSET, "RUB", 10_000_00L),
        Account("a2", "90", "Доходы", AccountType.INCOME, "RUB", 10_000_00L),
        Account("a3", "52", "Валютный", AccountType.ASSET, "USD", 0L)
    )

    @Test
    fun `double entry validation accepts balanced and rejects unbalanced or fx mismatch`() {
        val balanced = listOf(
            EntryLine("a1", EntrySide.DEBIT, 500_00L),
            EntryLine("a2", EntrySide.CREDIT, 500_00L)
        )
        assertNull(validateDoubleEntry(balanced, accounts))

        val unbalanced = listOf(
            EntryLine("a1", EntrySide.DEBIT, 500_00L),
            EntryLine("a2", EntrySide.CREDIT, 400_00L)
        )
        assertNotNull(validateDoubleEntry(unbalanced, accounts))

        val fxMismatch = listOf(
            EntryLine("a1", EntrySide.DEBIT, 100_00L),
            EntryLine("a3", EntrySide.CREDIT, 100_00L)
        )
        assertNotNull(validateDoubleEntry(fxMismatch, accounts))
    }

    @Test
    fun `money parser and formatter avoid floating point precision bugs`() {
        assertEquals(125_050L, parseMinorUnits("1 250,50"))
        assertEquals(10_050L, parseMinorUnits("100.5"))
        assertNull(parseMinorUnits("0"))
        assertNull(parseMinorUnits("-5"))
        assertNull(parseMinorUnits("12.345"))
        assertEquals("1 250,50 RUB", formatMinorUnits(125_050L, "RUB"))
    }

    @Test
    fun `account signFor matches betaNEX accounting rules`() {
        assertEquals(1L, AccountType.ASSET.signFor(EntrySide.DEBIT))
        assertEquals(-1L, AccountType.ASSET.signFor(EntrySide.CREDIT))
        assertEquals(1L, AccountType.INCOME.signFor(EntrySide.CREDIT))
        assertEquals(-1L, AccountType.INCOME.signFor(EntrySide.DEBIT))
    }

    @Test
    fun `login stores nex_session cookie and syncAccounts sends it back`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Set-Cookie", "nex_session=secret_tok_123; Path=/; HttpOnly")
                    .setBody(
                        """{"id":"u1","email":"dev@nex.local","display_name":"Шохрух","roles":["admin"],"tenant":"t1"}"""
                    )
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """[{"id":"a1","code":"50","name":"Касса","type":"asset","currency":"RUB","balance":250000}]"""
                    )
            )

            val api = NexClientFactory.create(server.url("/").toString())
            val repo = FinanceRepositoryImpl(api)

            val user = repo.login("t1", "dev@nex.local", "pass").getOrThrow()
            assertEquals("Шохрух", user.displayName)

            val synced = repo.syncAccounts().getOrThrow()
            assertEquals(1, synced.size)
            assertEquals(250_000L, synced.first().balanceMinor)

            server.takeRequest()
            val accountsReq = server.takeRequest()
            assertEquals("/api/v1/finance/accounts", accountsReq.path)
            assertTrue(accountsReq.getHeader("Cookie").orEmpty().contains("nex_session=secret_tok_123"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `outbox keeps transfer pending on 503 and retries with exact same Idempotency-Key`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"status":"posted"}"""))

            val outbox = TransferOutbox(NexClientFactory.create(server.url("/").toString()))
            val lines = listOf(
                EntryLine("a1", EntrySide.DEBIT, 150_00L),
                EntryLine("a2", EntrySide.CREDIT, 150_00L)
            )

            val first = outbox.enqueueAndTrySend("Перевод при слабом 3G", lines, accounts).getOrThrow()
            assertEquals(OutboxStatus.PENDING, first.status)
            assertEquals(1, first.attempts)

            val syncedCount = outbox.flushPending()
            assertEquals(1, syncedCount)

            val req1 = server.takeRequest()
            val req2 = server.takeRequest()
            assertEquals(first.idempotencyKey, req1.getHeader("Idempotency-Key"))
            assertEquals(req1.getHeader("Idempotency-Key"), req2.getHeader("Idempotency-Key"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `outbox marks 422 business rejection as FAILED and parses RFC 9457 detail`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(422)
                    .setBody("""{"title":"Проводка отклонена","status":422,"detail":"currency mismatch"}""")
            )
            val outbox = TransferOutbox(NexClientFactory.create(server.url("/").toString()))
            val lines = listOf(
                EntryLine("a1", EntrySide.DEBIT, 100_00L),
                EntryLine("a2", EntrySide.CREDIT, 100_00L)
            )
            val item = outbox.enqueueAndTrySend("Тест 422", lines, accounts).getOrThrow()
            assertEquals(OutboxStatus.FAILED, item.status)
            assertEquals("currency mismatch", item.lastError)
            // Повтор не должен отправлять FAILED повторно
            assertEquals(0, outbox.flushPending())
        } finally {
            server.shutdown()
        }
    }
}
