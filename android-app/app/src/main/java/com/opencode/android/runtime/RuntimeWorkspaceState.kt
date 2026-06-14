package com.opencode.android.runtime

import android.content.Context
import java.io.File

/** Persists which workspace directory the bundled runtime is serving across service restarts. */
object RuntimeWorkspaceState {
    private const val FILE_NAME = "runtime-active-workspace.txt"
    private val lock = Any()

    fun write(context: Context, absolutePath: String) {
        write(context.filesDir, absolutePath)
    }

    fun read(context: Context): String? = read(context.filesDir)

    fun clear(context: Context) {
        clear(context.filesDir)
    }

    fun write(filesDir: File, absolutePath: String) = synchronized(lock) {
        writeTo(filesDir, absolutePath)
    }

    fun read(filesDir: File): String? = synchronized(lock) {
        readFrom(filesDir)
    }

    fun clear(filesDir: File) = synchronized(lock) {
        stateFile(filesDir).delete()
    }

    /**
     * Atomic write: tmp + rename. There is no direct-write fallback — a partial write from the
     * old fallback could leave a truncated state file if the process was killed mid-write, and
     * the next start would mismatch the real workspace and kill a healthy runtime. If rename
     * fails we throw (caller already runCatches); the tmp is cleaned up and the previous state
     * file survives intact.
     */
    internal fun writeTo(dir: File, absolutePath: String) {
        val target = stateFile(dir)
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(absolutePath)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw java.io.IOException("cannot rename $tmp -> $target; previous state preserved")
        }
    }

    internal fun readFrom(dir: File): String? =
        stateFile(dir).takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotBlank() }

    private fun stateFile(filesDir: File): File = File(filesDir, FILE_NAME)
    internal fun stateFilePublic(filesDir: File): File = stateFile(filesDir)
}
