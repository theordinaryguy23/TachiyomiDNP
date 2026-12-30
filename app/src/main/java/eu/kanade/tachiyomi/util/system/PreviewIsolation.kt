package eu.kanade.tachiyomi.util.system

import android.content.Context
import android.os.Environment
import java.io.File

/** Preview storage uses its own package-scoped directory, never the production shared folder. */
internal object PreviewIsolation {
    fun directory(context: Context, name: String): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, name).apply { mkdirs() }

    fun pictures(context: Context): File =
        context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
            ?: File(context.filesDir, Environment.DIRECTORY_PICTURES).apply { mkdirs() }
}
