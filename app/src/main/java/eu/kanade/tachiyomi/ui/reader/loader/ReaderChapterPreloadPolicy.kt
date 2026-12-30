package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter

/**
 * Speculative work is allowed for an unloaded chapter. A failed fetch is only
 * retried by explicit user action; an already-loaded online chapter can still
 * be checked for a newly finished download, but local/download loaders need no refresh.
 */
internal object ReaderChapterPreloadPolicy {
    fun shouldStart(
        state: ReaderChapter.State,
        hasLoader: Boolean,
        onlineLoader: Boolean,
        explicitRetry: Boolean,
    ): Boolean = when (state) {
        ReaderChapter.State.Wait -> true
        ReaderChapter.State.Loading -> false
        is ReaderChapter.State.Error -> explicitRetry
        is ReaderChapter.State.Loaded -> !hasLoader || onlineLoader
    }
}

/** Emit once when a leading scroll transition is entered; leaving re-arms the target. */
internal class TransitionPreloadLatch<T : Any> {
    private var active: T? = null

    fun update(target: T?): T? {
        if (target === active) return null
        active = target
        return target
    }
}
