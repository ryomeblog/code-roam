package io.github.ryomeblog.coderoam.core.ssh

import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.setup.SetupBanner
import io.github.ryomeblog.coderoam.core.setup.SshKeys
import io.github.ryomeblog.coderoam.core.setup.SshOutcome
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper
import java.security.KeyPair
import java.security.PublicKey

data class SshTarget(val host: String, val port: Int, val user: String?)

/** ホスト鍵の信頼方法。固定済みなら完全一致のみ、未固定ならペアリング証明の照合で初めて信頼する。 */
sealed interface HostKeyPolicy {
    data class Pinned(val fingerprint: String) : HostKeyPolicy
    data class Pairing(val token: String) : HostKeyPolicy
}

data class ConnectResult(
    val outcome: SshOutcome,
    val detail: String = "",
    val session: SshSession? = null,
    /** 今回ペアリングが成立した場合に固定すべき指紋 */
    val newPin: String? = null,
    val user: String? = null,
)

/**
 * 接続・ホスト鍵確認・公開鍵認証・ペアリング照合までを行う（docs/SETUP.md, ADR-20/25）。
 * - ユーザー未指定時は [defaultUser] で試し、拒否されたら認証前バナーのユーザー名で1回だけ再接続する。
 * - 鍵不一致・証明不一致・認証拒否は呼び出し側で自動再試行しないこと。
 */
class SshConnector(
    private val connectTimeoutMs: Int = 8_000,
    private val socketTimeoutMs: Int = 30_000,
    private val log: (String) -> Unit = {},
) {
    fun connect(target: SshTarget, keyPair: KeyPair, policy: HostKeyPolicy, defaultUser: String? = null): ConnectResult {
        val first = target.user ?: defaultUser ?: return ConnectResult(SshOutcome.NOT_TRIED, "ユーザー名が未設定です")
        var bannerUser: String? = null
        val r = attempt(target, first, keyPair, policy) { bannerUser = it }
        if (r.outcome != SshOutcome.AUTH_REJECTED || target.user != null) return r
        val hinted = bannerUser
        if (hinted != null && hinted != first) {
            log("バナーのユーザー名で再試行: $hinted")
            return attempt(target, hinted, keyPair, policy) {}
        }
        return r
    }

    private fun attempt(
        target: SshTarget,
        user: String,
        keyPair: KeyPair,
        policy: HostKeyPolicy,
        onBannerUser: (String?) -> Unit,
    ): ConnectResult {
        var observed: String? = null
        val client = SSHClient(DefaultConfig())
        client.connectTimeout = connectTimeoutMs
        client.timeout = socketTimeoutMs
        client.addHostKeyVerifier(object : HostKeyVerifier {
            override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                val fp = SshKeys.sha256Fingerprint(Buffer.PlainBuffer().putPublicKey(key).compactData)
                observed = fp
                return when (policy) {
                    is HostKeyPolicy.Pinned -> SshKeys.fingerprintMatches(policy.fingerprint, fp)
                    is HostKeyPolicy.Pairing -> true // 証明照合まで信頼しない（照合前は秘密を送らない）
                }
            }
            override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
        })
        var handedOff = false
        try {
            try {
                client.connect(target.host, target.port)
            } catch (e: Exception) {
                val fp = observed
                if (policy is HostKeyPolicy.Pinned && fp != null && fp != policy.fingerprint) {
                    log("ホスト鍵不一致: 固定=${policy.fingerprint} 提示=$fp")
                    return ConnectResult(SshOutcome.HOST_KEY_MISMATCH, "（提示: $fp）")
                }
                return ConnectResult(SshOutcome.UNREACHABLE, "${e.javaClass.simpleName}: ${e.message.orEmpty()}".trim())
            }
            val fp = observed ?: return ConnectResult(SshOutcome.UNREACHABLE, "ホスト鍵を取得できません")
            try {
                client.authPublickey(user, KeyPairWrapper(keyPair))
            } catch (e: UserAuthException) {
                val banner = runCatching { client.userAuth.banner }.getOrNull()
                onBannerUser(SetupBanner.parse(banner)?.user)
                log("鍵認証拒否 user=$user")
                return ConnectResult(SshOutcome.AUTH_REJECTED, user = user)
            }
            val session = SshSession(client, user, fp)
            var newPin: String? = null
            if (policy is HostKeyPolicy.Pairing) {
                val proof = session.execRaw("cat ${Pairing.PROOF_PATH}")
                if (!proof.ok) return ConnectResult(SshOutcome.PROOF_MISSING, user = user)
                if (!Pairing.verify(proof.stdout, fp, policy.token)) {
                    log("ペアリング証明不一致 提示=$fp")
                    return ConnectResult(SshOutcome.PROOF_INVALID)
                }
                newPin = fp
                log("ペアリング成立: $fp")
            }
            handedOff = true
            return ConnectResult(SshOutcome.CONNECTED, session = session, newPin = newPin, user = user)
        } catch (e: Exception) {
            return ConnectResult(SshOutcome.UNREACHABLE, "${e.javaClass.simpleName}: ${e.message.orEmpty()}".trim())
        } finally {
            if (!handedOff) runCatching { client.disconnect() }
        }
    }

    companion object {
        /** 標準ターミナルVMの既定ユーザー（コミュニティ情報で確認、実機で再確認） */
        const val DEFAULT_LOCAL_USER = "droid"
    }
}
