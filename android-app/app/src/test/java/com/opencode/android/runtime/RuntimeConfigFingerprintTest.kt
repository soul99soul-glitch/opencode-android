package com.opencode.android.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class RuntimeConfigFingerprintTest {

    private fun newDir(): File =
        File(System.getProperty("java.io.tmpdir"), "rcfp-${System.nanoTime()}").apply { mkdirs() }

    private val baseConfig = RuntimeProviderConfig(
        enabled = true,
        displayName = "Test",
        baseUrl = "https://api.example.com/v1",
        codingBaseUrl = "https://code.example.com/v1",
        modelIds = listOf("gpt-4"),
        hasApiKey = true,
        mcpServers = listOf(RuntimeMcpServer("ctx", "https://mcp.example.com/sse", "tok")),
        plugins = listOf("my-plugin"),
        defaultPlugins = false,
    )

    @Test
    fun sameConfigProducesStableFingerprint() {
        val key = "sk-key"
        val a = RuntimeConfigFingerprint.compute(baseConfig, key)
        val b = RuntimeConfigFingerprint.compute(baseConfig, key)
        assertEquals(a, b)
    }

    @Test
    fun modelIdsChangeProducesDifferentFingerprint() {
        val key = "sk-key"
        val changed = baseConfig.copy(modelIds = listOf("gpt-4", "gpt-3.5"))
        assertNotEquals(
            RuntimeConfigFingerprint.compute(baseConfig, key),
            RuntimeConfigFingerprint.compute(changed, key),
        )
    }

    @Test
    fun baseUrlChangeProducesDifferentFingerprint() {
        val key = "sk-key"
        val changed = baseConfig.copy(baseUrl = "https://api2.example.com/v1")
        assertNotEquals(
            RuntimeConfigFingerprint.compute(baseConfig, key),
            RuntimeConfigFingerprint.compute(changed, key),
        )
    }

    @Test
    fun activeBaseUrlOverridesBlankForFingerprint() {
        val key = "sk-key"
        val withActive = baseConfig.copy(activeBaseUrl = "https://active.example.com/v1")
        val blankActive = baseConfig.copy(activeBaseUrl = "")
        assertNotEquals(
            RuntimeConfigFingerprint.compute(withActive, key),
            RuntimeConfigFingerprint.compute(blankActive, key),
        )
    }

    @Test
    fun mcpTokenChangeProducesDifferentFingerprint() {
        val key = "sk-key"
        val changed = baseConfig.copy(
            mcpServers = listOf(RuntimeMcpServer("ctx", "https://mcp.example.com/sse", "tok2")),
        )
        assertNotEquals(
            RuntimeConfigFingerprint.compute(baseConfig, key),
            RuntimeConfigFingerprint.compute(changed, key),
        )
    }

    @Test
    fun apiKeyChangeProducesDifferentFingerprint() {
        assertNotEquals(
            RuntimeConfigFingerprint.compute(baseConfig, "sk-key"),
            RuntimeConfigFingerprint.compute(baseConfig, "sk-other"),
        )
    }

    @Test
    fun enabledChangeProducesDifferentFingerprint() {
        val key = "sk-key"
        val changed = baseConfig.copy(enabled = false)
        assertNotEquals(
            RuntimeConfigFingerprint.compute(baseConfig, key),
            RuntimeConfigFingerprint.compute(changed, key),
        )
    }

    @Test
    fun fingerprintDoesNotPersistPlaintextSecrets() {
        val key = "super-secret-key-123"
        val token = "super-secret-token-456"
        val config = baseConfig.copy(
            mcpServers = listOf(RuntimeMcpServer("ctx", "https://mcp.example.com/sse", token)),
        )
        val fingerprint = RuntimeConfigFingerprint.compute(config, key)
        assertFalseContains(fingerprint, key)
        assertFalseContains(fingerprint, token)
    }

    @Test
    fun readWriteRoundTrip() {
        val dir = newDir()
        try {
            val fingerprint = RuntimeConfigFingerprint.compute(baseConfig, "sk-key")
            RuntimeConfigFingerprint.write(dir, fingerprint)
            assertEquals(fingerprint, RuntimeConfigFingerprint.read(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun readReturnsNullForMissingFile() {
        val dir = newDir()
        try {
            assertNull(RuntimeConfigFingerprint.read(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun overwritePreservesLatestValue() {
        val dir = newDir()
        try {
            RuntimeConfigFingerprint.write(dir, "aaa")
            RuntimeConfigFingerprint.write(dir, "bbb")
            assertEquals("bbb", RuntimeConfigFingerprint.read(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun assertFalseContains(haystack: String, needle: String) {
        val msg = "fingerprint must not contain plaintext secret '$needle'"
        org.junit.Assert.assertFalse(msg, haystack.contains(needle))
    }
}
