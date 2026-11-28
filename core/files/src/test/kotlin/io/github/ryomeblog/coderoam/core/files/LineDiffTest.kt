package io.github.ryomeblog.coderoam.core.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LineDiffTest {
    @Test fun diffMarksChangedLines() {
        val d = LineDiff.diff("a\nb\nc", "a\nB\nc\nd")!!
        assertEquals(listOf(' ' to "a", '-' to "b", '+' to "B", ' ' to "c", '+' to "d"), d.map { it.op to it.text })
    }

    @Test fun tooLargeReturnsNull() {
        val a = (1..3000).joinToString("\n") { "a$it" }
        val b = (1..3000).joinToString("\n") { "b$it" }
        assertNull(LineDiff.diff(a, b))
    }
}
