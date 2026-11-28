package io.github.ryomeblog.coderoam.core.ssh

import io.github.ryomeblog.coderoam.core.setup.PosixQuote
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.LocalPortForwarder
import net.schmizz.sshj.connection.channel.direct.Parameters
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.sftp.SFTPClient
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class ExecResult(val status: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = status == 0
}

/**
 * 認証・ホスト鍵確認済みの SSH 接続。SFTP / exec / PTY / ローカル転送は別チャネルで開く。
 * コマンドは必ず [exec] の args 版（PosixQuote）で組み立てる（DESIGN.md §6）。
 */
class SshSession internal constructor(
    private val client: SSHClient,
    val user: String,
    val hostKeyFingerprint: String,
) : Closeable {

    val isConnected: Boolean get() = client.isConnected && client.isAuthenticated

    @Volatile private var sftpClient: SFTPClient? = null

    /** 生のコマンド文字列で実行する。利用者入力を連結してはならない（内部の固定コマンド専用）。 */
    fun execRaw(command: String, stdin: ByteArray? = null, timeoutMs: Long = 30_000): ExecResult =
        client.startSession().use { s ->
            val cmd = s.exec(command)
            if (stdin != null) {
                cmd.outputStream.write(stdin)
                cmd.outputStream.flush()
            }
            cmd.outputStream.close()
            val err = ByteArrayOutputStream()
            val errReader = thread(isDaemon = true, name = "ssh-stderr") { cmd.errorStream.copyTo(err) }
            val out = cmd.inputStream.readBytes()
            errReader.join(timeoutMs)
            cmd.join(timeoutMs, TimeUnit.MILLISECONDS)
            ExecResult(cmd.exitStatus ?: -1, out.toString(Charsets.UTF_8), err.toString(Charsets.UTF_8))
        }

    /** 引数を POSIX 引用して実行する。cwd があれば `cd -- <cwd> &&` を前置する。 */
    fun exec(args: List<String>, cwd: String? = null, stdin: ByteArray? = null, timeoutMs: Long = 30_000): ExecResult =
        execRaw(buildCommand(args, cwd), stdin, timeoutMs)

    /** 長時間・逐次出力のコマンド（clone 等）。出力は行単位でコールバック。キャンセルは返り値の close。 */
    fun execStreaming(args: List<String>, cwd: String? = null, onLine: (String) -> Unit): StreamingExec {
        val s = client.startSession()
        val cmd = s.exec(buildCommand(args, cwd))
        cmd.outputStream.close()
        val pump = { input: InputStream ->
            thread(isDaemon = true) {
                runCatching {
                    input.bufferedReader(Charsets.UTF_8).useLines { lines ->
                        // git の進捗は \r 区切りなので分割して流す
                        lines.forEach { l -> l.split('\r').filter { it.isNotBlank() }.forEach(onLine) }
                    }
                }
            }
        }
        val t1 = pump(cmd.inputStream)
        val t2 = pump(cmd.errorStream)
        return StreamingExec(s, cmd, listOf(t1, t2))
    }

    fun openShell(term: String = "xterm-256color", cols: Int = 80, rows: Int = 24): ShellChannel {
        val s = client.startSession()
        s.allocatePTY(term, cols, rows, 0, 0, emptyMap())
        return ShellChannel(s, s.startShell())
    }

    /**
     * PTY 付きでコマンドを直接起動する（例：`tmux new-session -A -s <name>`）。
     * シェルへ文字列を打ち込まないため、起動直後の入力破棄（P0-02 で確認）の影響を受けない。
     */
    fun openPty(args: List<String>, cwd: String? = null, term: String = "xterm-256color", cols: Int = 80, rows: Int = 24): ShellChannel {
        val s = client.startSession()
        s.allocatePTY(term, cols, rows, 0, 0, emptyMap())
        val cmd = s.exec(buildCommand(args, cwd))
        return ShellChannel(s, cmd)
    }

    @Synchronized
    fun sftp(): SFTPClient {
        val existing = sftpClient
        if (existing != null && client.isConnected) return existing
        return client.newSFTPClient().also { sftpClient = it }
    }

    /**
     * Android 側 127.0.0.1:<空きポート> → 接続先 127.0.0.1:[remotePort] のローカル転送（ADR-31）。
     * ループバックにのみバインドし、LAN に公開しない。
     */
    fun forwardLocal(remotePort: Int, localPort: Int = 0): LocalForward {
        require(remotePort in 1..65535)
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), localPort))
        val params = Parameters("127.0.0.1", ss.localPort, "127.0.0.1", remotePort)
        val forwarder = client.newLocalPortForwarder(params, ss)
        val t = thread(isDaemon = true, name = "fwd-$remotePort") { runCatching { forwarder.listen() } }
        return LocalForward(ss.localPort, remotePort, ss, forwarder, t)
    }

    override fun close() {
        runCatching { sftpClient?.close() }
        runCatching { client.disconnect() }
    }

    companion object {
        fun buildCommand(args: List<String>, cwd: String? = null): String {
            require(args.isNotEmpty())
            val body = PosixQuote.join(args)
            return if (cwd == null) body else "cd -- ${PosixQuote.quote(cwd)} && $body"
        }
    }
}

class StreamingExec internal constructor(
    private val session: Session,
    private val command: Session.Command,
    private val pumps: List<Thread>,
) : Closeable {
    /** 終了まで待って終了コードを返す（キャンセル時は -1）。 */
    fun await(timeoutMs: Long = 0): Int {
        pumps.forEach { if (timeoutMs > 0) it.join(timeoutMs) else it.join() }
        command.join(5, TimeUnit.SECONDS)
        return command.exitStatus ?: -1
    }

    override fun close() {
        runCatching { command.close() }
        runCatching { session.close() }
    }
}

class ShellChannel internal constructor(
    private val session: Session,
    private val shell: net.schmizz.sshj.connection.channel.Channel,
) : Closeable {
    val output: InputStream get() = shell.inputStream
    val isOpen: Boolean get() = shell.isOpen
    /** コマンド終了時の終了コード（実行中・不明は null） */
    val exitStatus: Int? get() = (shell as? net.schmizz.sshj.connection.channel.direct.SessionChannel)?.exitStatus

    @Synchronized
    fun write(bytes: ByteArray) {
        shell.outputStream.write(bytes)
        shell.outputStream.flush()
    }

    fun resize(cols: Int, rows: Int) {
        // Shell / Command とも実体は SessionChannel（window-change を送れる）
        (shell as? net.schmizz.sshj.connection.channel.direct.SessionChannel)?.changeWindowDimensions(cols, rows, 0, 0)
    }

    override fun close() {
        runCatching { shell.close() }
        runCatching { session.close() }
    }
}

class LocalForward internal constructor(
    val localPort: Int,
    val remotePort: Int,
    private val socket: ServerSocket,
    private val forwarder: LocalPortForwarder,
    private val thread: Thread,
) : Closeable {
    val isOpen: Boolean get() = !socket.isClosed && thread.isAlive
    override fun close() {
        runCatching { forwarder.close() }
        runCatching { socket.close() }
    }
}
