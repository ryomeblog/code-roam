package io.github.ryomeblog.coderoam.ui.git

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.git.GitRepo
import io.github.ryomeblog.coderoam.core.git.GitUrl
import io.github.ryomeblog.coderoam.core.ssh.StreamingExec
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.data.ProjectRepository
import io.github.ryomeblog.coderoam.ui.common.AsciiKeyboard
import io.github.ryomeblog.coderoam.ui.common.copyToClipboard
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** S03：URL（https/ssh/owner/repo）と保存先、進捗表示、中止、認証失敗時の gh 案内。 */
@Composable
fun CloneScreen(c: AppContainer, repo: ProjectRepository, connected: Boolean, onCloned: (Project) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var dest by remember { mutableStateOf("") }
    var destEdited by remember { mutableStateOf(false) }
    var projectsDir by remember { mutableStateOf("projects") }
    val log = remember { mutableStateListOf<String>() }
    var running by remember { mutableStateOf<StreamingExec?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var authHelp by remember { mutableStateOf(false) }
    var partial by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) { projectsDir = c.store.profiles.first().active.projectsDir.trimEnd('/') }
    LaunchedEffect(url) {
        if (!destEdited) dest = GitUrl.normalize(url)?.let { "$projectsDir/${GitUrl.repoName(it)}" } ?: ""
    }
    LaunchedEffect(log.size) { if (log.isNotEmpty()) listState.scrollToItem(log.lastIndex) }

    fun start() {
        val u = GitUrl.normalize(url) ?: run { error = ctx.getString(R.string.clone_invalid_url); return }
        val d = repo.normalize(dest)
        error = null; authHelp = false; partial = null; log.clear()
        scope.launch {
            val session = runCatching { c.workspace.session() }.getOrElse { error = it.message; return@launch }
            val exists = withContext(Dispatchers.IO) { session.exec(listOf("test", "-e", d)).ok }
            if (exists) { error = ctx.getString(R.string.clone_exists); return@launch }
            val exec = withContext(Dispatchers.IO) {
                runCatching { GitRepo.clone(session, u, d) { line -> scope.launch { log += line; if (log.size > 500) log.removeAt(0) } } }
            }.getOrElse { error = it.message; return@launch }
            running = exec
            val code = withContext(Dispatchers.IO) { exec.await() }
            val wasCancelled = running == null
            running = null
            when {
                wasCancelled -> { error = ctx.getString(R.string.clone_cancelled, d); partial = d }
                code == 0 -> { val p = repo.add(d); repo.open(p); onCloned(p) }
                else -> {
                    error = ctx.getString(R.string.clone_failed, code)
                    authHelp = GitUrl.isAuthFailure(log.joinToString("\n"))
                    if (withContext(Dispatchers.IO) { session.exec(listOf("test", "-e", d)).ok }) partial = d
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.clone_title))
        OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.clone_url)) }, singleLine = true, keyboardOptions = AsciiKeyboard, modifier = Modifier.fillMaxWidth(), enabled = running == null)
        OutlinedTextField(dest, { dest = it; destEdited = true }, label = { Text(stringResource(R.string.clone_dest)) }, singleLine = true, keyboardOptions = AsciiKeyboard, modifier = Modifier.fillMaxWidth(), enabled = running == null)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = ::start, enabled = connected && running == null && url.isNotBlank() && dest.isNotBlank()) { Text(stringResource(R.string.clone_start)) }
            if (running != null) OutlinedButton(onClick = { val r = running; running = null; scope.launch(Dispatchers.IO) { r?.close() } }) { Text(stringResource(R.string.clone_cancel)) }
            partial?.let { d ->
                OutlinedButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { c.workspace.session().exec(listOf("rm", "-rf", "--", d)) } }
                        partial = null
                    }
                }) { Text(stringResource(R.string.clone_delete_partial)) }
            }
        }
        if (running != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = CrColors.bad) }
        if (authHelp) {
            Text(stringResource(R.string.clone_auth_help), color = CrColors.warn)
            OutlinedButton(onClick = { ctx.copyToClipboard("gh", "gh auth login") }) { Text(stringResource(R.string.clone_copy_gh)) }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f).background(CrColors.console).padding(6.dp), state = listState) {
            items(log) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = CrColors.muted) }
        }
    }
}
