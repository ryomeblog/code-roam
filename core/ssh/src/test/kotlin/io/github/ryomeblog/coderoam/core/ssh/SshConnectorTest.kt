package io.github.ryomeblog.coderoam.core.ssh

import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.setup.SshOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import kotlin.concurrent.thread

class SshConnectorTest {
    private lateinit var server: TestSshServer
    private val key = TestSshServer.ed25519()
    private val token = Pairing.newToken()
    private val connector = SshConnector(connectTimeoutMs = 3_000)
    private val opened = mutableListOf<AutoCloseable>()

    @Before fun setUp() {
        server = TestSshServer()
        server.authorize(key.public)
    }

    @After fun tearDown() {
        opened.forEach { runCatching { it.close() } }
        server.close()
    }

    private fun target(user: String? = "droid") = SshTarget("127.0.0.1", server.actualPort, user)
    private fun ConnectResult.track() = also { r -> r.session?.let(opened::add) }

    @Test fun pairingSucceedsAndPinsObservedHostKey() {
        server.writeProof(token)
        val r = connector.connect(target(), key, HostKeyPolicy.Pairing(token)).track()
        assertEquals(SshOutcome.CONNECTED, r.outcome)
        assertEquals(server.hostFingerprint, r.newPin)
        assertEquals("droid", r.user)
    }

    @Test fun pairingWithWrongTokenIsRejected() {
        server.writeProof(Pairing.newToken())
        val r = connector.connect(target(), key, HostKeyPolicy.Pairing(token)).track()
        assertEquals(SshOutcome.PROOF_INVALID, r.outcome)
        assertNull(r.session)
    }

    @Test fun missingProofIsReported() {
        assertEquals(SshOutcome.PROOF_MISSING, connector.connect(target(), key, HostKeyPolicy.Pairing(token)).track().outcome)
    }

    @Test fun pinnedHostKeyMustMatch() {
        val ok = connector.connect(target(), key, HostKeyPolicy.Pinned(server.hostFingerprint)).track()
        assertEquals(SshOutcome.CONNECTED, ok.outcome)
        assertNull(ok.newPin)
        val bad = connector.connect(target(), key, HostKeyPolicy.Pinned("SHA256:" + "A".repeat(43))).track()
        assertEquals(SshOutcome.HOST_KEY_MISMATCH, bad.outcome)
    }

    @Test fun unknownClientKeyIsAuthRejected() {
        val r = connector.connect(target(), TestSshServer.ed25519(), HostKeyPolicy.Pinned(server.hostFingerprint)).track()
        assertEquals(SshOutcome.AUTH_REJECTED, r.outcome)
    }

    @Test fun bannerProvidesUserNameWhenDefaultIsWrong() {
        server.writeProof(token)
        val r = connector.connect(target(user = null), key, HostKeyPolicy.Pairing(token), defaultUser = "nobody").track()
        assertEquals(SshOutcome.CONNECTED, r.outcome)
        assertEquals("droid", r.user)
    }

    @Test fun unreachablePort() {
        val free = ServerSocket(0).use { it.localPort }
        val r = connector.connect(SshTarget("127.0.0.1", free, "droid"), key, HostKeyPolicy.Pairing(token))
        assertEquals(SshOutcome.UNREACHABLE, r.outcome)
    }

    @Test fun execQuotesArgumentsSafely() {
        val s = connector.connect(target(), key, HostKeyPolicy.Pinned(server.hostFingerprint)).track().session!!
        val tricky = listOf("a b", "it's", "\$(echo pwned)", "日本語", "--", ";ls")
        val r = s.exec(listOf("printf", "%s\\n") + tricky)
        assertTrue(r.stderr, r.ok)
        assertEquals(tricky, r.stdout.trimEnd('\n').split('\n'))
        java.nio.file.Files.createDirectories(server.home.resolve("dir with space"))
        assertTrue(s.exec(listOf("pwd"), cwd = "dir with space").stdout.trim().endsWith("/dir with space"))
    }

    @Test fun execPassesStdinAndExitStatus() {
        val s = connector.connect(target(), key, HostKeyPolicy.Pinned(server.hostFingerprint)).track().session!!
        assertEquals("hello 日本", s.exec(listOf("cat"), stdin = "hello 日本".toByteArray()).stdout)
        assertEquals(3, s.exec(listOf("sh", "-c", "exit 3")).status)
    }

    @Test fun sftpRoundTrip() {
        val s = connector.connect(target(), key, HostKeyPolicy.Pinned(server.hostFingerprint)).track().session!!
        val sftp = s.sftp()
        sftp.mkdirs("work")
        val f = sftp.open("work/a.txt", setOf(net.schmizz.sshj.sftp.OpenMode.WRITE, net.schmizz.sshj.sftp.OpenMode.CREAT, net.schmizz.sshj.sftp.OpenMode.TRUNC))
        val bytes = "日本語 ✓\n".toByteArray()
        f.write(0, bytes, 0, bytes.size); f.close()
        assertEquals("日本語 ✓\n", java.nio.file.Files.readString(server.home.resolve("work/a.txt")))
        assertEquals(bytes.size.toLong(), sftp.stat("work/a.txt").size)
    }

    @Test fun localForwardReachesRemoteLoopbackService() {
        val remote = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            remote.accept().use { c ->
                c.getInputStream().bufferedReader().readLine()
                c.getOutputStream().write("HTTP/1.0 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray())
            }
        }
        val s = connector.connect(target(), key, HostKeyPolicy.Pinned(server.hostFingerprint)).track().session!!
        val fwd = s.forwardLocal(remote.localPort).also(opened::add)
        assertNotNull(fwd)
        val body = URI("http://127.0.0.1:${fwd.localPort}/").toURL().readText()
        assertEquals("ok", body)
        remote.close()
    }
}
