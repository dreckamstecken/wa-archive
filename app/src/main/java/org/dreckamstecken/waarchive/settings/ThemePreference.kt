package org.dreckamstecken.waarchive.settings

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/**
 * Dark-mode preference. Dark is the default on first launch
 * (missing preference = dark).
 */
object ThemePreference {

    private const val PREFS_FILE = "wa_archive_prefs"
    private const val KEY_DARK = "dark_mode"

    fun isDark(context: Context): Boolean =
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE).getBoolean(KEY_DARK, true)

    fun setDark(context: Context, dark: Boolean) {
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DARK, dark).apply()
        apply(context)
    }

    /** Applies the stored preference to the global night mode. Call once at startup. */
    fun apply(context: Context) {
        AppCompatDelegate.setDefaultNightMode(
            if (isDark(context)) AppCompatDelegate.MODE_NIGHT_YES
            else AppCompatDelegate.MODE_NIGHT_NO
        )
    }
}