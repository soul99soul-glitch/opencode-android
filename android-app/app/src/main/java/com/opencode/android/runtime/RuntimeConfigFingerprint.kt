package com.opencode.android.runtime

import java.io.File
import java.security.MessageDigest

/**
 * Persists a fingerprint of the provider config used to spawn the bundled runtime, so that a
 * healthy-but-stale runtime from a previous config cannot be silently "adopted" on the next
 * start. Adoption only compares this value; it describes "the config the running process was
 * launched with", so it is intentionally NOT cleared on stop (clearing it would merely force a
 * clean restart after upgrade, which is safe but wasteful).
 *
 * Tokens and the provider API key are folded in as SHA-256 hex digests — never as plaintext — so
 * the persisted file cannot leak secrets.
 */
object RuntimeConfigFingerprint {
    private const val FILE_NAME = "runtime-config-fingerprint.txt"
    private val lock = Any()

    fun compute(config: RuntimeProviderConfig, providerApiKey: String): String {
        val effectiveBaseUrl = config.activeBaseUrl.ifBlank { config.baseUrl }
        val sb = StringBuilder()
        sb.append("enabled=").append(config.enabled).append('\n')
        sb.append("baseUrl=").append(effectiveBaseUrl).append('\n')
        sb.append("codingBaseUrl=").append(config.codingBaseUrl).append('\n')
        sb.append("modelIds=").append(config.modelIds.joinToString(",")).append('\n')
        sb.append("hasApiKey=").append(config.hasApiKey).append('\n')
        config.mcpServers.sortedBy { it.name }.forEach { server ->
            sb.append("mcp.name=").append(server.name).append('\n')
            sb.append("mcp.url=").append(server.url).append('\n')
            sb.append("mcp.token=").append(sha256Hex(server.token)).append('\n')
        }
        sb.append("plugins=").append(config.plugins.joinToString(",")).append('\n')
        sb.append("defaultPlugins=").append(config.defaultPlugins).append('\n')
        sb.append("providerApiKey=").append(sha256Hex(providerApiKey)).append('\n')
        return sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
    }

    fun write(context: android.content.Context, fingerprint: String) {
        write(context.filesDir, fingerprint)
    }

    fun read(context: android.content.Context): String? = read(context.filesDir)

    fun write(filesDir: File, fingerprint: String) = synchronized(lock) {
        writeTo(filesDir, fingerprint)
    }

    fun read(filesDir: File): String? = synchronized(lock) {
        readFrom(filesDir)
    }

    fun clear(filesDir: File) = synchronized(lock) {
        fingerprintFile(filesDir).delete()
    }

    /**
     * Atomic write: tmp + rename, mirroring [RuntimeWorkspaceState]. A partial write could leave a
     * truncated fingerprint that mismatches a healthy runtime and needlessly evicts it; tmp+rename
     * keeps the previous fingerprint intact if the write fails.
     */
    internal fun writeTo(dir: File, fingerprint: String) {
        val target = fingerprintFile(dir)
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(fingerprint)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw java.io.IOException("cannot rename $tmp -> $target; previous fingerprint preserved")
        }
    }

    internal fun readFrom(dir: File): String? =
        fingerprintFile(dir).takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotBlank() }

    private fun fingerprintFile(filesDir: File): File = File(filesDir, FILE_NAME)
    internal fun fingerprintFilePublic(filesDir: File): File = fingerprintFile(filesDir)

    private val HEX = "0123456789abcdef".toCharArray()

    private fun sha256Hex(value: String): String =
        sha256Hex(value.toByteArray(Charsets.UTF_8))

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(HEX[b.toInt() ushr 4 and 0x0F]).append(HEX[b.toInt() and 0x0F])
        }
        return sb.toString()
    }
}
