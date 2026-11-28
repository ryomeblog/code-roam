package io.github.ryomeblog.coderoam.core.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    private val fp = "SHA256:hMQCC2B/cSm4TaY1HvFolFO1Jx9SLcoIfUZfQx0pWao"
    private val token = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_AbCdE"
    // printf 'CODEROAM1-HOSTKEY\n%s\n%s\n' "$fp" "$token" | sha256sum （スクリプトと同じ計算）
    private val shellProof = "931537a1061c73276d7697c1b8f33e954841dc222d908d6052ce011324c97b68"

    @Test fun proofMatchesShellSha256sum() = assertEquals(shellProof, Pairing.proof(fp, token))

    @Test fun verifyAcceptsAnyMatchingLine() {
        val file = "0".repeat(64) + "\n" + shellProof + "\n"
        assertTrue(Pairing.verify(file, fp, token))
    }

    @Test fun verifyRejectsOtherFingerprintOrToken() {
        assertFalse(Pairing.verify(shellProof, "SHA256:" + "A".repeat(43), token))
        assertFalse(Pairing.verify(shellProof, fp, "B".repeat(43)))
        assertFalse(Pairing.verify("", fp, token))
    }

    @Test fun newTokenFormat() {
        val t = Pairing.newToken()
        assertTrue(Pairing.isValidToken(t))
        assertFalse(t == Pairing.newToken())
    }

    @Test fun bannerParse() {
        assertEquals(SetupBanner("droid", 2222), SetupBanner.parse("CODEROAM1|droid|2222\n"))
        assertNull(SetupBanner.parse(null))
        assertNull(SetupBanner.parse("Welcome"))
        assertNull(SetupBanner.parse("CODEROAM1|root|2222"))
        assertNull(SetupBanner.parse("CODEROAM1|droid;x|2222"))
        assertNull(SetupBanner.parse("CODEROAM1|droid|02222"))
        assertNull(SetupBanner.parse("CODEROAM1|droid|2222|x"))
    }
}
