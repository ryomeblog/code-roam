package io.github.ryomeblog.coderoam.ui.files

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.files.FileEntry
import io.github.ryomeblog.coderoam.core.files.RemoteFiles
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.ui.common.copyToClipboard
import io.github.ryomeblog.coderoam.ui.terminal.appendToPrompt
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val FOLDED_BY_DEFAULT = setOf(".git", "node_modules")

/** S04：遅延展開ツリー、Git 状態記号、検索（名前／内容）、長押し操作、新規作成。 */
@Composable
fun FilesScreen(c: AppContainer, project: Project, connected: Boolean, onOpenFile: (String, Int?) -> Unit, message: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val children = remember(project.id) { mutableStateMapOf<String, List<FileEntry>>() }
    val expanded = remember(project.id) { mutableStateMapOf<String, Boolean>() }
    var marks by remember(project.id) { mutableStateOf<Map<String, Char>>(emptyMap()) }
    var loading by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var byContent by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Pair<String, Int?>>?>(null) }
    var menuFor by remember { mutableStateOf<FileEntry?>(null) }
    var creating by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // (親, isDir)
    var renaming by remember { mutableStateOf<FileEntry?>(null) }
    var deleting by remember { mutableStateOf<FileEntry?>(null) }

    suspend fun <T> io(block: (RemoteFiles) -> T): Result<T> = withContext(Dispatchers.IO) { runCatching { block(c.workspace.files(project)) } }

    suspend fun load(dir: String) {
        io { it.list(dir) }.onSuccess { children[dir] = it }.onFailure { message(ctx.getString(R.string.error_prefix, it.message ?: "")) }
    }

    suspend fun refresh() {
        loading = true
        val dirs = listOf("") + expanded.filterValues { it }.keys
        dirs.forEach { load(it) }
        marks = withContext(Dispatchers.IO) {
            runCatching {
                val st = c.workspace.git(project).status()
                val m = mutableMapOf<String, Char>()
                st.files.forEach { f ->
                    m[f.path] = f.mark
                    // 親フォルダにも印を付ける
                    var p = f.path.substringBeforeLast('/', "")
                    while (p.isNotEmpty()) { m.putIfAbsent(p, '•'); p = p.substringBeforeLast('/', "") }
                }
                m
            }.getOrDefault(emptyMap())
        }
        loading = false
    }

    val changeTick by c.workspace.changeTick.collectAsStateWithLifecycle()
    LaunchedEffect(project.id, connected, changeTick) { if (connected) refresh() }

    fun visible(): List<Pair<FileEntry, Int>> {
        val out = mutableListOf<Pair<FileEntry, Int>>()
        fun walk(dir: String, depth: Int) {
            children[dir].orEmpty().forEach { e ->
                out += e to depth
                if (e.isDir && expanded[e.path] == true) walk(e.path, depth + 1)
            }
        }
        walk("", 0)
        return out
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; if (it.isBlank()) results = null },
                placeholder = { Text(stringResource(R.string.files_search)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    scope.launch {
                        val q = query
                        results = if (byContent) io { f -> f.searchContent(q).map { "${it.path}:${it.line}  ${it.text.trim()}" to it.line } }.getOrDefault(emptyList())
                        else io { f -> f.searchNames(q).map { it to null } }.getOrDefault(emptyList())
                    }
                }),
                modifier = Modifier.weight(1f),
            )
            FilterChip(selected = !byContent, onClick = { byContent = false }, label = { Text(stringResource(R.string.files_search_names)) }, modifier = Modifier.padding(start = 4.dp))
            FilterChip(selected = byContent, onClick = { byContent = true }, label = { Text(stringResource(R.string.files_search_content)) }, modifier = Modifier.padding(start = 4.dp))
        }
        Row(Modifier.padding(horizontal = 4.dp)) {
            TextButton(onClick = { creating = "" to false }, enabled = connected) { Text(stringResource(R.string.files_new_file)) }
            TextButton(onClick = { creating = "" to true }, enabled = connected) { Text(stringResource(R.string.files_new_folder)) }
            Box(Modifier.weight(1f))
            TextButton(onClick = { scope.launch { refresh() } }, enabled = connected) { Text(stringResource(R.string.refresh)) }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        val res = results
        LazyColumn(Modifier.fillMaxSize()) {
            if (res != null) {
                items(res) { (label, line) ->
                    val path = label.substringBefore(':').substringBefore("  ")
                    Text(
                        label, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).combinedClickable(onClick = { onOpenFile(path, line) }).padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            } else {
                val rows = visible()
                if (rows.isEmpty() && !loading) item { Text(stringResource(R.string.files_empty), color = CrColors.muted, modifier = Modifier.padding(16.dp)) }
                items(rows, key = { it.first.path }) { (e, depth) ->
                    Box {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp)
                                .combinedClickable(
                                    onClick = {
                                        if (e.isDir) {
                                            val open = expanded[e.path] != true
                                            expanded[e.path] = open
                                            if (open && children[e.path] == null) scope.launch { load(e.path) }
                                        } else onOpenFile(e.path, null)
                                    },
                                    onLongClick = { menuFor = e },
                                )
                                .padding(start = (12 + depth * 16).dp, end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val icon = if (e.isDir) (if (expanded[e.path] == true) "▾" else "▸") else " "
                            Text(icon, Modifier.width(18.dp), color = CrColors.muted)
                            Text(
                                e.name + if (e.isLink) " ↪" else "",
                                Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (e.isDir && e.name in FOLDED_BY_DEFAULT) CrColors.muted else MaterialTheme.colorScheme.onSurface,
                            )
                            marks[e.path]?.let { m -> Text(m.toString(), color = markColor(m), fontFamily = FontFamily.Monospace) }
                        }
                        DropdownMenu(menuFor == e, onDismissRequest = { menuFor = null }) {
                            if (e.isDir) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.files_new_file)) }, onClick = { menuFor = null; creating = e.path to false })
                                DropdownMenuItem(text = { Text(stringResource(R.string.files_new_folder)) }, onClick = { menuFor = null; creating = e.path to true })
                            }
                            DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, onClick = { menuFor = null; renaming = e })
                            DropdownMenuItem(text = { Text(stringResource(R.string.files_copy_path)) }, onClick = {
                                menuFor = null; ctx.copyToClipboard(e.name, e.path)
                            })
                            DropdownMenuItem(text = { Text(stringResource(R.string.files_to_claude)) }, onClick = {
                                menuFor = null
                                scope.launch { appendToPrompt(c, project.id, "@${e.path}"); message(ctx.getString(R.string.files_added_to_prompt, e.path)) }
                            })
                            DropdownMenuItem(text = { Text(stringResource(R.string.delete), color = CrColors.bad) }, onClick = { menuFor = null; deleting = e })
                        }
                    }
                }
            }
        }
    }

    creating?.let { (parent, isDir) ->
        NameDialog(stringResource(if (isDir) R.string.files_new_folder else R.string.files_new_file), "", onDismiss = { creating = null }) { name ->
            scope.launch {
                val rel = RemoteFiles.join(parent, name)
                io { f -> RemoteFiles.validateName(name); if (isDir) f.createDir(rel) else f.createFile(rel) }
                    .onSuccess {
                        creating = null
                        if (parent.isNotEmpty()) expanded[parent] = true
                        load(parent)
                        if (!isDir) onOpenFile(rel, null)
                    }.onFailure { message(it.message ?: "") }
            }
        }
    }
    renaming?.let { e ->
        NameDialog(stringResource(R.string.rename), e.name, onDismiss = { renaming = null }) { name ->
            scope.launch {
                io { it.rename(e.path, name) }.onSuccess { renaming = null; load(e.path.substringBeforeLast('/', "")) }.onFailure { message(it.message ?: "") }
            }
        }
    }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.files_delete_title)) },
            text = { Text(stringResource(R.string.files_delete_body, e.path)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch { io { it.delete(e.path) }.onSuccess { load(e.path.substringBeforeLast('/', "")) }.onFailure { message(it.message ?: "") } }
                }) { Text(stringResource(R.string.delete), color = CrColors.bad) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

fun markColor(m: Char): Color = when (m) {
    'A', '?' -> CrColors.ok
    'D', 'U' -> CrColors.bad
    else -> CrColors.warn
}

@Composable
fun NameDialog(title: String, initial: String, ascii: Boolean = false, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.files_name)) }, singleLine = true,
                keyboardOptions = if (ascii) io.github.ryomeblog.coderoam.ui.common.AsciiKeyboard else KeyboardOptions.Default)
        },
        confirmButton = { TextButton(onClick = { onOk(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
