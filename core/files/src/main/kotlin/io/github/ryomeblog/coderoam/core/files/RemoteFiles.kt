package io.github.ryomeblog.coderoam.core.files

import io.github.ryomeblog.coderoam.core.ssh.SshSession
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.SFTPClient
import java.security.MessageDigest
import java.util.EnumSet
import java.util.UUID

data class FileEntry(val name: String, val path: String, val isDir: Boolean, val size: Long, val mtime: Long, val isLink: Boolean)

/** 開いた時点の版情報。保存前に再取得して比較する（IMPLEMENTATION-PLAN §4）。 */
data class FileMeta(val size: Long, val mtime: Long, val sha256: String)

data class ReadResult(
    val text: String?,
    val meta: FileMeta,
    /** 2MiB 超・バイナリ・ワークスペース外のリンク */
    val readOnly: Boolean,
    val binary: Boolean,
    val truncated: Boolean,
)

sealed interface SaveResult {
    data class Saved(val meta: FileMeta) : SaveResult
    /** 開いた後に外部（Claude 等）で変更された。current=null は削除済み */
    data class Conflict(val current: FileMeta?, val currentText: String?) : SaveResult
}

class FileOpException(message: String) : Exception(message)

/**
 * プロジェクトルート配下のファイル操作。パスはルート相対（"" がルート）。
 * `..` でルート外に出るパスは拒否する。exec は PosixQuote 経由のみ。
 */
class RemoteFiles(private val session: SshSession, val root: String) {
    private val sftp: SFTPClient get() = session.sftp()

    fun abs(rel: String): String {
        val parts = ArrayDeque<String>()
        for (p in rel.replace('\\', '/').split('/')) {
            when (p) {
                "", "." -> Unit
                ".." -> throw FileOpException("ルート外のパスは扱えません")
                else -> parts.addLast(p)
            }
        }
        val r = root.trimEnd('/').ifEmpty { "." }
        return if (parts.isEmpty()) r else r + "/" + parts.joinToString("/")
    }

    fun list(rel: String): List<FileEntry> =
        sftp.ls(abs(rel)).filter { it.name != "." && it.name != ".." }.map { e ->
            val a = e.attributes
            val isLink = a.type == FileMode.Type.SYMLINK
            val isDir = a.type == FileMode.Type.DIRECTORY || (isLink && runCatching { sftp.stat(e.path).type == FileMode.Type.DIRECTORY }.getOrDefault(false))
            FileEntry(e.name, join(rel, e.name), isDir, a.size, a.mtime, isLink)
        }.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))

    fun exists(rel: String): Boolean = sftp.statExistence(abs(rel)) != null

    /** シンボリックリンク等でルート外を指していないか。 */
    fun isInsideRoot(rel: String): Boolean = runCatching {
        val r = sftp.canonicalize(abs(""))
        val p = sftp.canonicalize(abs(rel))
        p == r || p.startsWith("$r/")
    }.getOrDefault(false)

    fun read(rel: String, maxBytes: Int = MAX_EDIT_BYTES): ReadResult {
        val path = abs(rel)
        val attrs = sftp.stat(path)
        if (attrs.type == FileMode.Type.DIRECTORY) throw FileOpException("フォルダは開けません")
        val bytes = readBytes(path, maxBytes + 1)
        val truncated = bytes.size > maxBytes
        val body = if (truncated) bytes.copyOf(maxBytes) else bytes
        val binary = looksBinary(body)
        val meta = if (truncated) FileMeta(attrs.size, attrs.mtime, "") else FileMeta(attrs.size, attrs.mtime, sha256(bytes))
        val inside = isInsideRoot(rel)
        return ReadResult(
            text = if (binary) null else String(body, Charsets.UTF_8),
            meta = meta,
            readOnly = truncated || binary || !inside,
            binary = binary,
            truncated = truncated,
        )
    }

    fun meta(rel: String): FileMeta? {
        val path = abs(rel)
        val attrs = sftp.statExistence(path) ?: return null
        return FileMeta(attrs.size, attrs.mtime, sha256(readBytes(path, Int.MAX_VALUE)))
    }

    /**
     * atomic 保存：版を再確認 → 同ディレクトリの一時ファイルへ書く → 権限を複製 → mv で置換。
     * expected と現在が異なれば上書きせず Conflict を返す（force=true の「上書き」選択時のみ無視）。
     */
    fun save(rel: String, text: String, expected: FileMeta?, force: Boolean = false): SaveResult {
        val path = abs(rel)
        val currentAttrs = sftp.statExistence(path)
        if (!force) {
            if (expected != null) {
                if (currentAttrs == null) return SaveResult.Conflict(null, null)
                val curBytes = readBytes(path, Int.MAX_VALUE)
                val cur = FileMeta(currentAttrs.size, currentAttrs.mtime, sha256(curBytes))
                if (cur.sha256 != expected.sha256) {
                    return SaveResult.Conflict(cur, if (looksBinary(curBytes)) null else String(curBytes, Charsets.UTF_8))
                }
            } else if (currentAttrs != null) {
                // 新規保存のつもりが既に存在する
                val curBytes = readBytes(path, Int.MAX_VALUE)
                return SaveResult.Conflict(FileMeta(currentAttrs.size, currentAttrs.mtime, sha256(curBytes)), String(curBytes, Charsets.UTF_8))
            }
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val dir = path.substringBeforeLast('/', ".")
        val name = path.substringAfterLast('/')
        val tmp = "$dir/.$name.coderoam-${UUID.randomUUID().toString().take(8)}.tmp"
        try {
            writeBytes(tmp, bytes)
            if (currentAttrs != null) {
                runCatching { sftp.chmod(tmp, currentAttrs.mode.permissionsMask) }
            }
            val r = session.exec(listOf("mv", "-f", "--", tmp, path))
            if (!r.ok) throw FileOpException("保存に失敗しました: ${r.stderr.trim()}")
        } catch (e: Exception) {
            runCatching { sftp.rm(tmp) }
            throw if (e is FileOpException) e else FileOpException("保存に失敗しました: ${e.message}")
        }
        val after = sftp.stat(path)
        return SaveResult.Saved(FileMeta(after.size, after.mtime, sha256(bytes)))
    }

    /** 添付などのバイナリをそのまま書き込む（既存は上書き）。 */
    fun upload(rel: String, bytes: ByteArray) {
        val path = abs(rel)
        sftp.mkdirs(path.substringBeforeLast('/', "."))
        writeBytes(path, bytes)
    }

    fun createFile(rel: String) {
        if (exists(rel)) throw FileOpException("同じ名前があります")
        writeBytes(abs(rel), ByteArray(0))
    }

    fun createDir(rel: String) {
        if (exists(rel)) throw FileOpException("同じ名前があります")
        sftp.mkdirs(abs(rel))
    }

    fun rename(rel: String, newName: String) {
        validateName(newName)
        val parent = rel.substringBeforeLast('/', "")
        val target = join(parent, newName)
        if (exists(target)) throw FileOpException("同じ名前があります")
        sftp.rename(abs(rel), abs(target))
    }

    fun delete(rel: String) {
        if (rel.isBlank()) throw FileOpException("ルートは削除できません")
        val r = session.exec(listOf("rm", "-rf", "--", abs(rel)))
        if (!r.ok) throw FileOpException("削除に失敗しました: ${r.stderr.trim()}")
    }

    /** ファイル名検索（Git 管理下は ls-files、それ以外は find）。上限 5000 件をクライアント側で絞る。 */
    fun searchNames(query: String, limit: Int = 200): List<String> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val root = abs("")
        var r = session.exec(listOf("git", "ls-files", "-co", "--exclude-standard"), cwd = root)
        if (!r.ok) {
            r = session.exec(listOf("find", ".", "-type", "f", "-not", "-path", "*/.git/*", "-not", "-path", "*/node_modules/*"), cwd = root)
        }
        return r.stdout.lineSequence().map { it.removePrefix("./") }.filter { it.isNotBlank() }.take(5000)
            .filter { it.lowercase().contains(q) }.take(limit).toList()
    }

    data class Hit(val path: String, val line: Int, val text: String)

    fun searchContent(query: String, limit: Int = 200): List<Hit> {
        if (query.isBlank()) return emptyList()
        val root = abs("")
        var r = session.exec(listOf("git", "grep", "-n", "-I", "--untracked", "-F", "-e", query, "--"), cwd = root)
        if (r.status > 1) {
            r = session.exec(listOf("grep", "-rnIF", "--exclude-dir=.git", "--exclude-dir=node_modules", "-e", query, "."), cwd = root)
        }
        return r.stdout.lineSequence().mapNotNull { l ->
            val m = HIT.matchEntire(l) ?: return@mapNotNull null
            Hit(m.groupValues[1].removePrefix("./"), m.groupValues[2].toInt(), m.groupValues[3].take(200))
        }.take(limit).toList()
    }

    private fun readBytes(path: String, max: Int): ByteArray =
        sftp.open(path, EnumSet.of(OpenMode.READ)).use { f ->
            f.RemoteFileInputStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                while (out.size() < max) {
                    val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }

    private fun writeBytes(path: String, bytes: ByteArray) {
        sftp.open(path, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC), FileAttributes.EMPTY).use { f ->
            f.RemoteFileOutputStream().use { it.write(bytes) }
        }
    }

    companion object {
        const val MAX_EDIT_BYTES = 2 * 1024 * 1024
        private val HIT = Regex("^(.+?):(\\d+):(.*)$")

        fun join(parent: String, name: String) = if (parent.isEmpty()) name else "$parent/$name"

        fun validateName(name: String) {
            if (name.isBlank() || name == "." || name == ".." || name.contains('/') || name.contains('\u0000')) {
                throw FileOpException("名前が不正です")
            }
        }

        fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

        fun looksBinary(b: ByteArray): Boolean {
            val n = minOf(b.size, 8000)
            for (i in 0 until n) if (b[i].toInt() == 0) return true
            return false
        }

        /** 拡張子 → エディタの言語キー（web/src/editor.js と対応）。 */
        fun languageOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "js", "jsx", "mjs", "cjs" -> "js"
            "ts", "tsx", "mts", "cts" -> "ts"
            "json" -> "json"
            "md", "markdown" -> "md"
            "html", "htm", "vue", "svelte" -> "html"
            "css", "scss" -> "css"
            "py" -> "py"
            "kt", "kts" -> "kt"
            "java" -> "java"
            "sh", "bash", "zsh" -> "sh"
            "yml", "yaml" -> "yaml"
            else -> ""
        }
    }
}
