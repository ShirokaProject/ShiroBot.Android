package org.shiroka.bot

import android.app.Application
import com.google.android.material.color.DynamicColors

class ShiroBotApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
