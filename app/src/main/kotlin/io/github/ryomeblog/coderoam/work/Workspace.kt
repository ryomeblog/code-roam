package io.github.ryomeblog.coderoam.work

import io.github.ryomeblog.coderoam.core.files.RemoteFiles
import io.github.ryomeblog.coderoam.core.git.GitRepo
import io.github.ryomeblog.coderoam.core.preview.PreviewForwarder
import io.github.ryomeblog.coderoam.core.ssh.ConnState
import io.github.ryomeblog.coderoam.core.ssh.ConnectionManager
import io.github.ryomeblog.coderoam.core.ssh.SshSession
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.core.terminal.SessionKind
import io.github.ryomeblog.coderoam.core.terminal.SessionName
import io.github.ryomeblog.coderoam.core.terminal.TerminalSession
import io.github.ryomeblog.coderoam.core.terminal.Tmux
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class NotConnectedException : Exception("接続されていません")

/**
 * 現在のプロジェクトの作業状態（ターミナルセッション・プレビュー転送）。
 * 切断時はチャネルを閉じ、再接続時は tmux へ attach し直すだけ（コマンドは再送しない）。
 */
class Workspace(private val scope: CoroutineScope, private val connection: ConnectionManager) {
    private val mutex = Mutex()
    private val _sessions = MutableStateFlow<List<TerminalSession>>(emptyList())
    val sessions: StateFlow<List<TerminalSession>> = _sessions
    private val _active = MutableStateFlow(0)
    val active: StateFlow<Int> = _active
    val preview = PreviewForwarder()
    private var project: Project? = null

    /** 外部（Claude 等）による変更の可能性を画面へ知らせる通番。 */
    val changeTick = MutableStateFlow(0L)

    init {
        scope.launch {
            connection.state.collect { st ->
                when (st) {
                    is ConnState.Connected -> withContext(Dispatchers.IO) { reattach(st.session) }
                    is ConnState.Reconnecting, ConnState.Disconnected, is ConnState.Failed -> {
                        _sessions.value.forEach { it.detach() }
                        preview.closeAll()
                    }
                    else -> Unit
                }
            }
        }
    }

    fun session(): SshSession = connection.session?.takeIf { it.isConnected } ?: throw NotConnectedException()

    fun files(p: Project) = RemoteFiles(session(), p.rootPath)
    fun git(p: Project) = GitRepo(session(), p.rootPath)

    /** プロジェクトを開く：既存の tmux セッションを探し、無ければ Claude セッションを1つ作る。 */
    suspend fun open(p: Project) = mutex.withLock {
        if (project?.id == p.id && _sessions.value.isNotEmpty()) return@withLock
        withContext(Dispatchers.IO) {
            _sessions.value.forEach { it.detach() }
            preview.closeAll()
        }
        project = p
        val s = connection.session
        val names = if (s?.isConnected == true) withContext(Dispatchers.IO) { runCatching { Tmux.list(s, p.id) }.getOrDefault(emptyList()) } else emptyList()
        val list = names.ifEmpty { listOf(SessionName(p.id, SessionKind.CLAUDE, 1)) }.map { TerminalSession(it, p.rootPath) }
        _sessions.value = list
        _active.value = 0
        if (s?.isConnected == true) withContext(Dispatchers.IO) { list.forEach { it.attach(s) } }
    }

    fun select(i: Int) {
        if (i in _sessions.value.indices) _active.value = i
    }

    suspend fun add(kind: SessionKind): Boolean = mutex.withLock {
        val p = project ?: return@withLock false
        val cur = _sessions.value
        if (cur.size >= MAX_SESSIONS) return@withLock false
        val idx = (cur.filter { it.name.kind == kind }.maxOfOrNull { it.name.index } ?: 0) + 1
        val t = TerminalSession(SessionName(p.id, kind, idx), p.rootPath)
        _sessions.value = cur + t
        _active.value = _sessions.value.lastIndex
        connection.session?.takeIf { it.isConnected }?.let { s -> withContext(Dispatchers.IO) { t.attach(s) } }
        true
    }

    /** セッション終了（UI で確認済み）。tmux セッションごと終了する。 */
    suspend fun close(t: TerminalSession) = mutex.withLock {
        withContext(Dispatchers.IO) { t.detach() }
        connection.session?.takeIf { it.isConnected }?.let { s -> withContext(Dispatchers.IO) { runCatching { Tmux.kill(s, t.name) } } }
        _sessions.value = _sessions.value - t
        _active.value = _active.value.coerceIn(0, (_sessions.value.size - 1).coerceAtLeast(0))
    }

    /** 終了したセッション（exit 済み）を作り直して attach する。 */
    suspend fun restart(t: TerminalSession) = withContext(Dispatchers.IO) {
        connection.session?.takeIf { it.isConnected }?.let { t.attach(it) }
    }

    private fun reattach(s: SshSession) {
        _sessions.value.forEach { runCatching { it.attach(s) } }
    }

    fun notifyChanged() {
        changeTick.value = changeTick.value + 1
    }

    companion object {
        const val MAX_SESSIONS = 4
    }
}
