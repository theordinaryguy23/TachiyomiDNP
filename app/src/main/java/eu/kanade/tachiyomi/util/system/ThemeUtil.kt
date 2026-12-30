package eu.kanade.tachiyomi.util.system

import android.content.Context
import android.content.res.Resources
import android.graphics.Color
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.preference.PreferenceKeys
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.ui.reader.settings.ReaderBackgroundColor
import uy.kohesive.injekt.injectLazy

object ThemeUtil {
    /** Migration method */
    fun convertNewThemes(context: Context) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val valid = Themes.entries.map { it.name }.toSet()
        val keys = listOf(PreferenceKeys.lightTheme, PreferenceKeys.darkTheme)
        val oldNames = mapOf(
            "SPRING" to Themes.SPRING_AND_DUSK.name,
            "DUSK" to Themes.SPRING_AND_DUSK.name,
            "STRAWBERRY_DAIQUIRI" to Themes.STRAWBERRIES.name,
            "CHOCOLATE_STRAWBERRIES" to Themes.STRAWBERRIES.name,
        )

        prefs.edit {
            for (key in keys) {
                // Do not overwrite the other valid selection during a legacy name migration.
                if (!prefs.contains(key)) continue
                val stored = try {
                    prefs.getString(key, null)
                } catch (_: ClassCastException) {
                    // A corrupt old value is absent, not a reason to clear valid other selections.
                    remove(key)
                    continue
                }
                val normalized = ThemeChoicePolicy.normalize(stored, valid, oldNames)
                if (stored != normalized) putString(key, normalized)
            }
        }
    }

    fun isPitchBlack(context: Context): Boolean {
        val preferences: PreferencesHelper by injectLazy()
        return context.isInNightMode() && preferences.themeDarkAmoled().get()
    }

    fun readerBackgroundColor(theme: Int): Int =
        when (ReaderBackgroundColor.fromPreference(theme)) {
            ReaderBackgroundColor.GRAY -> Color.rgb(32, 33, 37)
            ReaderBackgroundColor.BLACK -> Color.BLACK
            else -> Color.WHITE
        }
}

fun AppCompatActivity.setThemeByPref(preferences: PreferencesHelper) {
    setTheme(getPrefTheme(preferences).styleRes)
}

fun AppCompatActivity.getThemeWithExtras(
    theme: Resources.Theme,
    preferences: PreferencesHelper,
    oldTheme: Resources.Theme?,
): Resources.Theme {
    val useAmoled =
        (isInNightMode() || preferences.nightMode().get() == AppCompatDelegate.MODE_NIGHT_YES) &&
            preferences.themeDarkAmoled().get()
    if (oldTheme != null && useAmoled) {
        val array = oldTheme.obtainStyledAttributes(intArrayOf(R.attr.background))
        val bg = array.getColor(0, 0)
        array.recycle()
        if (bg == Color.BLACK) {
            return oldTheme
        }
    }
    if (useAmoled) {
        theme.applyStyle(R.style.ThemeOverlay_Tachiyomi_Amoled, true)
    }
    return theme
}

fun Context.getPrefTheme(preferences: PreferencesHelper): Themes {
    // Using a try catch in case I start to remove themes
    return try {
        (
            if ((applicationContext.isInNightMode() || preferences.nightMode().get() == AppCompatDelegate.MODE_NIGHT_YES) &&
                preferences.nightMode().get() != AppCompatDelegate.MODE_NIGHT_NO
            ) {
                preferences.darkTheme()
            } else {
                preferences.lightTheme()
            }
        ).get()
    } catch (e: Exception) {
        ThemeUtil.convertNewThemes(preferences.context)
        getPrefTheme(preferences)
    }
}
