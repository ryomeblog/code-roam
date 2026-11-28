package io.github.ryomeblog.coderoam.core.files

import io.github.ryomeblog.coderoam.core.setup.Pairing
import io.github.ryomeblog.coderoam.core.setup.SshOutcome
import io.github.ryomeblog.coderoam.core.ssh.HostKeyPolicy
import io.github.ryomeblog.coderoam.core.ssh.SshConnector
import io.github.ryomeblog.coderoam.core.ssh.SshSession
import io.github.ryomeblog.coderoam.core.ssh.SshTarget
import io.github.ryomeblog.coderoam.core.ssh.TestSshServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

class RemoteFilesTest {
    private lateinit var server: TestSshServer
    private lateinit var session: SshSession
    private lateinit var files: RemoteFiles

    @Before fun setUp() {
        server = TestSshServer()
        val key = TestSshServer.ed25519()
        server.authorize(key.public)
        val token = Pairing.newToken()
        server.writeProof(token)
        val r = SshConnector().connect(SshTarget("127.0.0.1", server.actualPort, "droid"), key, HostKeyPolicy.Pairing(token))
        assertEquals(SshOutcome.CONNECTED, r.outcome)
        session = r.session!!
        Files.createDirectories(server.home.resolve("projects/app/src"))
        Files.writeString(server.home.resolve("projects/app/src/main.js"), "console.log('こんにちは')\n")
        files = RemoteFiles(session, "projects/app")
    }

    @After fun tearDown() {
        session.close()
        server.close()
    }

    @Test fun listsDirectoriesFirst() {
        files.createFile("README.md")
        val e = files.list("")
        assertEquals(listOf("src", "README.md"), e.map { it.name })
        assertTrue(e[0].isDir)
        assertEquals("src/main.js", files.list("src").single().path)
    }

    @Test fun rejectsPathsOutsideRoot() {
        assertEquals("projects/app/src/a", files.abs("src/./a"))
        runCatching { files.abs("../secret") }.let { assertTrue(it.isFailure) }
    }

    @Test fun readAndAtomicSaveRoundTrip() {
        val r = files.read("src/main.js")
        assertFalse(r.readOnly)
        assertEquals("console.log('こんにちは')\n", r.text)
        val saved = files.save("src/main.js", "console.log('保存')\n", r.meta)
        assertTrue(saved is SaveResult.Saved)
        assertEquals("console.log('保存')\n", Files.readString(server.home.resolve("projects/app/src/main.js")))
        // 一時ファイルが残っていない
        assertEquals(listOf("main.js"), Files.list(server.home.resolve("projects/app/src")).map { it.fileName.toString() }.toList())
    }

    @Test fun externalChangeIsNotOverwritten() {
        val r = files.read("src/main.js")
        // Claude 等による外部変更
        Files.writeString(server.home.resolve("projects/app/src/main.js"), "external\n")
        val res = files.save("src/main.js", "mine\n", r.meta)
        assertTrue(res is SaveResult.Conflict)
        assertEquals("external\n", (res as SaveResult.Conflict).currentText)
        assertEquals("external\n", Files.readString(server.home.resolve("projects/app/src/main.js")))
        // 利用者が「上書き」を選んだ場合のみ置換
        assertTrue(files.save("src/main.js", "mine\n", r.meta, force = true) is SaveResult.Saved)
        assertEquals("mine\n", Files.readString(server.home.resolve("projects/app/src/main.js")))
    }

    @Test fun deletedFileIsConflict() {
        val r = files.read("src/main.js")
        Files.delete(server.home.resolve("projects/app/src/main.js"))
        val res = files.save("src/main.js", "x", r.meta) as SaveResult.Conflict
        assertNull(res.current)
    }

    @Test fun largeOrBinaryFilesAreReadOnly() {
        Files.write(server.home.resolve("projects/app/bin.dat"), byteArrayOf(1, 0, 2))
        assertTrue(files.read("bin.dat").binary)
        Files.write(server.home.resolve("projects/app/big.txt"), ByteArray(100) { 'a'.code.toByte() })
        val big = files.read("big.txt", maxBytes = 10)
        assertTrue(big.readOnly && big.truncated)
    }

    @Test fun createRenameDelete() {
        files.createDir("docs")
        files.createFile("docs/a.md")
        files.rename("docs/a.md", "b.md")
        assertTrue(files.exists("docs/b.md"))
        runCatching { files.rename("docs/b.md", "../x") }.let { assertTrue(it.isFailure) }
        files.delete("docs")
        assertFalse(files.exists("docs"))
    }

    @Test fun searchByNameAndContent() {
        assertEquals(listOf("src/main.js"), files.searchNames("MAIN"))
        val hits = files.searchContent("こんにちは")
        assertEquals("src/main.js", hits.single().path)
        assertEquals(1, hits.single().line)
    }

    @Test fun languageMapping() {
        assertEquals("ts", RemoteFiles.languageOf("App.tsx"))
        assertEquals("", RemoteFiles.languageOf("Makefile"))
    }
}
