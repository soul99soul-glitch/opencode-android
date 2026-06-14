package com.opencode.android.workspace

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import android.util.Log
import java.io.File

/** Two-way sync between a SAF document tree and a local bridge directory. */
object SafTreeSync {
    private const val TAG = "SafTreeSync"

    /** When false (default), files missing from the bridge directory are NOT deleted from the
     *  external SAF folder. Enable only after user explicitly opts in. */
    var pruneRemoteEnabled = false

    fun syncDown(context: Context, treeUri: Uri, targetDir: File) {
        targetDir.mkdirs()
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return
        copyChildren(context, root, targetDir)
    }

    fun syncUp(context: Context, sourceDir: File, treeUri: Uri) {
        if (!sourceDir.exists()) return
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return
        uploadChildren(context, sourceDir, root)
    }

    private fun copyChildren(context: Context, parent: DocumentFile, targetDir: File) {
        // Sync-down is strictly additive: remote files are copied into the bridge, but
        // bridge files absent from the remote snapshot are NEVER deleted here. The bridge
        // dir is also the runtime's live workspace, so a file the agent just wrote (and
        // which therefore has no remote counterpart yet) would otherwise be lost on every
        // sync-down (startup, restart, retry). Authoritative deletion of stale bridge
        // entries is not a sync-down responsibility.
        val remoteChildren = parent.listFiles().filter { child ->
            SafSyncPolicy.shouldSync(child.name.orEmpty())
        }

        remoteChildren.forEach { child ->
            val name = child.name ?: return@forEach
            if (child.isDirectory) {
                val subDir = File(targetDir, name)
                subDir.mkdirs()
                copyChildren(context, child, subDir)
            } else {
                copyFile(context, child, File(targetDir, name))
            }
        }
    }

    private fun copyFile(context: Context, source: DocumentFile, target: File) {
        target.parentFile?.mkdirs()
        val sourceModified = source.lastModified()
        if (target.exists() && target.lastModified() >= sourceModified && target.length() == source.length()) return
        context.contentResolver.openInputStream(source.uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        if (sourceModified > 0L) {
            target.setLastModified(sourceModified)
        }
    }

    private fun uploadChildren(context: Context, localDir: File, remoteDir: DocumentFile) {
        val localChildren = localDir.listFiles().orEmpty().filter { SafSyncPolicy.shouldSync(it.name) }
        val localNames = localChildren.map { it.name }.toSet()

        localChildren.forEach { local ->
            val name = local.name
            if (local.isDirectory) {
                val remoteChild = remoteDir.findFile(name) ?: remoteDir.createDirectory(name) ?: return@forEach
                uploadChildren(context, local, remoteChild)
            } else {
                val remoteChild = remoteDir.findFile(name)
                if (remoteChild == null || local.lastModified() > remoteChild.lastModified()) {
                    uploadFile(context, local, remoteDir)
                }
            }
        }

        pruneRemoteMissing(context, localNames, remoteDir)
    }

    /** Atomic upload plan: write bytes into a temp document, then rename into place, so a
     *  failure mid-write never truncates the original remote file. */
    internal sealed interface UploadPlan {
        data class Atomic(val tempName: String, val finalName: String) : UploadPlan
    }

    internal fun planUpload(finalName: String): UploadPlan =
        UploadPlan.Atomic(tempName = ".$finalName.tmp", finalName = finalName)

    private fun uploadFile(context: Context, local: File, parent: DocumentFile) {
        val name = local.name
        val plan = planUpload(name) as UploadPlan.Atomic
        val existing = parent.findFile(name)

        // Prefer the atomic path: write to a temp document, then swap it in. Only if the
        // provider refuses to create a temp document do we fall back to a direct overwrite
        // (no worse than the previous behavior). The original is never truncated until the
        // temp has been fully written.
        val temp = parent.findFile(plan.tempName) ?: parent.createFile(guessMimeType(name), plan.tempName)
        if (temp == null) {
            writeDirect(context, local, existing, parent, name)
            return
        }
        try {
            val wrote = context.contentResolver.openOutputStream(temp.uri, "wt")?.use { output ->
                local.inputStream().use { input -> input.copyTo(output) }
                true
            } ?: false
            if (!wrote) throw java.io.IOException("cannot open temp output stream for ${plan.tempName}")
            existing?.delete()
            if (!temp.renameTo(name)) {
                // renameTo unsupported: copy temp content into the final name (temp already
                // holds the correct bytes), then drop the temp.
                writeDirect(context, local, existing, parent, name)
                temp.delete()
            }
        } catch (e: Exception) {
            temp.delete() // clean up the partial temp; the original is untouched
            throw e
        }
    }

    private fun writeDirect(context: Context, local: File, existing: DocumentFile?, parent: DocumentFile, name: String) {
        if (existing != null && existing.isFile) {
            context.contentResolver.openOutputStream(existing.uri, "wt")?.use { output ->
                local.inputStream().use { input -> input.copyTo(output) }
            }
            return
        }
        existing?.delete()
        val remote = parent.createFile(guessMimeType(name), name) ?: return
        context.contentResolver.openOutputStream(remote.uri)?.use { output ->
            local.inputStream().use { input -> input.copyTo(output) }
        }
    }

    private fun pruneRemoteMissing(context: Context, localNames: Set<String>, remoteDir: DocumentFile) {
        remoteDir.listFiles().forEach { remote ->
            val name = remote.name ?: return@forEach
            if (!SafSyncPolicy.shouldSync(name)) return@forEach
            if (name !in localNames) {
                if (pruneRemoteEnabled) {
                    Log.w(TAG, "Pruning remote file (not in bridge): $name")
                    remote.delete()
                } else {
                    Log.d(TAG, "Remote file not in bridge, but prune disabled — keeping: $name")
                }
            }
        }
    }

    private fun guessMimeType(fileName: String): String {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        if (extension.isNotBlank()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.let { return it }
        }
        return "application/octet-stream"
    }
}
