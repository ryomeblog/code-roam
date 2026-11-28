package io.github.ryomeblog.coderoam.ui.git

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.git.DiffLine
import io.github.ryomeblog.coderoam.core.git.DiffLineKind
import io.github.ryomeblog.coderoam.core.git.GitFileStatus
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** S09：ファイル別差分（追加緑・削除赤・hunk 見出し）、ステージ／解除／破棄（確認）。 */
@Composable
fun DiffScreen(c: AppContainer, project: Project, path: String, staged: Boolean, untracked: Boolean, connected: Boolean, onDone: () -> Unit, message: (String) -> Unit) {
    var lines by remember { mutableStateOf<List<DiffLine>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(path, staged, connected) {
        if (!connected) return@LaunchedEffect
        lines = withContext(Dispatchers.IO) {
            runCatching { val g = c.workspace.git(project); if (untracked) g.diffUntracked(path) else g.diff(path, staged) }
                .onFailure { message(it.message ?: "") }.getOrDefault(emptyList())
        }
    }

    fun act(block: (io.github.ryomeblog.coderoam.core.git.GitRepo) -> Unit) {
        scope.launch {
            busy = true
            withContext(Dispatchers.IO) { runCatching { block(c.workspace.git(project)) } }
                .onSuccess { c.workspace.notifyChanged(); onDone() }
                .onFailure { message(it.message ?: "") }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Text(path, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        Text(stringResource(if (staged) R.string.diff_staged else R.string.diff_unstaged), color = CrColors.muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp))
        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (staged) OutlinedButton(onClick = { act { it.unstage(listOf(path)) } }, enabled = connected && !busy) { Text(stringResource(R.string.git_unstage)) }
            else {
                OutlinedButton(onClick = { act { it.stage(listOf(path)) } }, enabled = connected && !busy) { Text(stringResource(R.string.git_stage)) }
                OutlinedButton(onClick = { confirmDiscard = true }, enabled = connected && !busy) { Text(stringResource(R.string.discard), color = CrColors.bad) }
            }
        }
        if (busy || lines == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        val l = lines
        if (l != null && l.none { it.kind == DiffLineKind.ADD || it.kind == DiffLineKind.DEL }) {
            Text(stringResource(R.string.diff_empty), color = CrColors.muted, modifier = Modifier.padding(16.dp))
        }
        val hs = rememberScrollState()
        LazyColumn(Modifier.fillMaxSize().background(CrColors.console).horizontalScroll(hs)) {
            items(l.orEmpty().filter { it.kind != DiffLineKind.META }) { d ->
                val (bg, fg, sign) = when (d.kind) {
                    DiffLineKind.ADD -> Triple(CrColors.added, CrColors.addedText, "+")
                    DiffLineKind.DEL -> Triple(CrColors.removed, CrColors.removedText, "-")
                    DiffLineKind.HUNK -> Triple(Color(0xFF1D2531), Color(0xFF91BFFF), "")
                    else -> Triple(Color.Transparent, MaterialTheme.colorScheme.onSurface, " ")
                }
                Row(Modifier.background(bg).padding(horizontal = 4.dp)) {
                    if (d.kind != DiffLineKind.HUNK) {
                        Text((d.oldNo?.toString() ?: ""), Modifier.width(36.dp), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = CrColors.muted)
                        Text((d.newNo?.toString() ?: ""), Modifier.width(36.dp), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = CrColors.muted)
                    }
                    Text(sign + d.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = fg, softWrap = false)
                }
            }
        }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.git_discard_title)) },
            text = { Text(stringResource(R.string.git_discard_body, path)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    act { it.discard(GitFileStatus(path, '.', 'M', untracked = untracked)) }
                }) { Text(stringResource(R.string.discard), color = CrColors.bad) }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
