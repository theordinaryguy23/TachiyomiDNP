package eu.kanade.tachiyomi.data.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class AtomicBackupFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun failedWriteRetainsPreviousBackup() {
        val file = folder.newFile("previous.tachibk").apply { writeText("old verified snapshot") }
        val previous = file.readBytes()
        assertThrows(IOException::class.java) {
            AtomicBackupFile.write(file, { stage ->
                stage.writeText("partial")
                throw IOException("simulated disk error")
            }, {})
        }
        assertArrayEquals(previous, file.readBytes())
        assertEquals(listOf(file.name), folder.root.list()!!.toList())
    }

    @Test
    fun validationFailureRetainsPreviousBackup() {
        val file = folder.newFile("previous.tachibk").apply { writeText("old verified snapshot") }
        val previous = file.readBytes()
        assertThrows(IllegalStateException::class.java) {
            AtomicBackupFile.write(file, { it.writeText("bad new backup") }, {
                error("simulated validation failure")
            })
        }
        assertArrayEquals(previous, file.readBytes())
        assertEquals(listOf(file.name), folder.root.list()!!.toList())
    }

    @Test
    fun publishedBackupIsValidatedBeforeReplacement() {
        val file = folder.newFile("previous.tachibk").apply { writeText("old verified snapshot") }
        AtomicBackupFile.write(file, { stage -> stage.writeText("new verified snapshot") }, {
            assertEquals("old verified snapshot", file.readText())
            assertEquals("new verified snapshot", it.readText())
        })
        assertEquals("new verified snapshot", file.readText())
        assertEquals(listOf(file.name), folder.root.list()!!.toList())
    }
}
