package io.github.ryomeblog.coderoam.ui.web

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 同梱アセット（xterm.js / CodeMirror）を表示する WebView とネイティブ間のメッセージ通路。
 * - 読み込みは WebViewAssetLoader（https://appassets.androidplatform.net/assets/…）のみ。外部遷移は拒否。
 * - ブリッジは addWebMessageListener（許可オリジンは上記ドメインのみ）。evaluateJavascript に文字列を連結しない。
 * - ファイルアクセス無効。受信メッセージは JSON・type 必須・サイズ上限で検証する。
 */
class WebBridge {
    @Volatile private var proxy: JavaScriptReplyProxy? = null
    var onMessage: (type: String, msg: JsonObject) -> Unit = { _, _ -> }

    val ready: Boolean get() = proxy != null

    fun post(json: String) {
        runCatching { proxy?.postMessage(json) }
    }

    internal fun attach(p: JavaScriptReplyProxy) {
        proxy = p
    }

    internal fun detach() {
        proxy = null
    }

    internal fun receive(raw: String?) {
        if (raw == null || raw.length > MAX_MESSAGE) return
        val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        val type = runCatching { obj["type"]?.jsonPrimitive?.content }.getOrNull() ?: return
        onMessage(type, obj)
    }

    companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        const val MAX_MESSAGE = 8 * 1024 * 1024
    }
}

@SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
@Composable
fun BridgeWebView(page: String, bridge: WebBridge, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val webView = remember(page) {
        val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(ctx)).build()
        WebView(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.rgb(0x10, 0x14, 0x18))
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            settings.setSupportZoom(false)
            isFocusable = false
            isFocusableInTouchMode = false
            webViewClient = object : WebViewClientCompat() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    loader.shouldInterceptRequest(request.url)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(this, "CodeRoam", setOf(WebBridge.ORIGIN)) { _, message, sourceOrigin, isMainFrame, reply ->
                    if (!isMainFrame || sourceOrigin != Uri.parse(WebBridge.ORIGIN)) return@addWebMessageListener
                    bridge.attach(reply)
                    bridge.receive(message.data)
                }
            }
            loadUrl("${WebBridge.ORIGIN}/assets/$page/index.html")
        }
    }
    DisposableEffect(webView) {
        onDispose {
            bridge.detach()
            webView.destroy()
        }
    }
    AndroidView(factory = { webView }, modifier = modifier)
}
