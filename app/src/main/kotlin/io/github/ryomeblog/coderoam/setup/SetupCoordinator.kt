package io.github.ryomeblog.coderoam.setup

import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.core.setup.CheckState
import io.github.ryomeblog.coderoam.core.setup.NextAction
import io.github.ryomeblog.coderoam.core.setup.PrepareCommand
import io.github.ryomeblog.coderoam.core.setup.ProfileKind
import io.github.ryomeblog.coderoam.core.setup.SetupJudge
import io.github.ryomeblog.coderoam.core.setup.SetupJudgement
import io.github.ryomeblog.coderoam.core.setup.SetupObservation
import io.github.ryomeblog.coderoam.core.setup.SshOutcome
import io.github.ryomeblog.coderoam.core.setup.TerminalStateJudge
import io.github.ryomeblog.coderoam.core.setup.Tool
import io.github.ryomeblog.coderoam.core.setup.ToolResult
import io.github.ryomeblog.coderoam.core.ssh.ConnState
import io.github.ryomeblog.coderoam.core.ssh.ToolProbe
import io.github.ryomeblog.coderoam.core.storage.ConnectionProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SetupUiState(
    val profile: ConnectionProfile? = null,
    val terminalPackage: String? = null,
    val judgement: SetupJudgement? = null,
    val tools: Map<Tool, ToolResult> = emptyMap(),
    val checking: Boolean = false,
)

/**
 * 状態判定型セットアップ（v0.7）。起動・復帰・表示中ポーリングで自動判定し、次の1手と判定一覧を出す。
 * 判定順: 保存済み接続 → ローカル利用可否 → 必要時のみOS設定 → SSH準備 → ホスト鍵 → 認証 → 各ツール。
 */
class SetupCoordinator(private val c: AppContainer) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(SetupUiState())
    val state: StateFlow<SetupUiState> = _state

    /** 前面表示中のループ。keepPolling の間だけ間隔を延ばしつつ再判定する。 */
    suspend fun autoCheckWhileVisible() {
        var interval = 3_000L
        while (currentCoroutineContext().isActive) {
            val j = checkOnce()
            if (j?.keepPolling != true) return
            delay(interval)
            interval = (interval * 3 / 2).coerceAtMost(10_000L)
        }
    }

    suspend fun checkOnce(): SetupJudgement? = mutex.withLock {
        val profile = c.store.profilesNow().active
        _state.update { it.copy(checking = true, profile = profile) }
        try {
            // 外部SSHは Android 設定判定を完全に迂回する
            var terminal: CheckState? = null
            var pkg: String? = null
            if (profile.kind == ProfileKind.LOCAL) {
                val d = withContext(Dispatchers.Default) { c.terminalDetector.detect() }
                terminal = TerminalStateJudge.judge(d.result)
                pkg = d.packageName
            }
            publish(profile, terminal, SshOutcome.NOT_TRIED, "", emptyMap(), pkg)

            val (outcome, detail) = when (val st = c.connection.state.value) {
                is ConnState.Connected -> if (st.session.isConnected) SshOutcome.CONNECTED to "" else connectNow()
                is ConnState.Failed -> st.outcome to st.detail
                else -> connectNow()
            }
            val tools = if (outcome == SshOutcome.CONNECTED) {
                c.connection.session?.let { s -> withContext(Dispatchers.IO) { ToolProbe.probe(s) } } ?: emptyMap()
            } else {
                emptyMap()
            }
            return publish(c.store.profilesNow().active, terminal, outcome, detail, tools, pkg)
        } finally {
            _state.update { it.copy(checking = false) }
        }
    }

    private suspend fun connectNow(): Pair<SshOutcome, String> {
        val r = c.connection.connect()
        return r.outcome to r.detail
    }

    private fun publish(
        profile: ConnectionProfile,
        terminal: CheckState?,
        ssh: SshOutcome,
        detail: String,
        tools: Map<Tool, ToolResult>,
        pkg: String?,
    ): SetupJudgement {
        val j = SetupJudge.judge(SetupObservation(profile.kind, terminal, ssh, detail, tools, profile.commandCopied))
        val prev = _state.value.judgement
        if (prev?.next != j.next || prev.reason != j.reason) c.diagnostics.add("判定: ${j.next} — ${j.reason}")
        _state.update { it.copy(profile = profile, judgement = j, tools = tools, terminalPackage = pkg) }
        return j
    }

    val isReady: Boolean get() = _state.value.judgement?.next == NextAction.READY

    /** 準備コマンドを作り、コピーしたことを記録する（同じ更新内でトークンを読むので食い違わない）。 */
    suspend fun prepareCommand(): String = withContext(Dispatchers.IO) {
        var cmd = ""
        c.store.updateProfiles { s ->
            val p = s.active
            val script = c.app.assets.open("coderoam-setup.sh").use { it.readBytes().decodeToString() }
            val mode = if (p.kind == ProfileKind.LOCAL) PrepareCommand.Mode.LOCAL else PrepareCommand.Mode.EXTERNAL
            cmd = PrepareCommand.build(
                script, c.keys.authorizedKey(p.id), p.pairToken,
                if (mode == PrepareCommand.Mode.LOCAL) p.port else 2222, mode,
            )
            s.update(p.copy(commandCopied = true))
        }
        c.diagnostics.add("準備コマンドをコピー")
        cmd
    }

    fun launchTerminal() {
        val pkg = _state.value.terminalPackage
        val ok = pkg != null && c.terminalDetector.launchTerminal(pkg)
        c.diagnostics.add(if (ok) "ターミナル起動要求: $pkg" else "ターミナルを起動できません")
    }

    fun openSettings() = c.diagnostics.add("設定を開く: ${c.terminalDetector.openSettingsFallback()}")

    suspend fun switchKind(kind: ProfileKind) {
        c.connection.disconnect()
        c.store.updateProfiles { s -> s.copy(activeId = s.profiles.first { it.kind == kind }.id) }
        _state.update { SetupUiState() }
    }

    suspend fun editProfile(host: String, port: Int, user: String?) {
        c.connection.disconnect()
        c.store.updateProfiles { s -> s.update(s.active.copy(host = host.trim(), port = port, user = user?.trim()?.ifEmpty { null })) }
    }

    /** ホスト鍵変更時の復旧：固定指紋・トークンを破棄してペアリングからやり直す。 */
    suspend fun resetPairing() {
        c.connection.disconnect()
        c.store.updateProfiles { s ->
            s.update(s.active.copy(pinnedFingerprint = null, user = null, pairToken = io.github.ryomeblog.coderoam.core.setup.Pairing.newToken(), commandCopied = false))
        }
        c.diagnostics.add("ペアリングをリセット")
    }
}
