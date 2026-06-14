package com.opencode.android.ui.screen

import com.opencode.android.ui.screen.chat.decideSseRetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SseRetryPolicyTest {

    @Test
    fun backoffGrowsThenCaps() {
        assertEquals(1_000L, decideSseRetry(0, false).delayMs)
        assertEquals(2_000L, decideSseRetry(1, false).delayMs)
        assertEquals(4_000L, decideSseRetry(2, false).delayMs)
        assertEquals(8_000L, decideSseRetry(3, false).delayMs)
        assertEquals(16_000L, decideSseRetry(4, false).delayMs)
        // capped at 30s
        assertEquals(30_000L, decideSseRetry(10, false).delayMs)
        assertEquals(30_000L, decideSseRetry(59, false).delayMs)
    }

    @Test
    fun remoteStopsAfterCap() {
        assertTrue(decideSseRetry(0, false).shouldRetry)
        assertTrue(decideSseRetry(59, false).shouldRetry)
        assertFalse("remote must stop after 60 attempts", decideSseRetry(60, false).shouldRetry)
        assertFalse(decideSseRetry(100, false).shouldRetry)
    }

    @Test
    fun localBundledNeverGivesUp() {
        // local bundled: the runtime is local, retry indefinitely
        assertTrue(decideSseRetry(0, true).shouldRetry)
        assertTrue(decideSseRetry(10_000, true).shouldRetry)
    }
}
