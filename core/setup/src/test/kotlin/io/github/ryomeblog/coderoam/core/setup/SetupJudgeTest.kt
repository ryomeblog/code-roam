package io.github.ryomeblog.coderoam.core.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupJudgeTest {
    private fun local(terminal: CheckState?, ssh: SshOutcome, tools: Map<Tool, ToolResult> = emptyMap(), copied: Boolean = false) =
        SetupJudge.judge(SetupObservation(ProfileKind.LOCAL, terminal, ssh, tools = tools, commandCopied = copied))

    private val allTools = Tool.entries.associateWith { ToolResult(true, "v") }

    @Test fun savedConnectionSkipsAndroidSettings() {
        // 端末判定が UNKNOWN でも SSH 成功なら設定案内を出さない（AC-SET-05）
        val j = local(CheckState.UNKNOWN, SshOutcome.CONNECTED, allTools)
        assertEquals(NextAction.READY, j.next)
        assertEquals(CheckState.READY, j.items.first { it.id == ItemId.TERMINAL }.state)
        assertFalse(j.keepPolling)
    }

    @Test fun terminalReadyGoesStraightToPrepareCommand() {
        val j = local(CheckState.READY, SshOutcome.UNREACHABLE)
        assertEquals(NextAction.RUN_PREPARE_COMMAND, j.next)
        assertTrue(j.keepPolling)
    }

    @Test fun afterCopyTheReasonMentionsForwarding() {
        assertTrue(local(CheckState.READY, SshOutcome.UNREACHABLE, copied = true).reason.contains("転送"))
    }

    @Test fun unknownTerminalAsksToEnableButDoesNotClaimDisabled() {
        val j = local(CheckState.UNKNOWN, SshOutcome.UNREACHABLE)
        assertEquals(NextAction.ENABLE_LINUX, j.next)
        assertTrue(j.reason.contains("断定できません"))
    }

    @Test fun unsupportedSuggestsExternalSsh() =
        assertEquals(NextAction.SETUP_EXTERNAL_SSH, local(CheckState.UNSUPPORTED, SshOutcome.UNREACHABLE).next)

    @Test fun hostKeyProblemsStopWithoutPolling() {
        listOf(SshOutcome.HOST_KEY_MISMATCH, SshOutcome.PROOF_INVALID).forEach {
            val j = local(CheckState.READY, it)
            assertEquals(NextAction.STOP_HOST_KEY, j.next)
            assertFalse(j.keepPolling)
        }
    }

    @Test fun authRejectedDoesNotAutoLoop() {
        val j = local(CheckState.READY, SshOutcome.AUTH_REJECTED)
        assertEquals(NextAction.RUN_PREPARE_COMMAND, j.next)
        assertFalse(j.keepPolling)
    }

    @Test fun missingClaudeStillReady() {
        val tools = allTools + (Tool.CLAUDE to ToolResult(false, null))
        val j = local(CheckState.READY, SshOutcome.CONNECTED, tools)
        assertEquals(NextAction.READY, j.next)
        assertEquals(CheckState.NEEDS_ACTION, j.items.first { it.id == ItemId.TOOL_CLAUDE }.state)
    }

    @Test fun missingGitNeedsInstall() {
        val tools = allTools + (Tool.GIT to ToolResult(false, null))
        assertEquals(NextAction.INSTALL_REQUIRED_TOOLS, local(CheckState.READY, SshOutcome.CONNECTED, tools).next)
    }

    @Test fun externalNeverShowsTerminalItem() {
        val j = SetupJudge.judge(SetupObservation(ProfileKind.EXTERNAL, null, SshOutcome.UNREACHABLE))
        assertEquals(NextAction.CHECK_EXTERNAL_SERVER, j.next)
        assertTrue(j.items.none { it.id == ItemId.TERMINAL })
    }
}
