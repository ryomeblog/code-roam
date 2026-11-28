package io.github.ryomeblog.coderoam.core.ssh

import io.github.ryomeblog.coderoam.core.setup.SshOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ConnectionManagerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val key = TestSshServer.ed25519()
    private val servers = mutableListOf<TestSshServer>()

    @After fun tearDown() {
        scope.cancel()
        servers.forEach { it.close() }
    }

    private fun manager(port: () -> Int, fp: () -> String, attempts: AtomicInteger = AtomicInteger()) = ConnectionManager(
        scope = scope,
        connector = SshConnector(connectTimeoutMs = 2_000),
        request = {
            attempts.incrementAndGet()
            ConnectRequest(SshTarget("127.0.0.1", port(), "droid"), key, HostKeyPolicy.Pinned(fp()), null)
        },
        watchIntervalMs = 200,
        maxBackoffMs = 500,
    )

    @Test fun reconnectsAfterServerRestartWithoutUserAction() = runBlocking {
        val first = TestSshServer().also { it.authorize(key.public); servers += it }
        val port = first.actualPort
        val m = manager({ port }, { first.hostFingerprint })
        assertEquals(SshOutcome.CONNECTED, m.connect().outcome)

        first.stop()
        withTimeout(10_000) { m.state.first { it is ConnState.Reconnecting } }

        val second = TestSshServer(port = port, hostKeyPair = first.hostKey).also { it.authorize(key.public); servers += it }
        withTimeout(15_000) { m.state.first { it is ConnState.Connected } }
        assertTrue(m.session!!.isConnected)
        m.disconnect()
        second.stop()
    }

    @Test fun authRejectionIsNotRetried() = runBlocking {
        val s = TestSshServer().also { servers += it } // 鍵を登録しない
        val attempts = AtomicInteger()
        val m = manager({ s.actualPort }, { s.hostFingerprint }, attempts)
        assertEquals(SshOutcome.AUTH_REJECTED, m.connect().outcome)
        kotlinx.coroutines.delay(1_500)
        assertTrue(m.state.value is ConnState.Failed)
        assertEquals(1, attempts.get())
    }

    @Test fun hostKeyChangeAfterRestartStopsReconnecting() = runBlocking {
        val first = TestSshServer().also { it.authorize(key.public); servers += it }
        val port = first.actualPort
        val m = manager({ port }, { first.hostFingerprint })
        assertEquals(SshOutcome.CONNECTED, m.connect().outcome)
        first.stop()
        withTimeout(10_000) { m.state.first { it is ConnState.Reconnecting } }
        TestSshServer(port = port).also { it.authorize(key.public); servers += it } // 別のホスト鍵
        val failed = withTimeout(15_000) { m.state.first { it is ConnState.Failed } } as ConnState.Failed
        assertEquals(SshOutcome.HOST_KEY_MISMATCH, failed.outcome)
    }
}
