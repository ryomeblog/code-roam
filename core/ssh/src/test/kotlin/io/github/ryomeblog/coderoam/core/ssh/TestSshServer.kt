package io.github.ryomeblog.coderoam.core.ssh

import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.setup.SshKeys
import net.schmizz.sshj.common.Buffer
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.core.CoreModuleProperties
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.forward.AcceptAllForwardingFilter
import org.apache.sshd.server.shell.ProcessShellFactory
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.Security
import kotlin.concurrent.thread

/**
 * 結合テスト用の JVM 内 SSH サーバー（Apache MINA SSHD）。
 * 標準ターミナルVMの代替として、ユーザー droid・公開鍵認証のみ・認証前バナー・SFTP・exec・ローカル転送を再現する。
 * exec は一時ホームディレクトリで /bin/sh -c を実行する（macOS/Linux の開発機で動く）。
 */
class TestSshServer(
    val allowedUser: String = "droid",
    private val port: Int = 0,
    hostKeyPair: KeyPair? = null,
) : AutoCloseable {
    val home: Path = Files.createTempDirectory("coderoam-sshd-home")
    val hostKey: KeyPair = hostKeyPair ?: KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    val hostFingerprint: String = SshKeys.sha256Fingerprint(Buffer.PlainBuffer().putPublicKey(hostKey.public).compactData)
    private val authorized = mutableSetOf<PublicKey>()
    private val server: SshServer = SshServer.setUpDefaultServer()
    val actualPort: Int get() = server.port

    init {
        ensureBc()
        server.host = "127.0.0.1"
        server.port = port
        server.keyPairProvider = KeyPairProvider.wrap(hostKey)
        server.setPublickeyAuthenticator { user, key, _ -> user == allowedUser && authorized.any { it.encoded.contentEquals(key.encoded) } }
        server.passwordAuthenticator = null
        server.keyboardInteractiveAuthenticator = null
        CoreModuleProperties.WELCOME_BANNER.set(server, "CODEROAM1|$allowedUser|2222\n")
        server.fileSystemFactory = VirtualFileSystemFactory(home)
        server.subsystemFactories = listOf(SftpSubsystemFactory())
        server.forwardingFilter = AcceptAllForwardingFilter.INSTANCE
        server.setCommandFactory { _, command -> ShCommand(command, home) }
        server.shellFactory = ProcessShellFactory("/bin/sh", "/bin/sh", "-i")
        server.start()
    }

    fun authorize(key: PublicKey) { authorized += key }

    /** 準備スクリプトと同じ形式でペアリング証明を置く。 */
    fun writeProof(token: String) {
        val dir = home.resolve(".coderoam").also { Files.createDirectories(it) }
        Files.writeString(dir.resolve("hostkey-proof"), Pairing.proof(hostFingerprint, token) + "\n")
    }

    fun stop() = server.stop(true)

    override fun close() {
        runCatching { server.stop(true) }
        home.toFile().deleteRecursively()
    }

    private class ShCommand(private val command: String, private val home: Path) : Command {
        private lateinit var input: InputStream
        private lateinit var out: OutputStream
        private lateinit var err: OutputStream
        private lateinit var exit: ExitCallback
        override fun setInputStream(i: InputStream) { input = i }
        override fun setOutputStream(o: OutputStream) { out = o }
        override fun setErrorStream(e: OutputStream) { err = e }
        override fun setExitCallback(c: ExitCallback) { exit = c }
        override fun start(channel: ChannelSession, env: Environment) {
            thread(isDaemon = true) {
                val code = runCatching {
                    val p = ProcessBuilder("/bin/sh", "-c", command).directory(home.toFile())
                        .also { it.environment()["HOME"] = home.toString() }.start()
                    val pin = thread(isDaemon = true) { runCatching { input.copyTo(p.outputStream); p.outputStream.close() } }
                    val perr = thread(isDaemon = true) { p.errorStream.copyTo(err); err.flush() }
                    p.inputStream.copyTo(out); out.flush()
                    perr.join(); pin.interrupt()
                    p.waitFor()
                }.getOrElse { 127 }
                exit.onExit(code)
            }
        }
        override fun destroy(channel: ChannelSession) {}
    }

    companion object {
        fun ensureBc() {
            if (Security.getProvider("BC") !is BouncyCastleProvider) {
                Security.removeProvider("BC")
                Security.insertProviderAt(BouncyCastleProvider(), 1)
            }
        }

        fun ed25519(): KeyPair = KeyPairGenerator.getInstance("Ed25519", BouncyCastleProvider()).generateKeyPair()
    }
}
