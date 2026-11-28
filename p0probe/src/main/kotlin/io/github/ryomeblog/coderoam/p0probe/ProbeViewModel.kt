package io.github.ryomeblog.coderoam.p0probe

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.ryomeblog.coderoam.core.setup.CheckState
import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.setup.PrepareCommand
import io.github.ryomeblog.coderoam.core.setup.ProfileKind
import io.github.ryomeblog.coderoam.core.setup.SetupJudge
import io.github.ryomeblog.coderoam.core.setup.SetupJudgement
import io.github.ryomeblog.coderoam.core.setup.SetupObservation
import io.github.ryomeblog.coderoam.core.setup.SshOutcome
import io.github.ryomeblog.coderoam.core.setup.TerminalStateJudge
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
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ProbeUiState(
    val profile: Profile? = null,
    val terminalPackage: String? = null,
    val observation: SetupObservation? = null,
    val judgement: SetupJudgement? = null,
    val authorizedKey: String = "",
    val checking: Boolean = false,
    val log: List<String> = emptyList(),
)

/**
 * 状態判定型セットアップ（v0.7）。利用者に方式やステップを選ばせず、
 * 起動・復帰・表示中ポーリングで自動判定し、判定結果一覧と「次の1手」を出す。
 */
class ProbeViewModel(app: Application) : AndroidViewModel(app) {
    private val detector = TerminalDetector(app)
    private val profiles = ProfileStore(app)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(ProbeUiState())
    val state: StateFlow<ProbeUiState> = _state

    /** 接続ごとの P0 追加検査（SFTP/PTY 等）を一度だけ走らせるためのフラグ */
    private var diagnosticsDone = false

    init {
        // Android 同梱の縮小版 BC を完全版に置き換える（SSHJ の Ed25519/X25519 用）
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        log("device=${Build.MANUFACTURER} ${Build.MODEL} android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} build=${Build.DISPLAY}")
        _state.update { it.copy(profile = profiles.load(profiles.activeKind)) }
    }

    /**
     * 画面が前面にある間だけ呼ばれるループ（Activity の repeatOnLifecycle(RESUMED)）。
     * 復帰直後に必ず1回判定し、その後は keepPolling の間だけ間隔を延ばしながら再判定する。
     * 認証拒否・鍵不一致では自動ループしない（次の復帰時に1回だけ再判定）。
     */
    suspend fun autoCheckWhileVisible() {
        var interval = 3_000L
        while (currentCoroutineContextActive()) {
            val j = checkOnce()
            if (j?.keepPolling != true) return
            delay(interval)
            interval = (interval * 3 / 2).coerceAtMost(10_000L)
        }
    }

    private suspend fun currentCoroutineContextActive() = currentCoroutineContext().isActive

    /** 重複実行を抑制した1回分の判定。 */
    private suspend fun checkOnce(): SetupJudgement? = mutex.withLock {
        val profile = profiles.load(profiles.activeKind)
        val keys = ProbeKeyStore(getApplication(), profile.id)
        _state.update { it.copy(checking = true, profile = profile) }
        try {
            // 外部SSHは Android 設定判定を完全に迂回する
            val (terminal, pkg) = if (profile.kind == ProfileKind.LOCAL) {
                val d = withContext(Dispatchers.Default) { detector.detect() }
                TerminalStateJudge.judge(d.result) to d.packageName
            } else {
                null to null
            }
            observe(profile, terminal, SshOutcome.NOT_TRIED, pkg = pkg)

            val (keyPair, line) = withContext(Dispatchers.IO) {
                val kp = keys.loadOrCreate(); kp to keys.authorizedKey(kp)
            }
            _state.update { it.copy(authorizedKey = line) }

            val canTrySsh = profile.kind == ProfileKind.EXTERNAL && profile.host.isNotBlank() && profile.user != null ||
                profile.kind == ProfileKind.LOCAL
            val result = if (canTrySsh) {
                withContext(Dispatchers.IO) {
                    SshChecker(::log).check(profile, keyPair, runDiagnostics = !diagnosticsDone)
                }
            } else {
                CheckResult(SshOutcome.NOT_TRIED, "接続先が未設定です")
            }
            if (result.ssh == SshOutcome.CONNECTED) {
                diagnosticsDone = true
                profiles.save(profile.copy(
                    pinnedFingerprint = result.newPin ?: profile.pinnedFingerprint,
                    user = result.user ?: profile.user,
                    // ペアリング成立後は使用済みトークンを破棄（新しいものに置き換え）
                    pairToken = if (result.newPin != null) Pairing.newToken() else profile.pairToken,
                ))
            } else {
                diagnosticsDone = false
            }
            return observe(profiles.load(profile.kind), terminal, result.ssh, result.detail, result.tools, pkg)
        } finally {
            _state.update { it.copy(checking = false) }
        }
    }

    private fun observe(
        profile: Profile,
        terminal: CheckState?,
        ssh: SshOutcome,
        detail: String = "",
        tools: Map<io.github.ryomeblog.coderoam.core.setup.Tool, io.github.ryomeblog.coderoam.core.setup.ToolResult> = emptyMap(),
        pkg: String?,
    ): SetupJudgement {
        val o = SetupObservation(profile.kind, terminal, ssh, detail, tools, profile.commandCopied)
        val j = SetupJudge.judge(o)
        val prev = _state.value.judgement
        if (prev?.next != j.next || prev.reason != j.reason) log("判定: ${j.next} — ${j.reason}")
        _state.update { it.copy(profile = profile, observation = o, judgement = j, terminalPackage = pkg) }
        return j
    }

    /** 準備コマンド（公開鍵と使い捨てトークンのみを含む）を作る。コピーは記録するが成功の根拠にはしない。 */
    suspend fun prepareCommand(): String = withContext(Dispatchers.IO) {
        val profile = profiles.load(profiles.activeKind)
        val keys = ProbeKeyStore(getApplication(), profile.id)
        val line = keys.authorizedKey(keys.loadOrCreate())
        val script = getApplication<Application>().assets.open("coderoam-setup.sh").use { it.readBytes().decodeToString() }
        val mode = if (profile.kind == ProfileKind.LOCAL) PrepareCommand.Mode.LOCAL else PrepareCommand.Mode.EXTERNAL
        profiles.save(profile.copy(commandCopied = true))
        log("準備コマンドをコピー（${mode.name}）")
        PrepareCommand.build(script, line, profile.pairToken, if (mode == PrepareCommand.Mode.LOCAL) profile.port else 2222, mode)
    }

    fun launchTerminal() {
        val pkg = _state.value.terminalPackage
        val ok = pkg != null && detector.launchTerminal(pkg)
        log(if (ok) "ターミナル起動要求: $pkg（VM稼働は SSH で確認）" else "ターミナルを起動できません。手動で起動してください")
    }

    fun openSettings() = log("設定を開く: ${detector.openSettingsFallback()}（開いただけでは成功扱いしない）")

    // ---- 詳細設定（接続方式の変更・編集。初回の方式選択ではない） ----
    fun switchKind(kind: ProfileKind) {
        profiles.activeKind = kind
        diagnosticsDone = false
        _state.update { it.copy(profile = profiles.load(kind), judgement = null, observation = null) }
        log("接続方式を変更: $kind")
    }

    fun editProfile(host: String, port: Int, user: String?) {
        val p = profiles.load(profiles.activeKind)
        profiles.save(p.copy(host = host.trim(), port = port, user = user?.trim()?.ifEmpty { null }))
        _state.update { it.copy(profile = profiles.load(p.kind)) }
    }

    /** ホスト鍵変更時の復旧: 固定指紋・トークンを破棄してペアリングからやり直す（鍵は保持）。 */
    fun resetPairing() {
        profiles.reset(profiles.activeKind)
        diagnosticsDone = false
        _state.update { it.copy(profile = profiles.load(profiles.activeKind)) }
        log("ペアリングをリセットしました。準備コマンドを再実行してください")
    }

    fun clearLog() = _state.update { it.copy(log = emptyList()) }

    private fun log(line: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _state.update { it.copy(log = it.log + "[$ts] $line") }
    }
}
