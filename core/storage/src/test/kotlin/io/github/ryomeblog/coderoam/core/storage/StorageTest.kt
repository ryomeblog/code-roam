package io.github.ryomeblog.coderoam.core.storage

import io.github.ryomeblog.coderoam.core.setup.SshKeys
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

/** JVM で動く XOR フェイク（Keystore は端末上の計装テストで確認）。 */
private object FakeCipher : SecretCipher {
    override fun encrypt(plain: ByteArray) = byteArrayOf(0x42) + plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    override fun decrypt(data: ByteArray) = data.drop(1).map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
}

class StorageTest {
    @Test fun serializerRoundTripIsNotPlaintext() = runBlocking<Unit> {
        val default = ProfilesState()
        val s = EncryptedJsonSerializer(ProfilesState.serializer(), default, FakeCipher)
        val state = ProfilesState().let { it.update(it.active.copy(user = "droid", pinnedFingerprint = "SHA256:x")) }
        val out = ByteArrayOutputStream().also { s.writeTo(state, it) }.toByteArray()
        assertFalse(String(out).contains("droid"))
        assertEquals(state, s.readFrom(ByteArrayInputStream(out)))
        assertEquals(default, s.readFrom(ByteArrayInputStream(ByteArray(0))))
    }

    @Test fun clientKeyIsStableAndPrivateKeyEncrypted() {
        val dir = Files.createTempDirectory("keys").toFile()
        val ks = ClientKeyStore(dir, FakeCipher)
        val a = ks.loadOrCreate("local")
        val b = ClientKeyStore(dir, FakeCipher).loadOrCreate("local")
        assertArrayEquals(a.public.encoded, b.public.encoded)
        assertArrayEquals(a.private.encoded, b.private.encoded)
        val stored = java.io.File(dir, "local.key.enc").readBytes()
        assertFalse(stored.contentEquals(a.private.encoded))
        assertTrue(SshKeys.isValidEd25519AuthorizedKey(ks.authorizedKey("local")))
        val other = ks.loadOrCreate("external")
        assertFalse(a.public.encoded.contentEquals(other.public.encoded))
        dir.deleteRecursively()
    }

    @Test fun appStorePersistsAcrossInstances() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("store").toFile()
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        AppStore(dir, FakeCipher, scope1).apply {
            updateProfiles { it.copy(activeId = "external") }
            saveDraft("prompt:p1", "下書き")
        }
        scope1.cancel()
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val s2 = AppStore(dir, FakeCipher, scope2)
        assertEquals("external", s2.profilesNow().activeId)
        assertEquals("下書き", s2.drafts.first().drafts["prompt:p1"])
        scope2.cancel()
        dir.deleteRecursively()
    }
}
