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

        /** Cancel only the not-yet-started scheduled task. Safe for stop paths where an
         *  in-flight task may be a non-atomic syncDown. */
        fun cancelScheduled() {
            synchronized(this) {
                scheduled?.cancel(false)
                scheduled = null
            }
        }
    }

    fun syncDown(
        context: Context,
        treeUri: Uri,
        targetDir: File,
        timeoutMillis: Long = 5_000L,
    ) {
        val fut = tracker.submitNow {
            SafTreeSync.syncDown(context, treeUri, targetDir)
        }
        try {
            fut.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            // Surface the timeout to the caller (start() logs "did not finish within 10s")
            // and evict the runaway task so it doesn't block subsequent queued work on the
            // single-thread executor. cancel(true) interrupts the worker mid-copy; for
            // syncDown that can leave a partially-written bridge file, which the next
            // sync-down pass will overwrite (additive) — preferable to blocking all syncs.
            fut.cancel(true)
            throw e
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
        val fut = tracker.submitNow {
            SafTreeSync.syncUp(context, sourceDir, treeUri)
        }
        try {
            fut.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            // syncUp is atomic (temp + rename), so interrupting mid-write only abandons a
            // .tmp; the original remote is safe. Evict so the next sync isn't blocked.
            fut.cancel(true)
            throw e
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

    /** Cancels the not-yet-started scheduled sync-up only. Does NOT interrupt a running
     *  task — used by clearSafBridgeObserver/stop where an in-flight task may be a syncDown
     *  writing directly into bridge files (non-atomic); interrupting it would truncate. */
    fun cancelScheduledSync() {
        tracker.cancelScheduled()
    }

    /** Cancel the scheduled sync-up AND interrupt a currently-running one, so a subsequent
     *  flush sync-up starts immediately instead of queueing behind the running one and being
     *  interrupt()ed mid-write by the 5s timeout. */
    fun cancelAll() {
        tracker.cancelAll()
    }
}
