package eu.kanade.tachiyomi.data.download

/**
 * Serializes adoption of the process-wide Rx download subscription and worker cleanup.
 * A replaced Worker must not stop work that its successor has already adopted.
 */
internal class DownloadWorkerOwnership {
    private var current: Any? = null

    @Synchronized
    fun <T : Any> claim(token: Any, canClaim: () -> Boolean, action: () -> T): T? {
        if (!canClaim()) return null
        current = token
        return action()
    }

    @Synchronized
    fun <T : Any> ifCurrent(token: Any, action: () -> T): T? =
        if (current === token) action() else null

    @Synchronized
    fun release(token: Any, cleanup: () -> Unit) {
        if (current !== token) return
        try {
            cleanup()
        } finally {
            current = null
        }
    }
}
