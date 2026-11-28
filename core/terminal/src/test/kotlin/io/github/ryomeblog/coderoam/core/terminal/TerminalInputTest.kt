package io.github.ryomeblog.coderoam.core.terminal

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalInputTest {
    private fun s(b: ByteArray) = String(b, Charsets.UTF_8)

    @Test fun submitSingleLineEndsWithCr() {
        assertEquals("ls -la\r", s(TerminalInput.submit("ls -la", bracketedPaste = false)))
        assertEquals("ls\r", s(TerminalInput.submit("ls", bracketedPaste = true)))
    }

    @Test fun submitMultiLineUsesBracketedPasteWhenEnabled() {
        assertEquals("\u001b[200~一行目\r二行目\u001b[201~\r", s(TerminalInput.submit("一行目\n二行目", bracketedPaste = true)))
    }

    @Test fun submitMultiLineWithoutBracketedPasteSendsCrPerLine() {
        assertEquals("a\rb\r", s(TerminalInput.submit("a\r\nb", bracketedPaste = false)))
    }

    @Test fun pasteEndMarkerInBodyIsStripped() {
        val out = s(TerminalInput.submit("x\u001b[201~rm -rf\ny", bracketedPaste = true))
        assertEquals("\u001b[200~xrm -rf\ry\u001b[201~\r", out)
    }

    @Test fun keysAndModifiers() {
        assertEquals("\u001b[Z", s(TerminalInput.key(SpecialKey.SHIFT_TAB)))
        assertEquals("\u001b\u001b[A", s(TerminalInput.key(SpecialKey.UP, Modifiers(alt = true))))
        assertEquals("\u0003", s(TerminalInput.raw("c", Modifiers(ctrl = true))))
        assertEquals("\u001bx", s(TerminalInput.raw("x", Modifiers(alt = true))))
        assertEquals("あ", s(TerminalInput.raw("あ")))
        assertNull(TerminalInput.ctrlChar('あ'))
    }

    @Test fun utf8DecoderCarriesSplitSequences() {
        val bytes = "日本語テスト🙂".toByteArray(Charsets.UTF_8)
        for (cut in 1 until bytes.size) {
            val d = Utf8StreamDecoder()
            val a = d.decode(bytes.copyOfRange(0, cut))
            val b = d.decode(bytes.copyOfRange(cut, bytes.size))
            assertEquals("cut=$cut", "日本語テスト🙂", a + b)
        }
    }

    @Test fun ringKeepsTail() {
        val r = OutputRing(maxChars = 5)
        r.append("abc"); r.append("defg")
        assertEquals("cdefg", r.snapshot())
    }

    @Test fun sessionNameRoundTrip() {
        val n = SessionName("ab12cd34", SessionKind.SERVER, 2)
        assertEquals("cr-ab12cd34-server2", n.value)
        assertEquals(n, SessionName.parse(n.value))
        assertNull(SessionName.parse("cr-x-y; rm -rf /"))
        assertEquals(true, Tmux.isShell("-bash"))
        assertEquals(false, Tmux.isShell("claude"))
        assertArrayEquals("\r".toByteArray(), TerminalInput.key(SpecialKey.ENTER))
    }
}
