package io.github.ryomeblog.coderoam.core.terminal

/** 特殊キー列（SPECIFICATION §3）。 */
enum class SpecialKey(val label: String, internal val seq: String) {
    ESC("Esc", "\u001b"),
    TAB("Tab", "\t"),
    SHIFT_TAB("⇧Tab", "\u001b[Z"),
    UP("↑", "\u001b[A"),
    DOWN("↓", "\u001b[B"),
    RIGHT("→", "\u001b[C"),
    LEFT("←", "\u001b[D"),
    ENTER("Enter", "\r"),
    CTRL_C("^C", "\u0003"),
    BACKSPACE("⌫", "\u007f"),
}

/** Ctrl / Alt は「次の1キー」にだけ掛かる（押した後に自動解除）。 */
data class Modifiers(val ctrl: Boolean = false, val alt: Boolean = false) {
    val any: Boolean get() = ctrl || alt
}

object TerminalInput {
    private const val BP_START = "\u001b[200~"
    private const val BP_END = "\u001b[201~"

    /**
     * 確定済みテキストの送信（入力欄の「送信」）。
     * bracketed paste 有効なら `ESC[200~ 本文 ESC[201~` の後に Enter、無効なら本文の改行を CR にして最後に Enter。
     * 本文に貼り付け終了シーケンスが含まれる場合は除去する（貼り付け範囲からの脱出を防ぐ）。
     */
    fun submit(text: String, bracketedPaste: Boolean): ByteArray {
        val body = text.replace("\r\n", "\n").replace(BP_END, "").replace(BP_START, "")
        val s = if (bracketedPaste) {
            if (body.contains('\n')) BP_START + body.replace('\n', '\r') + BP_END + "\r" else body + "\r"
        } else {
            body.replace('\n', '\r') + "\r"
        }
        return s.toByteArray(Charsets.UTF_8)
    }

    fun key(k: SpecialKey, mods: Modifiers = Modifiers()): ByteArray {
        val s = if (mods.alt) "\u001b" + k.seq else k.seq
        return s.toByteArray(Charsets.UTF_8)
    }

    /**
     * 直接入力（raw）モードの確定文字。Ctrl が付いていれば制御文字に変換（a-z, @[\]^_ と ?）。
     * Alt は ESC 前置。
     */
    fun raw(text: String, mods: Modifiers = Modifiers()): ByteArray {
        if (text.isEmpty()) return ByteArray(0)
        var s = text.replace("\r\n", "\r").replace('\n', '\r')
        if (mods.ctrl) {
            val c = s[0]
            val ctl = ctrlChar(c)
            s = if (ctl != null) ctl + s.substring(1) else s
        }
        if (mods.alt) s = "\u001b" + s
        return s.toByteArray(Charsets.UTF_8)
    }

    fun ctrlChar(c: Char): String? = when (c) {
        in 'a'..'z' -> (c.code - 'a'.code + 1).toChar().toString()
        in 'A'..'Z' -> (c.code - 'A'.code + 1).toChar().toString()
        '@', ' ' -> "\u0000"
        '[' -> "\u001b"
        '\\' -> "\u001c"
        ']' -> "\u001d"
        '^' -> "\u001e"
        '_' -> "\u001f"
        '?' -> "\u007f"
        else -> null
    }
}

/** バイト列を UTF-8 で逐次復号する（読み取り境界で分割された多バイト文字を次回へ持ち越す）。 */
class Utf8StreamDecoder {
    private var pending = ByteArray(0)

    fun decode(chunk: ByteArray, len: Int = chunk.size): String {
        val buf = if (pending.isEmpty()) chunk.copyOf(len) else pending + chunk.copyOf(len)
        val cut = safeLength(buf)
        pending = buf.copyOfRange(cut, buf.size)
        return String(buf, 0, cut, Charsets.UTF_8)
    }

    companion object {
        /** 末尾の未完成な UTF-8 シーケンスを除いた長さ。 */
        fun safeLength(b: ByteArray): Int {
            val n = b.size
            var i = n - 1
            var back = 0
            while (i >= 0 && back < 4) {
                val v = b[i].toInt() and 0xff
                if (v and 0xC0 != 0x80) {
                    val need = when {
                        v and 0x80 == 0 -> 1
                        v and 0xE0 == 0xC0 -> 2
                        v and 0xF0 == 0xE0 -> 3
                        v and 0xF8 == 0xF0 -> 4
                        else -> 1
                    }
                    return if (n - i >= need) n else i
                }
                i--; back++
            }
            return n
        }
    }
}

/** 出力の保持（WebView 再生成時の再描画用）。文字数上限で古いものから捨てる。 */
class OutputRing(private val maxChars: Int = 512 * 1024) {
    private val sb = StringBuilder()

    @Synchronized
    fun append(s: String) {
        sb.append(s)
        if (sb.length > maxChars) sb.delete(0, sb.length - maxChars)
    }

    @Synchronized
    fun snapshot(): String = sb.toString()

    @Synchronized
    fun clear() = sb.setLength(0)
}
