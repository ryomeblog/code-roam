package io.github.ryomeblog.coderoam.ui.terminal

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.core.terminal.TermState
import io.github.ryomeblog.coderoam.core.terminal.TerminalInput
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun promptDraftKey(projectId: String) = "prompt:$projectId"

/**
 * S07：全画面の複数行入力。下書きは自動保存し、「ログを見る」で Terminal に戻っても保持する。
 * 送信先はアクティブなセッション。変換中は送信不可。送信失敗は再送しない。
 */
@Composable
fun PromptScreen(c: AppContainer, project: Project, connected: Boolean, onViewLog: () -> Unit, message: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val key = promptDraftKey(project.id)
    val sessions by c.workspace.sessions.collectAsStateWithLifecycle()
    val activeIdx by c.workspace.active.collectAsStateWithLifecycle()
    val settings by c.store.settings.collectAsStateWithLifecycle(null)
    val target = sessions.getOrNull(activeIdx)
    val attached = target?.state?.collectAsStateWithLifecycle()?.value is TermState.Attached
    var value by remember { mutableStateOf(TextFieldValue("")) }
    var loaded by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(key) {
        val d = c.store.drafts.first().drafts[key].orEmpty()
        value = TextFieldValue(d, TextRange(d.length))
        loaded = true
    }
    LaunchedEffect(value.text, loaded) {
        if (!loaded) return@LaunchedEffect
        delay(500)
        c.store.saveDraft(key, value.text)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur ->
                        if (cur.moveToFirst()) cur.getString(0) else null
                    } ?: "file"
                    val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
                    val bytes = ctx.contentResolver.openInputStream(uri)!!.use { input ->
                        val b = input.readBytes()
                        require(b.size <= 20 * 1024 * 1024) { "20MB を超えるファイルは添付できません" }
                        b
                    }
                    val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                    val rel = ".coderoam/attachments/$ts-$safe"
                    val files = c.workspace.files(project)
                    files.upload(".coderoam/.gitignore", "*\n".toByteArray())
                    files.upload(rel, bytes)
                    rel
                }
            }
            r.onSuccess { rel ->
                val ins = (if (value.text.isEmpty() || value.text.endsWith(' ') || value.text.endsWith('\n')) "" else " ") + "@$rel "
                val sel = value.selection.max
                val nt = value.text.substring(0, sel) + ins + value.text.substring(sel)
                value = TextFieldValue(nt, TextRange(sel + ins.length))
                message(ctx.getString(R.string.prompt_attached, rel))
            }.onFailure { message(ctx.getString(R.string.error_prefix, it.message ?: "")) }
        }
    }

    fun send() {
        val t = target ?: return
        if (value.composition != null || value.text.isBlank()) return
        scope.launch {
            val r = withContext(Dispatchers.IO) { t.write(TerminalInput.submit(value.text, bracketedPaste = true)) }
            r.onSuccess {
                value = TextFieldValue("")
                c.store.saveDraft(key, "")
                c.workspace.notifyChanged()
                if (settings?.closeImeAfterSend != false) keyboard?.hide()
                onViewLog()
            }.onFailure { message(ctx.getString(R.string.term_send_failed, it.message ?: "")) }
        }
    }

    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.prompt_to, target?.name?.label ?: "-"), color = CrColors.muted, fontSize = 12.sp)
        if (!connected) Text(stringResource(R.string.not_connected_banner), color = CrColors.warn, fontSize = 12.sp)
        OutlinedTextField(
            value = value,
            onValueChange = { value = it },
            placeholder = { Text(stringResource(R.string.prompt_hint)) },
            modifier = Modifier.fillMaxWidth().weight(1f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onViewLog) { Text(stringResource(R.string.prompt_view_log)) }
            OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = connected) { Text(stringResource(R.string.prompt_attach)) }
            OutlinedButton(onClick = { confirmClear = true }, enabled = value.text.isNotEmpty()) { Text(stringResource(R.string.prompt_clear)) }
            Button(
                onClick = ::send,
                enabled = connected && attached && value.composition == null && value.text.isNotBlank(),
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.send)) }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.prompt_clear_title)) },
            confirmButton = {
                TextButton(onClick = {
                    value = TextFieldValue("")
                    scope.launch { c.store.saveDraft(key, "") }
                    confirmClear = false
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** 「Claudeに渡す」：プロンプト下書きの末尾に `@相対パス` を追記する。 */
suspend fun appendToPrompt(c: AppContainer, projectId: String, text: String) {
    val key = promptDraftKey(projectId)
    val cur = c.store.drafts.first().drafts[key].orEmpty()
    val sep = if (cur.isEmpty() || cur.endsWith(' ') || cur.endsWith('\n')) "" else " "
    c.store.saveDraft(key, "$cur$sep$text ")
}
