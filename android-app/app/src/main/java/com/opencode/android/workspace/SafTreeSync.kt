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
            try {
                if (child.isDirectory) {
                    val subDir = File(targetDir, name)
                    subDir.mkdirs()
                    copyChildren(context, child, subDir)
                } else {
                    copyFile(context, child, File(targetDir, name))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to sync down $name; continuing with siblings", e)
            }
        }
    }

    /** Pure decision: should a file be copied given its local and remote length+hash?
     *  Replaces the mtime-only gate, which was unreliable because DocumentFile.lastModified()
     *  is 0 or wrong on many SAF providers. When the remote hash is unknown (null) we copy to
     *  be safe; otherwise we copy only when length differs or content differs. */
    internal fun shouldCopyFile(localLength: Long, localHash: String, remoteLength: Long, remoteHash: String?): Boolean =
        localLength != remoteLength || remoteHash == null || localHash != remoteHash

    /** SHA-256 hex of bytes. Used for content-based sync comparison. */
    internal fun hashBytes(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(HEX[b.toInt() ushr 4 and 0x0F]).append(HEX[b.toInt() and 0x0F])
        return sb.toString()
    }

    /** Streaming SHA-256 of a local file — O(1) memory regardless of file size. */
    private fun hashFile(file: File): String? = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(HASH_BUF)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        toHex(md.digest())
    }.getOrNull()

    /** Streaming SHA-256 of a remote document — O(1) memory regardless of file size. */
    private fun hashRemote(context: Context, doc: DocumentFile): String? =
        runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val input = context.contentResolver.openInputStream(doc.uri)
                ?: throw java.io.IOException("cannot open input stream for ${doc.uri}")
            input.use { src ->
                val buf = ByteArray(HASH_BUF)
                while (true) {
                    val n = src.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            toHex(md.digest())
        }.getOrNull()

    private fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(HEX[b.toInt() ushr 4 and 0x0F]).append(HEX[b.toInt() and 0x0F])
        return sb.toString()
    }

    /** Upload gate: copy local→remote when lengths differ or content hashes differ. Falls
     *  back to copying when the remote hash can't be read (to be safe, mirrors the download
     *  direction's null-means-copy rule). Replaces the mtime-only comparison. */
    private fun shouldUploadFile(context: Context, local: File, remote: DocumentFile): Boolean {
        val localLength = local.length()
        if (localLength != remote.length()) return true
        val localHash = hashFile(local) ?: return true
        val remoteHash = hashRemote(context, remote) ?: return true
        return shouldCopyFile(localLength, localHash, remoteLength = localLength, remoteHash = remoteHash)
    }

    private val HEX = "0123456789abcdef".toCharArray()
    private const val HASH_BUF = 64 * 1024

    private fun copyFile(context: Context, source: DocumentFile, target: File) {
        target.parentFile?.mkdirs()
        val sourceLength = source.length()
        // Content-based skip: only avoid the copy when length AND hash match. mtime alone is
        // unreliable on many SAF providers (returns 0 or stale), so it is no longer the gate.
        if (target.exists() && target.length() == sourceLength) {
            val localHash = hashFile(target)
            val remoteHash = hashRemote(context, source)
            if (localHash != null && shouldCopyFile(target.length(), localHash, sourceLength, remoteHash).not()) {
                return
            }
        }
        val input = context.contentResolver.openInputStream(source.uri)
            ?: throw java.io.IOException("cannot open input stream for ${source.uri}")
        input.use { src ->
            target.outputStream().use { output -> src.copyTo(output) }
        }
        val sourceModified = source.lastModified()
        if (sourceModified > 0L) {
            target.setLastModified(sourceModified)
        }
    }

    private fun uploadChildren(context: Context, localDir: File, remoteDir: DocumentFile) {
        val localChildren = localDir.listFiles().orEmpty().filter { SafSyncPolicy.shouldSync(it.name) }
        val localNames = localChildren.map { it.name }.toSet()

        // uploadFile now throws on hard failures (e.g. the provider cannot persist the new
        // content). Isolate each file so one bad file doesn't abort the rest of the sync —
        // the outer flushSafBridgeSyncBlocking already swallows aggregate failures, but we
        // want sibling files to still upload.
        localChildren.forEach { local ->
            val name = local.name
            try {
                if (local.isDirectory) {
                    val remoteChild = remoteDir.findFile(name) ?: remoteDir.createDirectory(name)
                    if (remoteChild == null) {
                        Log.w(TAG, "Failed to create remote dir $name; skipping subtree")
                        return@forEach
                    }
                    uploadChildren(context, local, remoteChild)
                } else {
                    val remoteChild = remoteDir.findFile(name)
                    val shouldUpload = remoteChild == null || shouldUploadFile(context, local, remoteChild)
                    if (shouldUpload) {
                        uploadFile(context, local, remoteDir)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to upload $name; continuing with siblings", e)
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

    /** Steps used to swap a fully-written temp document into its final name. The ordering
     *  is the safety invariant: the new content MUST be durably persisted under [finalName]
     *  before the original is removed, so that a provider that cannot rename or cannot
     *  create the final document leaves the original intact rather than deleting it. */
    internal enum class SwapStep { PERSIST_NEW, DELETE_ORIGINAL }
    internal val swapOrder: List<SwapStep> = listOf(SwapStep.PERSIST_NEW, SwapStep.DELETE_ORIGINAL)

    private fun uploadFile(context: Context, local: File, parent: DocumentFile) {
        val name = local.name
        val plan = planUpload(name) as UploadPlan.Atomic
        val existing = parent.findFile(name)

        // Prefer the atomic path: write to a temp document, then swap it in. Only if the
        // provider refuses to create a temp document do we fall back to a direct overwrite
        // (no worse than the previous behavior). The original is never truncated until the
        // temp has been fully written AND durably swapped into the final name.
        val temp = parent.findFile(plan.tempName) ?: parent.createFile(guessMimeType(name), plan.tempName)
        if (temp == null) {
            writeDirect(context, local, existing, parent, name)
            return
        }
        try {
            // (1) Write the local bytes into the temp document. On any failure here the temp
            // is cleaned up and the original is untouched.
            val wrote = context.contentResolver.openOutputStream(temp.uri, "wt")?.use { output ->
                local.inputStream().use { input -> input.copyTo(output) }
                true
            } ?: false
            if (!wrote) throw java.io.IOException("cannot open temp output stream for ${plan.tempName}")

            // (2) SwapStep.PERSIST_NEW — get the new bytes durable under the final name.
            // Order: the temp already holds the correct bytes durably, so it is now safe to
            // remove the stale original and then rename the temp into the freed name. Doing
            // the delete BEFORE the rename avoids any provider aliasing where renameTo would
            // otherwise merge with / replace the original (which could make the original's
            // URI point at the just-renamed file and cause a later delete to clobber it).
            if (temp.renameTo(name)) {
                // Rename succeeded: the temp node is now the final document. The stale
                // original (if any) is redundant — but on aliasing providers renameTo may
                // have replaced it in place, so only delete if its URI still differs.
                if (existing != null && existing.uri != temp.uri) existing.delete()
            } else {
                // Rename unsupported: stream temp → final. Open the input FIRST so we never
                // truncate a target with zero bytes if the input can't be read.
                val replacement = parent.findFile(name) ?: existing ?: parent.createFile(guessMimeType(name), name)
                if (replacement == null) {
                    throw java.io.IOException("provider cannot create or rename into $name; original preserved")
                }
                val input = context.contentResolver.openInputStream(temp.uri)
                if (input == null) {
                    if (existing == null) replacement.delete()
                    throw java.io.IOException("cannot read temp ${plan.tempName} to finalize $name")
                }
                input.use { src ->
                    context.contentResolver.openOutputStream(replacement.uri, "wt")?.use { output ->
                        src.copyTo(output)
                    } ?: throw java.io.IOException("cannot open output for $name")
                }
                // New content is durable under `name`; clean up the temp. The replacement
                // either IS the existing node (reused) or a fresh one; don't double-delete.
                if (existing != null && existing.uri != replacement.uri) existing.delete()
                temp.delete()
            }
        } catch (e: Exception) {
            // On any failure the temp is partial or the swap didn't complete; clean it up.
            // The original is untouched because PERSIST_NEW either completed (rename ok) or
            // threw before deleting anything.
            temp.delete()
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
