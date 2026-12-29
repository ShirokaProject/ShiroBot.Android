package org.shiroka.bot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (Prefs.bootAutoStart(context)) {
                Bot.log("系统事件触发自动启动 ($action)")
                val serviceIntent = Intent(context, Bot::class.java).setAction(Bot.ACTION_START)
                try {
                    context.startForegroundService(serviceIntent)
                } catch (e: Exception) {
                    Bot.log("自启拉起失败 · ${e.javaClass.simpleName}")
                }
            }
        }
    }
}
