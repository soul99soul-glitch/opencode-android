package com.opencode.android.runtime

import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimePortGuardInodeTest {

    // Real /proc/net/tcp row format:
    //   sl local_address rem_address st tx_queue:rx_queue tr:tm->when retrnsmt uid timeout inode ...
    // After trim+split on whitespace, index 9 = inode. 127.0.0.1 = 0100007F, port 4097 = 1001.
    @Test
    fun parsesIPv4LoopbackListener() {
        val lines = listOf(
            "   0: 0100007F:1001 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 11111 1 0000000000000000 1000000 0 0 10 0",
        )
        assertEquals(
            "11111",
            RuntimePortGuard.parseListeningInode(lines, "0100007F", "1001"),
        )
    }

    // Wildcard bind on IPv4 (0.0.0.0): must also resolve so adoption succeeds for a runtime
    // that bound 0.0.0.0 instead of 127.0.0.1.
    @Test
    fun parsesIPv4WildcardListener() {
        val lines = listOf(
            "   0: 00000000:1001 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 33333 1 0000000000000000 1000000 0 0 10 0",
        )
        assertEquals(
            "33333",
            RuntimePortGuard.parseListeningInode(lines, "00000000", "1001"),
        )
    }

    // tcp6 address is 4 little-endian uint32 words. ::1 prints as
    // 00000000000000000000000001000000 (three zero words + last word 01000000).
    @Test
    fun parsesIPv6LoopbackListener() {
        val lines = listOf(
            "   0: 00000000000000000000000001000000:1001 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 22222 1 0000000000000000 1000000 0 0 10 0",
        )
        assertEquals(
            "22222",
            RuntimePortGuard.parseListeningInode(lines, "00000000000000000000000001000000", "1001"),
        )
    }

    @Test
    fun returnsNullWhenNoListenerOnPort() {
        val lines = listOf(
            "   0: 0100007F:1002 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 11111 1 0000000000000000 1000000 0 0 10 0",
        )
        assertEquals(null, RuntimePortGuard.parseListeningInode(lines, "0100007F", "1001"))
    }
}
