package org.shiroka.bot

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

internal object KeepAlive {
    data class RootResult(val ok: Boolean, val detail: String)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ShiroBotKeepAlive").apply { isDaemon = true }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    // WindowManager owns the attached view until removeViewImmediate.
    private var overlayRef: java.lang.ref.WeakReference<View>? = null
    private var overlayView: View?
        get() = overlayRef?.get()
        set(value) {
            overlayRef = value?.let { java.lang.ref.WeakReference(it) }
        }
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayPixelModeCurrent: Boolean? = null

    @Volatile
    var rootGranted: Boolean = false
        private set

    @Volatile
    var lastRootStatus: String = "未检测"
        private set

    fun hasNotificationPermission(context: Context): Boolean {
        val granted = if (Build.VERSION.SDK_INT >= 33) {
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        return granted && (nm?.areNotificationsEnabled() ?: true)
    }

    fun openNotificationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        safeStartActivity(context, intent)
    }

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun requestOverlayPermission(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        safeStartActivity(context, intent)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimizations(context: Context) {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!safeStartActivity(context, direct)) {
            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            safeStartActivity(context, fallback)
        }
    }

    fun openAppInfo(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        safeStartActivity(context, intent)
    }

    private fun safeStartActivity(context: Context, intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private const val WAKE_TIMEOUT_MS = 10 * 60_000L
    private val renewWakeLock = Runnable { acquireWakeLock() }

    @Synchronized
    private fun acquireWakeLock() {
        val lock = wakeLock ?: return
        try {
            val wasHeld = lock.isHeld
            // A non-reference-counted lock resets its timeout on each acquisition.
            lock.acquire(WAKE_TIMEOUT_MS)
            mainHandler.removeCallbacks(renewWakeLock)
            mainHandler.postDelayed(renewWakeLock, WAKE_TIMEOUT_MS / 2)
            if (!wasHeld) Bot.log("已启用 CPU 唤醒锁保活")
        } catch (e: Exception) {
            Bot.log("CPU 唤醒锁获取失败 · ${e.javaClass.simpleName}")
        }
    }

    @Synchronized
    fun syncWakeLock(context: Context, active: Boolean) {
        if (active && Prefs.wakeLockKeepAlive(context)) {
            if (wakeLock == null) {
                val pm = context.applicationContext.getSystemService(PowerManager::class.java) ?: return
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ShiroBot:KeepAlive").apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) acquireWakeLock()
            return
        }
        mainHandler.removeCallbacks(renewWakeLock)
        val lock = wakeLock ?: return
        wakeLock = null
        if (lock.isHeld) {
            try {
                lock.release()
                Bot.log("已释放 CPU 唤醒锁")
            } catch (e: Exception) {
                Bot.log("CPU 唤醒锁释放失败 · ${e.javaClass.simpleName}")
            }
        }
    }

    fun syncOverlay(context: Context, active: Boolean, running: Boolean) {
        val appContext = context.applicationContext
        val want = active && Prefs.overlayKeepAlive(appContext) && canDrawOverlays(appContext)
        val pixelMode = Prefs.overlayPixelMode(appContext)
        mainHandler.post {
            val wm = appContext.getSystemService(WindowManager::class.java) ?: return@post
            if (!want) {
                removeOverlayOnMain(wm)
                return@post
            }
            if (overlayView != null && overlayPixelModeCurrent != pixelMode) {
                removeOverlayOnMain(wm)
            }
            if (overlayView == null) {
                try {
                    if (pixelMode) {
                        attachPixelOverlay(appContext, wm)
                        Bot.log("已启用 1px 隐形悬浮窗保活")
                    } else {
                        attachBadgeOverlay(appContext, wm, running)
                        Bot.log("已启用微缩状态浮标保活")
                    }
                    overlayPixelModeCurrent = pixelMode
                } catch (e: Exception) {
                    overlayView = null
                    overlayParams = null
                    overlayPixelModeCurrent = null
                    Bot.log("悬浮窗挂载失败 · ${e.javaClass.simpleName}")
                }
            } else if (!pixelMode) {
                updateBadgeAppearance(overlayView as? TextView, running)
            }
        }
    }

    private fun removeOverlayOnMain(wm: WindowManager) {
        val view = overlayView ?: return
        try {
            wm.removeViewImmediate(view)
        } catch (_: Exception) {
            try {
                wm.removeView(view)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        overlayParams = null
        overlayPixelModeCurrent = null
    }

    private fun attachPixelOverlay(context: Context, wm: WindowManager) {
        val view = View(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        wm.addView(view, params)
        overlayView = view
        overlayParams = params
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachBadgeOverlay(context: Context, wm: WindowManager, running: Boolean) {
        val density = context.resources.displayMetrics.density
        fun dp(n: Int) = (n * density).roundToInt()

        val badge = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            gravity = Gravity.CENTER
            elevation = dp(4).toFloat()
        }
        updateBadgeAppearance(badge, running)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(140)
        }

        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false
        val touchSlop = dp(6)

        badge.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    params.x = startX + dx
                    params.y = startY + dy
                    try {
                        wm.updateViewLayout(badge, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val open = Intent(context, Main::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        safeStartActivity(context, open)
                    }
                    true
                }
                else -> false
            }
        }

        wm.addView(badge, params)
        overlayView = badge
        overlayParams = params
    }

    private fun updateBadgeAppearance(badge: TextView?, running: Boolean) {
        if (badge == null) return
        val density = badge.resources.displayMetrics.density
        badge.text = if (running) "● ShiroBot" else "● 启动中"
        badge.setTextColor(if (running) 0xFF10B981.toInt() else 0xFFF59E0B.toInt())
        badge.background = GradientDrawable().apply {
            setColor(0xD9161B22.toInt())
            cornerRadius = 16f * density
            setStroke((1f * density).roundToInt().coerceAtLeast(1), 0x44FFFFFF)
        }
    }

    fun requestRootAsync(callback: (RootResult) -> Unit) {
        ioExecutor.execute {
            val result = checkRootSync()
            mainHandler.post { callback(result) }
        }
    }

    fun checkRootSync(): RootResult {
        return try {
            val proc = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val out = StringBuilder()
            val reader = Thread {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        var line = br.readLine()
                        while (line != null && out.length < 512) {
                            if (out.isNotEmpty()) out.append(' ')
                            out.append(line)
                            line = br.readLine()
                        }
                    }
                } catch (_: Exception) {
                }
            }
            reader.start()
            val finished = proc.waitFor(15, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                rootGranted = false
                lastRootStatus = "授权超时"
                return RootResult(false, "Root 授权超时")
            }
            reader.join(500)
            val text = out.toString().trim()
            if (proc.exitValue() == 0 && text.contains("uid=0")) {
                rootGranted = true
                lastRootStatus = "已授权 (uid=0)"
                RootResult(true, "Root 已授权 (uid=0)")
            } else {
                rootGranted = false
                lastRootStatus = "已拒绝或无 Root"
                RootResult(false, if (text.isEmpty()) "未获得 Root 权限" else "Root 拒绝 · ${text.take(60)}")
            }
        } catch (e: Exception) {
            rootGranted = false
            lastRootStatus = "设备未 Root"
            RootResult(false, "未检测到 su (${e.javaClass.simpleName})")
        }
    }

    fun applyRootKeepAliveAsync(context: Context, childPid: Int, quiet: Boolean = false, callback: ((RootResult) -> Unit)? = null) {
        val pkg = context.packageName
        val appPid = android.os.Process.myPid()
        ioExecutor.execute {
            val result = applyRootKeepAliveSync(pkg, appPid, childPid, quiet)
            if (callback != null) {
                mainHandler.post { callback(result) }
            }
        }
    }

    private fun applyRootKeepAliveSync(pkg: String, appPid: Int, childPid: Int, quiet: Boolean): RootResult {
        val cmds = buildString {
            append("echo -1000 > /proc/").append(appPid).append("/oom_score_adj 2>/dev/null; ")
            if (childPid > 0) {
                append("echo -1000 > /proc/").append(childPid).append("/oom_score_adj 2>/dev/null; ")
            }
            append("dumpsys deviceidle whitelist +").append(pkg).append(" >/dev/null 2>&1; ")
            append("cmd appops set ").append(pkg).append(" RUN_IN_BACKGROUND allow >/dev/null 2>&1; ")
            append("cmd appops set ").append(pkg).append(" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; ")
            append("am set-standby-bucket ").append(pkg).append(" active >/dev/null 2>&1; ")
            append("am set-inactive ").append(pkg).append(" false >/dev/null 2>&1; ")
            append("cat /proc/").append(appPid).append("/oom_score_adj 2>/dev/null")
        }
        return try {
            val proc = ProcessBuilder("su", "-c", cmds).redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText().trim() }
            val ok = proc.waitFor(12, TimeUnit.SECONDS) && proc.exitValue() == 0
            if (ok) {
                rootGranted = true
                val adj = out.lineSequence().lastOrNull()?.trim().orEmpty()
                val pids = if (childPid > 0) "App:$appPid, Bot:$childPid" else "App:$appPid"
                val detail = "OOM=${if (adj.isEmpty()) "-1000" else adj} · $pids"
                lastRootStatus = "已保活 ($detail)"
                if (!quiet) Bot.log("Root 保活已应用 · $detail")
                RootResult(true, detail)
            } else {
                proc.destroyForcibly()
                rootGranted = false
                lastRootStatus = "Root 执行失败"
                if (!quiet) Bot.log("Root 保活失败 · 未授权或命令异常")
                RootResult(false, "Root 保活执行失败")
            }
        } catch (e: Exception) {
            rootGranted = false
            lastRootStatus = "设备未 Root"
            if (!quiet) Bot.log("Root 保活不可用 · ${e.javaClass.simpleName}")
            RootResult(false, "未检测到 su")
        }
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format(java.util.Locale.ROOT, "%d小时%02d分%02d秒", hours, mins, secs)
        } else if (mins > 0L) {
            String.format(java.util.Locale.ROOT, "%02d分%02d秒", mins, secs)
        } else {
            String.format(java.util.Locale.ROOT, "%d秒", secs)
        }
    }

    fun directorySizeBytes(file: File): Long {
        if (java.nio.file.Files.isSymbolicLink(file.toPath()) || !file.exists()) return 0L
        if (file.isFile) return file.length()
        val children = file.listFiles() ?: return 0L
        var sum = 0L
        for (child in children) {
            sum += directorySizeBytes(child)
        }
        return sum
    }

    fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }

    fun isOverlayAttached(): Boolean = overlayView != null

    fun isWakeLockHeld(): Boolean = wakeLock?.isHeld == true
}
