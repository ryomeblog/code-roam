package io.github.ryomeblog.coderoam.ui.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.setup.CheckItem
import io.github.ryomeblog.coderoam.core.setup.CheckState
import io.github.ryomeblog.coderoam.core.ssh.ConnState
import io.github.ryomeblog.coderoam.ui.theme.CrColors

fun Context.copyToClipboard(label: String, text: String, sensitive: Boolean = false) {
    val clip = ClipData.newPlainText(label, text)
    if (sensitive && android.os.Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    Toast.makeText(this, getString(R.string.copied, label), Toast.LENGTH_SHORT).show()
}

@Composable
fun Section(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
fun CheckItemRow(item: CheckItem) {
    val (mark, color) = when (item.state) {
        CheckState.READY -> "✅" to CrColors.ok
        CheckState.NEEDS_ACTION -> "⚠️" to CrColors.warn
        CheckState.UNKNOWN -> "❔" to CrColors.muted
        CheckState.UNSUPPORTED -> "⛔" to CrColors.bad
        null -> "…" to CrColors.muted
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(mark, Modifier.width(28.dp))
        Text(item.label, Modifier.weight(1f))
        Text(item.detail, color = color, fontSize = 12.sp, modifier = Modifier.weight(1.4f))
    }
}

/** 全画面共通の接続状態表示。タップで再接続・設定へ。 */
@Composable
fun ConnectionChip(state: ConnState, onClick: () -> Unit) {
    val (label, color) = when (state) {
        is ConnState.Connected -> stringResource(R.string.conn_connected) to CrColors.ok
        ConnState.Connecting -> stringResource(R.string.conn_connecting) to CrColors.warn
        is ConnState.Reconnecting -> stringResource(R.string.conn_reconnecting, state.attempt) to CrColors.warn
        ConnState.Disconnected -> stringResource(R.string.conn_disconnected) to CrColors.muted
        is ConnState.Failed -> stringResource(R.string.conn_failed) to CrColors.bad
    }
    AssistChip(onClick = onClick, label = { Text("● $label", color = color, fontSize = 12.sp) })
}

/**
 * URL・パス・ホスト名など英数字の入力欄（日本語IMEのかな入力で始まらないようにする）。
 * Pixel 8a の Gboard（12キー日本語）は Uri / IME_FLAG_FORCE_ASCII を無視したため、
 * 英字配列が確実に出るパスワード種別を使う（表示は伏せない：visualTransformation は既定のまま）。DECISIONS ADR-38。
 */
val AsciiKeyboard = androidx.compose.foundation.text.KeyboardOptions(
    keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
    autoCorrectEnabled = false,
    capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None,
)
