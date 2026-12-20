package com.dsh.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ConsoleHistoryModelTest {
    @Test fun `append trims and ignores blank commands`() {
        assertEquals(listOf("echo hi"), ConsoleHistoryModel.append(emptyList(), "  echo hi  "))
        assertEquals(listOf("ls"), ConsoleHistoryModel.append(listOf("ls"), "   "))
    }

    @Test fun `append deduplicates only the immediately previous command`() {
        assertEquals(listOf("ls"), ConsoleHistoryModel.append(listOf("ls"), "ls"))
        assertEquals(listOf("ls", "pwd", "ls"), ConsoleHistoryModel.append(listOf("ls", "pwd"), "ls"))
    }

    @Test fun `append keeps the newest commands within the limit`() {
        assertEquals(listOf("b", "c"), ConsoleHistoryModel.append(listOf("a", "b"), "c", limit = 2))
        assertEquals(listOf("c"), ConsoleHistoryModel.append(listOf("a", "b"), "c", limit = 0))
    }

    @Test fun `sanitize restores stored history defensively`() {
        assertEquals(listOf("ls", "pwd"), ConsoleHistoryModel.sanitize(listOf(" ls ", "", "ls", "pwd", "pwd "), limit = 10))
        assertEquals(listOf("pwd"), ConsoleHistoryModel.sanitize(listOf("ls", "pwd"), limit = 1))
    }
}
