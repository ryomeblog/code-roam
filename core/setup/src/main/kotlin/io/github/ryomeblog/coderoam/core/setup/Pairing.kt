package io.github.ryomeblog.coderoam.core.setup

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * ターミナルからのコピー無しでホスト鍵を検証するためのペアリング（v0.7, ADR-20）。
 *
 * 1. アプリが使い捨てトークン T を生成し、公開鍵と一緒に準備コマンドへ埋め込む（アプリ→VMの一方向コピーのみ）。
 * 2. VM側スクリプトは各ホスト公開鍵の指紋 F について proof = SHA-256("CODEROAM1-HOSTKEY\n" + F + "\n" + T + "\n") を
 *    ~/.coderoam/hostkey-proof（600）へ保存する。
 * 3. アプリは接続時に提示されたホスト鍵の指紋 F' を記録し、公開鍵認証後に proof を読み、T と F' から再計算して照合する。
 *    一致した場合のみ F' を固定（pin）し、T を破棄する。以降は固定指紋と完全一致しない限り接続しない。
 *
 * なりすましサーバーは T を知らず、正規サーバーへの公開鍵認証も中継できない（署名がセッションに束縛される）ため
 * 正しい proof を返せない。照合前に送るのは公開鍵署名と proof 読み出しコマンドのみで、秘密情報は送らない。
 */
object Pairing {
    const val PROOF_PATH = ".coderoam/hostkey-proof"
    private val TOKEN = Regex("^[A-Za-z0-9_-]{43}$")
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    fun newToken(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun isValidToken(token: String): Boolean = TOKEN.matches(token)

    fun proof(fingerprint: String, token: String): String {
        require(isValidToken(token)) { "トークン形式が不正です" }
        require(fingerprint.startsWith("SHA256:")) { "指紋形式が不正です" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("CODEROAM1-HOSTKEY\n$fingerprint\n$token\n".toByteArray(Charsets.US_ASCII))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** proofファイル（1行1証明、ホスト鍵ごと）のいずれかが提示指紋と一致すれば true。 */
    fun verify(proofFile: String, observedFingerprint: String, token: String): Boolean {
        val expected = proof(observedFingerprint, token).toByteArray()
        return proofFile.lineSequence().map { it.trim() }.filter { HEX64.matches(it) }
            .any { MessageDigest.isEqual(it.toByteArray(), expected) }
    }
}

/**
 * 専用sshdが認証前に送るバナー `CODEROAM1|<user>|<port>`。ユーザー名をコピー無しで知るために使う。
 * 未検証サーバーからの値なので「ヒント」としてのみ扱い、信頼の根拠にはしない。
 */
data class SetupBanner(val user: String, val port: Int) {
    companion object {
        private val USER = Regex("^[a-z_][a-z0-9_-]{0,31}$")

        fun parse(banner: String?): SetupBanner? {
            val line = banner?.lineSequence()?.map { it.trim() }?.firstOrNull { it.startsWith("CODEROAM1|") } ?: return null
            val parts = line.split('|')
            if (parts.size != 3) return null
            val user = parts[1].takeIf { USER.matches(it) && it != "root" } ?: return null
            val port = parts[2].toIntOrNull()?.takeIf { it in 1..65535 && parts[2] == it.toString() } ?: return null
            return SetupBanner(user, port)
        }
    }
}
