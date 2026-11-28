package io.github.ryomeblog.coderoam.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.setup.NextAction
import io.github.ryomeblog.coderoam.core.setup.ProfileKind
import io.github.ryomeblog.coderoam.core.setup.Tool
import io.github.ryomeblog.coderoam.ui.common.CheckItemRow
import io.github.ryomeblog.coderoam.ui.common.Section
import io.github.ryomeblog.coderoam.ui.common.copyToClipboard
import kotlinx.coroutines.launch

/** S01：自動判定の結果に応じて「次の1手」と判定一覧を表示する。方式や段階を選ぶボタンは持たない（v0.7）。 */
@Composable
fun SetupScreen(c: AppContainer, openSettings: () -> Unit) {
    val s by c.setup.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val copyCommand: (Boolean) -> Unit = { thenLaunch ->
        scope.launch {
            ctx.copyToClipboard(ctx.getString(R.string.setup_copy_command), c.setup.prepareCommand(), sensitive = true)
            if (thenLaunch) c.setup.launchTerminal()
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                s.profile?.let {
                    val kind = stringResource(if (it.kind == ProfileKind.LOCAL) R.string.settings_local else R.string.settings_external)
                    Text("$kind  ${it.user ?: "(自動)"}@${it.host}:${it.port}", style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick = openSettings) { Text(stringResource(R.string.settings)) }
        }
        if (s.checking) LinearProgressIndicator(Modifier.fillMaxWidth())

        s.judgement?.let { j ->
            val warn = j.next == NextAction.STOP_HOST_KEY
            Card(
                Modifier.fillMaxWidth().testTag("next-action"),
                colors = if (warn) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer) else CardDefaults.cardColors(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(
                            when (j.next) {
                                NextAction.CHECKING -> R.string.setup_checking
                                NextAction.ENABLE_LINUX -> R.string.setup_enable_linux
                                NextAction.RUN_PREPARE_COMMAND -> R.string.setup_run_command
                                NextAction.SETUP_EXTERNAL_SSH -> R.string.setup_external
                                NextAction.CHECK_EXTERNAL_SERVER -> R.string.setup_check_external
                                NextAction.STOP_HOST_KEY -> R.string.setup_stop_hostkey
                                NextAction.INSTALL_REQUIRED_TOOLS -> R.string.setup_install_tools
                                NextAction.READY -> R.string.setup_ready
                            },
                        ),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    )
                    Text(j.reason)
                    val small = MaterialTheme.typography.bodySmall
                    when (j.next) {
                        NextAction.ENABLE_LINUX -> {
                            Text(stringResource(R.string.setup_enable_linux_help), style = small)
                            Button(onClick = c.setup::openSettings) { Text(stringResource(R.string.setup_open_settings)) }
                            Text(stringResource(R.string.setup_manual_terminal_hint), style = small)
                            OutlinedButton(onClick = { copyCommand(false) }) { Text(stringResource(R.string.setup_copy_command)) }
                        }
                        NextAction.RUN_PREPARE_COMMAND, NextAction.INSTALL_REQUIRED_TOOLS -> {
                            val canLaunch = s.terminalPackage != null
                            Button(onClick = { copyCommand(canLaunch) }) {
                                Text(stringResource(if (canLaunch) R.string.setup_copy_and_open else R.string.setup_copy_command))
                            }
                            Text(stringResource(R.string.setup_run_command_help), style = small)
                        }
                        NextAction.SETUP_EXTERNAL_SSH -> Button(onClick = {
                            scope.launch { c.setup.switchKind(ProfileKind.EXTERNAL); openSettings() }
                        }) { Text(stringResource(R.string.setup_go_external)) }
                        NextAction.CHECK_EXTERNAL_SERVER -> {
                            OutlinedButton(onClick = openSettings) { Text(stringResource(R.string.setup_edit_target)) }
                            if (s.profile?.user != null && s.profile?.host?.isNotBlank() == true) {
                                Button(onClick = { copyCommand(false) }) { Text(stringResource(R.string.setup_copy_external)) }
                                Text(stringResource(R.string.setup_external_help), style = small)
                            }
                        }
                        NextAction.STOP_HOST_KEY -> {
                            Text(stringResource(R.string.setup_hostkey_help), style = small)
                            OutlinedButton(onClick = openSettings) { Text(stringResource(R.string.settings)) }
                        }
                        // READY はルーターが自動で画面を切り替える（ボタン選択なし）
                        NextAction.READY, NextAction.CHECKING -> Unit
                    }
                }
            }
        }

        Section(stringResource(R.string.setup_results)) {
            s.judgement?.items?.forEach { CheckItemRow(it) } ?: Text(stringResource(R.string.setup_checking))
            Text(stringResource(R.string.setup_auto_hint), style = MaterialTheme.typography.bodySmall)
        }

        val missing = s.tools.filter { (t, r) -> !t.required && !r.installed }.keys
        if (missing.isNotEmpty()) {
            Section(stringResource(R.string.setup_optional_tools)) {
                if (Tool.CLAUDE in missing) Text(stringResource(R.string.setup_claude_help), style = MaterialTheme.typography.bodySmall)
                if (Tool.GH in missing) Text(stringResource(R.string.setup_gh_help), style = MaterialTheme.typography.bodySmall)
                if (Tool.NODE in missing) Text(stringResource(R.string.setup_node_help), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
