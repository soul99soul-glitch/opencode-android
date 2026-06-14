package com.opencode.android.ui.screen.chat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SseTextAggregatorTest {

    @Test
    fun appendsDeltasAndFlushesOnce() = runBlocking {
        val a = SseTextAggregator()
        a.appendText("hel")
        a.appendText("lo")
        assertEquals("hello", a.takeTextIfChanged())
        // Unchanged since last flush → null
        assertNull(a.takeTextIfChanged())
    }

    @Test
    fun snapshotReplacesBuffer() = runBlocking {
        val a = SseTextAggregator()
        a.appendText("partial")
        a.setTextSnapshot("full replacement")
        assertEquals("full replacement", a.takeTextIfChanged())
    }

    @Test
    fun reasoningIsIndependentFromText() = runBlocking {
        val a = SseTextAggregator()
        a.appendReasoning("think")
        assertEquals("think", a.takeReasoningIfChanged())
        // text was never touched
        assertNull(a.takeTextIfChanged())
        assertTrue(a.isTextEmpty())
        assertFalse(a.isReasoningEmpty())
    }

    @Test
    fun resetClearsEverything() = runBlocking {
        val a = SseTextAggregator()
        a.appendText("x")
        a.appendReasoning("y")
        a.takeTextIfChanged()
        a.reset()
        assertTrue(a.isEmpty())
        assertNull(a.takeTextIfChanged())
        assertNull(a.takeReasoningIfChanged())
    }

    @Test
    fun isEmptyReflectsBothChannels() = runBlocking {
        val a = SseTextAggregator()
        assertTrue(a.isEmpty())
        a.appendReasoning("y")
        assertFalse(a.isEmpty())
    }
}
