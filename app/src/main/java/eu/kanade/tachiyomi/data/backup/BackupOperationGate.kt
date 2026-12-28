package eu.kanade.tachiyomi.data.backup

import kotlinx.coroutines.sync.Mutex

/** Prevent creating a full snapshot while an import is still changing the library. */
internal object BackupOperationGate {
    val database = Mutex()
}
