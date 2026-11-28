package io.github.ryomeblog.coderoam.core.files

/** 競合表示用の簡易行差分（LCS）。大きすぎる入力は null（UI で「省略」表示）。 */
object LineDiff {
    data class Line(val op: Char, val text: String) // ' ' 共通, '-' a のみ, '+' b のみ

    fun diff(a: String, b: String, maxCells: Long = 4_000_000): List<Line>? {
        val x = a.split('\n')
        val y = b.split('\n')
        // 共通の先頭・末尾を除いて表を小さくする
        var pre = 0
        while (pre < x.size && pre < y.size && x[pre] == y[pre]) pre++
        var suf = 0
        while (suf < x.size - pre && suf < y.size - pre && x[x.size - 1 - suf] == y[y.size - 1 - suf]) suf++
        val xs = x.subList(pre, x.size - suf)
        val ys = y.subList(pre, y.size - suf)
        if (xs.size.toLong() * ys.size > maxCells) return null
        val n = xs.size
        val m = ys.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            dp[i][j] = if (xs[i] == ys[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        val out = mutableListOf<Line>()
        x.subList(0, pre).forEach { out += Line(' ', it) }
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                xs[i] == ys[j] -> { out += Line(' ', xs[i]); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { out += Line('-', xs[i]); i++ }
                else -> { out += Line('+', ys[j]); j++ }
            }
        }
        while (i < n) out += Line('-', xs[i++])
        while (j < m) out += Line('+', ys[j++])
        x.subList(x.size - suf, x.size).forEach { out += Line(' ', it) }
        return out
    }
}
