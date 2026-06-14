package com.opencode.android.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeReadinessTest {

    @Test
    fun readyWhenHealth200AndProviders2xx() {
        assertTrue(RuntimeReadiness.isRuntimeReady(200, 200))
        assertTrue(RuntimeReadiness.isRuntimeReady(200, 201))
        assertTrue(RuntimeReadiness.isRuntimeReady(200, 299))
    }

    @Test
    fun notReadyWhenHealthNot200() {
        assertFalse(RuntimeReadiness.isRuntimeReady(503, 200))
        assertFalse(RuntimeReadiness.isRuntimeReady(0, 200))
    }

    @Test
    fun notReadyWhenProvidersServerErrored() {
        // 5xx = the providers endpoint itself is broken → not ready (the C6 gap this fixes)
        assertFalse(RuntimeReadiness.isRuntimeReady(200, 500))
        assertFalse(RuntimeReadiness.isRuntimeReady(200, 503))
    }

    @Test
    fun readyWhenProvidersProbeInconclusive() {
        // 404/405 = older runtime without /config/providers → trust health (no regression)
        assertTrue(RuntimeReadiness.isRuntimeReady(200, 404))
        assertTrue(RuntimeReadiness.isRuntimeReady(200, 405))
        // 401/403 = auth not configured on this probe → trust health
        assertTrue(RuntimeReadiness.isRuntimeReady(200, 401))
        assertTrue(RuntimeReadiness.isRuntimeReady(200, 403))
        // null = providers probe couldn't connect → trust health (avoids bricking on a flaky probe)
        assertTrue(RuntimeReadiness.isRuntimeReady(200, null))
    }
}
