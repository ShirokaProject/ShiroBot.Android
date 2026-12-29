package org.shiroka.bot

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.ShapeAppearanceModel
import org.shiroka.bot.databinding.ActivityMainBinding
import java.io.File
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class Main : AppCompatActivity() {
    private enum class Tab { HOME, LOGS, SETTINGS }

    private companion object {
        const val REQ_POST_NOTIFICATIONS = 1001
        const val REQ_FILE_CHOOSER = 1002
        const val REQ_FM_UPLOAD = 1003
        const val REQ_FM_EXPORT = 1004
        const val STATE_TAB = "state_tab"
        const val STATE_DASHBOARD_HIDDEN = "state_dashboard_hidden"
        const val OLED_IDLE_DELAY_MS = 30_000L
        const val OLED_SHIFT_INTERVAL_MS = 15_000L
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var fileManager: FileManagerController
    private lateinit var dock: FloatingDockController

    private val handler = Handler(Looper.getMainLooper())
    private var currentTab = Tab.HOME
    private var fileManagerOpen = false
    private var shownUrl = ""
    private var webContentReady = false
    private var dashboardHidden = false
    private var webProbeToken = 0
    private var appliedThemeColor = "paper"
    private var appliedThemeMode = "auto"
    private var oledStandbyActive = false
    private var oledShiftStep = 0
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
            val stateKey = "$stateText|$active|$nextUrl|$webContentReady|$dashboardHidden|${KeepAlive.rootGranted}|${KeepAlive.isOverlayAttached()}"

            if (lastStateKey != stateKey) {
                lastStateKey = stateKey

                if (shownUrl != nextUrl) {
                    shownUrl = nextUrl
                    webProbeToken++
                    if (nextUrl.isEmpty()) {
                        webContentReady = false
                        dashboardHidden = false
                        binding.webView.visibility = View.INVISIBLE
                        binding.webView.alpha = 0f
                        binding.webView.loadUrl("about:blank")
                    } else {
                        webContentReady = false
                        binding.webView.visibility = View.INVISIBLE
                        binding.webView.alpha = 0f
                        binding.webView.loadUrl(nextUrl)
                    }
                }

                updatePowerButtons(active, stopping, nextUrl, stateText)
                syncHomeVisibility(animateWebReveal = false)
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

    private val oledEnterRunnable = Runnable {
        if (shouldRunOledGuard()) enterOledStandby()
    }

    private val oledShiftRunnable = object : Runnable {
        override fun run() {
            if (!oledStandbyActive || isDestroyed) return
            oledShiftStep++
            val tx = (sin(oledShiftStep * 0.72) * dp(40)).toFloat()
            val ty = (cos(oledShiftStep * 0.46) * dp(96)).toFloat()
            binding.landingContentGroup.animate()
                .translationX(tx)
                .translationY(ty)
                .setDuration(2000L)
                .start()
            val orbDriftY = (sin(oledShiftStep * 0.65) * dp(18)).toFloat()
            binding.dockOrb.animate()
                .translationY(orbDriftY)
                .setDuration(2000L)
                .start()
            handler.postDelayed(this, OLED_SHIFT_INTERVAL_MS)
        }
    }

    private fun isOnNativeHome(): Boolean =
        currentTab == Tab.HOME &&
            !fileManagerOpen &&
            binding.landingView.visibility == View.VISIBLE

    private fun applySystemBarMode() {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (isOnNativeHome()) {
            controller.hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
        } else {
            controller.show(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
        }
        ViewCompat.requestApplyInsets(binding.rootLayout)
    }

    private fun shouldRunOledGuard(): Boolean =
        Prefs.oledBurnInGuard(this) && isOnNativeHome()

    private fun resetOledIdleTimer() {
        handler.removeCallbacks(oledEnterRunnable)
        if (shouldRunOledGuard()) {
            handler.postDelayed(oledEnterRunnable, OLED_IDLE_DELAY_MS)
        }
    }

    private fun enterOledStandby() {
        if (oledStandbyActive || isDestroyed) return
        oledStandbyActive = true
        binding.landingView.setBackgroundColor(Color.BLACK)
        binding.landingContentGroup.animate().alpha(0.36f).setDuration(600L).start()
        binding.floatingDockHost.animate().alpha(0.20f).setDuration(600L).start()
        window.attributes = window.attributes.apply { screenBrightness = 0.02f }
        handler.removeCallbacks(oledShiftRunnable)
        handler.postDelayed(oledShiftRunnable, 1200L)
    }

    private fun exitOledStandby(animate: Boolean = true) {
        handler.removeCallbacks(oledEnterRunnable)
        handler.removeCallbacks(oledShiftRunnable)
        if (!oledStandbyActive) return
        oledStandbyActive = false
        val surface = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurface)
        binding.landingView.setBackgroundColor(surface)
        window.attributes = window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        if (animate) {
            binding.landingContentGroup.animate()
                .alpha(1f)
                .translationX(0f)
                .translationY(0f)
                .setDuration(240L)
                .start()
            binding.floatingDockHost.animate().alpha(1f).setDuration(240L).start()
            binding.dockOrb.animate().translationY(0f).setDuration(240L).start()
        } else {
            binding.landingContentGroup.animate().cancel()
            binding.landingContentGroup.alpha = 1f
            binding.landingContentGroup.translationX = 0f
            binding.landingContentGroup.translationY = 0f
            binding.floatingDockHost.animate().cancel()
            binding.floatingDockHost.alpha = 1f
            binding.dockOrb.animate().cancel()
            binding.dockOrb.translationY = 0f
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (oledStandbyActive) {
                // First tap wakes the OLED standby cleanly without triggering buttons underneath
                exitOledStandby(animate = true)
                resetOledIdleTimer()
                return true
            }
            resetOledIdleTimer()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBarMode()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        appliedThemeColor = Prefs.themeColor(this)
        appliedThemeMode = Prefs.themeMode(this)
        setTheme(if (appliedThemeColor == "chrome") R.style.Theme_ShiroBot_Chrome else R.style.Theme_ShiroBot_Paper)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (savedInstanceState != null) {
            currentTab = Tab.entries.getOrElse(savedInstanceState.getInt(STATE_TAB, 0)) { Tab.HOME }
            dashboardHidden = savedInstanceState.getBoolean(STATE_DASHBOARD_HIDDEN, false)
        }

        // Hide system bars ONLY on the Native Home OLED screen; restore normal system bars + padding on Dashboard/Logs/Settings/Files
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { v, insets ->
            val mask = if (isOnNativeHome()) {
                WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout()
            } else {
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            }
            val pad = insets.getInsets(mask)
            v.setPadding(pad.left, pad.top, pad.right, pad.bottom)
            WindowInsetsCompat.CONSUMED
        }

        setupWebView()
        setupLanding()
        setupLogView()
        setupSettingsView()
        setupFileManager()
        setupFloatingDock()
        setupNavigation()
        setupBackNavigation()

        switchTab(currentTab)
        refreshSettingsUi()
        refreshStorageAsync()
        handler.post(refreshTask)

        if (Prefs.launchAutoStart(this) && !Bot.active) {
            startBotWithPermissionCheck()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, currentTab.ordinal)
        outState.putBoolean(STATE_DASHBOARD_HIDDEN, dashboardHidden)
    }

    private inner class ThemeBridge {
        @JavascriptInterface
        fun onThemeChanged(rawColor: String?, rawMode: String?) {
            val nextColor = if (rawColor == "chrome") "chrome" else "paper"
            val nextMode = when (rawMode) {
                "light", "dark" -> rawMode
                else -> "auto"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val colorChanged = nextColor != appliedThemeColor
                val modeChanged = nextMode != appliedThemeMode
                if (!colorChanged && !modeChanged) return@runOnUiThread

                Prefs.setThemeColor(this@Main, nextColor)
                Prefs.setThemeMode(this@Main, nextMode)
                appliedThemeColor = nextColor
                appliedThemeMode = nextMode

                if (modeChanged) {
                    val nightMode = when (nextMode) {
                        "light" -> AppCompatDelegate.MODE_NIGHT_NO
                        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                    }
                    AppCompatDelegate.setDefaultNightMode(nightMode)
                }
                if (colorChanged) {
                    recreate()
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        binding.webView.apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.userAgentString = "${settings.userAgentString} ShiroBotAndroid/1"
            addJavascriptInterface(ThemeBridge(), "ShiroThemeBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                    return req.url.host != "127.0.0.1"
                }

                override fun onPageCommitVisible(view: WebView, url: String?) {
                    super.onPageCommitVisible(view, url)
                    if (url != null && url.startsWith("http://127.0.0.1")) {
                        view.evaluateJavascript(WebBridge.themeObserverScript(), null)
                        startWebPaintProbe()
                    }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    if (url != null && url.startsWith("http://127.0.0.1")) {
                        view.evaluateJavascript(WebBridge.themeObserverScript(), null)
                        startWebPaintProbe()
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

    private fun startWebPaintProbe() {
        if (webContentReady || shownUrl.isEmpty()) return
        val token = ++webProbeToken
        probeDashboardRendered(token, attempt = 0)
    }

    private fun probeDashboardRendered(token: Int, attempt: Int) {
        if (isDestroyed || token != webProbeToken || webContentReady || shownUrl.isEmpty()) return
        // Safety cap (~3.6s) so we never hang on native loading if DOM structure changes
        if (attempt >= 30) {
            markWebContentReady()
            return
        }
        val js = "(function(){var a=document.querySelector('#app');if(!a||!a.children.length)return false;var r=a.getBoundingClientRect();return r.height>80;})();"
        binding.webView.evaluateJavascript(js) { value ->
            if (isDestroyed || token != webProbeToken || webContentReady) return@evaluateJavascript
            if (value == "true") {
                handler.postDelayed({
                    if (!isDestroyed && token == webProbeToken) markWebContentReady()
                }, 90L)
            } else {
                handler.postDelayed({ probeDashboardRendered(token, attempt + 1) }, 120L)
            }
        }
    }

    private fun markWebContentReady() {
        if (webContentReady) return
        webContentReady = true
        lastStateKey = ""
        syncHomeVisibility(animateWebReveal = true)
    }

    private fun setupLanding() {
        binding.btnLandingPrimary.setOnClickListener {
            if (Bot.active && shownUrl.isNotEmpty() && webContentReady && dashboardHidden) {
                dashboardHidden = false
                lastStateKey = ""
                syncHomeVisibility(animateWebReveal = true)
            } else {
                toggleBotPower()
            }
        }
        binding.btnLandingStop.setOnClickListener {
            if (Bot.active) Bot.stopBot()
        }
    }

    private fun setupNavigation() {
        val nav = binding.mainNav
        // Insets are already applied to rootLayout.
        ViewCompat.setOnApplyWindowInsetsListener(nav) { _, insets -> insets }
        val targets = listOf(binding.dockBtnHome, binding.dockBtnLogs, binding.dockBtnFiles, binding.dockBtnSettings)
        val labels = listOf(R.string.nav_home, R.string.nav_logs, R.string.nav_files, R.string.nav_settings)
        val icons = listOf(R.drawable.ic_dashboard_24, R.drawable.ic_terminal_24, R.drawable.ic_folder_24, R.drawable.ic_settings_24)
        targets.forEachIndexed { i, target ->
            nav.menu.add(0, target.id, i, labels[i]).setIcon(icons[i])
        }
        nav.setOnItemSelectedListener { item ->
            targets.first { it.id == item.itemId }.performClick()
            true
        }
        val pin = binding.settingsInclude.pinNavigation
        val prefs = getPreferences(MODE_PRIVATE)
        fun applyMode() {
            nav.visibility = if (pin.isChecked) View.VISIBLE else View.GONE
            binding.floatingDockHost.visibility = if (pin.isChecked) View.GONE else View.VISIBLE
            val params = binding.contentFrame.layoutParams as android.view.ViewGroup.MarginLayoutParams
            params.bottomMargin = if (pin.isChecked) nav.height else 0
            binding.contentFrame.layoutParams = params
        }
        nav.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if (b - t != ob - ot) applyMode()
        }
        pin.isChecked = prefs.getBoolean("pinNavigation", true)
        pin.setOnCheckedChangeListener { _, value ->
            prefs.edit().putBoolean("pinNavigation", value).apply()
            applyMode()
        }
        applyMode()
    }

    private fun setupFloatingDock() {
        dock = FloatingDockController(
            context = this,
            binding = binding,
            onHomeOrDashboardToggle = {
                if (fileManagerOpen || currentTab != Tab.HOME) {
                    switchTab(Tab.HOME)
                } else if (Bot.active && shownUrl.isNotEmpty() && webContentReady) {
                    // Toggle between immersive Dashboard and Native Foreground Running Home
                    dashboardHidden = !dashboardHidden
                    lastStateKey = ""
                    syncHomeVisibility(animateWebReveal = !dashboardHidden)
                    if (dashboardHidden) {
                        toast("已收起 Dashboard，服务仍在运行")
                    }
                }
            },
            onSelectLogs = { switchTab(Tab.LOGS) },
            onSelectSettings = { switchTab(Tab.SETTINGS) },
            onSelectFiles = { openFileManager() }
        )
    }

    private fun setupLogView() {
        val logs = binding.logsInclude
        logs.btnLogPower.setOnClickListener { toggleBotPower() }

        logs.btnAutoScroll.isChecked = Prefs.logAutoScroll(this)
        updateAutoScrollButtonStyle(logs.btnAutoScroll, logs.btnAutoScroll.isChecked)
        logs.btnAutoScroll.addOnCheckedChangeListener { btn, checked ->
            Prefs.setLogAutoScroll(this, checked)
            updateAutoScrollButtonStyle(btn, checked)
            logUserPausedScroll = false
            if (checked) scrollLogToBottom()
        }
        logs.btnToBottom.setOnClickListener {
            logUserPausedScroll = false
            scrollLogToBottom()
        }
        logs.btnCopyLogs.setOnClickListener {
            val text = Bot.logs()
            if (text.isEmpty()) toast("暂无日志可复制")
            else copyToClipboard("ShiroBot Logs", text, "已复制 ${Bot.logCount()} 条日志")
        }
        logs.btnClearLogs.setOnClickListener {
            Bot.clearLogs()
            syncLogView(forceScroll = false)
            toast("日志已清空")
        }
        logs.btnCheckMarket.setOnClickListener { runMarketCheck(logs.btnCheckMarket) }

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

    private fun updateAutoScrollButtonStyle(btn: MaterialButton, checked: Boolean) {
        val bg = MaterialColors.getColor(
            btn,
            if (checked) com.google.android.material.R.attr.colorPrimaryContainer
            else com.google.android.material.R.attr.colorSurfaceContainerHigh
        )
        val fg = MaterialColors.getColor(
            btn,
            if (checked) com.google.android.material.R.attr.colorOnPrimaryContainer
            else com.google.android.material.R.attr.colorOnSurfaceVariant
        )
        btn.backgroundTintList = ColorStateList.valueOf(bg)
        btn.setTextColor(fg)
        btn.iconTint = ColorStateList.valueOf(fg)
    }

    private fun setupSettingsView() {
        val s = binding.settingsInclude
        s.btnSettingsPower.setOnClickListener { toggleBotPower() }
        s.btnHeroFileManager.setOnClickListener { openFileManager() }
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
                s.tvRootDesc.text = getString(R.string.root_request)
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
                s.btnRootTest.text = getString(R.string.root_test)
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

        s.swOledGuard.setOnCheckedChangeListener { _, checked ->
            if (bindingSettings) return@setOnCheckedChangeListener
            Prefs.setOledBurnInGuard(this, checked)
            if (!checked) exitOledStandby(animate = false)
            refreshSettingsUi()
        }

        populateCommonTools(s.toolsCardContent)
    }

    private fun populateCommonTools(container: LinearLayout) {
        container.removeAllViews()
        data class ToolItem(
            val title: String,
            val desc: String,
            val btnText: String,
            val iconRes: Int,
            val danger: Boolean = false,
            val action: (MaterialButton) -> Unit
        )

        val tools = listOf(
            ToolItem("文件管理", "浏览、在线编辑、上传、导出与删除配置、插件和日志", "打开", R.drawable.ic_folder_24) { openFileManager() },
            ToolItem("重启本地服务", "安全停止当前 CoreCLR 进程并重新启动", "重启", R.drawable.ic_refresh_24) {
                Bot.restartBot(this)
                toast("正在重启服务…")
            },
            ToolItem("刷新管理面板", "重新加载本地 Dashboard 页面并切换回面板", "刷新", R.drawable.ic_dashboard_24) {
                if (Bot.url.isEmpty()) toast("服务尚未就绪")
                else {
                    dashboardHidden = false
                    webContentReady = false
                    binding.webView.visibility = View.INVISIBLE
                    binding.webView.alpha = 0f
                    binding.webView.loadUrl(Bot.url)
                    switchTab(Tab.HOME)
                }
            },
            ToolItem("复制面板地址", "复制含本地访问令牌的 Dashboard 地址到剪贴板", "复制", R.drawable.ic_copy_24) {
                if (Bot.url.isEmpty()) toast("服务尚未启动")
                else copyToClipboard("ShiroBot Dashboard", Bot.url, "已复制面板地址（注意勿泄露令牌）")
            },
            ToolItem("外部浏览器打开面板", "使用系统默认浏览器访问本地 Dashboard", "打开", R.drawable.ic_open_in_new_24) {
                if (Bot.url.isEmpty()) toast("服务尚未启动")
                else try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Bot.url)))
                } catch (_: Exception) {
                    toast("无法打开外部浏览器")
                }
            },
            ToolItem("检测并刷新插件市场", "通过本地宿主接口验证并刷新在线插件列表", "检测", R.drawable.ic_refresh_24) { btn ->
                runMarketCheck(btn)
            },
            ToolItem("清理 WebView 缓存", "仅清理页面缓存，不会删除 Bot 配置与插件数据", "清理", R.drawable.ic_delete_24) {
                binding.webView.clearCache(true)
                toast("WebView 缓存已清理")
            },
            ToolItem("系统应用详情", "前往系统页面配置厂商自启动、后台锁定与通知渠道", "打开", R.drawable.ic_info_24) {
                KeepAlive.openAppInfo(this)
            },
            ToolItem("重新解压运行时", "修复运行时损坏（保留用户目录，下次启动时重新释放）", "重置", R.drawable.ic_refresh_24, danger = true) {
                confirmResetRuntime()
            }
        )

        val surfaceHigh = MaterialColors.getColor(container, com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val onSurface = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVar = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primary = MaterialColors.getColor(container, androidx.appcompat.R.attr.colorPrimary)
        val errColor = MaterialColors.getColor(container, androidx.appcompat.R.attr.colorError)
        val errBg = MaterialColors.getColor(container, com.google.android.material.R.attr.colorErrorContainer)
        val errFg = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnErrorContainer)
        val tonalBg = MaterialColors.getColor(container, com.google.android.material.R.attr.colorSecondaryContainer)
        val tonalFg = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSecondaryContainer)
        val tonalCtx = ContextThemeWrapper(this, com.google.android.material.R.style.Widget_Material3Expressive_Button_TonalButton)

        tools.forEachIndexed { idx, item ->
            val shapeOverlay = when {
                tools.size == 1 -> com.google.android.material.R.style.ShapeAppearance_Material3_ListItem_Single
                idx == 0 -> com.google.android.material.R.style.ShapeAppearance_Material3_ListItem_First
                idx == tools.lastIndex -> com.google.android.material.R.style.ShapeAppearance_Material3_ListItem_Last
                else -> com.google.android.material.R.style.ShapeAppearance_Material3_ListItem_Middle
            }

            val card = MaterialCardView(this).apply {
                cardElevation = 0f
                strokeWidth = 0
                preventCornerOverlap = false
                setCardBackgroundColor(surfaceHigh)
                shapeAppearanceModel = ShapeAppearanceModel.builder(this@Main, 0, shapeOverlay).build()
                isClickable = true
                isFocusable = true
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(14), dp(14))
            }

            val icon = ImageView(this).apply {
                setImageResource(item.iconRes)
                setColorFilter(if (item.danger) errColor else primary)
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(14) })

            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = item.title
                textSize = 15.5f
                setTextColor(if (item.danger) errColor else onSurface)
            })
            col.addView(TextView(this).apply {
                text = item.desc
                textSize = 12f
                setTextColor(onSurfaceVar)
                setPadding(0, dp(2), dp(10), 0)
            })
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val btn = MaterialButton(tonalCtx, null, 0).apply {
                text = item.btnText
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(14), 0, dp(14), 0)
                backgroundTintList = ColorStateList.valueOf(if (item.danger) errBg else tonalBg)
                setTextColor(if (item.danger) errFg else tonalFg)
                setOnClickListener { item.action(this) }
            }
            card.setOnClickListener { item.action(btn) }
            row.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)))
            card.addView(row, ViewGroup.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))

            val lp = LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (idx < tools.lastIndex) lp.bottomMargin = dp(2)
            container.addView(card, lp)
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
        val ready = active && nextUrl.isNotEmpty() && !stopping
        val loadingFrontend = ready && !webContentReady
        val busy = active && (nextUrl.isEmpty() || stopping || loadingFrontend)

        dock.updateStatusDot(active = active, ready = ready && webContentReady, stopping = stopping)

        val dotColor = ContextCompat.getColor(
            this,
            when {
                ready && webContentReady -> R.color.status_running
                active -> R.color.status_busy
                else -> R.color.status_stopped
            }
        )
        binding.landingStatusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }

        binding.landingDetail.text = when {
            stateText.startsWith("退出") || stateText.contains("异常") -> stateText
            loadingFrontend -> "正在加载 Dashboard…"
            ready && dashboardHidden -> "服务运行中"
            active -> stateText
            else -> "服务未启动"
        }

        binding.landingLoading.visibility = if (busy) View.VISIBLE else View.GONE

        val showRunningControls = ready && webContentReady && dashboardHidden
        binding.btnLandingStop.visibility = if (showRunningControls) View.VISIBLE else View.GONE

        val errBg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorErrorContainer)
        val errFg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnErrorContainer)
        val priBg = MaterialColors.getColor(binding.root, androidx.appcompat.R.attr.colorPrimary)
        val priFg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnPrimary)
        val tonalBg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSecondaryContainer)
        val tonalFg = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSecondaryContainer)

        binding.btnLandingPrimary.apply {
            when {
                showRunningControls -> {
                    text = getString(R.string.open_dashboard)
                    setIconResource(R.drawable.ic_dashboard_24)
                    backgroundTintList = ColorStateList.valueOf(priBg)
                    setTextColor(priFg)
                    iconTint = ColorStateList.valueOf(priFg)
                    isEnabled = true
                }
                stopping -> {
                    text = "正在停止…"
                    setIconResource(R.drawable.ic_stop_24)
                    backgroundTintList = ColorStateList.valueOf(errBg)
                    setTextColor(errFg)
                    iconTint = ColorStateList.valueOf(errFg)
                    isEnabled = false
                }
                active -> {
                    text = "停止服务"
                    setIconResource(R.drawable.ic_stop_24)
                    backgroundTintList = ColorStateList.valueOf(errBg)
                    setTextColor(errFg)
                    iconTint = ColorStateList.valueOf(errFg)
                    isEnabled = true
                }
                else -> {
                    text = "启动服务"
                    setIconResource(R.drawable.ic_play_24)
                    backgroundTintList = ColorStateList.valueOf(priBg)
                    setTextColor(priFg)
                    iconTint = ColorStateList.valueOf(priFg)
                    isEnabled = true
                }
            }
        }

        binding.btnLandingStop.apply {
            backgroundTintList = ColorStateList.valueOf(errBg)
            setTextColor(errFg)
            iconTint = ColorStateList.valueOf(errFg)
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

    private fun syncHomeVisibility(animateWebReveal: Boolean) {
        val showDashboard = Bot.active && shownUrl.isNotEmpty() && webContentReady && !dashboardHidden
        if (showDashboard) {
            exitOledStandby(animate = false)
            binding.webView.visibility = View.VISIBLE
            if (animateWebReveal && binding.webView.alpha < 0.99f) {
                binding.webView.animate().alpha(1f).setDuration(220L).start()
                binding.landingView.animate()
                    .alpha(0f)
                    .setDuration(200L)
                    .withEndAction {
                        binding.landingView.visibility = View.GONE
                        binding.landingView.alpha = 1f
                        applySystemBarMode()
                    }
                    .start()
            } else {
                binding.webView.animate().cancel()
                binding.landingView.animate().cancel()
                binding.webView.alpha = 1f
                binding.landingView.visibility = View.GONE
                binding.landingView.alpha = 1f
            }
        } else {
            binding.landingView.animate().cancel()
            binding.landingView.alpha = 1f
            binding.landingView.visibility = View.VISIBLE
            if (shownUrl.isEmpty() || !webContentReady) {
                binding.webView.visibility = View.INVISIBLE
                binding.webView.alpha = 0f
            } else {
                // Keep WebView alive while hidden so reopening Dashboard is instant
                binding.webView.visibility = View.INVISIBLE
            }
            resetOledIdleTimer()
        }
        applySystemBarMode()
        syncDockDestination()
    }

    private fun syncDockDestination() {
        val dest = when {
            fileManagerOpen -> FloatingDockController.Dest.FILES
            currentTab == Tab.LOGS -> FloatingDockController.Dest.LOGS
            currentTab == Tab.SETTINGS -> FloatingDockController.Dest.SETTINGS
            Bot.active && shownUrl.isNotEmpty() && webContentReady && !dashboardHidden -> FloatingDockController.Dest.DASHBOARD
            else -> FloatingDockController.Dest.HOME_NATIVE
        }
        dock.updateDestination(dest)
        val index = when (dest) {
            FloatingDockController.Dest.LOGS -> 1
            FloatingDockController.Dest.FILES -> 2
            FloatingDockController.Dest.SETTINGS -> 3
            else -> 0
        }
        binding.mainNav.menu.getItem(index).isChecked = true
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
            exitOledStandby(animate = false)
            syncLogView(forceScroll = true)
        } else if (tab == Tab.SETTINGS) {
            exitOledStandby(animate = false)
            refreshSettingsUi()
            refreshStorageAsync()
        } else {
            syncHomeVisibility(animateWebReveal = false)
        }
        applySystemBarMode()
        syncDockDestination()
    }

    private fun openFileManager() {
        exitOledStandby(animate = false)
        fileManagerOpen = true
        binding.homeContainer.visibility = View.GONE
        binding.logsInclude.logRoot.visibility = View.GONE
        binding.settingsInclude.settingsRoot.visibility = View.GONE
        binding.fileManagerInclude.fileManagerRoot.visibility = View.VISIBLE
        fileManager.open()
        applySystemBarMode()
        syncDockDestination()
    }

    private fun closeFileManager() {
        fileManagerOpen = false
        binding.fileManagerInclude.fileManagerRoot.visibility = View.GONE
        binding.homeContainer.visibility = if (currentTab == Tab.HOME) View.VISIBLE else View.GONE
        binding.logsInclude.logRoot.visibility = if (currentTab == Tab.LOGS) View.VISIBLE else View.GONE
        binding.settingsInclude.settingsRoot.visibility = if (currentTab == Tab.SETTINGS) View.VISIBLE else View.GONE
        if (currentTab == Tab.SETTINGS) refreshStorageAsync()
        applySystemBarMode()
        syncDockDestination()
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
        binding.logsInclude.logCountBadge.text = getString(R.string.log_count, count)
        binding.logsInclude.logTextView.text = if (count == 0) "暂无运行记录" else formatColoredLogs(Bot.logs())
        if (forceScroll || (Prefs.logAutoScroll(this) && !logUserPausedScroll)) {
            if (forceScroll) logUserPausedScroll = false
            scrollLogToBottom()
        }
    }

    private fun formatColoredLogs(raw: String): CharSequence {
        val dimColor = ContextCompat.getColor(this, R.color.terminal_dim)
        val okColor = ContextCompat.getColor(this, R.color.terminal_ok)
        val warnColor = ContextCompat.getColor(this, R.color.terminal_warn)
        val errColor = ContextCompat.getColor(this, R.color.terminal_err)
        val sb = SpannableStringBuilder(raw)
        var lineStart = 0
        val len = raw.length
        while (lineStart < len) {
            val nl = raw.indexOf('\n', lineStart)
            val lineEnd = if (nl == -1) len else nl
            val lineLen = lineEnd - lineStart
            if (lineLen >= 8 && raw[lineStart + 2] == ':' && raw[lineStart + 5] == ':') {
                sb.setSpan(ForegroundColorSpan(dimColor), lineStart, lineStart + 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val bodyStart = (lineStart + 10).coerceAtMost(lineEnd)
            val line = raw.substring(lineStart, lineEnd)
            val accent = when {
                line.contains("失败") || line.contains("异常") || line.contains("错误") || line.contains("退出 (") -> errColor
                line.contains("就绪") || line.contains("成功") || line.contains("已启用") -> okColor
                line.contains("正在") || line.contains("停止") -> warnColor
                else -> 0
            }
            if (accent != 0 && bodyStart < lineEnd) {
                sb.setSpan(ForegroundColorSpan(accent), bodyStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            lineStart = if (nl == -1) len else nl + 1
        }
        return sb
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
            s.tvRootDesc.text = getString(R.string.root_status, KeepAlive.lastRootStatus)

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
            s.swOledGuard.isChecked = Prefs.oledBurnInGuard(this)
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

        val s = binding.settingsInclude
        val active = Bot.active
        val stopping = active && Bot.stopping
        val ready = active && !stopping && Bot.url.isNotEmpty()
        val busy = active && (stopping || Bot.url.isEmpty())

        val cardBg = MaterialColors.getColor(
            s.heroStatusCard,
            when {
                ready -> com.google.android.material.R.attr.colorPrimaryContainer
                busy -> com.google.android.material.R.attr.colorTertiaryContainer
                else -> com.google.android.material.R.attr.colorSurfaceContainerHigh
            }
        )
        val cardFg = MaterialColors.getColor(
            s.heroStatusCard,
            when {
                ready -> com.google.android.material.R.attr.colorOnPrimaryContainer
                busy -> com.google.android.material.R.attr.colorOnTertiaryContainer
                else -> com.google.android.material.R.attr.colorOnSurface
            }
        )
        val iconCircleBg = MaterialColors.getColor(
            s.heroStatusCard,
            if (ready) androidx.appcompat.R.attr.colorPrimary
            else com.google.android.material.R.attr.colorSurfaceContainerHighest
        )
        val iconTint = MaterialColors.getColor(
            s.heroStatusCard,
            if (ready) com.google.android.material.R.attr.colorOnPrimary
            else com.google.android.material.R.attr.colorOnSurfaceVariant
        )

        s.heroStatusCard.setCardBackgroundColor(cardBg)
        s.tvHeroTitle.setTextColor(cardFg)
        s.tvHeroSubtitle.setTextColor(cardFg)
        s.heroIconContainer.setCardBackgroundColor(iconCircleBg)
        s.heroStatusIcon.setColorFilter(iconTint)
        s.heroIconContainer.visibility = if (busy) View.GONE else View.VISIBLE
        s.heroLoading.visibility = if (busy) View.VISIBLE else View.GONE
        s.heroStatusIcon.setImageResource(if (ready) R.drawable.ic_check_16 else R.drawable.ic_shield_24)

        val portText = if (Bot.url.isNotEmpty()) Uri.parse(Bot.url).port.toString() else ""
        s.tvHeroTitle.text = when {
            ready -> "服务运行中"
            busy -> if (stopping) "正在停止服务…" else Bot.state
            else -> "服务未运行"
        }
        s.tvHeroSubtitle.text = when {
            ready -> "PID ${Bot.childPid} · 端口 $portText · 已就绪 ${activeMethods.size} 项保活"
            else -> "已就绪 ${activeMethods.size} 项保活策略${if (activeMethods.isNotEmpty()) " (${activeMethods.joinToString(" / ")})" else ""}"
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
        applySystemBarMode()
        if (pendingOverlayEnable && KeepAlive.canDrawOverlays(this)) {
            pendingOverlayEnable = false
            Prefs.setOverlayKeepAlive(this, true)
            Bot.syncKeepAlive(this)
            toast("悬浮窗保活已开启")
        }
        refreshSettingsUi()
        resetOledIdleTimer()
    }

    override fun onPause() {
        exitOledStandby(animate = false)
        super.onPause()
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

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    dock.isExpanded() -> dock.collapse()
                    fileManagerOpen -> {
                        if (!fileManager.handleBack()) closeFileManager()
                    }
                    currentTab != Tab.HOME -> switchTab(Tab.HOME)
                    Bot.active && shownUrl.isNotEmpty() && webContentReady && !dashboardHidden -> {
                        val history = binding.webView.copyBackForwardList()
                        val prevUrl = if (history.currentIndex > 0) history.getItemAtIndex(history.currentIndex - 1)?.url else null
                        if (prevUrl != null && prevUrl.startsWith("http://127.0.0.1")) {
                            binding.webView.goBack()
                        } else {
                            // Return from Dashboard to Native OLED Standby Home screen
                            dashboardHidden = true
                            lastStateKey = ""
                            syncHomeVisibility(animateWebReveal = false)
                        }
                    }
                    Bot.active -> showExitOptionsDialog()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    private fun showExitOptionsDialog() {
        exitOledStandby(animate = false)
        MaterialAlertDialogBuilder(this)
            .setTitle("退出 ShiroBot")
            .setMessage("本地服务仍在运行中，你可以让程序继续留在后台，或停止服务并彻底退出。")
            .setPositiveButton("继续后台运行") { _, _ ->
                moveTaskToBack(true)
            }
            .setNegativeButton("停止并退出") { _, _ ->
                Bot.stopBot()
                finishAndRemoveTask()
            }
            .setNeutralButton("取消") { _, _ ->
                resetOledIdleTimer()
            }
            .setOnCancelListener { resetOledIdleTimer() }
            .show()
    }

    override fun onDestroy() {
        webProbeToken++
        exitOledStandby(animate = false)
        handler.removeCallbacks(refreshTask)
        dock.release()
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        binding.webView.destroy()
        super.onDestroy()
    }
}
