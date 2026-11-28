package io.github.ryomeblog.coderoam.ui.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.files.FileMeta
import io.github.ryomeblog.coderoam.core.files.LineDiff
import io.github.ryomeblog.coderoam.core.files.ReadResult
import io.github.ryomeblog.coderoam.core.files.RemoteFiles
import io.github.ryomeblog.coderoam.core.files.SaveResult
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.ui.terminal.appendToPrompt
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import io.github.ryomeblog.coderoam.ui.web.BridgeWebView
import io.github.ryomeblog.coderoam.ui.web.WebBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private data class Conflict(val theirs: String?, val theirsMeta: FileMeta?, val mine: String)

/**
 * S05：CodeMirror で編集し、SFTP で atomic 保存（§4）。開いた時点の版と異なれば上書きせず競合を出す。
 * 画面復帰・5秒ごと・Claude 送信後に外部変更を確認し、未保存なしなら自動再読込、ありなら競合表示。
 */
@Composable
fun EditorScreen(c: AppContainer, project: Project, path: String, line: Int?, connected: Boolean, onClose: () -> Unit, message: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val bridge = remember { WebBridge() }
    val pending = remember { ConcurrentHashMap<Int, CompletableDeferred<String>>() }
    val reqSeq = remember { AtomicInteger() }
    var readyTick by remember { mutableIntStateOf(0) }
    var file by remember { mutableStateOf<ReadResult?>(null) }
    var meta by remember { mutableStateOf<FileMeta?>(null) }
    var dirty by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf<Conflict?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }
    var saveAs by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val settings by c.store.settings.collectAsStateWithLifecycle(null)
    val changeTick by c.workspace.changeTick.collectAsStateWithLifecycle()
    var resumeTick by remember { mutableIntStateOf(0) }
    val name = path.substringAfterLast('/')

    bridge.onMessage = { type, m ->
        when (type) {
            "ready" -> readyTick++
            "changed" -> dirty = true
            "text" -> {
                val id = m["reqId"]?.jsonPrimitive?.content?.toIntOrNull()
                val text = m["text"]?.jsonPrimitive?.content
                if (id != null && text != null) pending.remove(id)?.complete(text)
            }
        }
    }

    suspend fun currentText(): String? {
        val id = reqSeq.incrementAndGet()
        val d = CompletableDeferred<String>()
        pending[id] = d
        bridge.post(buildJsonObject { put("type", "getText"); put("reqId", id) }.toString())
        return withTimeoutOrNull(5_000) { d.await() }.also { pending.remove(id) }
    }

    fun postLoad(r: ReadResult, gotoLine: Int?) {
        bridge.post(
            buildJsonObject {
                put("type", "load"); put("text", r.text ?: "")
                put("lang", RemoteFiles.languageOf(name)); put("readOnly", r.readOnly)
                put("scale", settings?.fontScale ?: 1f)
                if (gotoLine != null) put("line", gotoLine)
            }.toString(),
        )
    }

    suspend fun load(gotoLine: Int? = null) {
        busy = true
        withContext(Dispatchers.IO) { runCatching { c.workspace.files(project).read(path) } }
            .onSuccess { r -> file = r; meta = r.meta; dirty = false; error = null; if (bridge.ready) postLoad(r, gotoLine) }
            .onFailure { error = it.message }
        busy = false
    }

    suspend fun save(force: Boolean = false, target: String = path) {
        val text = currentText() ?: return
        busy = true
        val expected = if (target == path) meta else null
        withContext(Dispatchers.IO) { runCatching { c.workspace.files(project).save(target, text, expected, force) } }
            .onSuccess { r ->
                when (r) {
                    is SaveResult.Saved -> {
                        if (target == path) {
                            meta = r.meta; dirty = false
                            bridge.post("""{"type":"markClean"}""")
                        }
                        message(ctx.getString(R.string.editor_saved))
                    }
                    is SaveResult.Conflict -> conflict = Conflict(r.currentText, r.current, text)
                }
            }
            .onFailure { message(it.message ?: "") }
        busy = false
    }

    /** 外部変更の確認（stat → 変化があればハッシュ比較）。 */
    suspend fun checkExternal() {
        val m0 = meta ?: return
        if (conflict != null || busy || file?.truncated == true) return
        val cur = withContext(Dispatchers.IO) { runCatching { c.workspace.files(project).meta(path) }.getOrNull() } ?: run {
            if (dirty) conflict = Conflict(null, null, currentText() ?: return)
            return
        }
        if (cur.sha256 == m0.sha256) return
        if (!dirty) {
            load(); message(ctx.getString(R.string.editor_reloaded))
        } else {
            val theirs = withContext(Dispatchers.IO) { runCatching { c.workspace.files(project).read(path).text }.getOrNull() }
            conflict = Conflict(theirs, cur, currentText() ?: return)
        }
    }

    LaunchedEffect(path, connected) { if (connected) load(line) }
    LaunchedEffect(readyTick) { if (readyTick > 0) file?.let { postLoad(it, line) } }
    LaunchedEffect(changeTick, resumeTick) { if (connected && meta != null) checkExternal() }
    LaunchedEffect(path, connected) {
        while (connected) { delay(5_000); checkExternal() }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) resumeTick++ }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    BackHandler { if (dirty) confirmLeave = true else onClose() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text((if (dirty) "● " else "") + name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { bridge.post("""{"type":"search"}""") }) { Text(stringResource(R.string.files_search)) }
            TextButton(onClick = {
                scope.launch { appendToPrompt(c, project.id, "@$path"); message(ctx.getString(R.string.files_added_to_prompt, path)) }
            }) { Text(stringResource(R.string.files_to_claude)) }
            Button(onClick = { scope.launch { save() } }, enabled = connected && dirty && !busy && file?.readOnly == false) { Text(stringResource(R.string.save)) }
        }
        file?.takeIf { it.readOnly }?.let { r ->
            val reason = when {
                r.binary -> stringResource(R.string.editor_reason_binary)
                r.truncated -> stringResource(R.string.editor_reason_big)
                else -> stringResource(R.string.editor_reason_outside)
            }
            Text(stringResource(R.string.editor_readonly, reason), color = CrColors.warn, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
        }
        if (!connected) Text(stringResource(R.string.not_connected_banner), color = CrColors.warn, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
        error?.let { Text(stringResource(R.string.error_prefix, it), color = CrColors.bad, modifier = Modifier.padding(8.dp)) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.weight(1f).fillMaxWidth()) { BridgeWebView("editor", bridge, Modifier.fillMaxSize()) }
    }

    conflict?.let { cf ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.editor_conflict_title)) },
            text = {
                Column {
                    Text(stringResource(if (cf.theirsMeta == null) R.string.editor_conflict_deleted else R.string.editor_conflict_body), fontSize = 13.sp)
                    val d = LineDiff.diff(cf.theirs ?: "", cf.mine)
                    if (d == null) Text(stringResource(R.string.editor_diff_too_big), color = CrColors.muted)
                    else LazyColumn(Modifier.heightIn(max = 280.dp).padding(top = 8.dp).background(CrColors.console)) {
                        items(d.filter { it.op != ' ' }.take(400)) { l ->
                            Text(
                                "${l.op} ${l.text}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1,
                                color = if (l.op == '+') CrColors.addedText else CrColors.removedText,
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                    .background(if (l.op == '+') CrColors.added else CrColors.removed),
                            )
                        }
                    }
                    Row {
                        TextButton(onClick = { conflict = null; scope.launch { load() } }) { Text(stringResource(R.string.editor_reload)) }
                        TextButton(onClick = { conflict = null; scope.launch { save(force = true) } }) { Text(stringResource(R.string.editor_overwrite)) }
                        TextButton(onClick = { conflict = null; saveAs = "$name.mine" }) { Text(stringResource(R.string.editor_save_as)) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { conflict = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    saveAs?.let { initial ->
        NameDialog(stringResource(R.string.editor_save_as), initial, onDismiss = { saveAs = null }) { n ->
            saveAs = null
            scope.launch {
                runCatching { RemoteFiles.validateName(n) }.onFailure { message(it.message ?: ""); return@launch }
                save(target = RemoteFiles.join(path.substringBeforeLast('/', ""), n))
            }
        }
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.editor_unsaved_title)) },
            text = { Text(stringResource(R.string.editor_unsaved_body)) },
            confirmButton = { TextButton(onClick = { confirmLeave = false; onClose() }) { Text(stringResource(R.string.discard), color = CrColors.bad) } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
