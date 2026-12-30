package eu.kanade.tachiyomi.ui.library

/** View-thread ownership: one running history query and at most one pending invalidation. */
internal class LibraryResumeRefreshGate {
    private var generation = 0L
    private var active: Long? = null
    private var pending = false

    fun request(): Long? {
        if (active != null) {
            pending = true
            return null
        }
        return (++generation).also { active = it }
    }

    fun isCurrent(ticket: Long): Boolean = ticket == active

    /** True means work became dirty during this lookup: run a single follow-up. */
    fun complete(ticket: Long): Boolean {
        if (!isCurrent(ticket)) return false
        if (pending) {
            pending = false
            return true
        }
        active = null
        return false
    }

    fun cancel() {
        active = null
        pending = false
    }
}
