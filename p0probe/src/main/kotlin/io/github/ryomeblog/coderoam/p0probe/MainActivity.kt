package io.github.ryomeblog.coderoam.p0probe

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.ryomeblog.coderoam.core.setup.CheckItem
import io.github.ryomeblog.coderoam.core.setup.CheckState
import io.github.ryomeblog.coderoam.core.setup.NextAction
import io.github.ryomeblog.coderoam.core.setup.ProfileKind
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: ProbeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 前面にある間だけ自動判定。設定・ターミナルから戻るたびに再判定される（onResume相当）。
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.autoCheckWhileVisible() }
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    val s by vm.state.collectAsStateWithLifecycle()
                    ProbeScreen(s, vm, ::copy)
                }
            }
        }
    }

    private fun copy(label: String, text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "$label をコピーしました", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun ProbeScreen(s: ProbeUiState, vm: ProbeViewModel, copy: (String, String) -> Unit) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val copyCommand: (Boolean) -> Unit = { thenLaunch ->
        scope.launch {
            copy("準備コマンド", vm.prepareCommand())
            if (thenLaunch) vm.launchTerminal()
        }
    }
    val profile = s.profile

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row {
            Column(Modifier.weight(1f)) {
                Text("Code Roam P0 Probe", style = MaterialTheme.typography.titleLarge)
                Text(
                    profile?.let {
                        (if (it.kind == ProfileKind.LOCAL) "この端末" else "外部SSH") + "  ${it.user ?: "(自動)"}@${it.host}:${it.port}"
                    } ?: "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = { showDetails = !showDetails }) { Text(if (showDetails) "閉じる" else "詳細設定") }
        }
        if (s.checking) LinearProgressIndicator(Modifier.fillMaxWidth())

        if (showDetails && profile != null) DetailsSection(s, vm, copyCommand)

        s.judgement?.let { j -> NextActionCard(j.next, j.reason, s, vm, copyCommand) { showDetails = true } }

        Section("判定結果") {
            s.judgement?.items?.forEach { ItemRow(it) } ?: Text("確認しています…")
            Text("この画面にいる間と、他のアプリから戻ったときに自動で確認します。", style = MaterialTheme.typography.bodySmall)
        }

        Section("検証ログ（P0）") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { copy("検証ログ", s.log.joinToString("\n")) }) { Text("ログをコピー") }
                OutlinedButton(onClick = vm::clearLog) { Text("クリア") }
            }
            SelectionContainer { Text(s.log.joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
        }
    }
}

@Composable
private fun NextActionCard(
    next: NextAction,
    reason: String,
    s: ProbeUiState,
    vm: ProbeViewModel,
    copyCommand: (Boolean) -> Unit,
    openDetails: () -> Unit,
) {
    val warn = next == NextAction.STOP_HOST_KEY
    Card(
        Modifier.fillMaxWidth(),
        colors = if (warn) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer) else CardDefaults.cardColors(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                when (next) {
                    NextAction.CHECKING -> "確認しています"
                    NextAction.ENABLE_LINUX -> "Linux開発環境を有効にしてください"
                    NextAction.RUN_PREPARE_COMMAND -> "ターミナルで準備コマンドを実行してください"
                    NextAction.SETUP_EXTERNAL_SSH -> "外部SSHで開発できます"
                    NextAction.CHECK_EXTERNAL_SERVER -> "外部サーバーの準備が必要です"
                    NextAction.STOP_HOST_KEY -> "接続を停止しました"
                    NextAction.INSTALL_REQUIRED_TOOLS -> "必要なツールが不足しています"
                    NextAction.READY -> "開発を始められます"
                },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            )
            Text(reason)
            when (next) {
                NextAction.ENABLE_LINUX -> {
                    Text(
                        "設定 → 端末情報 → ビルド番号を7回タップ → 開発者向けオプション → Linux開発環境 をオン。終わったらこの画面に戻ると自動で確認します。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = vm::openSettings) { Text("設定を開く") }
                    Text("ターミナルを手動で開ける場合は、そのまま準備コマンドを実行しても構いません。", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { copyCommand(false) }) { Text("準備コマンドをコピー") }
                }
                NextAction.RUN_PREPARE_COMMAND, NextAction.INSTALL_REQUIRED_TOOLS -> {
                    Button(onClick = { copyCommand(s.terminalPackage != null) }) {
                        Text(if (s.terminalPackage != null) "コピーしてターミナルを開く" else "準備コマンドをコピー")
                    }
                    Text(
                        "ターミナルに貼り付けて実行 → sudo を承認 → 転送の許可を求められたら許可（通知が出ない場合はターミナルの ⚙ →「ポート管理」で 2222 をオン）。ターミナルから何かをコピーして戻る必要はありません。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                NextAction.SETUP_EXTERNAL_SSH -> Button(onClick = { vm.switchKind(ProfileKind.EXTERNAL); openDetails() }) { Text("外部SSHを設定する") }
                NextAction.CHECK_EXTERNAL_SERVER -> {
                    OutlinedButton(onClick = openDetails) { Text("接続先を編集") }
                    if (s.profile?.user != null && s.profile.host.isNotBlank()) {
                        Button(onClick = { copyCommand(false) }) { Text("外部用コマンドをコピー") }
                        Text("サーバーにログインして貼り付け・実行してください（sudo不要）。", style = MaterialTheme.typography.bodySmall)
                    }
                }
                NextAction.STOP_HOST_KEY -> {
                    Text("意図した再構築でない場合は接続しないでください。VMを作り直した場合のみ、ペアリングをリセットして準備コマンドを再実行します。",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = openDetails) { Text("詳細設定を開く") }
                }
                NextAction.READY -> Text("P0検証は docs/P0-VERIFICATION.md の手順で続けてください。", style = MaterialTheme.typography.bodySmall)
                NextAction.CHECKING -> Unit
            }
        }
    }
}

@Composable
private fun DetailsSection(s: ProbeUiState, vm: ProbeViewModel, copyCommand: (Boolean) -> Unit) {
    val p = s.profile ?: return
    var host by remember(p.kind, p.host) { mutableStateOf(p.host) }
    var port by remember(p.kind, p.port) { mutableStateOf(p.port.toString()) }
    var user by remember(p.kind, p.user) { mutableStateOf(p.user.orEmpty()) }
    Section("詳細設定") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileKind.entries.forEach { k ->
                val label = if (k == ProfileKind.LOCAL) "この端末" else "外部SSH"
                if (k == p.kind) Button(onClick = {}) { Text(label) } else OutlinedButton(onClick = { vm.switchKind(k) }) { Text(label) }
            }
        }
        OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text("ホスト") }, singleLine = true)
        Row {
            OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, Modifier.width(110.dp), label = { Text("ポート") }, singleLine = true)
            OutlinedTextField(user, { user = it }, Modifier.weight(1f).padding(start = 8.dp),
                label = { Text(if (p.kind == ProfileKind.LOCAL) "ユーザー（空欄=自動）" else "ユーザー") }, singleLine = true)
        }
        Button(onClick = { port.toIntOrNull()?.takeIf { it in 1..65535 }?.let { vm.editProfile(host, it, user) } }) { Text("保存") }
        Text("ホスト鍵: ${p.pinnedFingerprint ?: "未固定（ペアリング待ち）"}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        Text("公開鍵: ${s.authorizedKey}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { copyCommand(false) }) { Text("準備コマンドをコピー") }
            OutlinedButton(onClick = vm::resetPairing) { Text("ペアリングをリセット") }
        }
    }
}

@Composable
private fun ItemRow(item: CheckItem) {
    val (mark, color) = when (item.state) {
        CheckState.READY -> "✅" to Color(0xFF8DD8AF)
        CheckState.NEEDS_ACTION -> "⚠️" to Color(0xFFE9B18A)
        CheckState.UNKNOWN -> "❔" to Color(0xFF98A7BB)
        CheckState.UNSUPPORTED -> "⛔" to Color(0xFFFFB1B9)
        null -> "…" to Color(0xFF98A7BB)
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(mark, Modifier.width(28.dp))
        Text(item.label, Modifier.weight(1f))
        Text(item.detail, color = color, fontSize = 12.sp, modifier = Modifier.weight(1.4f))
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
