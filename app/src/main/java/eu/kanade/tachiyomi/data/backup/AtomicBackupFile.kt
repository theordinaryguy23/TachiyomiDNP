package eu.kanade.tachiyomi.data.backup

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** File-backed backup commit: a failed write, validation or move never truncates the old file. */
internal object AtomicBackupFile {
    fun write(target: File, write: (File) -> Unit, validate: (File) -> Unit) {
        val parent = requireNotNull(target.absoluteFile.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "Could not create backup directory" }
        val stage = File.createTempFile(".backup-", ".partial", parent)
        try {
            write(stage)
            validate(stage)
            RandomAccessFile(stage, "rw").use { it.fd.sync() }
            // Stage and destination are in the same directory. Deliberately do not
            // fall back to truncating a valid destination if atomic move is refused.
            Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            stage.delete()
        }
    }
}
