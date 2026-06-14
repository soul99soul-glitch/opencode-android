package com.opencode.android.ui.screen.chat

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Thread-safe accumulator for SSE text/reasoning deltas.
 *
 * Replaces the raw shared `StringBuilder` that raced between the IO-thread SSE reader
 * (append/clear) and the main-thread 100ms throttle loop (toString). `clear()` + `append()`
 * could be observed mid-operation (flicker, wrong text) and concurrent growth could throw
 * `StringIndexOutOfBoundsException`. All access is serialized through a single [Mutex].
 */
internal class SseTextAggregator {
    private val mutex = Mutex()
    private val text = StringBuilder()
    private val reasoning = StringBuilder()
    private var flushedText = ""
    private var flushedReasoning = ""

    suspend fun appendText(delta: String) = mutex.withLock { text.append(delta) }
    suspend fun appendReasoning(delta: String) = mutex.withLock { reasoning.append(delta) }
    suspend fun setTextSnapshot(full: String) = mutex.withLock { text.clear(); text.append(full) }
    suspend fun setReasoningSnapshot(full: String) = mutex.withLock { reasoning.clear(); reasoning.append(full) }

    suspend fun reset() = mutex.withLock {
        text.clear()
        reasoning.clear()
        flushedText = ""
        flushedReasoning = ""
    }

    /** Returns the current text if it differs from the last flushed value, then marks it flushed. */
    suspend fun takeTextIfChanged(): String? = mutex.withLock {
        val cur = text.toString()
        if (cur != flushedText) {
            flushedText = cur
            cur
        } else {
            null
        }
    }

    suspend fun takeReasoningIfChanged(): String? = mutex.withLock {
        val cur = reasoning.toString()
        if (cur != flushedReasoning) {
            flushedReasoning = cur
            cur
        } else {
            null
        }
    }

    suspend fun isTextEmpty(): Boolean = mutex.withLock { text.isEmpty() }
    suspend fun isReasoningEmpty(): Boolean = mutex.withLock { reasoning.isEmpty() }
    suspend fun isEmpty(): Boolean = mutex.withLock { text.isEmpty() && reasoning.isEmpty() }

    /** Non-consuming peek for status display. */
    suspend fun snapshotTextNonEmpty(): Boolean = mutex.withLock { text.isNotEmpty() }
    suspend fun snapshotReasoningNonEmpty(): Boolean = mutex.withLock { reasoning.isNotEmpty() }
}
