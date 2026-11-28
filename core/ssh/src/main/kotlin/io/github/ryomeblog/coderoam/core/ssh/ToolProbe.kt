package io.github.ryomeblog.coderoam.core.ssh

import io.github.ryomeblog.coderoam.core.setup.Tool
import io.github.ryomeblog.coderoam.core.setup.ToolResult

/** 接続先のツール導入状況を個別に判定する。Claude はバージョンのみ（ログインは別確認）。 */
object ToolProbe {
    fun command(tool: Tool): String = when (tool) {
        Tool.BASH -> "bash --version | head -1"
        Tool.GIT -> "git --version"
        Tool.TMUX -> "tmux -V"
        // 対話ログインシェルでないと PATH に載らない CLI があるため bash -lc
        Tool.NODE -> "bash -lc 'node --version'"
        Tool.CLAUDE -> "bash -lc 'claude --version'"
        Tool.GH -> "bash -lc 'gh --version | head -1'"
    }

    fun probe(session: SshSession): Map<Tool, ToolResult> = Tool.entries.associateWith { t ->
        runCatching {
            val r = session.execRaw(command(t), timeoutMs = 15_000)
            ToolResult(r.ok, r.stdout.trim().lineSequence().firstOrNull()?.take(80)?.takeIf { r.ok })
        }.getOrElse { ToolResult(false, null) }
    }
}
