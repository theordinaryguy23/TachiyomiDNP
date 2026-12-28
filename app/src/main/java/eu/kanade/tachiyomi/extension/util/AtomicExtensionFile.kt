package eu.kanade.tachiyomi.extension.util

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Stage beside the installed APK, verify, then atomically replace it. Never delete the old file first. */
internal object AtomicExtensionFile {
    fun replace(
        source: File,
        target: File,
        verify: (File) -> Boolean,
        commit: (File, File) -> Unit = { staged, destination ->
            Files.move(
                staged.toPath(),
                destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        },
    ): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        var staged: File? = null
        return try {
            val candidate = File.createTempFile(".extension-", ".apk", parent)
            staged = candidate
            // Android's dynamic code loading requires a read-only file before it is loaded.
            candidate.outputStream().use { output ->
                source.inputStream().use { it.copyTo(output) }
                output.fd.sync()
            }
            if (candidate.length() != source.length() || !verify(candidate) || !candidate.setReadOnly()) {
                false
            } else {
                commit(candidate, target)
                true
            }
        } catch (_: Exception) {
            // In particular, if ATOMIC_MOVE isn't supported, fail closed instead of deleting
            // the only valid extension. The previous install remains the source of truth.
            false
        } finally {
            staged?.delete()
        }
    }
}
