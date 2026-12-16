package org.dreckamstecken.waarchive

import android.app.Application
import org.dreckamstecken.waarchive.settings.ThemePreference
import org.dreckamstecken.waarchive.util.Logger

/** Applies the stored dark-mode preference before any UI is created. */
class WaArchiveApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Logger.init(this)
        ThemePreference.apply(this)
    }
}