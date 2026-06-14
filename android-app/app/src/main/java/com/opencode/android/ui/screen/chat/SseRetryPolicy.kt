package com.opencode.android.ui.screen.chat

/** Decision for whether and how long to wait before the next SSE reconnect attempt.
 *  Replaces the unconditional `delay(1_000); true` that hammered a dead server forever. */
internal data class SseRetryDecision(val shouldRetry: Boolean, val delayMs: Long)

/**
 * @param attempt zero-based retry index (0 = first retry)
 * @param isLocalBundled when true, retries indefinitely (the runtime is local); otherwise
 *        stops after [REMOTE_MAX_ATTEMPTS] so a dead LAN/remote server doesn't drain the
 *        battery with a reconnect every second for the whole session.
 */
internal fun decideSseRetry(attempt: Int, isLocalBundled: Boolean): SseRetryDecision {
    if (!isLocalBundled && attempt >= REMOTE_MAX_ATTEMPTS) return SseRetryDecision(false, 0L)
    // Exponential backoff: 1s, 2s, 4s, 8s, 16s, 32s, 32s, … capped at 30s.
    val shift = attempt.coerceAtMost(BACKOFF_SHIFT_CAP)
    val raw = BASE_DELAY_MS * (1L shl shift)
    return SseRetryDecision(true, raw.coerceAtMost(MAX_DELAY_MS))
}

private const val REMOTE_MAX_ATTEMPTS = 60
private const val BASE_DELAY_MS = 1_000L
private const val BACKOFF_SHIFT_CAP = 5 // 1<<5 = 32s, then clamped
private const val MAX_DELAY_MS = 30_000L
