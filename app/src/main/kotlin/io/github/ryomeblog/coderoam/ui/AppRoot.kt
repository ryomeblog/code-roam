package io.github.ryomeblog.coderoam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.setup.NextAction
import io.github.ryomeblog.coderoam.core.ssh.ConnState
import io.github.ryomeblog.coderoam.data.ProjectRepository
import io.github.ryomeblog.coderoam.ui.common.ConnectionChip
import io.github.ryomeblog.coderoam.ui.projects.ProjectsScreen
import io.github.ryomeblog.coderoam.ui.settings.SettingsScreen
import io.github.ryomeblog.coderoam.ui.setup.SetupScreen
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.ui.files.EditorScreen
import io.github.ryomeblog.coderoam.ui.files.FilesScreen
import io.github.ryomeblog.coderoam.ui.git.CloneScreen
import io.github.ryomeblog.coderoam.ui.git.DiffScreen
import io.github.ryomeblog.coderoam.ui.git.GitScreen
import io.github.ryomeblog.coderoam.ui.preview.PreviewScreen
import io.github.ryomeblog.coderoam.ui.terminal.PromptScreen
import io.github.ryomeblog.coderoam.ui.terminal.TerminalScreen
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.navigation.NavType
import androidx.navigation.navArgument
import android.net.Uri
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

object Routes {
    const val PROJECTS = "projects"
    const val CLONE = "clone"
    const val FILES = "files"
    const val EDITOR = "editor"
    const val TERMINAL = "terminal"
    const val PROMPT = "prompt"
    const val GIT = "git"
    const val DIFF = "diff"
    const val PREVIEW = "preview"
    const val SETTINGS = "settings"
}

/**
 * ルーター（v0.3/v0.7）：判定が READY になるまでは S01、READY になったら自動でメイン画面へ。
 * 接続が自動回復しない失敗（Failed）になったら S01（復旧画面）に戻る。
 */
@Composable
fun AppRoot(c: AppContainer) {
    val conn by c.connection.state.collectAsStateWithLifecycle()
    val setup by c.setup.state.collectAsStateWithLifecycle()
    var entered by rememberSaveable { mutableStateOf(false) }
    var settingsFromSetup by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(setup.judgement?.next) { if (setup.judgement?.next == NextAction.READY) entered = true }
    LaunchedEffect(conn) { if (conn is ConnState.Failed) entered = false }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.safeDrawingPadding()) {
            when {
                settingsFromSetup -> {
                    BackHandler { settingsFromSetup = false }
                    SettingsScreen(c) { settingsFromSetup = false }
                }
                !entered -> SetupScreen(c, openSettings = { settingsFromSetup = true })
                else -> MainScaffold(c, conn)
            }
        }
    }
}

private data class Tab(val route: String, val label: Int, val icon: Int, val needsProject: Boolean)

private val tabs = listOf(
    Tab(Routes.PROJECTS, R.string.nav_project, R.drawable.ic_nav_project, false),
    Tab(Routes.FILES, R.string.nav_files, R.drawable.ic_nav_files, true),
    Tab(Routes.TERMINAL, R.string.nav_terminal, R.drawable.ic_nav_terminal, true),
    Tab(Routes.GIT, R.string.nav_git, R.drawable.ic_nav_git, true),
    Tab(Routes.PREVIEW, R.string.nav_preview, R.drawable.ic_nav_preview, true),
)

@Composable
private fun MainScaffold(c: AppContainer, conn: ConnState) {
    val nav = rememberNavController()
    val repo = remember { ProjectRepository(c) }
    val scope = rememberCoroutineScope()
    val projects by c.store.projects.collectAsStateWithLifecycle(null)
    val project = projects?.current
    val hasProject = project != null
    val connected = conn is ConnState.Connected
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    var confirmExit by remember { mutableStateOf(false) }
    val activity = LocalContext.current as? android.app.Activity
    val snackbar = remember { SnackbarHostState() }
    val message: (String) -> Unit = { m -> if (m.isNotBlank()) scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(m) } }

    // 戻る順序：IMEを閉じる（システム）→ 子画面を戻る（NavHost）→ 最上位で終了確認
    BackHandler(enabled = route == Routes.PROJECTS) { confirmExit = true }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            androidx.compose.foundation.layout.Row(
                Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(project?.name ?: stringResource(R.string.app_name), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                ConnectionChip(conn) { scope.launch { c.connection.reconnectNow() } }
                TextButton(onClick = { nav.navigate(Routes.SETTINGS) { launchSingleTop = true } }) { Text(stringResource(R.string.settings)) }
            }
            Box(Modifier.weight(1f)) {
                MainNavHost(nav, c, repo, project, connected, message)
            }
            if (!imeVisible && route?.substringBefore('?') in TOP_ROUTES) {
                NavigationBar {
                    tabs.forEach { t ->
                        val enabled = connected && (!t.needsProject || hasProject)
                        NavigationBarItem(
                            selected = route == t.route,
                            enabled = enabled,
                            onClick = {
                                nav.navigate(t.route) {
                                    popUpTo(Routes.PROJECTS) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(painterResource(t.icon), contentDescription = stringResource(t.label)) },
                            label = { Text(stringResource(t.label), fontSize = 11.sp) },
                        )
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp))
    }
    if (confirmExit) {
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text(stringResource(R.string.exit_title)) },
            text = { Text(stringResource(R.string.exit_body)) },
            confirmButton = { TextButton(onClick = { activity?.finish() }) { Text(stringResource(R.string.exit)) } },
            dismissButton = { TextButton(onClick = { confirmExit = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private val TOP_ROUTES = setOf(Routes.PROJECTS, Routes.FILES, Routes.TERMINAL, Routes.GIT, Routes.PREVIEW)

private fun enc(s: String) = Uri.encode(s)

@Composable
private fun MainNavHost(
    nav: NavHostController,
    c: AppContainer,
    repo: ProjectRepository,
    project: Project?,
    connected: Boolean,
    message: (String) -> Unit,
) {
    fun goTab(r: String) = nav.navigate(r) {
        popUpTo(Routes.PROJECTS) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    NavHost(nav, startDestination = Routes.PROJECTS) {
        composable(Routes.PROJECTS) {
            ProjectsScreen(c, repo, enabled = connected, onOpen = { goTab(Routes.TERMINAL) }, onClone = { nav.navigate(Routes.CLONE) })
        }
        composable(Routes.SETTINGS) { SettingsScreen(c) { nav.popBackStack() } }
        composable(Routes.CLONE) {
            CloneScreen(c, repo, connected) { nav.popBackStack(); goTab(Routes.FILES) }
        }
        composable(Routes.FILES) {
            NeedProject(project) { p ->
                FilesScreen(c, p, connected, onOpenFile = { path, line ->
                    nav.navigate("${Routes.EDITOR}?path=${enc(path)}&line=${line ?: 0}")
                }, message = message)
            }
        }
        composable(
            "${Routes.EDITOR}?path={path}&line={line}",
            arguments = listOf(navArgument("path") { type = NavType.StringType }, navArgument("line") { type = NavType.IntType; defaultValue = 0 }),
        ) { e ->
            val path = e.arguments?.getString("path").orEmpty()
            val line = e.arguments?.getInt("line")?.takeIf { it > 0 }
            NeedProject(project) { p -> EditorScreen(c, p, path, line, connected, onClose = { nav.popBackStack() }, message = message) }
        }
        composable(Routes.TERMINAL) {
            NeedProject(project) { p -> TerminalScreen(c, p, connected, onLongInput = { nav.navigate(Routes.PROMPT) }, message = message) }
        }
        composable(Routes.PROMPT) {
            NeedProject(project) { p -> PromptScreen(c, p, connected, onViewLog = { nav.popBackStack() }, message = message) }
        }
        composable(Routes.GIT) {
            NeedProject(project) { p ->
                GitScreen(c, p, connected, onOpenDiff = { path, staged, untracked ->
                    nav.navigate("${Routes.DIFF}?path=${enc(path)}&staged=$staged&untracked=$untracked")
                }, message = message)
            }
        }
        composable(
            "${Routes.DIFF}?path={path}&staged={staged}&untracked={untracked}",
            arguments = listOf(
                navArgument("path") { type = NavType.StringType },
                navArgument("staged") { type = NavType.BoolType; defaultValue = false },
                navArgument("untracked") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { e ->
            val a = e.arguments
            NeedProject(project) { p ->
                DiffScreen(c, p, a?.getString("path").orEmpty(), a?.getBoolean("staged") == true, a?.getBoolean("untracked") == true, connected,
                    onDone = { nav.popBackStack() }, message = message)
            }
        }
        composable(Routes.PREVIEW) {
            NeedProject(project) { p -> PreviewScreen(c, p, connected, onOpenTerminal = { goTab(Routes.TERMINAL) }) }
        }
    }
}

@Composable
private fun NeedProject(project: Project?, content: @Composable (Project) -> Unit) {
    if (project == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.projects_need_project), color = CrColors.muted)
        }
    } else content(project)
}
