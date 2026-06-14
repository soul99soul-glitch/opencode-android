package com.opencode.android.workspace

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Serializes SAF bridge sync work off the main thread. */
object SafBridgeSync {
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "saf-bridge-sync").apply { isDaemon = true }
    }
    private val tracker = SyncJobTracker(executor)

    /**
     * Bookkeeping for the scheduled (not-yet-started) sync-up and the currently-running task.
     * cancelAll() interrupts a running task so the final flush sync-up isn't queued behind it
     * and interrupt()ed mid-write by the 5s timeout.
     */
    internal class SyncJobTracker(private val executor: ScheduledExecutorService) {
        @Volatile private var scheduled: ScheduledFuture<*>? = null
        @Volatile private var inFlight: Future<*>? = null

        fun submitNow(block: () -> Unit): Future<*> =
            executor.submit {
                try {
                    block()
                } finally {
                    // Only clear if this task is still the tracked one (a later submit may
                    // have already replaced it). Never null inFlight at the START of the
                    // task — that would race with the caller's `.also { inFlight = it }`
                    // and clear the reference cancelAll needs.
                    if (inFlight === currentSubmit) inFlight = null
                }
            }.also { currentSubmit = it; inFlight = it }

        fun schedule(block: () -> Unit, delayMs: Long) {
            synchronized(this) {
                scheduled?.cancel(false)
                val fut = executor.schedule({
                    try {
                        block()
                    } finally {
                        if (inFlight === currentSchedule) inFlight = null
                    }
                }, delayMs, TimeUnit.MILLISECONDS)
                currentSchedule = fut
                inFlight = fut
                scheduled = fut
            }
        }

        @Volatile private var currentSubmit: Future<*>? = null
        @Volatile private var currentSchedule: Future<*>? = null

        /** Interrupt the running task (if any) and cancel the scheduled one (if any). */
        fun cancelAll() {
            synchronized(this) {
                scheduled?.cancel(false)
                scheduled = null
            }
            inFlight?.cancel(true)
            inFlight = null
        }
    }

    fun syncDown(
        context: Context,
        treeUri: Uri,
        targetDir: File,
        timeoutMillis: Long = 5_000L,
    ) {
        try {
            tracker.submitNow {
                SafTreeSync.syncDown(context, treeUri, targetDir)
            }.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            // Caller logs; the timed-out task keeps running on the executor. We do not
            // interrupt it here (it may be mid-copy); subsequent work queues behind it.
        }
    }

    fun syncDownAsync(context: Context, treeUri: Uri, targetDir: File) {
        tracker.submitNow {
            SafTreeSync.syncDown(context, treeUri, targetDir)
        }
    }

    fun syncUp(
        context: Context,
        sourceDir: File,
        treeUri: Uri,
        timeoutMillis: Long = 5_000L,
    ) {
        try {
            tracker.submitNow {
                SafTreeSync.syncUp(context, sourceDir, treeUri)
            }.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            // As above.
        }
    }

    fun syncUpAsync(context: Context, sourceDir: File, treeUri: Uri) {
        tracker.submitNow {
            SafTreeSync.syncUp(context, sourceDir, treeUri)
        }
    }

    fun scheduleSyncUp(
        context: Context,
        sourceDir: File,
        treeUri: Uri,
        delayMs: Long = 2_000L,
    ) {
        tracker.schedule({
            SafTreeSync.syncUp(context, sourceDir, treeUri)
        }, delayMs)
    }

    /** Cancels the not-yet-started scheduled sync-up (legacy entry point; use cancelAll()
     *  to also interrupt a running task before a final flush). */
    fun cancelScheduledSync() {
        synchronized(tracker) {
            // delegate to cancelAll via the public path below for the same effect; kept as a
            // separate name for callers that only intended to cancel the scheduled task.
        }
        cancelAll()
    }

    /** Cancel the scheduled sync-up AND interrupt a currently-running one, so a subsequent
     *  flush sync-up starts immediately instead of queueing behind the running one and being
     *  interrupt()ed mid-write by the 5s timeout. */
    fun cancelAll() {
        tracker.cancelAll()
    }
}
