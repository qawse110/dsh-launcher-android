package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PortConflictGuardTest {
    private val header = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode"

    @Test fun `parses ipv4 listener and extracts port and uid`() {
        val line = "   2: 0100007F:0C08 00000000:0000 0A 00000000:00000000 00:00000000 00:00000000 10063 0 13661357 1"
        val listeners = PortConflictGuard.parseListeners(header + "\n" + line)
        assertEquals(listOf(PortConflictGuard.Listener(3080, 10063L)), listeners)
    }

    @Test fun `ignores established sockets and malformed rows`() {
        val rows = listOf(
            header,
            "  45: 0100007F:CFF6 0100007F:0C08 08 00000001:00000000 00:00000000 100 0 13680669 1",
            "  16: broken",
            "   5: 0000000000000000FFFF00000100007F:D3D6 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00:00000000 10440 0 123 1",
        )
        assertEquals(listOf(PortConflictGuard.Listener(54230, 10440L)), PortConflictGuard.parseListeners(rows.joinToString("\n")))
    }

    @Test fun `only another uid on the requested port is foreign`() {
        val own = "   1: 0100007F:0C08 00000000:0000 0A 0:0 00:00000000 00:00000000 10440 0 1 1"
        val other = "   2: 0100007F:0C08 00000000:0000 0A 0:0 00:00000000 00:00000000 10063 0 2 1"
        val otherPort = "   3: 0100007F:1F90 00000000:0000 0A 0:0 00:00000000 00:00000000 10063 0 3 1"
        val texts = listOf(listOf(header, own, otherPort).joinToString("\n"), listOf(header, other).joinToString("\n"))
        assertEquals(listOf(PortConflictGuard.Listener(3080, 10063L)), PortConflictGuard.foreignListeners(texts, 10440L, 3080))
        assertEquals(listOf(PortConflictGuard.Listener(3080, 10063L)), PortConflictGuard.foreignListeners(texts.drop(1), 10440L, 3080))
        assertTrue(PortConflictGuard.foreignListeners(listOf(listOf(header, own).joinToString("\n")), 10440L, 3080).isEmpty())
    }
}
