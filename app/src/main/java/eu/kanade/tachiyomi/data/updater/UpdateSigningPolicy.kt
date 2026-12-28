package eu.kanade.tachiyomi.data.updater

/** APK preflight policy. The platform still verifies every installation. */
internal object UpdateSigningPolicy {
    fun accepts(installed: Set<String>, candidate: Set<String>, verifiedLineage: Set<String>): Boolean {
        if (installed.isEmpty() || candidate.isEmpty()) return false
        if (installed == candidate) return true
        // Multiple-signer APKs cannot use single-signer rotation.
        return installed.size == 1 && candidate.size == 1 &&
            verifiedLineage.containsAll(installed) && verifiedLineage.containsAll(candidate)
    }
}
