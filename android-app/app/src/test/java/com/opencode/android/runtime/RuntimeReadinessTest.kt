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
    fun notReadyWhenProvidersProbeFailed() {
        // providers returned an error → not ready (was the C6 gap: health 200 alone adopted a
        // runtime whose DNS/config was broken)
        assertFalse(RuntimeReadiness.isRuntimeReady(200, 500))
        assertFalse(RuntimeReadiness.isRuntimeReady(200, 401))
        assertFalse(RuntimeReadiness.isRuntimeReady(200, null))
    }
}
