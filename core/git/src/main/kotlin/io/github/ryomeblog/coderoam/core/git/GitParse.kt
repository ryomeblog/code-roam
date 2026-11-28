package io.github.ryomeblog.coderoam.core.git

object GitParse {
    /** `git status --porcelain=v2 -z --branch --untracked-files=all` */
    fun status(out: String): GitStatus {
        var branch: String? = null
        var upstream: String? = null
        var ahead = 0
        var behind = 0
        val files = mutableListOf<GitFileStatus>()
        val recs = out.split('\u0000')
        var i = 0
        while (i < recs.size) {
            val r = recs[i]
            when {
                r.startsWith("# branch.head ") -> branch = r.removePrefix("# branch.head ").takeIf { it != "(detached)" }
                r.startsWith("# branch.upstream ") -> upstream = r.removePrefix("# branch.upstream ")
                r.startsWith("# branch.ab ") -> {
                    val p = r.removePrefix("# branch.ab ").split(' ')
                    ahead = p.getOrNull(0)?.removePrefix("+")?.toIntOrNull() ?: 0
                    behind = p.getOrNull(1)?.removePrefix("-")?.toIntOrNull() ?: 0
                }
                r.startsWith("1 ") -> {
                    val f = r.split(' ', limit = 9)
                    files += GitFileStatus(f[8], f[1][0], f[1][1])
                }
                r.startsWith("2 ") -> {
                    val f = r.split(' ', limit = 10)
                    val orig = recs.getOrNull(i + 1)
                    files += GitFileStatus(f[9], f[1][0], f[1][1], origPath = orig)
                    i++
                }
                r.startsWith("u ") -> {
                    val f = r.split(' ', limit = 11)
                    files += GitFileStatus(f[10], f[1][0], f[1][1], conflicted = true)
                }
                r.startsWith("? ") -> files += GitFileStatus(r.substring(2), '?', '?', untracked = true)
            }
            i++
        }
        return GitStatus(branch, upstream, ahead, behind, files)
    }

    const val LOG_FORMAT = "%H%x1f%P%x1f%an%x1f%at%x1f%D%x1f%s%x1e"

    fun log(out: String): List<Commit> = out.split('\u001e').mapNotNull { rec ->
        val r = rec.trim('\n', '\u0000')
        if (r.isBlank()) return@mapNotNull null
        val f = r.split('\u001f')
        if (f.size < 6) return@mapNotNull null
        Commit(f[0], f[1].split(' ').filter { it.isNotBlank() }, f[2], f[3].toLongOrNull() ?: 0, f[4], f[5])
    }

    /**
     * レーン割当（貪欲法）。lanes[i] は「次にその列に現れるはずのコミット」。
     * コミットの列＝それを待っている最初のレーン（なければ空きレーン）。第1親は同じ列を継ぎ、他の親は空き列へ。
     */
    fun graph(commits: List<Commit>, initial: List<String?> = emptyList()): List<GraphRow> {
        val lanes = initial.toMutableList()
        val rows = mutableListOf<GraphRow>()
        for (c in commits) {
            val before = lanes.toList()
            var col = lanes.indexOf(c.hash)
            if (col < 0) {
                col = lanes.indexOf(null).takeIf { it >= 0 } ?: lanes.size.also { lanes.add(null) }
            }
            // 同じコミットを待っていた他のレーンは合流して閉じる
            for (k in lanes.indices) if (k != col && lanes[k] == c.hash) lanes[k] = null
            lanes[col] = c.parents.firstOrNull()
            for (p in c.parents.drop(1)) {
                if (lanes.contains(p)) continue
                val free = lanes.indexOf(null)
                if (free >= 0) lanes[free] = p else lanes.add(p)
            }
            while (lanes.isNotEmpty() && lanes.last() == null) lanes.removeAt(lanes.size - 1)
            rows += GraphRow(c, col, before, lanes.toList())
        }
        return rows
    }

    private val HUNK = Regex("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*")

    fun diff(out: String): List<DiffLine> {
        val res = mutableListOf<DiffLine>()
        var o = 0
        var n = 0
        var inHunk = false
        for (l in out.lines()) {
            val m = HUNK.matchEntire(l)
            when {
                m != null -> {
                    o = m.groupValues[1].toInt(); n = m.groupValues[2].toInt(); inHunk = true
                    res += DiffLine(DiffLineKind.HUNK, l, null, null)
                }
                !inHunk -> if (l.isNotEmpty()) res += DiffLine(DiffLineKind.META, l, null, null)
                l.startsWith("+") -> res += DiffLine(DiffLineKind.ADD, l.substring(1), null, n++)
                l.startsWith("-") -> res += DiffLine(DiffLineKind.DEL, l.substring(1), o++, null)
                l.startsWith(" ") -> res += DiffLine(DiffLineKind.CTX, l.substring(1), o++, n++)
                l.startsWith("\\") -> res += DiffLine(DiffLineKind.META, l, null, null)
                l.startsWith("diff --git") -> { inHunk = false; res += DiffLine(DiffLineKind.META, l, null, null) }
            }
        }
        return res
    }

    fun branches(out: String): List<Branch> = out.lines().mapNotNull { l ->
        val f = l.split('\u001f')
        if (f.size < 2 || f[0].isBlank()) return@mapNotNull null
        val name = f[0]
        if (name.endsWith("/HEAD")) return@mapNotNull null
        Branch(name.removePrefix("refs/heads/").removePrefix("refs/remotes/"), f[1] == "*", name.startsWith("refs/remotes/"))
    }
}

object GitUrl {
    private val SHORT = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
    private val SCP = Regex("^[A-Za-z0-9_.-]+@[A-Za-z0-9_.-]+:[A-Za-z0-9_./~-]+$")

    /** `owner/repo` → GitHub https。https / ssh:// / git@host:path のみ許可。 */
    fun normalize(input: String): String? {
        val s = input.trim()
        if (s.isEmpty() || s.startsWith("-") || s.any { it.isWhitespace() || it.code < 0x20 }) return null
        return when {
            SHORT.matches(s) -> "https://github.com/${s.removeSuffix(".git")}.git"
            s.startsWith("https://") -> s.takeIf { it.length > 8 }
            s.startsWith("ssh://") -> s
            SCP.matches(s) -> s
            else -> null
        }
    }

    fun repoName(url: String): String =
        url.trimEnd('/').substringAfterLast('/').substringAfterLast(':').removeSuffix(".git").ifEmpty { "repo" }

    /** 認証失敗の典型文言（gh auth login の案内を出す）。 */
    fun isAuthFailure(output: String): Boolean {
        val o = output.lowercase()
        return listOf("authentication failed", "could not read username", "permission denied (publickey)", "repository not found", "terminal prompts disabled").any { o.contains(it) }
    }
}
