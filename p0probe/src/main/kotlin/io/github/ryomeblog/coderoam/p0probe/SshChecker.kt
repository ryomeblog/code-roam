package io.github.ryomeblog.coderoam.p0probe

import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.setup.ProfileKind
import io.github.ryomeblog.coderoam.core.setup.SetupBanner
import io.github.ryomeblog.coderoam.core.setup.SshKeys
import io.github.ryomeblog.coderoam.core.setup.SshOutcome
import io.github.ryomeblog.coderoam.core.setup.Tool
import io.github.ryomeblog.coderoam.core.setup.ToolResult
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper
import net.schmizz.sshj.xfer.InMemoryDestFile
import net.schmizz.sshj.xfer.InMemorySourceFile
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.PublicKey
import java.util.concurrent.TimeUnit

data class CheckResult(
    val ssh: SshOutcome,
    val detail: String = "",
    val tools: Map<Tool, ToolResult> = emptyMap(),
    /** ペアリングが今回成立した場合の固定すべき指紋 */
    val newPin: String? = null,
    /** 認証に成功したユーザー名（バナー由来を含む） */
    val user: String? = null,
)

/**
 * 1回分の自動検査。コマンドの自動再送はしない。秘密情報はログに出さない。
 * - 固定指紋があれば完全一致しない限り認証に進まない。
 * - 固定指紋が無ければペアリング証明（Pairing）を照合できた場合だけ固定する。照合前に送るのは公開鍵署名と証明の読み出しのみ。
 */
class SshChecker(private val log: (String) -> Unit) {

    fun check(profile: Profile, keyPair: KeyPair, runDiagnostics: Boolean): CheckResult {
        val candidates = buildList {
            profile.user?.let(::add)
            if (profile.kind == ProfileKind.LOCAL && profile.user == null) add(DEFAULT_LOCAL_USER)
        }
        if (candidates.isEmpty()) return CheckResult(SshOutcome.NOT_TRIED, "ユーザー名が未設定です")

        var observed: String? = null
        var bannerUser: String? = null
        for (user in candidates) {
            val r = attempt(profile, keyPair, user, runDiagnostics) { fp, banner ->
                observed = observed ?: fp
                bannerUser = bannerUser ?: SetupBanner.parse(banner)?.user
            }
            if (r.ssh != SshOutcome.AUTH_REJECTED) return r
            // バナーが別ユーザーを示していれば1回だけ再接続（OpenSSHは接続中のユーザー変更を許さない）
            val hinted = bannerUser
            if (hinted != null && hinted != user && hinted !in candidates) {
                log("バナーのユーザー名で再試行: $hinted")
                return attempt(profile, keyPair, hinted, runDiagnostics) { _, _ -> }
            }
        }
        return CheckResult(SshOutcome.AUTH_REJECTED, "鍵が未登録、またはユーザー名が異なります")
    }

    private fun attempt(
        profile: Profile,
        keyPair: KeyPair,
        user: String,
        runDiagnostics: Boolean,
        onObserved: (String?, String?) -> Unit,
    ): CheckResult {
        var observedFp: String? = null
        val ssh = SSHClient(DefaultConfig())
        ssh.connectTimeout = 5_000
        ssh.timeout = 20_000
        ssh.addHostKeyVerifier(object : HostKeyVerifier {
            override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                val fp = SshKeys.sha256Fingerprint(Buffer.PlainBuffer().putPublicKey(key).compactData)
                observedFp = fp
                val pin = profile.pinnedFingerprint ?: return true // 未固定: 証明照合まで信頼しない
                return SshKeys.fingerprintMatches(pin, fp)
            }
            override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
        })
        try {
            try {
                ssh.connect(profile.host, profile.port)
            } catch (e: Exception) {
                val pin = profile.pinnedFingerprint
                if (pin != null && observedFp != null && observedFp != pin) {
                    log("⛔ ホスト鍵不一致: 固定=$pin 提示=$observedFp")
                    return CheckResult(SshOutcome.HOST_KEY_MISMATCH, "（提示: $observedFp）")
                }
                return CheckResult(SshOutcome.UNREACHABLE, "${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
            }
            val fp = observedFp ?: return CheckResult(SshOutcome.UNREACHABLE, "ホスト鍵を取得できません")

            try {
                ssh.authPublickey(user, KeyPairWrapper(keyPair))
            } catch (e: UserAuthException) {
                val banner = runCatching { ssh.userAuth.banner }.getOrNull()
                onObserved(fp, banner)
                log("鍵認証拒否 user=$user banner=${SetupBanner.parse(banner) ?: "なし"}")
                return CheckResult(SshOutcome.AUTH_REJECTED, user = user)
            }
            onObserved(fp, null)

            var newPin: String? = null
            if (profile.pinnedFingerprint == null) {
                val (status, proof) = execRaw(ssh, "cat ${Pairing.PROOF_PATH}")
                if (status != 0) {
                    log("ペアリング証明なし（準備コマンド未実行または旧版）")
                    return CheckResult(SshOutcome.PROOF_MISSING, user = user)
                }
                if (!Pairing.verify(proof, fp, profile.pairToken)) {
                    log("⛔ ペアリング証明不一致 提示=$fp")
                    return CheckResult(SshOutcome.PROOF_INVALID)
                }
                newPin = fp
                log("✅ ペアリング成立。ホスト鍵を固定: $fp")
            }

            val tools = Tool.entries.associateWith { checkTool(ssh, it) }
            tools.forEach { (t, r) -> log("${if (r.installed) "✅" else "—"} ${t.label}: ${r.version ?: "未導入"}") }
            if (runDiagnostics) diagnostics(ssh)
            return CheckResult(SshOutcome.CONNECTED, tools = tools, newPin = newPin, user = user)
        } finally {
            runCatching { ssh.disconnect() }
        }
    }

    private fun checkTool(ssh: SSHClient, tool: Tool): ToolResult {
        // 対話ログインシェルでないとPATHに載らないCLIがあるため bash -lc で確認。ログイン状態は確認しない。
        val cmd = when (tool) {
            Tool.BASH -> "bash --version | head -1"
            Tool.GIT -> "git --version"
            Tool.TMUX -> "tmux -V"
            Tool.NODE -> "bash -lc 'node --version'"
            Tool.CLAUDE -> "bash -lc 'claude --version'"
            Tool.GH -> "bash -lc 'gh --version'"
        }
        return runCatching {
            val (status, out) = execRaw(ssh, cmd)
            ToolResult(status == 0, out.trim().lineSequence().firstOrNull()?.take(80)?.takeIf { status == 0 })
        }.getOrElse { ToolResult(false, null) }
    }

    /** P0 計測用の追加検査（接続ごとに1回）。結果はログのみ。 */
    private fun diagnostics(ssh: SSHClient) {
        step("環境") {
            execRaw(ssh, "uname -m; . /etc/os-release && echo \"\$PRETTY_NAME\"; nproc; free -m | awk 'NR==2{print \"mem \"\$2\"MiB\"}'; df -h ~ | tail -1")
                .second.trim().lines().joinToString(" | ")
        }
        step("tmux継続（2回目以降は EXISTING が期待値）") {
            execRaw(ssh, "tmux has-session -t coderoam-p0 2>/dev/null && echo EXISTING || (tmux new-session -d -s coderoam-p0 && echo CREATED)").second.trim()
        }
        step("SFTP 往復（UTF-8・一時ファイル→rename）") { sftpRoundTrip(ssh) }
        step("ロケール") {
            execRaw(ssh, "echo LANG=\${LANG:-unset} LC_ALL=\${LC_ALL:-unset}; locale -a 2>/dev/null | tr '\\n' ' '").second.trim()
        }
        step("PTY 日本語・resize") { ptyTest(ssh) }
    }

    private fun execRaw(ssh: SSHClient, command: String): Pair<Int, String> =
        ssh.startSession().use { s ->
            val cmd = s.exec(command)
            val stdout = cmd.inputStream.readBytes().toString(Charsets.UTF_8)
            cmd.errorStream.readBytes()
            cmd.join(15, TimeUnit.SECONDS)
            (cmd.exitStatus ?: -1) to stdout
        }

    private fun sftpRoundTrip(ssh: SSHClient): String {
        val content = "Code Roam P0 日本語テスト ✓\n".toByteArray(Charsets.UTF_8)
        ssh.newSFTPClient().use { sftp ->
            sftp.mkdirs(".coderoam")
            val tmp = ".coderoam/p0-sftp.tmp"
            val dst = ".coderoam/p0-sftp.txt"
            sftp.put(object : InMemorySourceFile() {
                override fun getName() = "p0-sftp.tmp"
                override fun getLength() = content.size.toLong()
                override fun getInputStream(): InputStream = content.inputStream()
            }, tmp)
            runCatching { sftp.rm(dst) }
            sftp.rename(tmp, dst)
            val out = ByteArrayOutputStream()
            sftp.get(dst, object : InMemoryDestFile() {
                override fun getLength() = -1L
                override fun getOutputStream(): OutputStream = out
                override fun getOutputStream(append: Boolean): OutputStream = out
            })
            val size = sftp.stat(dst).size
            sftp.rm(dst)
            check(out.toByteArray().contentEquals(content)) { "読み戻し内容が一致しません" }
            return "write/rename/read/stat/rm ok size=$size"
        }
    }

    private fun ptyTest(ssh: SSHClient): String {
        ssh.startSession().use { session ->
            session.allocatePTY("xterm-256color", 80, 24, 0, 0, emptyMap())
            val shell = session.startShell()
            val out = StringBuilder()
            val reader = Thread {
                val buf = ByteArray(4096)
                val decoder = Charsets.UTF_8.newDecoder()
                val pending = ByteArrayOutputStream()
                try {
                    while (true) {
                        val n = shell.inputStream.read(buf); if (n < 0) break
                        pending.write(buf, 0, n)
                        // UTF-8 境界をまたぐ断片を保持し、完全に復号できる分だけ取り出す
                        val bytes = pending.toByteArray()
                        val cut = utf8SafeLength(bytes)
                        synchronized(out) { out.append(decoder.decode(ByteBuffer.wrap(bytes, 0, cut))) }
                        pending.reset(); pending.write(bytes, cut, bytes.size - cut)
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }

            fun send(s: String) { shell.outputStream.write(s.toByteArray(Charsets.UTF_8)); shell.outputStream.flush() }
            fun waitFor(token: String, ms: Long = 5000): Boolean {
                val end = System.currentTimeMillis() + ms
                while (System.currentTimeMillis() < end) {
                    if (synchronized(out) { out.contains(token) }) return true
                    Thread.sleep(50)
                }
                return false
            }

            // シェル起動直後の先行入力は端末初期化で破棄されうるため、プロンプト表示を待ってから送る
            val prompt = waitFor("$ ", 8000)
            send("echo \"日本語テスト-\$((40+2))\"\n")
            val jp = waitFor("日本語テスト-42")
            shell.changeWindowDimensions(100, 30, 0, 0)
            Thread.sleep(300)
            send("stty size\n")
            val resized = waitFor("30 100")
            send("exit\n")
            shell.join(3, TimeUnit.SECONDS)
            reader.join(1000)
            val tail = synchronized(out) { out.take(600).toString() }
                .replace("\u001b", "<ESC>").replace("\r", "").replace("\n", "⏎")
            check(jp) { "日本語エコーを受信できません。prompt=${if (prompt) "ok" else "ng"} resize=${if (resized) "ok" else "ng"} 受信末尾: $tail" }
            check(resized) { "resize が反映されません（stty size != 30 100）" }
            return "UTF-8 echo ok / resize 80x24→100x30 ok (prompt=${if (prompt) "ok" else "timeout"})"
        }
    }

    private fun step(label: String, block: () -> String) = try {
        val t0 = System.currentTimeMillis()
        log("✅ $label: ${block()} (${System.currentTimeMillis() - t0}ms)")
    } catch (e: Exception) {
        log("❌ $label: ${e.javaClass.simpleName}: ${e.message}")
    }

    companion object {
        /** 標準ターミナルVMの既定ユーザー名（仮説。P0-01で確認）。バナーで上書きされる。 */
        const val DEFAULT_LOCAL_USER = "droid"

        /** 末尾の不完全な UTF-8 シーケンスを除いた長さ。 */
        fun utf8SafeLength(b: ByteArray): Int {
            var i = b.size - 1
            var back = 0
            while (i >= 0 && back < 4 && (b[i].toInt() and 0xC0) == 0x80) { i--; back++ }
            if (i < 0) return b.size
            val lead = b[i].toInt() and 0xFF
            val need = when {
                lead < 0x80 -> 1
                lead >= 0xF0 -> 4
                lead >= 0xE0 -> 3
                lead >= 0xC0 -> 2
                else -> 1
            }
            return if (back + 1 >= need) b.size else i
        }
    }
}
