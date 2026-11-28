package io.github.ryomeblog.coderoam.core.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** ベクタは `ssh-keygen -t ed25519` で生成した使い捨て鍵の公開部分のみ（秘密鍵は破棄済み）。 */
class SshKeysTest {
    private val line = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAICRjiEg7e2EEsr3IbyDl8CZkxobSvqfCTO9MeJJpyeZc coderoam-test"
    private val fingerprint = "SHA256:hMQCC2B/cSm4TaY1HvFolFO1Jx9SLcoIfUZfQx0pWao"
    private val blob = Base64.getDecoder().decode(line.split(' ')[1])
    private val raw = blob.copyOfRange(blob.size - 32, blob.size)

    @Test fun encodesAuthorizedKeyLikeOpenSsh() {
        assertEquals(line, SshKeys.ed25519AuthorizedKey(raw, "coderoam-test"))
    }

    @Test fun fingerprintMatchesSshKeygen() {
        assertEquals(fingerprint, SshKeys.sha256Fingerprint(blob))
        assertTrue(SshKeys.fingerprintMatches(fingerprint, SshKeys.sha256Fingerprint(blob)))
    }

    @Test fun extractsRawFromX509() {
        val prefix = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)
        assertTrue(raw.contentEquals(SshKeys.ed25519RawFromX509(prefix + raw)))
    }

    @Test fun validatesLineStrictly() {
        assertTrue(SshKeys.isValidEd25519AuthorizedKey(line))
        assertFalse(SshKeys.isValidEd25519AuthorizedKey("$line'; rm -rf ~"))
        assertFalse(SshKeys.isValidEd25519AuthorizedKey(line.replace("ssh-ed25519", "ssh-rsa")))
        assertFalse(SshKeys.isValidEd25519AuthorizedKey("$line\nssh-ed25519 AAAA x"))
    }
}
