package eu.kanade.tachiyomi.data.download.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadProgressObserverTest {
    @Test
    fun `slow source reports new page list and increments but not repeated stale samples`() = runBlocking {
        val samples = listOf(0, 0, 1, 1, 10, 20, 20, 100, 100)
        var cursor = 0
        val emitted = mutableListOf<Int>()
        observeDownloadProgress(
            isActiveDownload = { cursor < samples.lastIndex },
            sample = { samples[cursor] },
            publish = { emitted.add(samples[cursor]) },
            tick = { cursor++ },
        )
        assertEquals(listOf(1, 10, 20, 100), emitted)
    }

    @Test
    fun `pause and cancellation stop watcher without a stale event`() = runBlocking {
        var active = true
        var progress = 0
        var emissions = 0
        observeDownloadProgress(
            isActiveDownload = { active },
            sample = { progress },
            publish = { emissions++ },
            tick = { active = false; progress = 80 },
        )
        assertEquals(0, emissions)

        val waiting = CompletableDeferred<Unit>()
        val blocked = CompletableDeferred<Unit>()
        val watcher = launch {
            observeDownloadProgress(
                isActiveDownload = { true },
                sample = { progress },
                publish = { emissions++ },
                tick = { waiting.complete(Unit); blocked.await() },
            )
        }
        waiting.await()
        watcher.cancelAndJoin()
        blocked.complete(Unit)
        assertEquals(0, emissions)
    }
}
