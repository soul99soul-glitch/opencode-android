package com.opencode.android.workspace

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SyncJobTrackerTest {

    /**
     * C5 / I1 regression: cancelAll() must interrupt an already-running task, not just the
     * not-yet-started scheduled one. Previously cancelScheduledSync used cancel(false) which
     * leaves a running sync-up blocking the single-thread executor, so the final flush sync-up
     * queued behind it, hit the 5s timeout, and was interrupt()ed mid-write.
     */
    @Test
    fun cancelAllInterruptsRunningTask() {
        val executor = Executors.newSingleThreadScheduledExecutor()
        val tracker = SafBridgeSync.SyncJobTracker(executor)
        val started = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)
        val release = CountDownLatch(1)

        tracker.submitNow {
            started.countDown()
            try {
                release.await(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                interrupted.set(true)
            }
        }
        assertTrue("task should start", started.await(2, TimeUnit.SECONDS))
        // Give the worker a moment to be inside the await.
        Thread.sleep(50)
        tracker.cancelAll()
        // Interrupt delivery isn't instantaneous; allow a brief window.
        Thread.sleep(200)
        assertTrue("running task must be interrupted by cancelAll", interrupted.get())
        executor.shutdownNow()
    }

    @Test
    fun cancelAllCancelsNotYetStartedScheduledTask() {
        val executor = Executors.newSingleThreadScheduledExecutor()
        val tracker = SafBridgeSync.SyncJobTracker(executor)
        val ran = AtomicBoolean(false)
        tracker.schedule({ ran.set(true) }, 5_000L)
        tracker.cancelAll()
        // Scheduled future should be cancelled so it never runs.
        Thread.sleep(100)
        assertFalse("scheduled task must be cancelled, not run", ran.get())
        executor.shutdownNow()
    }
}
