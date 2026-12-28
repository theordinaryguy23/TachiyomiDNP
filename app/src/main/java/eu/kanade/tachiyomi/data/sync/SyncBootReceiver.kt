package eu.kanade.tachiyomi.data.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Older app versions scheduled Firestore writes here. Do not reschedule. */
class SyncBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) SyncWorker.cancelPeriodic(context)
    }
}
