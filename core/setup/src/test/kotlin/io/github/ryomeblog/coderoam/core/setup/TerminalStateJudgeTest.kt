package io.github.ryomeblog.coderoam.core.setup

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalStateJudgeTest {
    @Test fun launchableIsReadyWithoutDeveloperOptionsCheck() =
        assertEquals(CheckState.READY, TerminalStateJudge.judge(TerminalProbeResult(launchable = true, packageVisible = true)))

    @Test fun visibleButNotLaunchableNeedsAction() =
        assertEquals(CheckState.NEEDS_ACTION, TerminalStateJudge.judge(TerminalProbeResult(launchable = false, packageVisible = true)))

    @Test fun notFoundIsUnknownNotUnsupported() =
        assertEquals(CheckState.UNKNOWN, TerminalStateJudge.judge(TerminalProbeResult(launchable = false, packageVisible = false)))

    @Test fun unsupportedOnlyWithDefiniteReason() =
        assertEquals(
            CheckState.UNSUPPORTED,
            TerminalStateJudge.judge(TerminalProbeResult(false, false, definitelyUnsupportedReason = "64bit ABIなし")),
        )
}
