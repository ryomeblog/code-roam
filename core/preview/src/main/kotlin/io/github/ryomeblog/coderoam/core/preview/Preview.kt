package io.github.ryomeblog.coderoam.core.preview

import io.github.ryomeblog.coderoam.core.ssh.LocalForward
import io.github.ryomeblog.coderoam.core.ssh.SshSession
import java.net.URI

sealed interface PreviewResult {
    data class Open(val localPort: Int, val remotePort: Int) : PreviewResult {
        val url: String get() = "http://127.0.0.1:$localPort/"
    }
    /** 接続先でそのポートを待ち受けていない（開発サーバー未起動） */
    data class NotListening(val remotePort: Int) : PreviewResult
    /** SSH 未接続・転送失敗 */
    data class Failed(val message: String) : PreviewResult
}

/**
 * プレビュー用ローカル転送（ADR-31）：Android 127.0.0.1:<空き> → 接続先 127.0.0.1:<port>。
 * ポートごとに1本、切断時（[closeAll]）に閉じる。
 */
class PreviewForwarder {
    private val forwards = mutableMapOf<Int, LocalForward>()

    @Synchronized
    fun open(session: SshSession?, remotePort: Int): PreviewResult {
        if (remotePort !in 1..65535) return PreviewResult.Failed("ポート番号が不正です")
        if (session == null || !session.isConnected) return PreviewResult.Failed("接続されていません")
        if (!isListening(session, remotePort)) return PreviewResult.NotListening(remotePort)
        forwards[remotePort]?.let { if (it.isOpen) return PreviewResult.Open(it.localPort, remotePort) else it.close() }
        return try {
            val f = session.forwardLocal(remotePort) // localPort=0 → 空きポートを自動選択（競合回避）
            forwards[remotePort] = f
            PreviewResult.Open(f.localPort, remotePort)
        } catch (e: Exception) {
            PreviewResult.Failed(e.message ?: "転送を開けません")
        }
    }

    @Synchronized
    fun close(remotePort: Int) {
        forwards.remove(remotePort)?.close()
    }

    @Synchronized
    fun closeAll() {
        forwards.values.forEach { it.close() }
        forwards.clear()
    }

    @Synchronized
    fun openPorts(): Map<Int, Int> = forwards.filterValues { it.isOpen }.mapValues { it.value.localPort }

    companion object {
        /** 接続先の 127.0.0.1:<port> に TCP 接続できるか（bash の /dev/tcp を使う。ポートは引数で渡す）。 */
        fun isListening(session: SshSession, port: Int): Boolean =
            session.exec(listOf("bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/\"$1\"", "_", port.toString()), timeoutMs = 10_000).ok

        /** プレビュー WebView 内で開いてよい URL（転送先のループバックのみ）。それ以外は外部ブラウザ確認へ。 */
        fun isPreviewUrl(url: String, localPorts: Collection<Int>): Boolean = runCatching {
            val u = URI(url)
            u.scheme == "http" && (u.host == "127.0.0.1" || u.host == "localhost") && u.port in localPorts
        }.getOrDefault(false)

        fun parsePorts(text: String): List<Int> =
            text.split(',', ' ', '\n').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..65535 }.distinct()
    }
}
