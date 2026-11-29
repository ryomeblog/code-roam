package io.github.ryomeblog.coderoam.ui.terminal

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ryomeblog.coderoam.AppContainer
import io.github.ryomeblog.coderoam.R
import io.github.ryomeblog.coderoam.core.storage.Project
import io.github.ryomeblog.coderoam.core.terminal.Modifiers
import io.github.ryomeblog.coderoam.core.terminal.SessionKind
import io.github.ryomeblog.coderoam.core.terminal.SpecialKey
import io.github.ryomeblog.coderoam.core.terminal.TermState
import io.github.ryomeblog.coderoam.core.terminal.TerminalInput
import io.github.ryomeblog.coderoam.core.terminal.TerminalSession
import io.github.ryomeblog.coderoam.core.terminal.Tmux
import io.github.ryomeblog.coderoam.ui.theme.CrColors
import io.github.ryomeblog.coderoam.ui.web.BridgeWebView
import io.github.ryomeblog.coderoam.ui.web.WebBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val ZWSP = "​"
private const val CHUNK = 64 * 1024

/**
 * S06：セッションタブ＋xterm.js 表示＋入力バー（通常／直接入力）。長文は S07。
 * IME 変換中（composition あり）は送信しない。送信失敗は再送せず下書きを保持する。
 */
@Composable
fun TerminalScreen(c: AppContainer, project: Project, connected: Boolean, onLongInput: () -> Unit, message: (String) -> Unit) {
    val ws = c.workspace
    val sessions by ws.sessions.collectAsStateWithLifecycle()
    val activeIdx by ws.active.collectAsStateWithLifecycle()
    val settings by c.store.settings.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    LaunchedEffect(project.id, connected) { if (connected) ws.open(project) }

    val active = sessions.getOrNull(activeIdx)
    val bridge = remember { WebBridge() }
    var readyTick by remember { mutableIntStateOf(0) }
    var bracketed by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(80 to 24) }
    var link by remember { mutableStateOf<String?>(null) }
    var closing by remember { mutableStateOf<TerminalSession?>(null) }
    var addMenu by remember { mutableStateOf(false) }

    bridge.onMessage = { type, m ->
        when (type) {
            "ready" -> readyTick++
            "resize" -> {
                val cols = m["cols"]?.jsonPrimitive?.int ?: 80
                val rows = m["rows"]?.jsonPrimitive?.int ?: 24
                size = cols to rows
                ws.sessions.value.getOrNull(ws.active.value)?.resize(cols, rows)
            }
            // xterm.js からの端末応答（DA・カーソル位置等）。利用者の文字入力はここを通らない。
            "input" -> m["data"]?.jsonPrimitive?.content?.let { d ->
                ws.sessions.value.getOrNull(ws.active.value)?.writeAsync(d.toByteArray(Charsets.UTF_8))
            }
            "state" -> bracketed = m["bracketedPaste"]?.jsonPrimitive?.content == "true"
            "link" -> link = m["url"]?.jsonPrimitive?.content?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        }
    }

    // アクティブセッションの出力を xterm.js へ（切替・WebView 再生成時は保持分を再描画）
    LaunchedEffect(active, readyTick) {
        val t = active ?: return@LaunchedEffect
        if (readyTick == 0) return@LaunchedEffect
        fun post(text: String) {
            text.chunked(CHUNK).forEach { ch -> bridge.post(buildJsonObject { put("type", "output"); put("data", ch) }.toString()) }
        }
        t.resize(size.first, size.second)
        t.output.onSubscription {
            bridge.post("""{"type":"reset"}""")
            post(t.ring.snapshot())
            bridge.post("""{"type":"scrollToBottom"}""")
        }.collect { post(it) }
    }
    LaunchedEffect(settings?.fontScale, readyTick) {
        val s = settings?.fontScale ?: return@LaunchedEffect
        bridge.post(buildJsonObject { put("type", "font"); put("scale", s) }.toString())
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (sessions.isNotEmpty()) {
                ScrollableTabRow(selectedTabIndex = activeIdx.coerceIn(0, sessions.lastIndex), modifier = Modifier.weight(1f), edgePadding = 4.dp) {
                    sessions.forEachIndexed { i, t ->
                        val st by t.state.collectAsStateWithLifecycle()
                        Tab(
                            selected = i == activeIdx,
                            onClick = { ws.select(i) },
                            text = {
                                Text(
                                    (if (st is TermState.Attached) "" else "○ ") + t.name.label,
                                    modifier = Modifier.combinedClickable(onClick = { ws.select(i) }, onLongClick = { closing = t }),
                                )
                            },
                        )
                    }
                }
            } else {
                Box(Modifier.weight(1f))
            }
            Box {
                TextButton(onClick = { addMenu = true }, enabled = connected) { Text("＋") }
                DropdownMenu(addMenu, onDismissRequest = { addMenu = false }) {
                    SessionKind.entries.forEach { k ->
                        DropdownMenuItem(text = { Text(k.label) }, onClick = {
                            addMenu = false
                            scope.launch { if (!ws.add(k)) message(ctx.getString(R.string.term_max_sessions)) }
                        })
                    }
                }
            }
        }
        if (!connected) {
            Text(stringResource(R.string.not_connected_banner), color = CrColors.warn, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(CrColors.console)) {
            BridgeWebView("terminal", bridge, Modifier.fillMaxSize())
            val st = active?.state?.collectAsStateWithLifecycle()?.value
            when (st) {
                is TermState.Ended -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.term_ended), color = CrColors.muted)
                    Button(onClick = { scope.launch { ws.restart(active) } }, enabled = connected) { Text(stringResource(R.string.term_restart)) }
                }
                is TermState.Error -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.term_error, st.message), color = CrColors.bad)
                    Button(onClick = { scope.launch { ws.restart(active) } }, enabled = connected) { Text(stringResource(R.string.retry)) }
                }
                TermState.Attaching -> Text(stringResource(R.string.term_attaching), color = CrColors.muted, modifier = Modifier.align(Alignment.Center))
                else -> Unit
            }
        }
        if (active != null) {
            InputBar(c, active, connected, bracketed, settings?.closeImeAfterSend ?: true, onLongInput, message)
        }
    }

    link?.let { url ->
        AlertDialog(
            onDismissRequest = { link = null },
            title = { Text(stringResource(R.string.open_link_title)) },
            text = { Text(stringResource(R.string.open_link_body, url)) },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    link = null
                }) { Text(stringResource(R.string.open)) }
            },
            dismissButton = { TextButton(onClick = { link = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    closing?.let { t ->
        AlertDialog(
            onDismissRequest = { closing = null },
            title = { Text(stringResource(R.string.term_close_title, t.name.label)) },
            text = { Text(stringResource(R.string.term_close_body)) },
            confirmButton = { TextButton(onClick = { scope.launch { ws.close(t) }; closing = null }) { Text(stringResource(R.string.term_close)) } },
            dismissButton = { TextButton(onClick = { closing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun InputBar(
    c: AppContainer,
    t: TerminalSession,
    connected: Boolean,
    bracketed: Boolean,
    closeIme: Boolean,
    onLongInput: () -> Unit,
    message: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val draftKey = "input:${t.name.value}"
    var value by remember(t) { mutableStateOf(TextFieldValue("")) }
    var loaded by remember(t) { mutableStateOf(false) }
    var raw by remember(t) { mutableStateOf(false) }
    var rawValue by remember(t) { mutableStateOf(TextFieldValue(ZWSP, TextRange(1))) }
    var mods by remember { mutableStateOf(Modifiers()) }
    val attached = t.state.collectAsStateWithLifecycle().value is TermState.Attached
    val canSend = connected && attached

    LaunchedEffect(t) {
        value = TextFieldValue(c.store.drafts.first().drafts[draftKey].orEmpty())
        value = value.copy(selection = TextRange(value.text.length))
        loaded = true
    }
    // 下書きの自動保存（500ms デバウンス）。変換中の文字も下書きには残す（送信はしない）。
    LaunchedEffect(value.text, loaded) {
        if (!loaded) return@LaunchedEffect
        delay(500)
        c.store.saveDraft(draftKey, value.text)
    }

    fun write(bytes: ByteArray, onOk: () -> Unit = {}) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { t.write(bytes) }
            r.onSuccess { onOk() }.onFailure { message(ctx.getString(R.string.term_send_failed, it.message ?: "")) }
        }
    }

    fun sendKey(k: SpecialKey) {
        write(TerminalInput.key(k, mods))
        mods = Modifiers()
    }

    fun submit() {
        if (!canSend || value.composition != null) return
        val text = value.text
        if (text.isEmpty()) {
            write(TerminalInput.key(SpecialKey.ENTER))
            return
        }
        write(TerminalInput.submit(text, bracketed)) {
            value = TextFieldValue("")
            scope.launch { c.store.saveDraft(draftKey, "") }
            c.workspace.notifyChanged()
            if (closeIme) keyboard?.hide()
        }
    }

    fun claude(args: String) {
        scope.launch {
            val fg = withContext(Dispatchers.IO) { runCatching { Tmux.foregroundCommand(c.workspace.session(), t.name) }.getOrNull() }
            if (Tmux.isShell(fg)) write(TerminalInput.submit(args, false))
            else message(ctx.getString(R.string.term_busy, fg ?: "?"))
        }
    }

    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 4.dp, vertical = 2.dp)) {
        // 特殊キー列（1行・横スクロール）
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf(SpecialKey.ESC, SpecialKey.TAB, SpecialKey.SHIFT_TAB).forEach { k -> KeyButton(k.label, canSend) { sendKey(k) } }
            FilterChip(selected = mods.ctrl, onClick = { mods = mods.copy(ctrl = !mods.ctrl) }, label = { Text("Ctrl") })
            FilterChip(selected = mods.alt, onClick = { mods = mods.copy(alt = !mods.alt) }, label = { Text("Alt") })
            listOf(SpecialKey.UP, SpecialKey.DOWN, SpecialKey.LEFT, SpecialKey.RIGHT, SpecialKey.ENTER, SpecialKey.CTRL_C)
                .forEach { k -> KeyButton(k.label, canSend) { sendKey(k) } }
            listOf("|", "~", "/", "-").forEach { ch ->
                KeyButton(ch, canSend) {
                    if (raw || mods.any) {
                        write(TerminalInput.raw(ch, mods)); mods = Modifiers()
                    } else {
                        val sel = value.selection
                        val nt = value.text.replaceRange(sel.min, sel.max, ch)
                        value = TextFieldValue(nt, TextRange(sel.min + ch.length))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.term_claude_start), Modifier.padding(start = 4.dp), color = CrColors.muted, fontSize = 12.sp)
            KeyButton("▶", canSend) { claude("claude") }
            KeyButton(stringResource(R.string.term_claude_continue), canSend) { claude("claude --continue") }
            KeyButton(stringResource(R.string.term_claude_resume), canSend) { claude("claude --resume") }
            Box(Modifier.weight(1f))
            FilterChip(selected = raw, onClick = { raw = !raw }, label = { Text(stringResource(R.string.term_mode_raw)) })
            FilterChip(selected = false, onClick = onLongInput, label = { Text(stringResource(R.string.term_mode_long)) })
        }
        if (raw) {
            // 直接入力：確定した文字だけを即送信。空欄での削除は ZWSP の消失で検知して DEL を送る。
            OutlinedTextField(
                value = rawValue,
                onValueChange = { v ->
                    if (v.composition != null) { rawValue = v; return@OutlinedTextField }
                    when {
                        !v.text.startsWith(ZWSP) || v.text.isEmpty() -> write(TerminalInput.key(SpecialKey.BACKSPACE))
                        v.text.length > 1 -> { write(TerminalInput.raw(v.text.substring(1), mods)); mods = Modifiers() }
                    }
                    rawValue = TextFieldValue(ZWSP, TextRange(1))
                },
                enabled = canSend,
                placeholder = { Text(stringResource(R.string.term_raw_hint), fontSize = 12.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSend = { write(TerminalInput.key(SpecialKey.ENTER)) }),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { v ->
                        // Ctrl/Alt 待ちのときは、確定した次の1文字を修飾付きで直接送る
                        if (mods.any && v.composition == null && v.text.length == value.text.length + 1) {
                            val ch = v.text.substring(v.selection.min - 1, v.selection.min)
                            write(TerminalInput.raw(ch, mods)); mods = Modifiers()
                        } else {
                            value = v
                        }
                    },
                    placeholder = { Text(stringResource(R.string.term_input_hint), fontSize = 12.sp) },
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                )
                Button(
                    onClick = ::submit,
                    enabled = canSend && value.composition == null,
                    modifier = Modifier.padding(start = 4.dp).widthIn(min = 64.dp).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.send)) }
            }
        }
    }
}

@Composable
private fun KeyButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp),
        modifier = Modifier.heightIn(min = 40.dp),
    ) { Text(label, fontSize = 13.sp) }
}
