package com.opencode.android.runtime

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.Locale

/** Detects which process owns a localhost TCP listen port (used to reject foreign runtime serves). */
internal object RuntimePortGuard {
    // IPv4 loopback 127.0.0.1 in /proc/net/tcp little-endian hex.
    private const val LOOPBACK_HEX_V4 = "0100007F"
    // IPv4 wildcard 0.0.0.0.
    private const val WILDCARD_HEX_V4 = "00000000"
    // IPv6 loopback ::1 in /proc/net/tcp6 (4 little-endian uint32 words).
    private const val LOOPBACK_HEX_V6 = "00000000000000000000000001000000"
    // IPv6 wildcard ::.
    private const val WILDCARD_HEX_V6 = "00000000000000000000000000000000"
    private const val TCP_STATE_LISTEN = "0A"

    fun findListeningPid(port: Int): Int? {
        val portHex = portToProcHex(port)
        // Match loopback OR wildcard on both IPv4 and IPv6 so adoption succeeds regardless of
        // whether the runtime bound 127.0.0.1, 0.0.0.0, ::1, or ::.
        val inode = readTcpSocketInode(portHex, isV6 = false)
            ?: readTcpSocketInode(portHex, isV6 = true)
            ?: return null
        return findPidForSocketInode(inode)
    }

    fun processUid(pid: Int): Int? = runCatching {
        File("/proc/$pid/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("Uid:") }
                ?.split(Regex("\\s+"))
                ?.getOrNull(1)
                ?.toInt()
        }
    }.getOrNull()

    fun killProcess(pid: Int, signal: Int = OsConstants.SIGKILL) {
        runCatching { android.system.Os.kill(pid, signal) }
    }

    fun portToProcHex(port: Int): String {
        val value = port and 0xFFFF
        return String.format(Locale.US, "%04X", value)
    }

    private fun readTcpSocketInode(localPortHex: String, isV6: Boolean): String? = runCatching {
        val file = if (isV6) File("/proc/net/tcp6") else File("/proc/net/tcp")
        val (loopback, wildcard) = if (isV6) LOOPBACK_HEX_V6 to WILDCARD_HEX_V6 else LOOPBACK_HEX_V4 to WILDCARD_HEX_V4
        val lines = file.readLines().drop(1)
        parseListeningInode(lines, loopback, localPortHex)
            ?: parseListeningInode(lines, wildcard, localPortHex)
    }.getOrNull()

    internal fun parseListeningInode(lines: List<String>, localHostHex: String, localPortHex: String): String? {
        return lines.firstNotNullOfOrNull { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 10) return@firstNotNullOfOrNull null
            val local = parts[1]
            val state = parts[3]
            if (!state.equals(TCP_STATE_LISTEN, ignoreCase = true)) return@firstNotNullOfOrNull null
            val address = local.substringBefore(':')
            val port = local.substringAfter(':', "")
            if (address.equals(localHostHex, ignoreCase = true) && port.equals(localPortHex, ignoreCase = true)) {
                parts[9]
            } else {
                null
            }
        }
    }

    private fun findPidForSocketInode(inode: String): Int? {
        // A listening socket is inherited by every forked child (git, plugins), so the inode
        // appears in many processes' fd tables. Prefer the one whose cmdline contains
        // 'libopencode_runtime.so' AND 'serve' — that's the actual serve process — falling
        // back to the first fd match if cmdline can't be read.
        var fallback: Int? = null
        File("/proc").listFiles()?.forEach { entry ->
            val pid = entry.name.toIntOrNull() ?: return@forEach
            val fdDir = File(entry, "fd")
            val owns = fdDir.listFiles()?.any { fd ->
                val target = runCatching { Os.readlink(fd.absolutePath) }.getOrNull()
                target == "socket:[$inode]"
            } == true
            if (owns) {
                val cmdline = runCatching {
                    File(entry, "cmdline").readText().replace('\u0000', ' ')
                }.getOrNull().orEmpty()
                if (cmdline.contains("libopencode_runtime.so") && cmdline.contains("serve")) {
                    return pid
                }
                if (fallback == null) fallback = pid
            }
        }
        return fallback
    }
}
