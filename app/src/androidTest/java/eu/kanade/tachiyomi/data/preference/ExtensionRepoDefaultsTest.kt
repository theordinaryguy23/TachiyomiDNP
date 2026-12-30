package eu.kanade.tachiyomi.data.preference

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionRepoDefaultsTest {
    @Test
    fun unsetAndExplicitlySavedRepositoriesAreNotRewritten() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "extension_repo_defaults_test"
        val isolatedContext = object : ContextWrapper(application) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                application.getSharedPreferences("extension_repo_defaults_test", mode)
        }
        val store = application.getSharedPreferences(name, Context.MODE_PRIVATE)
        store.edit().clear().commit()
        try {
            val fresh = PreferencesHelper(isolatedContext)
            assertTrue(fresh.extensionRepos().get().isEmpty())
            assertFalse(store.contains("extension_repos"))

            // Simulate an explicit existing choice, including the formerly default repo.
            val saved = setOf("https://example.invalid/repo", "https://raw.githubusercontent.com/keiyoushi/extensions/repo")
            store.edit().putStringSet("extension_repos", saved).commit()
            assertEquals(saved, PreferencesHelper(isolatedContext).extensionRepos().get())
            assertEquals(saved, store.getStringSet("extension_repos", emptySet()))

            store.edit().putStringSet("extension_repos", emptySet()).commit()
            assertTrue(PreferencesHelper(isolatedContext).extensionRepos().get().isEmpty())
            assertTrue(store.contains("extension_repos"))
        } finally {
            application.deleteSharedPreferences(name)
        }
    }
}
