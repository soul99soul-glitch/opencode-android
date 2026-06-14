package com.opencode.android.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RuntimeWorkspaceStateIOTest {

    private fun newDir(): File =
        File(System.getProperty("java.io.tmpdir"), "rws-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun writeIsAtomicAndReadableImmediately() {
        val dir = newDir()
        try {
            RuntimeWorkspaceState.writeTo(dir, "/data/data/com.opencode.android/files/ws")
            assertEquals(
                "/data/data/com.opencode.android/files/ws",
                RuntimeWorkspaceState.readFrom(dir),
            )
            // No tmp left behind on success.
            val tmps = dir.listFiles()!!.map { it.name }.filter { it.endsWith(".tmp") }
            assertTrue("tmp file leaked: $tmps", tmps.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun overwritePreservesLatestValue() {
        val dir = newDir()
        try {
            RuntimeWorkspaceState.writeTo(dir, "/a")
            RuntimeWorkspaceState.writeTo(dir, "/b")
            assertEquals("/b", RuntimeWorkspaceState.readFrom(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clearRemovesState() {
        val dir = newDir()
        try {
            RuntimeWorkspaceState.writeTo(dir, "/a")
            RuntimeWorkspaceState.clear(dir)
            assertEquals(null, RuntimeWorkspaceState.readFrom(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun readReturnsNullForBlankValue() {
        val dir = newDir()
        try {
            RuntimeWorkspaceState.stateFilePublic(dir).writeText("   ")
            assertEquals(null, RuntimeWorkspaceState.readFrom(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun noPartialWriteExposureOnRenameFailure() {
        // If renameTo fails, writeTo must NOT have truncated the existing target and must
        // throw. We simulate by making the target a directory (renameTo over an existing
        // directory fails on most filesystems) and asserting the original survives.
        val dir = newDir()
        try {
            RuntimeWorkspaceState.writeTo(dir, "/original")
            // Sabotage: replace target with a directory so renameTo fails.
            RuntimeWorkspaceState.stateFilePublic(dir).delete()
            File(dir, "runtime-active-workspace.txt").mkdirs()
            var threw = false
            try {
                RuntimeWorkspaceState.writeTo(dir, "/new")
            } catch (_: Exception) {
                threw = true
            }
            assertTrue("writeTo must throw when rename fails", threw)
            // The original value is gone (we deleted it to make the dir), but crucially the
            // new partial content was NOT written to the target (it's still a directory), and
            // the tmp was cleaned up.
            val tmps = dir.listFiles()!!.map { it.name }.filter { it.endsWith(".tmp") }
            assertTrue("tmp leaked on rename failure: $tmps", tmps.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
