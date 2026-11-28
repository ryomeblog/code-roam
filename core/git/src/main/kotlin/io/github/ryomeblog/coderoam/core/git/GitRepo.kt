package io.github.ryomeblog.coderoam.core.git

import io.github.ryomeblog.coderoam.core.ssh.ExecResult
import io.github.ryomeblog.coderoam.core.ssh.SshSession
import io.github.ryomeblog.coderoam.core.ssh.StreamingExec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class GitException(message: String, val output: String = "") : Exception(message)

/**
 * プロジェクトルートでの Git 操作。引数はすべて PosixQuote 経由で渡し、パスの前に `--` を置く。
 * 書込系はリポジトリ単位で直列化する。force push・reset --hard は提供しない（SPECIFICATION §4）。
 */
class GitRepo(private val session: SshSession, val root: String) {
    private val lock: ReentrantLock = locks.getOrPut(root) { ReentrantLock() }

    private fun git(vararg args: String, stdin: ByteArray? = null, timeoutMs: Long = 60_000): ExecResult =
        session.exec(BASE + args.toList(), cwd = root, stdin = stdin, timeoutMs = timeoutMs)

    private fun write(vararg args: String, stdin: ByteArray? = null, timeoutMs: Long = 120_000): ExecResult =
        lock.withLock { git(*args, stdin = stdin, timeoutMs = timeoutMs) }

    private fun ExecResult.orThrow(what: String): ExecResult {
        if (!ok) throw GitException("$what に失敗しました", (stdout + "\n" + stderr).trim())
        return this
    }

    fun isRepo(): Boolean = git("rev-parse", "--is-inside-work-tree").stdout.trim() == "true"

    fun status(): GitStatus = GitParse.status(
        git("status", "--porcelain=v2", "-z", "--branch", "--untracked-files=all").orThrow("状態の取得").stdout,
    )

    fun log(skip: Int = 0, count: Int = 100): List<Commit> {
        val r = git("log", "--all", "--topo-order", "-n", count.toString(), "--skip=$skip", "--format=${GitParse.LOG_FORMAT}")
        if (!r.ok && r.stderr.contains("does not have any commits")) return emptyList()
        return GitParse.log(r.orThrow("履歴の取得").stdout)
    }

    fun diff(path: String, staged: Boolean): List<DiffLine> {
        checkPath(path)
        val args = mutableListOf("diff", "--no-color", "--no-ext-diff", "-U3")
        if (staged) args += "--cached"
        args += listOf("--", path)
        return GitParse.diff(git(*args.toTypedArray()).orThrow("差分の取得").stdout)
    }

    /** 未追跡ファイルの内容を「全行追加」の差分として表示する。 */
    fun diffUntracked(path: String): List<DiffLine> {
        checkPath(path)
        val r = git("diff", "--no-color", "--no-index", "--", "/dev/null", path)
        return GitParse.diff(r.stdout)
    }

    fun stage(paths: List<String>) { paths.forEach(::checkPath); write("add", "--", *paths.toTypedArray()).orThrow("ステージ") }
    fun unstage(paths: List<String>) { paths.forEach(::checkPath); write("restore", "--staged", "--", *paths.toTypedArray()).orThrow("ステージ解除") }

    /** 作業ツリーの変更を破棄（UI 側で確認済みであること）。未追跡は削除。 */
    fun discard(f: GitFileStatus) {
        checkPath(f.path)
        if (f.untracked) write("clean", "-f", "--", f.path).orThrow("破棄")
        else write("restore", "--worktree", "--", f.path).orThrow("破棄")
    }

    fun commit(message: String): ExecResult {
        require(message.isNotBlank()) { "メッセージが空です" }
        return write("commit", "-F", "-", stdin = message.toByteArray(Charsets.UTF_8)).orThrow("commit")
    }

    fun push(): ExecResult {
        val st = status()
        val args = if (st.upstream == null && st.branch != null) arrayOf("push", "-u", "origin", st.branch) else arrayOf("push")
        return write(*args, timeoutMs = 300_000).orThrow("push")
    }

    fun pull(): ExecResult = write("pull", "--ff-only", timeoutMs = 300_000).orThrow("pull")
    fun fetch(): ExecResult = write("fetch", "--all", "--prune", timeoutMs = 300_000).orThrow("fetch")

    fun branches(): List<Branch> = GitParse.branches(
        git("for-each-ref", "--format=%(refname)%1f%(HEAD)", "refs/heads", "refs/remotes").orThrow("ブランチ一覧").stdout,
    )

    fun checkout(branch: String) {
        validBranch(branch)
        val local = branches().any { !it.remote && it.name == branch }
        if (local) write("switch", branch).orThrow("ブランチ切替")
        else {
            // origin/<name> から追跡ブランチを作る
            val remote = branch.substringAfter('/')
            validBranch(remote)
            write("switch", "--track", "-c", remote, branch).orThrow("ブランチ切替")
        }
    }

    fun createBranch(name: String) {
        validBranch(name)
        write("switch", "-c", name).orThrow("ブランチ作成")
    }

    private fun validBranch(name: String) {
        if (name.isBlank() || name.startsWith("-")) throw GitException("ブランチ名が不正です")
        val r = git("check-ref-format", "--branch", name)
        if (!r.ok) throw GitException("ブランチ名が不正です")
    }

    companion object {
        private val locks = ConcurrentHashMap<String, ReentrantLock>()

        /** 対話プロンプトで止まらないようにし、日本語パスをエスケープしない。 */
        val BASE = listOf("env", "GIT_TERMINAL_PROMPT=0", "LC_ALL=C.UTF-8", "git", "-c", "core.quotepath=false")

        fun checkPath(p: String) {
            if (p.isBlank() || p.startsWith("-") || p.split('/').any { it == ".." }) throw GitException("パスが不正です")
        }

        /**
         * `git clone --progress -- <url> <dir>` を逐次出力で実行（キャンセル＝返り値の close）。
         * dir はホーム相対/絶対パス。既存なら拒否は呼び出し側で確認する。
         */
        fun clone(session: SshSession, url: String, dir: String, onLine: (String) -> Unit): StreamingExec {
            if (dir.isBlank() || dir.startsWith("-")) throw GitException("保存先が不正です")
            val parent = dir.trimEnd('/').substringBeforeLast('/', "")
            if (parent.isNotEmpty()) session.exec(listOf("mkdir", "-p", "--", parent))
            return session.execStreaming(BASE + listOf("clone", "--progress", "--", url, dir), onLine = onLine)
        }
    }
}
