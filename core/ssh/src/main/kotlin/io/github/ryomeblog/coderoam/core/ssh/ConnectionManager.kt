package io.github.ryomeblog.coderoam.core.ssh

import io.github.ryomeblog.coderoam.core.setup.SshOutcome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.KeyPair

sealed interface ConnState {
    data object Disconnected : ConnState
    data object Connecting : ConnState
    data class Connected(val session: SshSession) : ConnState
    data class Reconnecting(val attempt: Int, val delayMs: Long, val lastDetail: String) : ConnState
    /** 自動では回復しない失敗（鍵不一致・証明不一致・認証拒否・証明なし） */
    data class Failed(val outcome: SshOutcome, val detail: String) : ConnState
}

/** 接続に必要な情報。呼び出しのたびに最新の保存値から作る。 */
data class ConnectRequest(
    val target: SshTarget,
    val keyPair: KeyPair,
    val policy: HostKeyPolicy,
    val defaultUser: String?,
)

/**
 * プロファイル1件分の接続を保持する。
 * - 切断を検知したら指数バックオフ（1,2,4,…最大30秒）で再接続。
 * - 認証拒否・ホスト鍵不一致・証明不一致は再試行しない（DESIGN.md §4）。
 * - 再接続でコマンドを再送しない。上位（ターミナル）は tmux attach のみ行う。
 */
class ConnectionManager(
    private val scope: CoroutineScope,
    private val connector: SshConnector,
    private val request: suspend () -> ConnectRequest?,
    private val onConnected: suspend (ConnectResult) -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val watchIntervalMs: Long = 3_000,
    private val maxBackoffMs: Long = 30_000,
) {
    private val _state = MutableStateFlow<ConnState>(ConnState.Disconnected)
    val state: StateFlow<ConnState> = _state
    private val mutex = Mutex()
    private var watchJob: Job? = null

    val session: SshSession? get() = (_state.value as? ConnState.Connected)?.session

    /** 1回接続を試みる。成功時は監視を開始する。 */
    suspend fun connect(): ConnectResult = mutex.withLock {
        session?.takeIf { it.isConnected }?.let { return ConnectResult(SshOutcome.CONNECTED, session = it, user = it.user) }
        _state.value = ConnState.Connecting
        val result = attemptOnce()
        if (result.outcome == SshOutcome.CONNECTED) startWatch()
        result
    }

    private suspend fun attemptOnce(): ConnectResult {
        val req = request() ?: return ConnectResult(SshOutcome.NOT_TRIED, "接続先が未設定です").also {
            _state.value = ConnState.Failed(it.outcome, it.detail)
        }
        val r = withContext(io) { connector.connect(req.target, req.keyPair, req.policy, req.defaultUser) }
        _state.value = when (r.outcome) {
            SshOutcome.CONNECTED -> ConnState.Connected(r.session!!)
            SshOutcome.UNREACHABLE, SshOutcome.NOT_TRIED -> ConnState.Disconnected
            else -> ConnState.Failed(r.outcome, r.detail)
        }
        if (r.outcome == SshOutcome.CONNECTED) onConnected(r)
        return r
    }

    private fun startWatch() {
        watchJob?.cancel()
        watchJob = scope.launch {
            while (isActive) {
                delay(watchIntervalMs)
                val s = session ?: return@launch
                if (s.isConnected) continue
                runCatching { s.close() }
                reconnectLoop()
                return@launch
            }
        }
    }

    private suspend fun reconnectLoop() {
        var attempt = 0
        var backoff = 1_000L
        var last = ""
        while (scope.isActive) {
            attempt++
            _state.value = ConnState.Reconnecting(attempt, backoff, last)
            delay(backoff)
            val r = mutex.withLock { attemptOnce() }
            when (r.outcome) {
                SshOutcome.CONNECTED -> { startWatch(); return }
                SshOutcome.UNREACHABLE, SshOutcome.NOT_TRIED -> {
                    last = r.detail
                    backoff = (backoff * 2).coerceAtMost(maxBackoffMs)
                }
                else -> return // Failed 状態のまま停止
            }
        }
    }

    /** 利用者操作による再接続（Failed からの復旧もここ）。 */
    suspend fun reconnectNow(): ConnectResult {
        watchJob?.cancel()
        session?.close()
        _state.value = ConnState.Disconnected
        return connect()
    }

    fun disconnect() {
        watchJob?.cancel()
        session?.close()
        _state.value = ConnState.Disconnected
    }
}
