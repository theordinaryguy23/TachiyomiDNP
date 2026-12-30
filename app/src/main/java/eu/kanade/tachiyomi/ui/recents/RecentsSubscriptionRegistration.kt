package eu.kanade.tachiyomi.ui.recents

/** Presenter registration is terminal only at destruction, not when a view is recreated. */
internal class RecentsSubscriptionRegistration {
    private var registered = false
    private var destroyed = false

    fun registerOnce(register: () -> Unit) {
        if (registered || destroyed) return
        register()
        registered = true
    }

    fun unregisterOnce(unregister: () -> Unit) {
        if (destroyed) return
        destroyed = true
        if (registered) unregister()
        registered = false
    }
}
