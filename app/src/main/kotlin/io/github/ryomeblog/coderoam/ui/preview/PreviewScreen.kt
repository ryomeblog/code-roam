package io.github.ryomeblog.coderoam.ui.preview

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.text.KeyboardOptions
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.preview.PreviewForwarder
import io.github.ryomeblog.coderoam.core.preview.PreviewResult
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * S10：プロジェクト別ポートの登録と表示。SSH ローカル転送（ADR-31）で開き、ネイティブブリッジのない WebView に表示。
 * 転送先以外への遷移は確認のうえ外部ブラウザへ。
 */
@Composable
fun PreviewScreen(c: AppContainer, project: Project, connected: Boolean, onOpenTerminal: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf<PreviewResult.Open?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var notListening by remember { mutableStateOf<Int?>(null) }
    var adding by remember { mutableStateOf(false) }

    fun start(port: Int) {
        problem = null; notListening = null
        scope.launch {
            when (val r = withContext(Dispatchers.IO) { c.workspace.preview.open(c.connection.session, port) }) {
                is PreviewResult.Open -> open = r
                is PreviewResult.NotListening -> notListening = r.remotePort
                is PreviewResult.Failed -> problem = ctx.getString(R.string.preview_failed, r.message)
            }
        }
    }

    val cur = open
    if (cur != null && connected) {
        PreviewPage(cur, onClose = { open = null }, onExternal = { url ->
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        })
        return
    }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.preview_ports), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { adding = true }) { Text(stringResource(R.string.preview_add_port)) }
        }
        if (!connected) Text(stringResource(R.string.not_connected_banner), color = CrColors.warn, fontSize = 12.sp)
        notListening?.let { p ->
            Text(stringResource(R.string.preview_not_listening, p), color = CrColors.warn)
            OutlinedButton(onClick = onOpenTerminal) { Text(stringResource(R.string.preview_open_terminal)) }
        }
        problem?.let { Text(it, color = CrColors.bad) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(project.previewPorts) { port ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("127.0.0.1:$port", Modifier.weight(1f))
                    TextButton(onClick = {
                        scope.launch { c.store.updateProjects { s -> s.copy(projects = s.projects.map { if (it.id == project.id) it.copy(previewPorts = it.previewPorts - port) else it }) } }
                    }) { Text(stringResource(R.string.delete), color = CrColors.muted) }
                    Button(onClick = { start(port) }, enabled = connected) { Text(stringResource(R.string.preview_start)) }
                }
            }
        }
    }
    if (adding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(R.string.preview_add_port)) },
            text = {
                OutlinedTextField(text, { text = it.filter(Char::isDigit).take(5) }, label = { Text(stringResource(R.string.preview_port)) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            },
            confirmButton = {
                TextButton(onClick = {
                    val ports = PreviewForwarder.parsePorts(text)
                    adding = false
                    if (ports.isNotEmpty()) scope.launch {
                        c.store.updateProjects { s -> s.copy(projects = s.projects.map { if (it.id == project.id) it.copy(previewPorts = (it.previewPorts + ports).distinct()) else it }) }
                    }
                }) { Text(stringResource(R.string.add)) }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PreviewPage(target: PreviewResult.Open, onClose: () -> Unit, onExternal: (String) -> Unit) {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf(target.url) }
    var leaving by remember { mutableStateOf<String?>(null) }
    val webView = remember(target) {
        WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            // 開発中のアプリ表示のため JS は有効。ネイティブブリッジは公開しない。ファイルアクセス無効。
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url.toString()
                    if (PreviewForwarder.isPreviewUrl(u, listOf(target.localPort))) return false
                    leaving = u
                    return true
                }

                override fun onPageStarted(view: WebView, u: String, favicon: Bitmap?) { url = u }
            }
            loadUrl(target.url)
        }
    }
    DisposableEffect(webView) { onDispose { webView.destroy() } }
    BackHandler { if (webView.canGoBack()) webView.goBack() else onClose() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (webView.canGoBack()) webView.goBack() else onClose() }) { Text("←") }
            TextButton(onClick = { webView.reload() }) { Text("⟳") }
            Text(url, Modifier.weight(1f), fontSize = 12.sp, maxLines = 1)
            TextButton(onClick = { onExternal(url) }) { Text(stringResource(R.string.preview_external)) }
        }
        Text(stringResource(R.string.preview_forwarding, target.localPort, target.remotePort), color = CrColors.muted, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) { AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize()) }
    }
    leaving?.let { u ->
        AlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text(stringResource(R.string.preview_leave_title)) },
            text = { Text(stringResource(R.string.preview_leave_body, u)) },
            confirmButton = { TextButton(onClick = { leaving = null; onExternal(u) }) { Text(stringResource(R.string.open)) } },
            dismissButton = { TextButton(onClick = { leaving = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
