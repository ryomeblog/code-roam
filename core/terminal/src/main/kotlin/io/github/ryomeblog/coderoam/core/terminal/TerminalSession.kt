package io.github.ryomeblog.coderoam.core.terminal

import io.github.ryomeblog.coderoam.core.ssh.ShellChannel
import io.github.ryomeblog.coderoam.core.ssh.SshSession
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.thread

enum class SessionKind(val label: String, val key: String) {
    CLAUDE("Claude", "claude"),
    BASH("Bash", "bash"),
    SERVER("Server", "server"),
}

sealed interface TermState {
    data object Detached : TermState
    data object Attaching : TermState
    data object Attached : TermState
    /** tmux セッション自体が終了した（exit 等） */
    data class Ended(val code: Int?) : TermState
    data class Error(val message: String) : TermState
}

/**
 * tmux 名：`cr-<projectId>-<kind><n>`。アプリ専用ソケット（-L coderoam）を使い、利用者自身の tmux と混ざらない。
 */
data class SessionName(val projectId: String, val kind: SessionKind, val index: Int) {
    val value: String get() = "cr-$projectId-${kind.key}$index"
    val label: String get() = if (index == 1) kind.label else "${kind.label} $index"

    companion object {
        private val re = Regex("^cr-([A-Za-z0-9]+)-(claude|bash|server)([0-9]+)$")
        fun parse(s: String): SessionName? {
            val m = re.matchEntire(s.trim()) ?: return null
            val kind = SessionKind.entries.first { it.key == m.groupValues[2] }
            return SessionName(m.groupValues[1], kind, m.groupValues[3].toInt())
        }
    }
}

object Tmux {
    const val SOCKET = "coderoam"
    const val CONF = ".coderoam/tmux.conf"

    /**
     * 外側端末（xterm.js）の代替画面を使わない（スクロールバックに履歴を残す）、ステータス行なし（タブはアプリが表示）、
     * 履歴 5000 行、ESC 遅延を短く。
     */
    val CONF_BODY = """
        # Managed by Code Roam. Used only with: tmux -L coderoam
        set -g terminal-overrides ',xterm*:smcup@:rmcup@'
        set -g history-limit 5000
        set -g status off
        set -g mouse off
        set -g escape-time 10
        set -g set-clipboard off
        setw -g aggressive-resize on
    """.trimIndent() + "\n"

    /** 設定ファイルの絶対パス（cwd がプロジェクトでもホームの設定を読む）。ensureConf で確定する。 */
    @Volatile private var confPath: String = CONF

    fun base(): List<String> = listOf("tmux", "-L", SOCKET, "-f", confPath, "-u")

    fun ensureConf(s: SshSession) {
        val home = s.execRaw("printf %s \"\$HOME\"").stdout.trim()
        if (home.startsWith("/")) confPath = "$home/$CONF"
        s.exec(listOf("mkdir", "-p", ".coderoam"))
        s.exec(listOf("sh", "-c", "cat > \"$1\"", "_", CONF), stdin = CONF_BODY.toByteArray())
    }

    fun list(s: SshSession, projectId: String): List<SessionName> {
        val r = s.exec(base() + listOf("ls", "-F", "#{session_name}"))
        if (!r.ok) return emptyList()
        return r.stdout.lines().mapNotNull { SessionName.parse(it) }.filter { it.projectId == projectId }
            .sortedWith(compareBy({ it.kind.ordinal }, { it.index }))
    }

    fun foregroundCommand(s: SshSession, name: SessionName): String? {
        val r = s.exec(base() + listOf("display-message", "-p", "-t", name.value, "#{pane_current_command}"))
        return r.stdout.trim().takeIf { r.ok && it.isNotEmpty() }
    }

    fun kill(s: SshSession, name: SessionName) = s.exec(base() + listOf("kill-session", "-t", name.value))

    /** シェルがフォアグラウンドか（Claude 起動ボタンを有効にする条件）。 */
    fun isShell(cmd: String?): Boolean = cmd != null && cmd.substringAfterLast('/').trimStart('-') in setOf("bash", "sh", "zsh", "fish", "dash")
}

/**
 * 1つの tmux セッションへの接続。再接続は attach のみで、コマンドを再送しない（AGENTS.md）。
 * 送信失敗は呼び出し側へ返し、キューに積まない。
 */
class TerminalSession(val name: SessionName, val root: String) {
    private val _state = MutableStateFlow<TermState>(TermState.Detached)
    val state: StateFlow<TermState> = _state
    private val _output = MutableSharedFlow<String>(extraBufferCapacity = 1024, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val output: SharedFlow<String> = _output
    val ring = OutputRing()

    @Volatile private var channel: ShellChannel? = null
    @Volatile private var cols = 80
    @Volatile private var rows = 24

    val isAttached: Boolean get() = channel?.isOpen == true

    @Synchronized
    fun attach(s: SshSession) {
        if (channel?.isOpen == true) return
        _state.value = TermState.Attaching
        try {
            Tmux.ensureConf(s)
            s.exec(listOf("mkdir", "-p", "--", root))
            val ch = s.openPty(Tmux.base() + listOf("new-session", "-A", "-s", name.value), cwd = root, cols = cols, rows = rows)
            channel = ch
            _state.value = TermState.Attached
            pump(s, ch)
        } catch (e: Exception) {
            channel = null
            _state.value = TermState.Error(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun pump(s: SshSession, ch: ShellChannel) = thread(isDaemon = true, name = "term-${name.value}") {
        val dec = Utf8StreamDecoder()
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = ch.output.read(buf)
                if (n < 0) break
                val text = dec.decode(buf, n)
                if (text.isNotEmpty()) {
                    ring.append(text)
                    _output.tryEmit(text)
                }
            }
        } catch (_: Exception) {
        }
        synchronized(this) {
            if (channel === ch) {
                channel = null
                _state.value = if (s.isConnected) TermState.Ended(ch.exitStatus) else TermState.Detached
            }
        }
    }

    /** 送信（失敗時は例外を返すだけで再送しない）。 */
    fun write(bytes: ByteArray): Result<Unit> = runCatching {
        val ch = channel ?: error("not attached")
        check(ch.isOpen) { "not attached" }
        ch.write(bytes)
    }

    fun resize(c: Int, r: Int) {
        if (c < 2 || r < 2) return
        cols = c; rows = r
        runCatching { channel?.resize(c, r) }
    }

    @Synchronized
    fun detach() {
        val ch = channel ?: return
        channel = null
        runCatching { ch.close() }
        _state.value = TermState.Detached
    }
}
