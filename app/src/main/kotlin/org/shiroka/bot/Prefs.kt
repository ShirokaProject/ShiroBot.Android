package org.shiroka.bot

import android.content.Context
import android.content.SharedPreferences

internal object Prefs {
    private const val FILE = "shirobot_settings"
    private const val KEY_NOTIFY_KEEPALIVE = "notify_keepalive"
    private const val KEY_OVERLAY_KEEPALIVE = "overlay_keepalive"
    private const val KEY_OVERLAY_PIXEL_MODE = "overlay_pixel_mode"
    private const val KEY_ROOT_KEEPALIVE = "root_keepalive"
    private const val KEY_WAKELOCK = "wakelock_keepalive"
    private const val KEY_AUTO_RESTART = "auto_restart"
    private const val KEY_BOOT_AUTOSTART = "boot_autostart"
    private const val KEY_LAUNCH_AUTOSTART = "launch_autostart"
    private const val KEY_LOG_AUTO_SCROLL = "log_auto_scroll"
    private const val KEY_THEME_COLOR = "theme_color"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_OLED_GUARD = "oled_burnin_guard"

    private fun sp(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun notifyKeepAlive(context: Context): Boolean =
        sp(context).getBoolean(KEY_NOTIFY_KEEPALIVE, true)

    fun setNotifyKeepAlive(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_NOTIFY_KEEPALIVE, value).apply()
    }

    fun overlayKeepAlive(context: Context): Boolean =
        sp(context).getBoolean(KEY_OVERLAY_KEEPALIVE, false)

    fun setOverlayKeepAlive(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_OVERLAY_KEEPALIVE, value).apply()
    }

    fun overlayPixelMode(context: Context): Boolean =
        sp(context).getBoolean(KEY_OVERLAY_PIXEL_MODE, false)

    fun setOverlayPixelMode(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_OVERLAY_PIXEL_MODE, value).apply()
    }

    fun rootKeepAlive(context: Context): Boolean =
        sp(context).getBoolean(KEY_ROOT_KEEPALIVE, false)

    fun setRootKeepAlive(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_ROOT_KEEPALIVE, value).apply()
    }

    fun wakeLockKeepAlive(context: Context): Boolean =
        sp(context).getBoolean(KEY_WAKELOCK, true)

    fun setWakeLockKeepAlive(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_WAKELOCK, value).apply()
    }

    fun autoRestart(context: Context): Boolean =
        sp(context).getBoolean(KEY_AUTO_RESTART, true)

    fun setAutoRestart(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_AUTO_RESTART, value).apply()
    }

    fun bootAutoStart(context: Context): Boolean =
        sp(context).getBoolean(KEY_BOOT_AUTOSTART, false)

    fun setBootAutoStart(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_BOOT_AUTOSTART, value).apply()
    }

    fun launchAutoStart(context: Context): Boolean =
        sp(context).getBoolean(KEY_LAUNCH_AUTOSTART, false)

    fun setLaunchAutoStart(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_LAUNCH_AUTOSTART, value).apply()
    }

    fun logAutoScroll(context: Context): Boolean =
        sp(context).getBoolean(KEY_LOG_AUTO_SCROLL, true)

    fun setLogAutoScroll(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_LOG_AUTO_SCROLL, value).apply()
    }

    fun themeColor(context: Context): String =
        sp(context).getString(KEY_THEME_COLOR, "paper") ?: "paper"

    fun setThemeColor(context: Context, value: String) {
        val norm = if (value == "chrome") "chrome" else "paper"
        sp(context).edit().putString(KEY_THEME_COLOR, norm).apply()
    }

    fun themeMode(context: Context): String =
        sp(context).getString(KEY_THEME_MODE, "auto") ?: "auto"

    fun setThemeMode(context: Context, value: String) {
        val norm = when (value) {
            "light", "dark" -> value
            else -> "auto"
        }
        sp(context).edit().putString(KEY_THEME_MODE, norm).apply()
    }

    fun oledBurnInGuard(context: Context): Boolean =
        sp(context).getBoolean(KEY_OLED_GUARD, true)

    fun setOledBurnInGuard(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(KEY_OLED_GUARD, value).apply()
    }
}
