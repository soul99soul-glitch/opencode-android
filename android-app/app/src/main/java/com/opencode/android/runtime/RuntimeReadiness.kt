package com.opencode.android.runtime

/**
 * Shared readiness decision: the runtime is "ready" only when both /global/health returns 200
 * AND an authenticated providers probe returns 2xx. /global/health returns 200 even when DNS or
 * config is broken, so a health-200-alone check adopted a misconfigured runtime whose failure
 * surfaced only on the first message. Requiring the providers probe distinguishes "process
 * alive" from "actually usable".
 */
internal object RuntimeReadiness {
    fun isRuntimeReady(healthCode: Int, providersCode: Int?): Boolean =
        healthCode == 200 && providersCode != null && providersCode in 200..299
}
