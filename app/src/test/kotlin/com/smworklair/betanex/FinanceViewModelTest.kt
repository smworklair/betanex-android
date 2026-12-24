package com.smworklair.betanex

import androidx.lifecycle.viewModelScope
import com.smworklair.betanex.data.BaseUrlHolder
import com.smworklair.betanex.data.FinanceRepositoryImpl
import com.smworklair.betanex.data.NexClientFactory
import com.smworklair.betanex.data.OutboxStatus
import com.smworklair.betanex.data.TransferOutbox
import com.smworklair.betanex.ui.FinanceIntent
import com.smworklair.betanex.ui.FinanceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FinanceViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Default)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `login loads accounts and pending transfer reflects optimistic delta`() = runBlocking {
        val server = MockWebServer()
        server.start()
        val baseUrl = server.url("/").toString()
        val holder = BaseUrlHolder(baseUrl)
        val api = NexClientFactory.create(baseUrl, baseUrlHolder = holder)
        val repo = FinanceRepositoryImpl(api)
        val outbox = TransferOutbox(api)
        val vm = FinanceViewModel(repo, outbox, holder)

        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Set-Cookie", "nex_session=s1; Path=/; HttpOnly")
                    .setBody("""{"id":"u1","email":"a@b.c","display_name":"Шохрух","roles":["admin"],"tenant":"t1"}""")
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """[
                            {"id":"a1","code":"50","name":"Касса","type":"asset","currency":"RUB","balance":100000},
                            {"id":"a2","code":"90","name":"Доходы","type":"income","currency":"RUB","balance":100000}
                        ]"""
                    )
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
            server.enqueue(MockResponse().setResponseCode(503))

            vm.onIntent(FinanceIntent.Login(baseUrl, "t1", "a@b.c", "secret"))
            val afterLogin = withTimeout(5_000) {
                vm.state.first { it.isAuthenticated && it.accounts.size == 2 }
            }
            assertTrue(afterLogin.isAuthenticated)
            assertEquals(2, afterLogin.accounts.size)

            vm.onIntent(FinanceIntent.PostTransfer("Комиссия", "a1", "a2", "250,00"))
            val afterTransfer = withTimeout(5_000) {
                vm.state.first { it.pendingCount == 1 }
            }
            assertEquals(OutboxStatus.PENDING, afterTransfer.outbox.first().status)
            val cash = afterTransfer.accounts.first { it.id == "a1" }
            assertEquals(25_000L, afterTransfer.pendingDeltaFor(cash))
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            server.shutdown()
        }
    }

    @Test
    fun `local demo mode works without server and simulates offline queue flush`() = runBlocking {
        val holder = BaseUrlHolder("http://127.0.0.1:1/")
        val api = NexClientFactory.create("http://127.0.0.1:1/", baseUrlHolder = holder)
        val repo = FinanceRepositoryImpl(api)
        val outbox = TransferOutbox(api)
        val vm = FinanceViewModel(repo, outbox, holder)

        try {
            vm.onIntent(FinanceIntent.EnterLocalDemo)
            val seeded = withTimeout(3_000) { vm.state.first { it.isAuthenticated && it.accounts.size == 4 } }
            assertTrue(seeded.isLocalDemo)

            // Включаем симуляцию офлайна -> проводка ложится в PENDING
            vm.onIntent(FinanceIntent.ToggleSimulateOffline)
            vm.onIntent(FinanceIntent.PostTransfer("Без сети", "a4", "a1", "1000"))
            val pendingState = withTimeout(3_000) { vm.state.first { it.pendingCount == 1 } }
            assertEquals(OutboxStatus.PENDING, pendingState.outbox.first().status)

            // Возвращаем «сеть» и доотправляем очередь -> SYNCED и сальдо обновилось
            vm.onIntent(FinanceIntent.ToggleSimulateOffline)
            vm.onIntent(FinanceIntent.FlushOutbox)
            val syncedState = withTimeout(3_000) { vm.state.first { it.pendingCount == 0 } }
            assertEquals(OutboxStatus.SYNCED, syncedState.outbox.first().status)
            assertEquals(124_000_00L, syncedState.accounts.first { it.id == "a1" }.balanceMinor)
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }
}
