package io.github.ryomeblog.coderoam.core.preview

import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.ssh.HostKeyPolicy
import io.github.ryomeblog.coderoam.core.ssh.SshConnector
import io.github.ryomeblog.coderoam.core.ssh.SshSession
import io.github.ryomeblog.coderoam.core.ssh.SshTarget
import io.github.ryomeblog.coderoam.core.ssh.TestSshServer
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI

class PreviewTest {
    private lateinit var server: TestSshServer
    private lateinit var session: SshSession
    private val fwd = PreviewForwarder()

    @Before fun setUp() {
        server = TestSshServer()
        val key = TestSshServer.ed25519()
        server.authorize(key.public)
        val token = Pairing.newToken()
        server.writeProof(token)
        session = SshConnector().connect(SshTarget("127.0.0.1", server.actualPort, "droid"), key, HostKeyPolicy.Pairing(token)).session!!
    }

    @After fun tearDown() {
        fwd.closeAll()
        session.close()
        server.close()
    }

    @Test fun forwardsHttpThroughSsh() {
        val http = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        http.createContext("/") { ex ->
            val body = "<h1>Code Roam プレビュー</h1>".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        http.start()
        try {
            val r = fwd.open(session, http.address.port) as PreviewResult.Open
            val text = URI(r.url).toURL().readText()
            assertEquals("<h1>Code Roam プレビュー</h1>", text)
            assertTrue(fwd.openPorts().containsKey(http.address.port))
            // 2回目は同じ転送を再利用
            assertEquals(r, fwd.open(session, http.address.port))
        } finally {
            http.stop(0)
        }
    }

    @Test fun reportsNotListening() {
        val free = java.net.ServerSocket(0).use { it.localPort }
        assertEquals(PreviewResult.NotListening(free), fwd.open(session, free))
        assertTrue(fwd.open(null, 8000) is PreviewResult.Failed)
    }

    @Test fun urlPolicy() {
        assertTrue(PreviewForwarder.isPreviewUrl("http://127.0.0.1:4100/a?b", listOf(4100)))
        assertFalse(PreviewForwarder.isPreviewUrl("http://127.0.0.1:4101/", listOf(4100)))
        assertFalse(PreviewForwarder.isPreviewUrl("https://example.com/", listOf(4100)))
        assertFalse(PreviewForwarder.isPreviewUrl("javascript:alert(1)", listOf(4100)))
        assertEquals(listOf(5173, 3000), PreviewForwarder.parsePorts("5173, 3000 99999 x 5173"))
    }
}
