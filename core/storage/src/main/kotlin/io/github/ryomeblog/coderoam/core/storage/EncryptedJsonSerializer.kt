package io.github.ryomeblog.coderoam.core.storage

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

/** DataStore 用：JSON をまるごと SecretCipher で暗号化して保存する。 */
class EncryptedJsonSerializer<T>(
    private val serializer: KSerializer<T>,
    override val defaultValue: T,
    private val cipher: SecretCipher,
) : Serializer<T> {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override suspend fun readFrom(input: InputStream): T {
        val bytes = input.readBytes()
        if (bytes.isEmpty()) return defaultValue
        return try {
            json.decodeFromString(serializer, cipher.decrypt(bytes).decodeToString())
        } catch (e: Exception) {
            throw CorruptionException("保存データを読み込めません", e)
        }
    }

    override suspend fun writeTo(t: T, output: OutputStream) {
        output.write(cipher.encrypt(json.encodeToString(serializer, t).encodeToByteArray()))
    }
}
