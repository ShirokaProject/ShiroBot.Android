package org.shiroka.bot

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate

class ShiroBotApp : Application() {
    override fun onCreate() {
        super.onCreate()
        applySavedNightMode(this)
    }

    companion object {
        fun applySavedNightMode(app: Application) {
            val mode = when (Prefs.themeMode(app)) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }
}
