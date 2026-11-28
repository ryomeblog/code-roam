package io.github.ryomeblog.coderoam.ui.projects

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.data.ProjectRepository
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** S02：最近順のプロジェクト一覧、clone・既存ディレクトリ登録、登録解除（ファイルは消さない）。 */
@Composable
fun ProjectsScreen(c: AppContainer, repo: ProjectRepository, enabled: Boolean, onOpen: (Project) -> Unit, onClone: () -> Unit) {
    val profileId by c.store.profiles.map { it.activeId }.collectAsStateWithLifecycle("local")
    val all by c.store.projects.collectAsStateWithLifecycle(null)
    val projects = all?.projects.orEmpty().filter { it.profileId == profileId }.sortedByDescending { it.lastOpenedAt }
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Project?>(null) }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onClone, enabled = enabled) { Text(stringResource(R.string.projects_clone)) }
            OutlinedButton(onClick = { adding = true }, enabled = enabled) { Text(stringResource(R.string.projects_add_existing)) }
        }
        if (projects.isEmpty()) Text(stringResource(R.string.projects_empty), color = CrColors.muted)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(projects, key = { it.id }) { p ->
                Card(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .combinedClickable(onClick = { scope.launch { repo.open(p); onOpen(p) } }, onLongClick = { removing = p }),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Text(p.rootPath, style = MaterialTheme.typography.bodySmall, color = CrColors.muted)
                    }
                }
            }
        }
    }

    if (adding) {
        var path by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        val notFound = stringResource(R.string.projects_not_found)
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(R.string.projects_add_existing)) },
            text = {
                Column {
                    OutlinedTextField(path, { path = it; error = null }, label = { Text(stringResource(R.string.projects_path)) }, singleLine = true, keyboardOptions = io.github.ryomeblog.coderoam.ui.common.AsciiKeyboard)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        repo.addExisting(path).onSuccess { adding = false }.onFailure { error = it.message ?: notFound }
                    }
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    removing?.let { p ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.projects_remove_title)) },
            text = { Text(stringResource(R.string.projects_remove_body, p.name)) },
            confirmButton = { TextButton(onClick = { scope.launch { repo.remove(p) }; removing = null }) { Text(stringResource(R.string.projects_remove)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
