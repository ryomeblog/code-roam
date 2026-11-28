package io.github.ryomeblog.coderoam.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.BuildConfig
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.setup.ProfileKind
import io.github.ryomeblog.coderoam.core.storage.AppSettings
import io.github.ryomeblog.coderoam.core.storage.ProfilesState
import io.github.ryomeblog.coderoam.ui.common.CheckItemRow
import io.github.ryomeblog.coderoam.ui.common.Section
import io.github.ryomeblog.coderoam.ui.common.copyToClipboard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** S11：接続先（方式変更・詳細編集・ペアリングリセット）、表示、データ、環境診断、ライセンス。 */
@Composable
fun SettingsScreen(c: AppContainer, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val profiles by c.store.profiles.collectAsStateWithLifecycle(null as ProfilesState?)
    val settings by c.store.settings.collectAsStateWithLifecycle(AppSettings())
    val setup by c.setup.state.collectAsStateWithLifecycle()
    val log by c.diagnostics.lines.collectAsStateWithLifecycle()
    var showLicenses by remember { mutableStateOf(false) }
    val p = profiles?.active ?: return
    var pubkey by remember(p.id) { mutableStateOf("") }
    LaunchedEffect(p.id) { pubkey = withContext(Dispatchers.IO) { c.keys.authorizedKey(p.id) } }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.settings), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        }

        Section(stringResource(R.string.settings_connection)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProfileKind.entries.forEach { k ->
                    val label = stringResource(if (k == ProfileKind.LOCAL) R.string.settings_local else R.string.settings_external)
                    if (k == p.kind) Button(onClick = {}) { Text(label) }
                    else OutlinedButton(onClick = { scope.launch { c.setup.switchKind(k) } }) { Text(label) }
                }
            }
            var host by remember(p.id, p.host) { mutableStateOf(p.host) }
            var port by remember(p.id, p.port) { mutableStateOf(p.port.toString()) }
            var user by remember(p.id, p.user) { mutableStateOf(p.user.orEmpty()) }
            OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.settings_host)) }, singleLine = true, keyboardOptions = io.github.ryomeblog.coderoam.ui.common.AsciiKeyboard)
            Row {
                OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, Modifier.width(110.dp),
                    label = { Text(stringResource(R.string.settings_port)) }, singleLine = true)
                OutlinedTextField(user, { user = it }, Modifier.weight(1f).padding(start = 8.dp), singleLine = true, keyboardOptions = io.github.ryomeblog.coderoam.ui.common.AsciiKeyboard,
                    label = { Text(stringResource(if (p.kind == ProfileKind.LOCAL) R.string.settings_user_auto else R.string.settings_user)) })
            }
            Button(onClick = {
                port.toIntOrNull()?.takeIf { it in 1..65535 }?.let { scope.launch { c.setup.editProfile(host, it, user) } }
            }) { Text(stringResource(R.string.save)) }
            Text(stringResource(R.string.settings_hostkey, p.pinnedFingerprint ?: stringResource(R.string.settings_hostkey_none)),
                fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            Text(stringResource(R.string.settings_pubkey, pubkey), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch { ctx.copyToClipboard(ctx.getString(R.string.setup_copy_command), c.setup.prepareCommand(), sensitive = true) }
                }) { Text(stringResource(R.string.setup_copy_command)) }
                OutlinedButton(onClick = { scope.launch { c.setup.resetPairing() } }) { Text(stringResource(R.string.settings_reset_pairing)) }
            }
        }

        Section(stringResource(R.string.settings_display)) {
            Text(stringResource(R.string.settings_font_scale, (settings.fontScale * 100).toInt()))
            Slider(settings.fontScale, { v -> scope.launch { c.store.updateSettings { it.copy(fontScale = v) } } }, valueRange = 0.7f..1.6f, steps = 8)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.settings_close_ime), Modifier.weight(1f))
                Switch(settings.closeImeAfterSend, { v -> scope.launch { c.store.updateSettings { it.copy(closeImeAfterSend = v) } } })
            }
        }

        Section(stringResource(R.string.settings_data)) {
            OutlinedButton(onClick = { scope.launch { c.store.clearDrafts() } }) { Text(stringResource(R.string.settings_clear_drafts)) }
        }

        Section(stringResource(R.string.settings_diagnostics)) {
            setup.judgement?.items?.forEach { CheckItemRow(it) }
            OutlinedButton(onClick = { ctx.copyToClipboard(ctx.getString(R.string.settings_copy_log), log.joinToString("\n")) }) {
                Text(stringResource(R.string.settings_copy_log))
            }
            Text(log.takeLast(30).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
        }

        Section(stringResource(R.string.settings_about)) {
            Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME))
            TextButton(onClick = { showLicenses = true }) { Text(stringResource(R.string.settings_licenses)) }
        }
    }
    if (showLicenses) {
        AlertDialog(
            onDismissRequest = { showLicenses = false },
            title = { Text(stringResource(R.string.settings_licenses)) },
            text = { Text(stringResource(R.string.licenses_text), fontSize = 12.sp) },
            confirmButton = { TextButton(onClick = { showLicenses = false }) { Text(stringResource(R.string.ok)) } },
        )
    }
}
