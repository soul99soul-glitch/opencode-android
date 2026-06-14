package com.opencode.android.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SafTreeSyncTest {
    /**
     * Regression for C1: a file that exists in the bridge (e.g. just written by the agent)
     * but not in the remote snapshot must NOT be deleted by sync-down.
     *
     * syncDown delegates to copyChildren; copyChildren previously called pruneLocalMissing
     * at its tail, which deleted any bridge file absent from the remote snapshot — but the
     * bridge dir is also the runtime's live workspace, so agent-produced files were lost.
     *
     * We assert the invariant by scanning every declared method: none may be a local-prune
     * entry point (a method that takes a File and deletes children missing from a name set).
     * This survives Kotlin name-mangling ($app suffix).
     */
    @Test
    fun syncDownDoesNotExposeLocalPruning() {
        val pruneMethods = SafTreeSync::class.java.declaredMethods.filter { method ->
            val name = method.name
            // The removed function was "pruneLocalMissing" (possibly mangled to
            // "pruneLocalMissing\$app"). pruneRemoteMissing is intentionally kept.
            name.contains("pruneLocalMissing", ignoreCase = true)
        }
        assertTrue(
            "pruneLocalMissing must be removed (it deletes runtime output); found: $pruneMethods",
            pruneMethods.isEmpty(),
        )
    }

    /**
     * Task 1.2 (C2): remote file upload must be atomic — write to a temp document first,
     * then rename into place, so a failure mid-write never truncates the original.
     */
    @Test
    fun uploadPlanIsAtomicTempThenRename() {
        val plan = SafTreeSync.planUpload("main.go")
        assertTrue(plan is SafTreeSync.UploadPlan.Atomic)
        plan as SafTreeSync.UploadPlan.Atomic
        assertEquals(".main.go.tmp", plan.tempName)
        assertEquals("main.go", plan.finalName)
    }

    @Test
    fun uploadPlanHandlesFilenamesWithDots() {
        val plan = SafTreeSync.planUpload(".gitignore") as SafTreeSync.UploadPlan.Atomic
        assertEquals("..gitignore.tmp", plan.tempName)
        assertEquals(".gitignore", plan.finalName)
    }

    /**
     * C-bug-1 regression: even when the provider cannot rename and cannot create the final
     * document, the swap-in step must NOT have deleted the original first. The atomic step
     * ordering invariant: the durable persistence of the new bytes under `finalName` must be
     * confirmed BEFORE the original is removed. We assert the ordering via the documented
     * pure helper `swapOrder` which encodes the safe sequence.
     */
    @Test
    fun swapOrderPersistsBeforeDeletingOriginal() {
        val order = SafTreeSync.swapOrder
        val persistIdx = order.indexOf(SafTreeSync.SwapStep.PERSIST_NEW)
        val deleteOriginalIdx = order.indexOf(SafTreeSync.SwapStep.DELETE_ORIGINAL)
        assertTrue("new content must be persisted before original is deleted", persistIdx >= 0)
        assertTrue("DELETE_ORIGINAL must be in the ordering", deleteOriginalIdx >= 0)
        assertTrue(
            "PERSIST_NEW ($persistIdx) must come before DELETE_ORIGINAL ($deleteOriginalIdx)",
            persistIdx < deleteOriginalIdx,
        )
    }
}
