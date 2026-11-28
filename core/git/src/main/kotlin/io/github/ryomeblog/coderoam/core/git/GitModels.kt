package io.github.ryomeblog.coderoam.core.git

/** porcelain v2 の1エントリ。x=index 側, y=作業ツリー側（'.' は変更なし）。 */
data class GitFileStatus(
    val path: String,
    val x: Char,
    val y: Char,
    val origPath: String? = null,
    val untracked: Boolean = false,
    val conflicted: Boolean = false,
) {
    val staged: Boolean get() = !untracked && !conflicted && x != '.'
    val unstaged: Boolean get() = !untracked && !conflicted && y != '.'

    /** ツリー表示用の1文字（M/A/D/R/?/U）。 */
    val mark: Char get() = when {
        conflicted -> 'U'
        untracked -> '?'
        y != '.' -> if (y == 'D') 'D' else 'M'
        x == 'A' -> 'A'
        x == 'D' -> 'D'
        x == 'R' -> 'R'
        else -> 'M'
    }
}

data class GitStatus(
    val branch: String?,
    val upstream: String?,
    val ahead: Int,
    val behind: Int,
    val files: List<GitFileStatus>,
) {
    val staged get() = files.filter { it.staged }
    val unstaged get() = files.filter { it.unstaged }
    val untracked get() = files.filter { it.untracked }
    val conflicted get() = files.filter { it.conflicted }
    val isClean get() = files.isEmpty()
}

data class Commit(
    val hash: String,
    val parents: List<String>,
    val author: String,
    val time: Long,
    val refs: String,
    val subject: String,
) {
    val short: String get() = hash.take(7)
}

/** 履歴グラフの1行：この行のコミットの列と、上下へ伸びる線。 */
data class GraphRow(
    val commit: Commit,
    val column: Int,
    /** この行の上端で通過/合流する列（行開始時の各レーン） */
    val lanesBefore: List<String?>,
    /** 行の下端へ続く列 */
    val lanesAfter: List<String?>,
)

enum class DiffLineKind { HUNK, ADD, DEL, CTX, META }

data class DiffLine(val kind: DiffLineKind, val text: String, val oldNo: Int?, val newNo: Int?)

data class Branch(val name: String, val current: Boolean, val remote: Boolean)
