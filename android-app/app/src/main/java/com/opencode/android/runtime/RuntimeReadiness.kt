package com.opencode.android.runtime

/**
 * Shared readiness decision. /global/health returns 200 even when DNS/config is broken, so
 * health-200 alone is not a real readiness signal. We also probe an authenticated providers
 * endpoint, but treat "inconclusive" results as "trust health" so that:
 *  - older runtimes without /config/providers (404/405) still adopt,
 *  - an unauthenticated probe (null auth → 401) still adopts when health is up,
 *  - a transient connection failure on the providers probe (null) still adopts.
 *
 * Only a definitive providers-side error (5xx) blocks adoption.
 */
internal object RuntimeReadiness {
    fun isRuntimeReady(healthCode: Int, providersCode: Int?): Boolean {
        if (healthCode != 200) return false
        // providersCode: 2xx → ready. 404/405/401/403/null → inconclusive (old runtime /
        // unconfigured auth / transient), trust health. 5xx → genuinely broken, not ready.
        if (providersCode == null) return true
        if (providersCode in 200..299) return true
        if (providersCode in 400..499) return true // route missing or auth-config gap; health is authoritative
        return false // 5xx or other → real failure
    }
}
