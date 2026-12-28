package eu.kanade.tachiyomi.extension.util

/** Synchronizes ownership across the collector, PackageInstaller callbacks and cancellation. */
internal class InstallOperationState {
    @Volatile var downloadId: Long = -1L
        private set
    @Volatile var sessionId: Int? = null
        private set
    private var closed = false
    private var terminal = false
    private var confirmationClaimed = false

    @Synchronized
    fun assignDownload(id: Long) {
        check(!closed && downloadId == -1L && id >= 0)
        downloadId = id
    }

    @Synchronized
    fun isActive(id: Long): Boolean = !closed && !terminal && id >= 0 && downloadId == id

    @Synchronized
    fun registerSession(id: Long, session: Int): Boolean {
        if (!isActive(id) || session < 0 || (sessionId != null && sessionId != session)) return false
        sessionId = session
        return true
    }

    @Synchronized
    fun matchesSession(id: Long, session: Int): Boolean = isActive(id) && sessionId == session

    @Synchronized
    fun claimConfirmation(id: Long, session: Int): Boolean {
        if (!matchesSession(id, session) || confirmationClaimed) return false
        confirmationClaimed = true
        return true
    }

    @Synchronized
    fun acceptTerminal(id: Long): Boolean {
        if (!isActive(id)) return false
        terminal = true
        return true
    }

    @Synchronized
    fun close(): Int? {
        if (closed) return null
        closed = true
        return sessionId
    }
}
