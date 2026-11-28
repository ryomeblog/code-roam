package io.github.ryomeblog.coderoam.ui.git

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.git.Branch
import io.github.ryomeblog.coderoam.core.git.GitException
import io.github.ryomeblog.coderoam.core.git.GitFileStatus
import io.github.ryomeblog.coderoam.core.git.GitParse
import io.github.ryomeblog.coderoam.core.git.GitRepo
import io.github.ryomeblog.coderoam.core.git.GitStatus
import io.github.ryomeblog.coderoam.core.git.GitUrl
import io.github.ryomeblog.coderoam.core.git.GraphRow
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.ui.files.NameDialog
import io.github.ryomeblog.coderoam.ui.files.markColor
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val laneColors = listOf(Color(0xFF91BFFF), Color(0xFF8DD8AF), Color(0xFFE9B18A), Color(0xFFD5A6FF), Color(0xFFFFB1B9), Color(0xFF7FDBDB))

/** S08：変更（ステージ操作・commit）、履歴グラフ、ブランチ。push/pull/fetch の出力は全文表示。 */
@Composable
fun GitScreen(c: AppContainer, project: Project, connected: Boolean, onOpenDiff: (String, Boolean, Boolean) -> Unit, message: (String) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<GitStatus?>(null) }
    var notRepo by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val changeTick by c.workspace.changeTick.collectAsStateWithLifecycle()

    suspend fun refresh() {
        busy = true
        withContext(Dispatchers.IO) { runCatching { val g = c.workspace.git(project); if (!g.isRepo()) null else g.status() } }
            .onSuccess { notRepo = it == null; status = it }
            .onFailure { message(it.message ?: "") }
        busy = false
    }

    /** 書込系の実行。失敗時は出力を全文表示する。 */
    fun run(showOutput: Boolean = false, block: (GitRepo) -> String?) {
        scope.launch {
            busy = true
            withContext(Dispatchers.IO) { runCatching { block(c.workspace.git(project)) } }
                .onSuccess { out -> if (showOutput && !out.isNullOrBlank()) output = out }
                .onFailure { e -> output = listOfNotNull(e.message, (e as? GitException)?.output).joinToString("\n\n") +
                    (if (GitUrl.isAuthFailure((e as? GitException)?.output.orEmpty())) "\n\n" + ctx.getString(R.string.clone_auth_help) else "") }
            busy = false
            refresh()
        }
    }

    LaunchedEffect(project.id, connected, changeTick) { if (connected) refresh() }

    Column(Modifier.fillMaxSize()) {
        status?.let { s ->
            Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("⎇ ${s.branch ?: "(detached)"}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (s.upstream != null) Text(stringResource(R.string.git_ahead_behind, s.ahead, s.behind), color = CrColors.muted, fontSize = 12.sp)
            }
        }
        Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { run(true) { it.fetch().let { r -> r.stdout + r.stderr } } }, enabled = connected && !busy && !notRepo) { Text(stringResource(R.string.git_fetch)) }
            OutlinedButton(onClick = { run(true) { it.pull().let { r -> r.stdout + r.stderr } } }, enabled = connected && !busy && !notRepo) { Text(stringResource(R.string.git_pull)) }
            OutlinedButton(onClick = { run(true) { it.push().let { r -> r.stdout + r.stderr } } }, enabled = connected && !busy && !notRepo) { Text(stringResource(R.string.git_push)) }
            TextButton(onClick = { scope.launch { refresh() } }, enabled = connected) { Text(stringResource(R.string.refresh)) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (notRepo) {
            Text(stringResource(R.string.git_not_repo), color = CrColors.muted, modifier = Modifier.padding(16.dp))
            return@Column
        }
        TabRow(selectedTabIndex = tab) {
            listOf(R.string.git_changes, R.string.git_history, R.string.git_branches).forEachIndexed { i, r ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(stringResource(r)) })
            }
        }
        when (tab) {
            0 -> ChangesTab(status, connected && !busy, onOpenDiff, run = { block -> run(false) { block(it); null } }, commit = { msg -> run(true) { it.commit(msg).let { r -> r.stdout } } })
            1 -> HistoryTab(c, project, connected, changeTick)
            2 -> BranchesTab(c, project, status, connected && !busy) { block -> run(false) { block(it); null } }
        }
    }
    output?.let { out ->
        AlertDialog(
            onDismissRequest = { output = null },
            title = { Text(stringResource(R.string.git_output)) },
            text = { SelectionContainer { Text(out, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.verticalScroll(rememberScrollState())) } },
            confirmButton = { TextButton(onClick = { output = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
}


@Composable
private fun ChangesTab(
    status: GitStatus?,
    enabled: Boolean,
    onOpenDiff: (String, Boolean, Boolean) -> Unit,
    run: ((GitRepo) -> Unit) -> Unit,
    commit: (String) -> Unit,
) {
    var msg by rememberSaveable { mutableStateOf("") }
    var discarding by remember { mutableStateOf<GitFileStatus?>(null) }
    val s = status ?: return
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            if (s.isClean) item { Text(stringResource(R.string.git_clean), color = CrColors.muted, modifier = Modifier.padding(16.dp)) }
            fun section(title: Int, files: List<GitFileStatus>, staged: Boolean) {
                if (files.isEmpty()) return
                item { Text(stringResource(title) + " (${files.size})", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 12.dp, top = 10.dp)) }
                items(files, key = { (if (staged) "s:" else "w:") + it.path }) { f ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { onOpenDiff(f.path, staged, f.untracked) }.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val mark = if (staged) (if (f.x == 'A') 'A' else if (f.x == 'D') 'D' else 'M') else f.mark
                        Text(mark.toString(), color = markColor(mark), fontFamily = FontFamily.Monospace, modifier = Modifier.width(18.dp))
                        Text(f.path, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        if (!f.conflicted) {
                            if (staged) TextButton(onClick = { run { it.unstage(listOf(f.path)) } }, enabled = enabled) { Text(stringResource(R.string.git_unstage)) }
                            else {
                                TextButton(onClick = { discarding = f }, enabled = enabled) { Text(stringResource(R.string.discard), color = CrColors.bad) }
                                TextButton(onClick = { run { it.stage(listOf(f.path)) } }, enabled = enabled) { Text(stringResource(R.string.git_stage)) }
                            }
                        }
                    }
                }
            }
            section(R.string.git_conflicted, s.conflicted, false)
            section(R.string.git_staged, s.staged, true)
            section(R.string.git_unstaged, s.unstaged, false)
            section(R.string.git_untracked, s.untracked, false)
        }
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val unstagedAll = s.unstaged + s.untracked
            if (unstagedAll.isNotEmpty()) {
                OutlinedButton(onClick = { run { g -> g.stage(unstagedAll.map { it.path }) } }, enabled = enabled) { Text(stringResource(R.string.git_stage_all)) }
            }
            OutlinedTextField(msg, { msg = it }, label = { Text(stringResource(R.string.git_commit_message)) }, maxLines = 4, modifier = Modifier.fillMaxWidth())
            Button(
                onClick = { val m = msg; msg = ""; commit(m) },
                enabled = enabled && msg.isNotBlank() && s.staged.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.git_commit)) }
        }
    }
    discarding?.let { f ->
        AlertDialog(
            onDismissRequest = { discarding = null },
            title = { Text(stringResource(R.string.git_discard_title)) },
            text = { Text(stringResource(R.string.git_discard_body, f.path)) },
            confirmButton = { TextButton(onClick = { discarding = null; run { it.discard(f) } }) { Text(stringResource(R.string.discard), color = CrColors.bad) } },
            dismissButton = { TextButton(onClick = { discarding = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun HistoryTab(c: AppContainer, project: Project, connected: Boolean, changeTick: Long) {
    var rows by remember { mutableStateOf<List<GraphRow>>(emptyList()) }
    var loaded by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.JAPAN) }

    suspend fun loadPage(reset: Boolean) {
        val skip = if (reset) 0 else loaded
        val page = withContext(Dispatchers.IO) { runCatching { c.workspace.git(project).log(skip, 100) }.getOrDefault(emptyList()) }
        val all = (if (reset) emptyList() else rows.map { it.commit }) + page
        rows = GitParse.graph(all)
        loaded = all.size
        more = page.size == 100
    }
    LaunchedEffect(project.id, connected, changeTick) { if (connected) loadPage(true) }

    LazyColumn(Modifier.fillMaxSize()) {
        items(rows, key = { it.commit.hash }) { r ->
            Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                val lanes = maxOf(r.lanesBefore.size, r.lanesAfter.size, r.column + 1)
                Canvas(Modifier.width((14 * lanes + 8).dp).fillMaxHeight()) {
                    val w = 14.dp.toPx()
                    fun x(i: Int) = 4.dp.toPx() + w * i + w / 2
                    val mid = size.height / 2
                    r.lanesBefore.forEachIndexed { i, h ->
                        if (h == null) return@forEachIndexed
                        val to = if (h == r.commit.hash) r.column else i
                        drawLine(laneColors[i % laneColors.size], Offset(x(i), 0f), Offset(x(to), mid), 3f)
                    }
                    r.lanesAfter.forEachIndexed { i, h ->
                        if (h == null) return@forEachIndexed
                        val from = if (r.commit.parents.contains(h)) r.column else i
                        drawLine(laneColors[i % laneColors.size], Offset(x(from), mid), Offset(x(i), size.height), 3f)
                    }
                    drawCircle(laneColors[r.column % laneColors.size], 5.dp.toPx(), Offset(x(r.column), mid))
                }
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(r.commit.subject, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                    Text(
                        listOf(r.commit.short, r.commit.author, fmt.format(Date(r.commit.time * 1000)), r.commit.refs).filter { it.isNotBlank() }.joinToString("  "),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = CrColors.muted,
                    )
                }
            }
        }
        if (more && rows.isNotEmpty()) item {
            TextButton(onClick = { scope.launch { loadPage(false) } }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.git_load_more)) }
        }
    }
}

@Composable
private fun BranchesTab(c: AppContainer, project: Project, status: GitStatus?, enabled: Boolean, run: ((GitRepo) -> Unit) -> Unit) {
    var branches by remember { mutableStateOf<List<Branch>>(emptyList()) }
    var creating by remember { mutableStateOf(false) }
    var confirmSwitch by remember { mutableStateOf<Branch?>(null) }
    LaunchedEffect(status) {
        branches = withContext(Dispatchers.IO) { runCatching { c.workspace.git(project).branches() }.getOrDefault(emptyList()) }
    }
    fun switch(b: Branch) = run { it.checkout(b.name) }
    Column(Modifier.fillMaxSize()) {
        TextButton(onClick = { creating = true }, enabled = enabled, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.git_new_branch)) }
        LazyColumn {
            items(branches, key = { (if (it.remote) "r:" else "l:") + it.name }) { b ->
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (b.current) "●" else " ", color = CrColors.ok, modifier = Modifier.width(18.dp))
                    Text(b.name, Modifier.weight(1f), color = if (b.remote) CrColors.muted else MaterialTheme.colorScheme.onSurface)
                    if (!b.current) TextButton(onClick = {
                        if (status?.isClean == false) confirmSwitch = b else switch(b)
                    }, enabled = enabled) { Text(stringResource(R.string.git_switch)) }
                }
            }
        }
    }
    if (creating) NameDialog(stringResource(R.string.git_new_branch), "", ascii = true, onDismiss = { creating = false }) { n ->
        creating = false
        run { it.createBranch(n) }
    }
    confirmSwitch?.let { b ->
        AlertDialog(
            onDismissRequest = { confirmSwitch = null },
            title = { Text(b.name) },
            text = { Text(stringResource(R.string.git_dirty_warning)) },
            confirmButton = { TextButton(onClick = { confirmSwitch = null; switch(b) }) { Text(stringResource(R.string.git_switch)) } },
            dismissButton = { TextButton(onClick = { confirmSwitch = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
