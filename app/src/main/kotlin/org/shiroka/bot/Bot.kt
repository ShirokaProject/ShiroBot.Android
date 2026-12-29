package org.shiroka.bot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.system.Os
import android.text.format.DateFormat
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.io.InputStreamReader
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class Bot : Service() {
    companion object {
        const val ACTION_START = "org.shiroka.bot.START"
        const val ACTION_STOP = "org.shiroka.bot.STOP"
        const val ACTION_RESTART = "org.shiroka.bot.RESTART"
        const val ACTION_SYNC_KEEPALIVE = "org.shiroka.bot.SYNC_KEEPALIVE"
        const val READY_MARKER = "ready-10"
        private const val SUPERVISED_RESTART_EXIT_CODE = 75

        private const val CHANNEL_ID = "bot"
        private const val NOTIFY_ID = 1
        private const val MAX_LOG_LINES = 500
        private const val MAX_CRASH_RETRIES = 5

        @Volatile var state: String = "已停止"
        @Volatile var url: String = ""
        @Volatile var child: Process? = null
        @Volatile var childPid: Int = -1
        @Volatile var active: Boolean = false
        @Volatile var stopping: Boolean = false
        @Volatile var startedAt: Long = 0L
        @Volatile var logVersion: Long = 0L

        @Volatile private var restartRequested: Boolean = false
        @Volatile private var consecutiveCrashes: Int = 0
        @Volatile private var runningInstance: Bot? = null

        private val history = ArrayDeque<String>()
        private val mainHandler = Handler(Looper.getMainLooper())
        private val pidPattern = Pattern.compile("pid=(\\d+)")

        @Synchronized
        fun log(text: String) {
            if (history.size >= MAX_LOG_LINES) history.removeFirst()
            val line = "${DateFormat.format("HH:mm:ss", System.currentTimeMillis())}  $text"
            history.addLast(line)
            logVersion++
            Log.i("ShiroBotHost", line)
        }

        @Synchronized
        fun logs(): String = history.joinToString("\n")

        @Synchronized
        fun logCount(): Int = history.size

        @Synchronized
        fun clearLogs() {
            history.clear()
            logVersion++
        }

        fun startService(context: Context) {
            val intent = Intent(context, Bot::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun restartBot(context: Context) {
            if (!active) {
                startService(context)
                return
            }
            restartRequested = true
            log("请求重启本地服务")
            stopBot()
        }

        fun syncKeepAlive(context: Context) {
            val service = runningInstance
            if (service != null && active) {
                service.applyAllKeepAlive(quiet = false)
            } else {
                KeepAlive.syncWakeLock(context, false)
                KeepAlive.syncOverlay(context, false, false)
            }
        }

        @Synchronized
        fun stopBot() {
            if (!active || stopping) return
            log("请求停止")
            stopping = true
            val running = child
            if (running != null) {
                Thread {
                    running.destroy()
                    try {
                        if (!running.waitFor(12, TimeUnit.SECONDS)) {
                            log("等待退出超时，强制停止")
                            running.destroyForcibly()
                        }
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }.start()
            }
        }

        private fun extractPid(process: Process): Int {
            try {
                val field = process.javaClass.getDeclaredField("pid")
                field.isAccessible = true
                val value = field.getInt(process)
                if (value > 0) return value
            } catch (_: Exception) {
            }
            val matcher = pidPattern.matcher(process.toString())
            if (matcher.find()) {
                return matcher.group(1)?.toIntOrNull() ?: -1
            }
            return -1
        }
    }

    private var rootGuardRunning = false
    private val rootGuardTask = object : Runnable {
        override fun run() {
            if (!active || stopping || !Prefs.rootKeepAlive(this@Bot)) {
                rootGuardRunning = false
                return
            }
            KeepAlive.applyRootKeepAliveAsync(this@Bot, childPid, quiet = true)
            mainHandler.postDelayed(this, 60_000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                restartRequested = false
                stopBot()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                restartBot(this)
                return stickyMode()
            }
            ACTION_SYNC_KEEPALIVE -> {
                if (active) applyAllKeepAlive(quiet = false)
                return if (active) stickyMode() else START_NOT_STICKY
            }
        }

        if (active) {
            updateNotification()
            return stickyMode()
        }

        runningInstance = this
        ensureNotificationChannel()
        startForeground(NOTIFY_ID, buildNotification("正在启动本地服务…"))
        stopping = false
        active = true
        startedAt = System.currentTimeMillis()
        state = "正在启动…"
        log(state)

        applyAllKeepAlive(quiet = false)
        Thread({ runBot(startId) }, "ShiroBotRunner").start()
        return stickyMode()
    }

    private fun stickyMode(): Int =
        if (Prefs.autoRestart(this) || Prefs.notifyKeepAlive(this)) START_STICKY else START_NOT_STICKY

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(CHANNEL_ID, "ShiroBot 后台服务", NotificationManager.IMPORTANCE_LOW).apply {
            description = "保持 ShiroBot 本地服务在后台稳定运行"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, Main::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPending = PendingIntent.getService(
            this,
            1,
            Intent(this, Bot::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val restartPending = PendingIntent.getService(
            this,
            2,
            Intent(this, Bot::class.java).setAction(ACTION_RESTART),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("ShiroBot")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(openApp)
            .setOngoing(Prefs.notifyKeepAlive(this))
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "重启", restartPending).build())
            .addAction(Notification.Action.Builder(null, "停止", stopPending).build())

        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    private fun updateNotification() {
        if (!active) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val detail = when {
            stopping -> "正在停止服务…"
            url.isNotEmpty() -> {
                val port = Uri.parse(url).port
                val keepAliveTags = mutableListOf<String>()
                if (Prefs.notifyKeepAlive(this)) keepAliveTags.add("通知")
                if (Prefs.overlayKeepAlive(this) && KeepAlive.canDrawOverlays(this)) keepAliveTags.add("悬浮窗")
                if (Prefs.rootKeepAlive(this) && KeepAlive.rootGranted) keepAliveTags.add("Root")
                val suffix = if (keepAliveTags.isNotEmpty()) " · 保活: ${keepAliveTags.joinToString("/")}" else ""
                "运行中 (端口 $port)$suffix"
            }
            else -> "$state · 点击打开面板"
        }
        nm.notify(NOTIFY_ID, buildNotification(detail))
    }

    internal fun applyAllKeepAlive(quiet: Boolean) {
        updateNotification()
        KeepAlive.syncWakeLock(this, active && !stopping)
        KeepAlive.syncOverlay(this, active && !stopping, url.isNotEmpty())
        if (active && !stopping && Prefs.rootKeepAlive(this)) {
            KeepAlive.applyRootKeepAliveAsync(this, childPid, quiet = quiet) {
                updateNotification()
            }
            if (!rootGuardRunning) {
                rootGuardRunning = true
                mainHandler.removeCallbacks(rootGuardTask)
                mainHandler.postDelayed(rootGuardTask, 60_000L)
            }
        } else {
            rootGuardRunning = false
            mainHandler.removeCallbacks(rootGuardTask)
        }
    }

    private fun resolveDeviceName(): String {
        val candidates = listOf(
            try { Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) } catch (_: Exception) { null },
            try { Settings.Secure.getString(contentResolver, "bluetooth_name") } catch (_: Exception) { null },
            Build.MODEL
        )
        for (raw in candidates) {
            val clean = raw?.trim().orEmpty()
            if (clean.isNotEmpty() && !clean.equals("localhost", ignoreCase = true)) {
                return clean
            }
        }
        return "Android"
    }

    private fun migrateLegacyLayout(base: File, dataDir: File, legacyAppBackup: File) {
        dataDir.mkdirs()
        val legacyApp = File(base, "app")
        if (!legacyApp.isDirectory) return

        val userEntries = setOf("config.toml", "plugins", "adapters", "logs", "cache")
        legacyApp.listFiles()?.forEach { child ->
            if (child.name in userEntries) {
                val dest = File(dataDir, child.name)
                if (!dest.exists()) {
                    if (!child.renameTo(dest)) {
                        child.copyRecursively(dest, overwrite = false)
                        child.deleteRecursively()
                    }
                }
            }
        }

        // Keep legacy multi-file DLLs only under runtime/app fallback if no single-file host exists yet
        val singleHost = File(base, "runtime/shirobot/ShiroBot")
        if (!singleHost.isFile) {
            legacyAppBackup.mkdirs()
            legacyApp.listFiles()?.forEach { child ->
                if (child.name !in userEntries) {
                    val dest = File(legacyAppBackup, child.name)
                    if (!dest.exists()) child.renameTo(dest)
                }
            }
        }
        // Remove leftover host DLLs from legacy /v1/app once migrated
        legacyApp.listFiles()?.forEach { child ->
            if (child.name !in userEntries) child.deleteRecursively()
        }
        if (legacyApp.listFiles()?.isEmpty() == true) legacyApp.delete()
    }

    private fun prepareRuntime(base: File) {
        val lib = File(applicationInfo.nativeLibraryDir)
        val marker = File(base, READY_MARKER)
        val bundledHost = File(base, "runtime/shirobot/ShiroBot")
        val initialized = marker.isFile
        // PackageManager may change nativeLibraryDir on every reinstall.
        if (initialized && marker.readText() == lib.path &&
            (bundledHost.isFile || File(base, "runtime/app/ShiroBot.dll").isFile)) return

        val links = assets.open("runtime.tsv").bufferedReader().useLines { lines ->
            lines.map { line ->
                val (name, path) = line.split('\t', limit = 2)
                val source = File(lib, name)
                if (!source.isFile) throw IOException("安装包缺少运行时文件 $name")
                source to File(base, path)
            }.toList()
        }
        for ((source, target) in links) {
            // Dashboard updates replace the host link with a regular file.
            if (initialized && target == bundledHost && target.isFile &&
                !java.nio.file.Files.isSymbolicLink(target.toPath())) continue
            target.parentFile!!.mkdirs()
            val temp = File(target.parentFile, target.name + ".link-tmp")
            temp.delete()
            // CoreCLR resolves its own real path and expects System.Private.CoreLib.dll beside it.
            if (source.name == "libcoreclr.so") {
                source.copyTo(temp)
                check(temp.setReadOnly()) { "无法保护 CoreCLR 文件" }
            } else {
                Os.symlink(source.path, temp.path)
            }
            Os.rename(temp.path, target.path)
        }
        marker.writeText(lib.path)
    }

    private fun runBot(startId: Int) {
        val base = File(filesDir, "v1")
        val dataDir = File(base, "data")
        val hostDir = File(base, "runtime/shirobot")
        val legacyAppBackup = File(base, "runtime/app")
        val bundleCacheDir = File(base, "runtime/bundle-cache")
        var dns: AndroidDns? = null
        var unexpectedExit = false
        val bootTimestamp = System.currentTimeMillis()
        try {
            prepareRuntime(base)
            migrateLegacyLayout(base, dataDir, legacyAppBackup)
            hostDir.mkdirs()
            bundleCacheDir.mkdirs()

            val fonts = File(base, "fonts.conf")
            FileWriter(fonts).use { w ->
                w.write("<fontconfig><dir>/system/fonts</dir><cachedir>$cacheDir</cachedir></fontconfig>")
            }

            val lib = applicationInfo.nativeLibraryDir
            val root = "$base/runtime"
            val fxrDir = File("$root/host/fxr").listFiles()?.firstOrNull()
                ?: throw IOException("libhostfxr directory not found")
            val fxr = "${fxrDir.path}/libhostfxr.so"

            val singleHost = File(hostDir, "ShiroBot")
            val launchTarget = when {
                singleHost.isFile -> singleHost.path
                File(legacyAppBackup, "ShiroBot.dll").isFile -> File(legacyAppBackup, "ShiroBot.dll").path
                else -> throw IOException("ShiroBot host binary not found")
            }

            val pb = ProcessBuilder(
                "$lib/libmusl.so",
                "--library-path",
                base.toString(),
                "$lib/libstart.so",
                fxr,
                root,
                launchTarget,
                "--no-console",
                "--supervised"
            ).apply {
                directory(dataDir)
                redirectErrorStream(true)
            }

            val env = pb.environment()
            env["DOTNET_ROOT"] = root
            env["DOTNET_BUNDLE_EXTRACT_BASE_DIR"] = bundleCacheDir.path
            env["SHIROBOT_HOME"] = dataDir.path
            env["SHIROBOT_HOST_UPDATE_DIR"] = hostDir.path
            env["SHIROBOT_HOST_LAUNCHER"] = org.json.JSONArray(listOf(
                "$lib/libmusl.so",
                "--library-path",
                base.toString(),
                "$lib/libstart.so",
                fxr,
                root
            )).toString()
            env["FONTCONFIG_FILE"] = fonts.path
            env["FONTCONFIG_PATH"] = base.path
            val release = Build.VERSION.RELEASE
            val kernel = Os.uname().release
            val deviceName = resolveDeviceName()
            env["SHIROBOT_ANDROID_RELEASE"] = release
            env["SHIROBOT_ANDROID_KERNEL"] = kernel
            env["SHIROBOT_DEVICE_NAME"] = deviceName
            log("Android $release · $deviceName (Linux $kernel)")

            dns = AndroidDns()
            env["SHIROBOT_DNS"] = dns.name

            val trust = File("/apex/com.android.conscrypt/cacerts")
            env["SSL_CERT_DIR"] = if (trust.isDirectory) trust.path else "/system/etc/security/cacerts"
            env["HOME"] = base.toString()
            env["TMPDIR"] = cacheDir.toString()
            env["DOTNET_EnableDiagnostics"] = "0"
            env["DOTNET_SYSTEM_GLOBALIZATION_INVARIANT"] = "1"

            val proc: Process
            synchronized(Bot::class.java) {
                if (stopping) {
                    state = "已停止"
                    return
                }
                proc = pb.start()
                child = proc
                childPid = extractPid(proc)
            }

            if (childPid > 0) {
                log("Bot 进程已启动 (PID $childPid)")
            }
            if (Prefs.rootKeepAlive(this)) {
                KeepAlive.applyRootKeepAliveAsync(this, childPid, quiet = false) {
                    updateNotification()
                }
            }

            state = "等待 Dashboard…"
            updateNotification()

            val link = Pattern.compile("http://127[.]0[.]0[.]1:[0-9]+/dashboard/[?]token=[a-zA-Z0-9_-]+")
            val filterKeep = Regex(".*(Avalonia 渲染服务|fontconfig|SkiaSharp|HarfBuzz|Unsupported syscall|收到进程停止信号|宿主 API 服务已启动|Error|Exception|Fail|已连接|上线|离线|插件).*")
            val filterSensitive = Regex("(?i).*(token|密钥|password|secret|://.*@).*")

            try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val m = link.matcher(line)
                        if (m.find()) {
                            url = m.group()
                            state = "运行中"
                            log("Dashboard 就绪")
                            updateNotification()
                            KeepAlive.syncOverlay(this, active && !stopping, true)
                        }
                        if (filterKeep.matches(line) && !filterSensitive.matches(line)) {
                            log(line.take(240))
                        }
                    }
                }
            } catch (error: IOException) {
                if (!stopping) throw error
            }

            val code = proc.waitFor()
            log("进程退出 · $code")
            if (code == SUPERVISED_RESTART_EXIT_CODE && !stopping) {
                restartRequested = true
                log("宿主请求重启，正在重新拉起服务…")
            }
            val cleanStop = (stopping && (code == 0 || code == 143)) || (code == SUPERVISED_RESTART_EXIT_CODE)
            unexpectedExit = !stopping && !restartRequested
            state = if (code == SUPERVISED_RESTART_EXIT_CODE) "正在重启…"
            else if (cleanStop) "已停止"
            else "退出 $code · $state"
        } catch (ex: Exception) {
            unexpectedExit = !stopping && !restartRequested
            state = "启动异常"
            log("${ex.javaClass.simpleName}: ${ex.message?.take(120).orEmpty()}")
        } finally {
            dns?.close()
            val proc = child
            if (proc != null && proc.isAlive) {
                proc.destroyForcibly()
                try {
                    proc.waitFor()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            mainHandler.removeCallbacks(rootGuardTask)
            rootGuardRunning = false
            KeepAlive.syncWakeLock(this, false)
            KeepAlive.syncOverlay(this, false, false)

            val shouldRestartManual: Boolean
            val shouldRestartCrash: Boolean
            synchronized(Bot::class.java) {
                child = null
                childPid = -1
                url = ""
                active = false
                startedAt = 0L
                runningInstance = null
                log(state)

                shouldRestartManual = restartRequested
                restartRequested = false

                if (System.currentTimeMillis() - bootTimestamp > 30_000L) {
                    consecutiveCrashes = 0
                }
                shouldRestartCrash = unexpectedExit && Prefs.autoRestart(this) && consecutiveCrashes < MAX_CRASH_RETRIES
                if (shouldRestartCrash) {
                    consecutiveCrashes++
                }
            }

            stopSelf(startId)

            if (shouldRestartManual) {
                mainHandler.postDelayed({
                    try {
                        startService(applicationContext)
                    } catch (e: Exception) {
                        log("重启服务失败 · ${e.javaClass.simpleName}")
                    }
                }, 600L)
            } else if (shouldRestartCrash) {
                val attempt = consecutiveCrashes
                log("检测到异常退出，3 秒后自动重启 ($attempt/$MAX_CRASH_RETRIES)")
                mainHandler.postDelayed({
                    if (!active && !stopping && Prefs.autoRestart(applicationContext)) {
                        try {
                            startService(applicationContext)
                        } catch (e: Exception) {
                            log("自动重启失败 · ${e.javaClass.simpleName}")
                        }
                    }
                }, 3000L)
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(rootGuardTask)
        rootGuardRunning = false
        stopBot()
        KeepAlive.syncWakeLock(this, false)
        KeepAlive.syncOverlay(this, false, false)
        super.onDestroy()
    }
}
