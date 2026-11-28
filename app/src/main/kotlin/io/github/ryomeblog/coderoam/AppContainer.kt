package io.github.ryomeblog.coderoam

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import io.github.ryomeblog.coderoam.core.ssh.ConnState
import io.github.ryomeblog.coderoam.core.ssh.ConnectRequest
import io.github.ryomeblog.coderoam.core.ssh.ConnectionManager
import io.github.ryomeblog.coderoam.core.ssh.HostKeyPolicy
import io.github.ryomeblog.coderoam.core.ssh.SshConnector
import io.github.ryomeblog.coderoam.core.ssh.SshTarget
import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.setup.ProfileKind
import io.github.ryomeblog.coderoam.core.storage.AppStore
import io.github.ryomeblog.coderoam.core.storage.ClientKeyStore
import io.github.ryomeblog.coderoam.core.storage.KeystoreCipher
import io.github.ryomeblog.coderoam.core.storage.SecretCipher
import io.github.ryomeblog.coderoam.service.ConnectionService
import io.github.ryomeblog.coderoam.setup.AndroidTerminalDetector
import io.github.ryomeblog.coderoam.setup.SetupCoordinator
import io.github.ryomeblog.coderoam.setup.TerminalDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.security.Security
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 手動DI（ADR-30）。テストでは各依存を差し替えたインスタンスを作る。 */
class AppContainer(
    val app: Application,
    cipher: SecretCipher = KeystoreCipher(),
    val terminalDetector: TerminalDetector = AndroidTerminalDetector(app),
    connector: SshConnector? = null,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val diagnostics = DiagnosticLog()

    init {
        // Android 同梱の縮小版 BC を完全版に置き換える（SSHJ の Ed25519/X25519 用）
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
    }

    val store = AppStore(File(app.noBackupFilesDir, "store"), cipher, scope)
    val keys = ClientKeyStore(File(app.noBackupFilesDir, "keys"), cipher)

    val connection = ConnectionManager(
        scope = scope,
        connector = connector ?: SshConnector(log = diagnostics::add),
        request = ::buildRequest,
        onConnected = { r ->
            // ペアリング成立時は指紋を固定し、使用済みトークンを破棄（新しいものへ置換）
            store.updateProfiles { s ->
                val p = s.active
                s.update(
                    p.copy(
                        pinnedFingerprint = r.newPin ?: p.pinnedFingerprint,
                        user = r.user ?: p.user,
                        pairToken = if (r.newPin != null) Pairing.newToken() else p.pairToken,
                    ),
                )
            }
        },
    )

    val setup = SetupCoordinator(this)

    /** 現在のプロジェクトの作業状態（ターミナル・プレビュー転送）。 */
    val workspace = io.github.ryomeblog.coderoam.work.Workspace(scope, connection)

    init {
        scope.launch {
            connection.state.collect { st ->
                val svc = Intent(app, ConnectionService::class.java)
                when (st) {
                    is ConnState.Connected -> runCatching { ContextCompat.startForegroundService(app, svc) }
                    is ConnState.Disconnected, is ConnState.Failed -> app.stopService(svc)
                    else -> Unit
                }
            }
        }
    }

    private suspend fun buildRequest(): ConnectRequest? {
        val p = store.profilesNow().active
        if (p.host.isBlank()) return null
        if (p.kind == ProfileKind.EXTERNAL && p.user == null) return null
        val policy = p.pinnedFingerprint?.let { HostKeyPolicy.Pinned(it) } ?: HostKeyPolicy.Pairing(p.pairToken)
        return ConnectRequest(
            target = SshTarget(p.host, p.port, p.user),
            keyPair = keys.loadOrCreate(p.id),
            policy = policy,
            defaultUser = if (p.kind == ProfileKind.LOCAL) SshConnector.DEFAULT_LOCAL_USER else null,
        )
    }
}

/** 診断ログ（メモリのみ、上限500行）。秘密鍵・トークン・下書きを書かないこと。 */
class DiagnosticLog {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines
    fun add(line: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _lines.update { (it + "[$ts] $line").takeLast(500) }
    }
}
