package io.github.ryomeblog.coderoam.core.git

import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.ssh.HostKeyPolicy
import io.github.ryomeblog.coderoam.core.ssh.SshConnector
import io.github.ryomeblog.coderoam.core.ssh.SshSession
import io.github.ryomeblog.coderoam.core.ssh.SshTarget
import io.github.ryomeblog.coderoam.core.ssh.TestSshServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

/** ローカル bare リポジトリを使った結合テスト（開発機の git を TestSshServer の exec 経由で実行）。 */
class GitRepoTest {
    private lateinit var server: TestSshServer
    private lateinit var session: SshSession

    @Before fun setUp() {
        server = TestSshServer()
        val key = TestSshServer.ed25519()
        server.authorize(key.public)
        val token = Pairing.newToken()
        server.writeProof(token)
        session = SshConnector().connect(SshTarget("127.0.0.1", server.actualPort, "droid"), key, HostKeyPolicy.Pairing(token)).session!!
        sh("git init -q --bare -b main origin.git && git init -q -b main seed && cd seed && git config user.email t@example.com && git config user.name T && echo 'hello' > README.md && git add . && git commit -qm init && git remote add origin ../origin.git && git push -q origin main")
    }

    @After fun tearDown() {
        session.close()
        server.close()
    }

    private fun sh(cmd: String) {
        val r = session.execRaw(cmd)
        check(r.ok) { r.stderr }
    }

    @Test fun cloneStatusDiffStageCommitPushLog() {
        val lines = mutableListOf<String>()
        val code = GitRepo.clone(session, "origin.git", "projects/app") { lines += it }.await(60_000)
        assertEquals(0, code)
        sh("cd projects/app && git config user.email t@example.com && git config user.name T")
        val repo = GitRepo(session, "projects/app")
        assertTrue(repo.isRepo())
        assertTrue(repo.status().isClean)
        assertEquals("main", repo.status().branch)

        Files.writeString(server.home.resolve("projects/app/README.md"), "hello\n日本語\n")
        Files.writeString(server.home.resolve("projects/app/新規.txt"), "x\n")
        val st = repo.status()
        assertEquals(listOf("README.md"), st.unstaged.map { it.path })
        assertEquals(listOf("新規.txt"), st.untracked.map { it.path })

        val d = repo.diff("README.md", staged = false)
        assertTrue(d.any { it.kind == DiffLineKind.ADD && it.text == "日本語" && it.newNo == 2 })
        assertTrue(repo.diffUntracked("新規.txt").any { it.kind == DiffLineKind.ADD && it.text == "x" })

        repo.stage(listOf("README.md", "新規.txt"))
        assertEquals(2, repo.status().staged.size)
        repo.unstage(listOf("新規.txt"))
        assertEquals(listOf("README.md"), repo.status().staged.map { it.path })
        repo.stage(listOf("新規.txt"))
        repo.commit("日本語のコミット\n\n本文")
        assertTrue(repo.status().isClean)
        assertEquals(1, repo.status().ahead)
        repo.push()
        assertEquals(0, repo.status().ahead)

        val log = repo.log()
        assertEquals("日本語のコミット", log.first().subject)
        assertEquals(2, log.size)
        assertEquals(listOf(0, 0), GitParse.graph(log).map { it.column })
    }

    @Test fun branchesDiscardAndPull() {
        GitRepo.clone(session, "origin.git", "a") {}.await(60_000)
        val repo = GitRepo(session, "a")
        repo.createBranch("feature/x")
        assertEquals("feature/x", repo.status().branch)
        assertTrue(repo.branches().any { it.name == "main" && !it.current })
        repo.checkout("main")
        assertEquals("main", repo.status().branch)
        runCatching { repo.createBranch("-bad") }.let { assertTrue(it.isFailure) }
        runCatching { repo.createBranch("a..b") }.let { assertTrue(it.isFailure) }

        Files.writeString(server.home.resolve("a/README.md"), "changed\n")
        Files.writeString(server.home.resolve("a/tmp.txt"), "t\n")
        repo.status().files.forEach { repo.discard(it) }
        assertTrue(repo.status().isClean)
        assertEquals("hello\n", Files.readString(server.home.resolve("a/README.md")))

        // 別クローンで push された変更を ff-only で取り込む
        sh("cd seed && echo more >> README.md && git commit -qam second && git push -q origin main")
        repo.fetch()
        assertEquals(1, repo.status().behind)
        repo.pull()
        assertEquals(0, repo.status().behind)
    }

    @Test fun rejectsBadPaths() {
        runCatching { GitRepo.checkPath("../x") }.let { assertTrue(it.isFailure) }
        runCatching { GitRepo.checkPath("--force") }.let { assertTrue(it.isFailure) }
    }

    @Test fun urlNormalization() {
        assertEquals("https://github.com/ryomeblog/code-roam.git", GitUrl.normalize("ryomeblog/code-roam"))
        assertEquals("git@github.com:o/r.git", GitUrl.normalize("git@github.com:o/r.git"))
        assertNull(GitUrl.normalize("--upload-pack=x"))
        assertNull(GitUrl.normalize("file:///etc"))
        assertNull(GitUrl.normalize("http://example.com/r.git"))
        assertEquals("code-roam", GitUrl.repoName("https://github.com/ryomeblog/code-roam.git"))
        assertTrue(GitUrl.isAuthFailure("fatal: could not read Username for 'https://github.com'"))
    }

    @Test fun graphLanesForMerge() {
        val c = listOf(
            Commit("m", listOf("a", "b"), "", 0, "", "merge"),
            Commit("b", listOf("r"), "", 0, "", "b"),
            Commit("a", listOf("r"), "", 0, "", "a"),
            Commit("r", emptyList(), "", 0, "", "root"),
        )
        val g = GitParse.graph(c)
        assertEquals(listOf(0, 1, 0, 0), g.map { it.column })
        assertEquals(listOf("a", "b"), g[0].lanesAfter)
        assertEquals(emptyList<String?>(), g[3].lanesAfter)
    }

    @Test fun statusParsesRenameAndConflict() {
        val out = "# branch.head main\u0000# branch.upstream origin/main\u0000# branch.ab +2 -1\u0000" +
            "2 R. N... 100644 100644 100644 a b R100 new.txt\u0000old.txt\u0000" +
            "u UU N... 100644 100644 100644 100644 a b c conf.txt\u0000? new dir/f.txt\u0000"
        val s = GitParse.status(out)
        assertEquals(2, s.ahead); assertEquals(1, s.behind)
        assertEquals("old.txt", s.files[0].origPath)
        assertEquals('U', s.files[1].mark)
        assertEquals("new dir/f.txt", s.untracked.single().path)
    }
}
