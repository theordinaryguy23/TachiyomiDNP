package eu.kanade.tachiyomi.ui.setting.search

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import eu.kanade.tachiyomi.ui.setting.SettingsAdvancedController
import eu.kanade.tachiyomi.ui.setting.SettingsAppearanceController
import eu.kanade.tachiyomi.ui.setting.SettingsBackupController
import eu.kanade.tachiyomi.ui.setting.SettingsBrowseController
import eu.kanade.tachiyomi.ui.setting.SettingsController
import eu.kanade.tachiyomi.ui.setting.SettingsDownloadController
import eu.kanade.tachiyomi.ui.setting.SettingsGeneralController
import eu.kanade.tachiyomi.ui.setting.SettingsLibraryController
import eu.kanade.tachiyomi.ui.setting.SettingsReaderController
import eu.kanade.tachiyomi.ui.setting.SettingsSecurityController
import eu.kanade.tachiyomi.ui.setting.SettingsTrackingController
import eu.kanade.tachiyomi.util.system.isLTR
import kotlinx.coroutines.cancel
import kotlinx.coroutines.yield
import kotlin.reflect.KClass
import kotlin.reflect.full.createInstance

object SettingsSearchHelper {
    /**
     * All subclasses of `SettingsController` should be listed here, in order to have their preferences searchable.
     */
    private val settingControllersList: List<KClass<out SettingsController>> =
        listOf(
            SettingsAdvancedController::class,
            SettingsBackupController::class,
            SettingsBrowseController::class,
            SettingsDownloadController::class,
            SettingsGeneralController::class,
            SettingsAppearanceController::class,
            SettingsSecurityController::class,
            SettingsLibraryController::class,
            SettingsReaderController::class,
            SettingsTrackingController::class,
        )

    /**
     * Preference screens must be created on Main. Yield between categories so the normal
     * lifecycle/UI dispatcher can process input, and never expose a partially built index.
     */
    @SuppressLint("RestrictedApi")
    suspend fun loadPreferenceSearchResults(context: Context): List<SettingsSearchResult> {
        val preferenceManager = PreferenceManager(context)
        val results = mutableListOf<SettingsSearchResult>()
        settingControllersList.forEach { kClass ->
            yield()
            val ctrl = kClass.createInstance()
            try {
                val screen = ctrl.setupPreferenceScreen(preferenceManager.createPreferenceScreen(context))
                for (i in 0 until screen.preferenceCount) {
                    val rootPref = screen.getPreference(i)
                    if (rootPref.title == null) continue
                    collectSearchResults(results, kClass, context.resources, rootPref, "${screen.title}")
                }
            } finally {
                // Search-only controllers are never attached or navigated to. Their preference
                // observers must not outlive indexing.
                ctrl.viewScope.cancel()
            }
        }
        return results
    }

    /**
     * Index only visible preferences, keeping metadata but not the temporary controller.
     */
    private fun collectSearchResults(
        results: MutableList<SettingsSearchResult>,
        controllerClass: KClass<out SettingsController>,
        resources: Resources?,
        pref: Preference,
        breadcrumbs: String,
    ) {
        if (!pref.isVisible) return
        if (pref is PreferenceGroup) {
            val path = addLocalizedBreadcrumb(breadcrumbs, "${pref.title}", resources)
            for (i in 0 until pref.preferenceCount) {
                collectSearchResults(results, controllerClass, resources, pref.getPreference(i), path)
            }
        } else if (pref.title != null) {
            // A broken optional summary should not make this setting (or the index) unsearchable.
            val summary = try {
                pref.summary?.toString().orEmpty()
            } catch (_: Exception) {
                ""
            }
            results.add(
                SettingsSearchResult(
                    key = pref.key,
                    title = pref.title.toString(),
                    summary = summary,
                    breadcrumb = breadcrumbs,
                    searchController = controllerClass,
                ),
            )
        }
    }

    private fun addLocalizedBreadcrumb(
        path: String,
        node: String,
        resources: Resources?,
    ): String =
        if ((resources ?: Resources.getSystem()).isLTR) {
            // This locale reads left to right.
            "$path > $node"
        } else {
            // This locale reads right to left.
            "$node < $path"
        }

    data class SettingsSearchResult(
        val key: String?,
        val title: String,
        val summary: String,
        val breadcrumb: String,
        val searchController: KClass<out SettingsController>,
    ) {
        fun matches(query: String): Boolean =
            title.contains(query, ignoreCase = true) ||
                summary.contains(query, ignoreCase = true) ||
                breadcrumb.replace(">", "").replace("<", "").contains(query, ignoreCase = true)
    }
}
