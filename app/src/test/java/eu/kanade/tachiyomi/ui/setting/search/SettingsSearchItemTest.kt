package eu.kanade.tachiyomi.ui.setting.search

import eu.kanade.tachiyomi.ui.setting.SettingsBackupController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchItemTest {
    private val item = SettingsSearchHelper.SettingsSearchResult(
        key = "backup_directory",
        title = "Backup directory",
        summary = "Keep your files here",
        breadcrumb = "Backup and restore > Automatic",
        searchController = SettingsBackupController::class,
    )

    @Test
    fun `different result identities are not equal`() {
        val first = SettingsSearchItem(item, "backup")
        val second = SettingsSearchItem(item.copy(key = "backup_interval"), "backup")
        assertNotEquals(first, second)
        assertEquals(first, SettingsSearchItem(item, "backup"))
        assertEquals(first.hashCode(), SettingsSearchItem(item, "backup").hashCode())
    }

    @Test
    fun `highlight changes trigger row rebind`() {
        assertNotEquals(SettingsSearchItem(item, "backup"), SettingsSearchItem(item, "directory"))
    }

    @Test
    fun `matches title summary or breadcrumb case insensitively`() {
        assertTrue(item.matches("DIRECTORY"))
        assertTrue(item.matches("files here"))
        assertTrue(item.matches("Automatic"))
        assertFalse(item.matches("not present"))
    }
}
