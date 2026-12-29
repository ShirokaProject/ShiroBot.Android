package org.shiroka.bot

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.divider.MaterialDivider
import org.shiroka.bot.databinding.ActivityMainBinding
import java.io.File
import kotlin.math.roundToInt

class Main : AppCompatActivity() {
    private enum class Tab { HOME, LOGS, SETTINGS }

    private companion object {
        const val REQ_POST_NOTIFICATIONS = 1001
        const val REQ_FILE_CHOOSER = 1002
        const val REQ_FM_UPLOAD = 1003
        const val REQ_FM_EXPORT = 1004
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var fileManager: FileManagerController

    private val handler = Handler(Looper.getMainLooper())
    private var currentTab = Tab.HOME
    private var fileManagerOpen = false
    private var shownUrl = ""
    private var lastStateKey = ""
    private var lastRenderedLogVersion = -1L
    private var logUserPausedScroll = false
    private var pendingOverlayEnable = false
    private var bindingSettings = false
    private var storageText = "计算中…"
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    private fun dp(n: Int): Int = (resources.displayMetrics.density * n).roundToInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun copyToClipboard(labelText: String, content: String, okMsg: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(labelText, content))
        toast(okMsg)
    }

    private val refreshTask = object : Runnable {
        override fun run() {
            val active = Bot.active
            val stopping = active && Bot.stopping
            val nextUrl = Bot.url
            val stateText = if (stopping) "正在停止" else Bot.state
            val stateKey = "$stateText|$active|$nextUrl|${KeepAlive.rootGranted}|${KeepAlive.isOverlayAttached()}"

            if (lastStateKey != stateKey) {
                lastStateKey = stateKey
                updatePowerButtons(active, stopping, nextUrl, stateText)

                if (shownUrl != nextUrl) {
                    shownUrl = nextUrl
                    binding.landingView.visibility = if (nextUrl.isEmpty()) View.VISIBLE else View.GONE
                    binding.webView.visibility = if (nextUrl.isEmpty()) View.GONE else View.VISIBLE
                    binding.webView.loadUrl(if (nextUrl.isEmpty()) "about:blank" else nextUrl)
                }

                updateKeepAliveSummaryViews()
            }

            if (currentTab == Tab.LOGS && !fileManagerOpen) {
                syncLogView(forceScroll = false)
            } else if (currentTab == Tab.SETTINGS && !fileManagerOpen) {
                updateRuntimeInfoText()
            }

            handler.postDelayed(this, 450L)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Apply system bar + IME insets cleanly on root and consume them so WebView never double-pads safe-area-inset-top
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        setupWebView()
        setupLanding()
        setupLogView()
        setupSettingsView()
        setupFileManager()
        setupBottomNav()

        switchTab(Tab.HOME)
        refreshSettingsUi()
        refreshStorageAsync()
        handler.post(refreshTask)

        if (Prefs.launchAutoStart(this) && !Bot.active) {
            startBotWithPermissionCheck()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        binding.webView.apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.userAgentString = "${settings.userAgentString} ShiroBotAndroid/1"
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                    return req.url.host != "127.0.0.1"
                }

                override fun onPageCommitVisible(view: WebView, url: String?) {
                    super.onPageCommitVisible(view, url)
                    if (url != null && url.startsWith("http://127.0.0.1")) {
                        view.evaluateJavascript(MobileCss.injectScript(), null)
                    }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    if (url != null && url.startsWith("http://127.0.0.1")) {
                        view.evaluateJavascript(MobileCss.injectScript(), null)
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView,
                    filePathCallback: ValueCallback<Array<Uri>>,
                    fileChooserParams: FileChooserParams
                ): Boolean {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = filePathCallback
                    return try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(fileChooserParams.createIntent(), REQ_FILE_CHOOSER)
                        true
                    } catch (_: Exception) {
                        fileChooserCallback = null
                        false
                    }
                }
            }
        }
    }

    private fun setupLanding() {
        binding.btnLandingPower.setOnClickListener { toggleBotPower() }
        binding.chipKeepAliveSummary.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_settings
        }
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> switchTab(Tab.HOME)
                R.id.nav_logs -> switchTab(Tab.LOGS)
                R.id.nav_settings -> switchTab(Tab.SETTINGS)
                else -> return@setOnItemSelectedListener false
            }
            true
        }
    }

    private fun setupLogView() {
        val logs = binding.logsInclude
        logs.btnLogPower.setOnClickListener { toggleBotPower() }

        logs.chipAutoScroll.isChecked = Prefs.logAutoScroll(this)
        logs.chipAutoScroll.setOnCheckedChangeListener { _, checked ->
            Prefs.setLogAutoScroll(this, checked)
            logUserPausedScroll = false
            if (checked) scrollLogToBottom()
        }
        logs.chipToBottom.setOnClickListener {
            logUserPausedScroll = false
            scrollLogToBottom()
        }
        logs.chipCopyLogs.setOnClickListener {
            val text = Bot.logs()
            if (text.isEmpty()) toast("暂无日志可复制")
            else copyToClipboard("ShiroBot Logs", text, "已复制 ${Bot.logCount()} 条日志")
        }
        logs.chipClearLogs.setOnClickListener {
            Bot.clearLogs()
            syncLogView(forceScroll = false)
            toast("日志已清空")
        }
        logs.chipCheckMarket.setOnClickListener { runMarketCheck(logs.chipCheckMarket) }

        logs.logScrollView.setOnScrollChangeListener { v, _, scrollY, _, _ ->
            val child = (v as ScrollView).getChildAt(0) ?: return@setOnScrollChangeListener
            val maxScroll = (child.bottom + v.paddingBottom - v.height).coerceAtLeast(0)
            logUserPausedScroll = maxScroll - scrollY > dp(24)
        }

        logs.logTextView.movementMethod = null
        logs.logTextView.setOnLongClickListener {
            val content = Bot.logs()
            if (content.isNotEmpty()) {
                copyToClipboard("ShiroBot Logs", content, "已复制全部 ${Bot.logCount()} 条日志")
            }
            true
        }
    }

    private fun setupSettingsView() {
        val s = binding.settingsInclude
        s.btnSettingsPower.setOnClickListener { toggleBotPower() }
        s.rowNotify.setOnClickListener { KeepAlive.openNotificationSettings(this) }

        s.swNotify.setOnCheckedChangeListener { _, checked ->
            if (bindingSettings) return@setOnCheckedChangeListener
            Prefs.setNotifyKeepAlive(this, checked)
            if (checked && !KeepAlive.hasNotificationPermission(this)) {
                requestNotificationPermissionOrSettings()
            }
            Bot.syncKeepAlive(this)
            refreshSettingsUi()
        }

        s.swOverlay.setOnCheckedChangeListener { _, checked ->
            if (bindingSettings) return@setOnCheckedChangeListener
            if (checked && !KeepAlive.canDrawOverlays(this)) {
                pendingOverlayEnable = true
                bindingSettings = true
                s.swOverlay.isChecked = false
                bindingSettings = false
                toast("请授予「显示在其他应用上层」权限")
                KeepAlive.requestOverlayPermission(this)
            } else {
                pendingOverlayEnable = false
                Prefs.setOverlayKeepAlive(this, checked)
                Bot.syncKeepAlive(this)
                refreshSettingsUi()
            }
        }

        s.swOverlayPixel.setOnCheckedChangeListener { _, checked ->
            if (bindingSettings) return@setOnCheckedChangeListener
            Prefs.setOverlayPixelMode(this, checked)
            Bot.syncKeepAlive(this)
            refreshSettingsUi()
        }

        s.swRoot.setOnCheckedChangeListener { _, checked ->
            if (bindingSettings) return@setOnCheckedChangeListener
            if (checked) {
                s.tvRootDesc.text = "正在请求 Root 授权…"
                KeepAlive.requestRootAsync { res ->
                    if (isDestroyed) return@requestRootAsync
                    if (res.ok) {
                        Prefs.setRootKeepAlive(this, true)
                        Bot.log("Root 授权成功，启用 Root 保活")
                        if (Bot.active) {
                            Bot.syncKeepAlive(this)
                        } else {
                            KeepAlive.applyRootKeepAliveAsync(this, -1, quiet = false) {
                                if (!isDestroyed) refreshSettingsUi()
                            }
                        }
                        toast("Root 保活已启用")
                    } else {
                        Prefs.setRootKeepAlive(this, false)
                        bindingSettings = true
                        s.swRoot.isChecked = false
                        bindingSettings = false
                        toast(res.detail)
                    }
                    refreshSettingsUi()
                }
            } else {
                Prefs.setRootKeepAlive(this, false)
                Bot.syncKeepAlive(this)
                refreshSettingsUi()
            }
        }

        s.btnRootTest.setOnClickListener {
            s.btnRootTest.isEnabled = false
            s.btnRootTest.text = "执行中…"
            KeepAlive.applyRootKeepAliveAsync(this, Bot.childPid, quiet = false) { res ->
                if (isDestroyed) return@applyRootKeepAliveAsync
                s.btnRootTest.isEnabled = true
                s.btnRootTest.text = "检测 / 立即应用 Root 保活"
                toast(if (res.ok) "Root 保活成功 · ${res.detail}" else res.detail)
                refreshSettingsUi()
            }
        }

        s.swWakeLock.setOnCheckedChangeListener { _, checked ->
            if (bindingSettings) return@setOnCheckedChangeListener
            Prefs.setWakeLockKeepAlive(this, checked)
            Bot.syncKeepAlive(this)
            refreshSettingsUi()
        }

        s.btnBattery.setOnClickListener { KeepAlive.requestIgnoreBatteryOptimizations(this) }

        s.swAutoRestart.setOnCheckedChangeListener { _, checked ->
            if (bindingSettings) return@setOnCheckedChangeListener
            Prefs.setAutoRestart(this, checked)
            refreshSettingsUi()
        }

        s.swBootStart.setOnCheckedChangeListener { _, checked ->
            if (bindingSettings) return@setOnCheckedChangeListener
            Prefs.setBootAutoStart(this, checked)
            refreshSettingsUi()
        }

        s.swLaunchStart.setOnCheckedChangeListener { _, checked ->
            if (bindingSettings) return@setOnCheckedChangeListener
            Prefs.setLaunchAutoStart(this, checked)
            refreshSettingsUi()
        }

        populateCommonTools(s.toolsCardContent)
    }

    private fun populateCommonTools(container: LinearLayout) {
        container.removeAllViews()
        data class ToolItem(val title: String, val desc: String, val btnText: String, val danger: Boolean = false, val action: (MaterialButton) -> Unit)

        val tools = listOf(
            ToolItem("文件管理", "浏览、在线编辑、上传、导出与删除配置、插件和日志", "打开") { openFileManager() },
            ToolItem("重启本地服务", "安全停止当前 CoreCLR 进程并重新启动", "重启") {
                Bot.restartBot(this)
                toast("正在重启服务…")
            },
            ToolItem("刷新管理面板", "重新加载本地 Dashboard 页面并切换回面板", "刷新") {
                if (Bot.url.isEmpty()) toast("服务尚未就绪")
                else {
                    binding.webView.loadUrl(Bot.url)
                    binding.bottomNav.selectedItemId = R.id.nav_home
                }
            },
            ToolItem("复制面板地址", "复制含本地访问令牌的 Dashboard 地址到剪贴板", "复制") {
                if (Bot.url.isEmpty()) toast("服务尚未启动")
                else copyToClipboard("ShiroBot Dashboard", Bot.url, "已复制面板地址（注意勿泄露令牌）")
            },
            ToolItem("外部浏览器打开面板", "使用系统默认浏览器访问本地 Dashboard", "打开") {
                if (Bot.url.isEmpty()) toast("服务尚未启动")
                else try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Bot.url)))
                } catch (_: Exception) {
                    toast("无法打开外部浏览器")
                }
            },
            ToolItem("检测并刷新插件市场", "通过本地宿主接口验证并刷新在线插件列表", "检测") { btn ->
                runMarketCheck(btn)
            },
            ToolItem("清理 WebView 缓存", "仅清理页面缓存，不会删除 Bot 配置与插件数据", "清理") {
                binding.webView.clearCache(true)
                toast("WebView 缓存已清理")
            },
            ToolItem("系统应用详情", "前往系统页面配置厂商自启动、后台锁定与通知渠道", "打开") {
                KeepAlive.openAppInfo(this)
            },
            ToolItem("重新解压运行时", "修复运行时损坏（保留用户目录，下次启动时重新释放）", "重置", danger = true) {
                confirmResetRuntime()
            }
        )

        tools.forEachIndexed { idx, item ->
            if (idx > 0) {
                container.addView(MaterialDivider(this).apply {
                    dividerInsetStart = dp(16)
                    dividerInsetEnd = dp(16)
                })
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(14), dp(12))
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = item.title
                textSize = 15.5f
                setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
            })
            col.addView(TextView(this).apply {
                text = item.desc
                textSize = 12f
                setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
                setPadding(0, dp(2), dp(10), 0)
            })
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val tonalCtx = ContextThemeWrapper(this, com.google.android.material.R.style.Widget_Material3_Button_TonalButton)
            val btn = MaterialButton(tonalCtx, null, 0).apply {
                text = item.btnText
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(14), 0, dp(14), 0)
                if (item.danger) {
                    val errBg = MaterialColors.getColor(this, com.google.android.material.R.attr.colorErrorContainer)
                    val errFg = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnErrorContainer)
                    backgroundTintList = ColorStateList.valueOf(errBg)
                    setTextColor(errFg)
                } else {
                    val bg = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondaryContainer)
                    val fg = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSecondaryContainer)
                    backgroundTintList = ColorStateList.valueOf(bg)
                    setTextColor(fg)
                }
                setOnClickListener { item.action(this) }
            }
            row.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
            container.addView(row)
        }
    }

    private fun setupFileManager() {
        fileManager = FileManagerController(
            activity = this,
            binding = binding.fileManagerInclude,
            onClose = { closeFileManager() },
            onRequestUpload = { launchFileManagerUpload() },
            onRequestExport = { name, mime -> launchFileManagerExport(name, mime) }
        )
    }

    private fun toggleBotPower() {
        if (Bot.active) Bot.stopBot() else startBotWithPermissionCheck()
    }

    private fun updatePowerButtons(active: Boolean, stopping: Boolean, nextUrl: String, stateText: String) {
        val badge = binding.bottomNav.getOrCreateBadge(R.id.nav_home)
        badge.isVisible = active
        badge.clearNumber()
        badge.backgroundColor = ContextCompat.getColor(
            this,
            if (active && nextUrl.isNotEmpty() && !stopping) R.color.status_running else R.color.status_busy
        )

        binding.landingDetail.text = when {
            stateText.startsWith("退出") || stateText.contains("异常") -> "$stateText · 切换底部「日志」查看详情"
            active -> stateText
            else -> "启动本地服务，打开管理面板"
        }

        val errBg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorErrorContainer)
        val errFg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnErrorContainer)
        val priBg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorPrimary)
        val priFg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnPrimary)
        val tonalBg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSecondaryContainer)
        val tonalFg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSecondaryContainer)

        binding.btnLandingPower.apply {
            text = when {
                stopping -> "正在停止…"
                active -> "停止服务"
                else -> "启动本地服务"
            }
            setIconResource(if (active) R.drawable.ic_stop_24 else R.drawable.ic_play_24)
            backgroundTintList = ColorStateList.valueOf(if (active) errBg else priBg)
            val fg = if (active) errFg else priFg
            setTextColor(fg)
            iconTint = ColorStateList.valueOf(fg)
            isEnabled = !stopping
        }

        listOf(binding.logsInclude.btnLogPower, binding.settingsInclude.btnSettingsPower).forEach { btn ->
            btn.text = when {
                stopping -> "停止中"
                active -> "停止"
                else -> "启动"
            }
            btn.setIconResource(if (active) R.drawable.ic_stop_24 else R.drawable.ic_play_24)
            val bg = if (active) errBg else tonalBg
            val fg = if (active) errFg else tonalFg
            btn.backgroundTintList = ColorStateList.valueOf(bg)
            btn.setTextColor(fg)
            btn.iconTint = ColorStateList.valueOf(fg)
            btn.isEnabled = !stopping
        }
    }

    private fun switchTab(tab: Tab) {
        currentTab = tab
        if (fileManagerOpen) {
            fileManagerOpen = false
            binding.fileManagerInclude.fileManagerRoot.visibility = View.GONE
        }
        binding.homeContainer.visibility = if (tab == Tab.HOME) View.VISIBLE else View.GONE
        binding.logsInclude.logRoot.visibility = if (tab == Tab.LOGS) View.VISIBLE else View.GONE
        binding.settingsInclude.settingsRoot.visibility = if (tab == Tab.SETTINGS) View.VISIBLE else View.GONE

        if (tab == Tab.LOGS) {
            syncLogView(forceScroll = true)
        } else if (tab == Tab.SETTINGS) {
            refreshSettingsUi()
            refreshStorageAsync()
        }
    }

    private fun openFileManager() {
        fileManagerOpen = true
        binding.homeContainer.visibility = View.GONE
        binding.logsInclude.logRoot.visibility = View.GONE
        binding.settingsInclude.settingsRoot.visibility = View.GONE
        binding.fileManagerInclude.fileManagerRoot.visibility = View.VISIBLE
        fileManager.open()
    }

    private fun closeFileManager() {
        fileManagerOpen = false
        binding.fileManagerInclude.fileManagerRoot.visibility = View.GONE
        binding.settingsInclude.settingsRoot.visibility = View.VISIBLE
        refreshStorageAsync()
    }

    private fun launchFileManagerUpload() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_FM_UPLOAD)
        } catch (_: Exception) {
            toast("无法打开系统文件选择器")
        }
    }

    private fun launchFileManagerExport(fileName: String, mimeType: String) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_FM_EXPORT)
        } catch (_: Exception) {
            toast("无法打开系统保存对话框")
        }
    }

    private fun scrollLogToBottom() {
        val sv = binding.logsInclude.logScrollView
        sv.post {
            val child = sv.getChildAt(0) ?: return@post
            val maxScroll = (child.bottom + sv.paddingBottom - sv.height).coerceAtLeast(0)
            sv.scrollTo(0, maxScroll)
        }
    }

    private fun syncLogView(forceScroll: Boolean) {
        val version = Bot.logVersion
        if (!forceScroll && version == lastRenderedLogVersion) return
        lastRenderedLogVersion = version
        val count = Bot.logCount()
        binding.logsInclude.logCountChip.text = "$count 条"
        binding.logsInclude.logTextView.text = if (count == 0) "暂无运行记录" else Bot.logs()
        if (forceScroll || (Prefs.logAutoScroll(this) && !logUserPausedScroll)) {
            if (forceScroll) logUserPausedScroll = false
            scrollLogToBottom()
        }
    }

    private fun runMarketCheck(triggerView: TextView? = null) {
        if (Bot.url.isEmpty()) {
            toast("请先启动本地服务")
            return
        }
        val oldText = triggerView?.text?.toString()
        triggerView?.isEnabled = false
        triggerView?.text = "检测中…"
        Thread {
            val result = MarketCheck.run(Bot.url)
            Bot.log(result)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (result.startsWith("市场刷新成功")) {
                    binding.webView.evaluateJavascript("window.dispatchEvent(new Event(\"shirobot-market-ready\"))", null)
                }
                triggerView?.isEnabled = true
                if (oldText != null) triggerView.text = oldText
                syncLogView(forceScroll = true)
                toast(result)
            }
        }.start()
    }

    private fun startBotWithPermissionCheck() {
        if (Prefs.notifyKeepAlive(this) && !KeepAlive.hasNotificationPermission(this)) {
            requestNotificationPermissionOrSettings(startAfter = true)
            return
        }
        Bot.startService(this)
    }

    private fun requestNotificationPermissionOrSettings(startAfter: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS)
            if (startAfter) Bot.startService(this)
        } else if (!KeepAlive.hasNotificationPermission(this)) {
            toast("系统通知已被关闭，请在通知设置中开启")
            KeepAlive.openNotificationSettings(this)
            if (startAfter) Bot.startService(this)
        }
    }

    private fun confirmResetRuntime() {
        MaterialAlertDialogBuilder(this)
            .setTitle("重新解压运行时")
            .setMessage("将清除运行时完成标记，下次启动时重新解压 runtime.zip（如服务正在运行会先停止）。是否继续？")
            .setPositiveButton("确定") { _, _ ->
                if (Bot.active) Bot.stopBot()
                val marker = File(File(filesDir, "v1"), Bot.READY_MARKER)
                val removed = !marker.exists() || marker.delete()
                Bot.log(if (removed) "已重置运行时标记，下次启动将重新解压" else "重置运行时标记失败")
                toast(if (removed) "已重置，重新启动服务即可生效" else "重置失败")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun refreshSettingsUi() {
        val s = binding.settingsInclude
        bindingSettings = true
        try {
            s.swNotify.isChecked = Prefs.notifyKeepAlive(this)
            val notifyOk = KeepAlive.hasNotificationPermission(this)
            s.tvNotifyDesc.text = if (notifyOk) {
                "通知权限正常 · 前台常驻通知保护（点击可进系统通知设置）"
            } else {
                "通知权限未开启 · 点击此处前往开启以保障保活效果"
            }

            val overlayPerm = KeepAlive.canDrawOverlays(this)
            val overlayOn = Prefs.overlayKeepAlive(this)
            s.swOverlay.isChecked = overlayOn && overlayPerm
            s.tvOverlayDesc.text = when {
                overlayOn && overlayPerm && KeepAlive.isOverlayAttached() ->
                    "运行中已挂载 · ${if (Prefs.overlayPixelMode(this)) "1px 隐形模式" else "微缩浮标模式"}"
                overlayOn && overlayPerm ->
                    "权限已就绪 · 启动服务后自动挂载悬浮窗"
                overlayPerm ->
                    "已获得悬浮窗权限 · 开启后提高后台进程优先级"
                else ->
                    "未授权「显示在其他应用上层」· 打开开关将跳转授权"
            }

            s.swOverlayPixel.isChecked = Prefs.overlayPixelMode(this)

            s.swRoot.isChecked = Prefs.rootKeepAlive(this)
            s.tvRootDesc.text = "当前状态：${KeepAlive.lastRootStatus} · 设置 oom_score_adj=-1000 与白名单"

            s.swWakeLock.isChecked = Prefs.wakeLockKeepAlive(this)

            val ignoringBattery = KeepAlive.isIgnoringBatteryOptimizations(this)
            s.tvBatteryDesc.text = if (ignoringBattery) {
                "已加入系统电池优化白名单，降低休眠冻结概率"
            } else {
                "未加入白名单 · 建议点击设置设为「不受限制」"
            }
            s.btnBattery.text = if (ignoringBattery) "已开启" else "去设置"

            s.swAutoRestart.isChecked = Prefs.autoRestart(this)
            s.swBootStart.isChecked = Prefs.bootAutoStart(this)
            s.swLaunchStart.isChecked = Prefs.launchAutoStart(this)
        } finally {
            bindingSettings = false
        }

        updateKeepAliveSummaryViews()
        updateRuntimeInfoText()
    }

    private fun updateKeepAliveSummaryViews() {
        val activeMethods = mutableListOf<String>()
        if (Prefs.notifyKeepAlive(this) && KeepAlive.hasNotificationPermission(this)) activeMethods.add("通知")
        if (Prefs.overlayKeepAlive(this) && KeepAlive.canDrawOverlays(this)) activeMethods.add("悬浮窗")
        if (Prefs.rootKeepAlive(this) && KeepAlive.rootGranted) activeMethods.add("Root")
        if (Prefs.wakeLockKeepAlive(this)) activeMethods.add("唤醒锁")
        if (KeepAlive.isIgnoringBatteryOptimizations(this)) activeMethods.add("电池白名单")

        binding.settingsInclude.settingsSummaryChip.text = "已就绪 ${activeMethods.size} 项"
        binding.chipKeepAliveSummary.text = if (activeMethods.isEmpty()) {
            "保活未配置 · 点击前往设置"
        } else {
            "保活策略：${activeMethods.joinToString(" · ")}"
        }
    }

    private fun updateRuntimeInfoText() {
        val uptime = if (Bot.active && Bot.startedAt > 0L) {
            KeepAlive.formatDuration(System.currentTimeMillis() - Bot.startedAt)
        } else {
            "未运行"
        }
        val portText = if (Bot.url.isNotEmpty()) Uri.parse(Bot.url).port.toString() else "-"
        val appPid = android.os.Process.myPid()
        val botPid = if (Bot.childPid > 0) Bot.childPid.toString() else "-"
        val kernel = try { Os.uname().release } catch (_: Exception) { "-" }
        val versionName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "-"
        } catch (_: Exception) {
            "-"
        }

        binding.settingsInclude.tvRuntimeInfo.text = buildString {
            appendLine("应用版本 : v$versionName ($packageName)")
            appendLine("系统环境 : Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("内核版本 : $kernel")
            appendLine("服务状态 : ${Bot.state} · 运行时长 $uptime")
            appendLine("面板端口 : $portText")
            appendLine("进程 PID : App=$appPid / Bot=$botPid")
            appendLine("保活挂载 : 唤醒锁=${if (KeepAlive.isWakeLockHeld()) "已持有" else "未持有"} | 悬浮窗=${if (KeepAlive.isOverlayAttached()) "已挂载" else "未挂载"}")
            appendLine("Root状态 : ${KeepAlive.lastRootStatus}")
            append("数据占用 : $storageText")
        }
    }

    private fun refreshStorageAsync() {
        Thread {
            val size = KeepAlive.directorySizeBytes(File(filesDir, "v1"))
            val formatted = KeepAlive.formatBytes(size)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                storageText = formatted
                if (currentTab == Tab.SETTINGS && !fileManagerOpen) updateRuntimeInfoText()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        if (pendingOverlayEnable && KeepAlive.canDrawOverlays(this)) {
            pendingOverlayEnable = false
            Prefs.setOverlayKeepAlive(this, true)
            Bot.syncKeepAlive(this)
            toast("悬浮窗保活已开启")
        }
        refreshSettingsUi()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            Bot.syncKeepAlive(this)
            refreshSettingsUi()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_FILE_CHOOSER -> {
                val results = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
                fileChooserCallback?.onReceiveValue(results)
                fileChooserCallback = null
            }
            REQ_FM_UPLOAD -> {
                if (resultCode == RESULT_OK) fileManager.handleUploadResult(data)
            }
            REQ_FM_EXPORT -> {
                fileManager.handleExportResult(if (resultCode == RESULT_OK) data?.data else null)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            fileManagerOpen -> {
                if (!fileManager.handleBack()) closeFileManager()
            }
            currentTab != Tab.HOME -> {
                binding.bottomNav.selectedItemId = R.id.nav_home
            }
            shownUrl.isNotEmpty() && binding.webView.canGoBack() -> binding.webView.goBack()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshTask)
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        binding.webView.destroy()
        super.onDestroy()
    }
}
