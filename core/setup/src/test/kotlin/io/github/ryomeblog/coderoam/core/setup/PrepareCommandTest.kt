package io.github.ryomeblog.coderoam.core.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PrepareCommandTest {
    private val key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAICRjiEg7e2EEsr3IbyDl8CZkxobSvqfCTO9MeJJpyeZc coderoam-p0"
    private val token = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCdE"

    @Test fun embedsScriptKeyAndToken() {
        val cmd = PrepareCommand.build("#!/bin/bash\necho hi\n", key, token)
        assertTrue(cmd.startsWith("mkdir -p ~/.coderoam && cat > ~/.coderoam/setup.sh <<'CODEROAM_SETUP_EOF'\n"))
        assertTrue(cmd.contains("\necho hi\nCODEROAM_SETUP_EOF\n"))
        assertTrue(cmd.endsWith("bash ~/.coderoam/setup.sh --port 2222 --pubkey '$key' --pair-token $token\n"))
    }

    @Test fun externalMode() {
        val cmd = PrepareCommand.build("x", key, token, port = 22, mode = PrepareCommand.Mode.EXTERNAL)
        assertTrue(cmd.endsWith("bash ~/.coderoam/setup.sh --external --pubkey '$key' --pair-token $token\n"))
    }

    @Test fun rejectsUnsafeInput() {
        assertThrows(IllegalArgumentException::class.java) { PrepareCommand.build("x", "$key'", token) }
        assertThrows(IllegalArgumentException::class.java) { PrepareCommand.build("x", key, "$token;rm") }
        assertThrows(IllegalArgumentException::class.java) { PrepareCommand.build("x", key, token, port = 22) }
        assertThrows(IllegalArgumentException::class.java) {
            PrepareCommand.build("a\nCODEROAM_SETUP_EOF\nb", key, token)
        }
    }

    @Test fun posixQuote() {
        assertEquals("abc/def.txt", PosixQuote.quote("abc/def.txt"))
        assertEquals("''", PosixQuote.quote(""))
        assertEquals("'a b'", PosixQuote.quote("a b"))
        assertEquals("'it'\\''s'", PosixQuote.quote("it's"))
        assertEquals("'\$(rm -rf ~)'", PosixQuote.quote("\$(rm -rf ~)"))
        assertEquals("'日本語'", PosixQuote.quote("日本語"))
        assertEquals("git log -- 'a b'", PosixQuote.join(listOf("git", "log", "--", "a b")))
    }
}
