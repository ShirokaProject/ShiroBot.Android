package org.shiroka.bot

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageButton
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.color.MaterialColors
import org.shiroka.bot.databinding.ActivityMainBinding
import kotlin.math.abs
import kotlin.math.roundToInt

internal class FloatingDockController(
    private val context: Context,
    private val binding: ActivityMainBinding,
    private val onHomeOrDashboardToggle: () -> Unit,
    private val onSelectLogs: () -> Unit,
    private val onSelectSettings: () -> Unit,
    private val onSelectFiles: () -> Unit
) {
    enum class Dest { DASHBOARD, HOME_NATIVE, LOGS, SETTINGS, FILES }

    private val handler = Handler(Looper.getMainLooper())
    private val host = binding.floatingDockHost
    private val orb = binding.dockOrb
    private val capsule = binding.dockCapsule
    private val scrim = binding.dockScrim

    private var expanded = false
    private val position = context.getSharedPreferences("floating_dock", Context.MODE_PRIVATE)
    private var dockedRight = position.getBoolean("right", true)
    private var heightFraction = position.getFloat("height_fraction", 0.78f).coerceIn(0f, 1f)
    private var dragging = false
    private var currentDest = Dest.HOME_NATIVE
    private var springX: SpringAnimation? = null
    private var springY: SpringAnimation? = null

    private val idleDimRunnable = Runnable {
        if (!expanded) {
            host.animate().alpha(0.78f).setDuration(260L).start()
        }
    }

    private fun dp(n: Float): Float = context.resources.displayMetrics.density * n

    init {
        applyFrostedSurfaces()
        setupTouchDrag()
        setupButtons()

        binding.rootLayout.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (!dragging && view.width > 0 && view.height > 0) {
                springX?.cancel()
                springY?.cancel()
                restorePosition()
            }
        }
        scheduleIdleDim()
    }

    private fun applyFrostedSurfaces() {
        val surface = MaterialColors.getColor(host, com.google.android.material.R.attr.colorSurfaceContainerHighest)
        val outline = MaterialColors.getColor(host, com.google.android.material.R.attr.colorOutlineVariant)
        val onSurface = MaterialColors.getColor(host, com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVar = MaterialColors.getColor(host, com.google.android.material.R.attr.colorOnSurfaceVariant)

        // Translucent frosted glass pill (82% opaque surface + crisp hairline stroke)
        val glassBg = ColorUtils.setAlphaComponent(surface, 212)
        val glassStroke = ColorUtils.setAlphaComponent(outline, 130)

        orb.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(glassBg)
            setStroke(dp(1f).roundToInt().coerceAtLeast(1), glassStroke)
        }
        capsule.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999f)
            setColor(glassBg)
            setStroke(dp(1f).roundToInt().coerceAtLeast(1), glassStroke)
        }
        binding.dockOrbIcon.imageTintList = ColorStateList.valueOf(onSurface)
        binding.dockDivider.setBackgroundColor(ColorUtils.setAlphaComponent(outline, 120))
        binding.dockBtnCollapse.imageTintList = ColorStateList.valueOf(onSurfaceVar)
        updateStatusDot(active = false, ready = false, stopping = false)
    }

    private fun setupButtons() {
        scrim.setOnClickListener { collapse() }
        binding.dockBtnCollapse.setOnClickListener { collapse() }

        binding.dockBtnHome.setOnClickListener {
            collapse()
            onHomeOrDashboardToggle()
        }
        binding.dockBtnLogs.setOnClickListener {
            collapse()
            onSelectLogs()
        }
        binding.dockBtnSettings.setOnClickListener {
            collapse()
            onSelectSettings()
        }
        binding.dockBtnFiles.setOnClickListener {
            collapse()
            onSelectFiles()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchDrag() {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f

        orb.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    springX?.cancel()
                    springY?.cancel()
                    cancelIdleDim()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = host.x
                    startY = host.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val (minX, maxX, minY, maxY) = boundsFor(orb.width.coerceAtLeast(dp(50f).roundToInt()), orb.height.coerceAtLeast(dp(50f).roundToInt()))
                        host.x = (startX + dx).coerceIn(minX, maxX)
                        host.y = (startY + dy).coerceIn(minY, maxY)
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        if (dragging) snapToNearestEdge() else expand()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        restorePosition()
                    }
                    scheduleIdleDim()
                    true
                }
                else -> false
            }
        }
    }

    private data class Bounds(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float)

    private fun boundsFor(viewW: Int, viewH: Int): Bounds {
        val p = binding.rootLayout
        val availW = (p.width - p.paddingLeft - p.paddingRight).coerceAtLeast(viewW)
        val availH = (p.height - p.paddingTop - p.paddingBottom).coerceAtLeast(viewH)
        val marginX = dp(12f)
        val marginTop = dp(16f)
        val marginBottom = dp(20f)
        val minX = p.paddingLeft + marginX
        val maxX = (p.paddingLeft + availW - viewW - marginX).coerceAtLeast(minX)
        val minY = p.paddingTop + marginTop
        val maxY = (p.paddingTop + availH - viewH - marginBottom).coerceAtLeast(minY)
        return Bounds(minX, maxX, minY, maxY)
    }

    private fun restorePosition() {
        val orbSize = dp(50f).roundToInt()
        val width = if (expanded) capsule.measuredWidth.coerceAtLeast(dp(236f).roundToInt()) else orbSize
        val height = if (expanded) dp(54f).roundToInt() else orbSize
        val (minX, maxX, minY, maxY) = boundsFor(width, height)
        host.x = if (dockedRight) maxX else minX
        host.y = minY + (maxY - minY) * heightFraction
    }

    private fun snapToNearestEdge() {
        val w = host.width.coerceAtLeast(dp(50f).roundToInt())
        val h = host.height.coerceAtLeast(dp(50f).roundToInt())
        val (minX, maxX, minY, maxY) = boundsFor(w, h)
        val centerX = host.x + w / 2f
        val midX = (minX + maxX + w) / 2f
        dockedRight = centerX >= midX
        val targetX = if (dockedRight) maxX else minX
        val targetY = host.y.coerceIn(minY, maxY)
        dragging = false
        // Only a completed drag changes the saved position, never an inset or keyboard resize.
        if (maxY > minY) heightFraction = (targetY - minY) / (maxY - minY)
        position.edit().putBoolean("right", dockedRight).putFloat("height_fraction", heightFraction).apply()
        animateTo(targetX, targetY)
        scheduleIdleDim()
    }

    private fun animateTo(targetX: Float, targetY: Float) {
        springX?.cancel()
        springY?.cancel()
        springX = SpringAnimation(host, DynamicAnimation.X, targetX).apply {
            spring.dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY
            spring.stiffness = SpringForce.STIFFNESS_MEDIUM
            start()
        }
        springY = SpringAnimation(host, DynamicAnimation.Y, targetY).apply {
            spring.dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
            spring.stiffness = SpringForce.STIFFNESS_MEDIUM
            start()
        }
    }

    fun expand() {
        if (expanded) return
        expanded = true
        cancelIdleDim()
        scrim.visibility = View.VISIBLE
        orb.visibility = View.GONE
        capsule.visibility = View.VISIBLE
        capsule.measure(
            View.MeasureSpec.makeMeasureSpec(binding.rootLayout.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dp(54f).roundToInt(), View.MeasureSpec.EXACTLY)
        )
        val capW = capsule.measuredWidth.coerceAtLeast(dp(236f).roundToInt())
        val capH = dp(54f).roundToInt()
        restorePosition()
        capsule.pivotX = if (dockedRight) capW.toFloat() else 0f
        capsule.pivotY = capH / 2f
        capsule.scaleX = 0.72f
        capsule.scaleY = 0.85f
        capsule.alpha = 0f
        capsule.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(190L)
            .start()
    }

    fun collapse() {
        if (!expanded) return
        expanded = false
        scrim.visibility = View.GONE
        capsule.visibility = View.GONE
        orb.visibility = View.VISIBLE
        restorePosition()
        orb.scaleX = 0.82f
        orb.scaleY = 0.82f
        orb.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
        scheduleIdleDim()
    }

    fun isExpanded(): Boolean = expanded

    fun updateDestination(dest: Dest) {
        currentDest = dest
        val activeBg = MaterialColors.getColor(host, com.google.android.material.R.attr.colorPrimaryContainer)
        val activeFg = MaterialColors.getColor(host, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val normalFg = MaterialColors.getColor(host, com.google.android.material.R.attr.colorOnSurfaceVariant)

        // When inside immersive Dashboard, the Home button displays a Home icon so one tap closes Dashboard back to Native Home
        binding.dockBtnHome.setImageResource(
            if (dest == Dest.DASHBOARD) R.drawable.ic_home_24 else R.drawable.ic_dashboard_24
        )
        binding.dockOrbIcon.setImageResource(
            when (dest) {
                Dest.DASHBOARD -> R.drawable.ic_dashboard_24
                Dest.HOME_NATIVE -> R.drawable.ic_home_24
                Dest.LOGS -> R.drawable.ic_terminal_24
                Dest.SETTINGS -> R.drawable.ic_settings_24
                Dest.FILES -> R.drawable.ic_folder_24
            }
        )

        styleDockButton(binding.dockBtnHome, dest == Dest.DASHBOARD || dest == Dest.HOME_NATIVE, activeBg, activeFg, normalFg)
        styleDockButton(binding.dockBtnLogs, dest == Dest.LOGS, activeBg, activeFg, normalFg)
        styleDockButton(binding.dockBtnSettings, dest == Dest.SETTINGS, activeBg, activeFg, normalFg)
        styleDockButton(binding.dockBtnFiles, dest == Dest.FILES, activeBg, activeFg, normalFg)
    }

    private fun styleDockButton(btn: ImageButton, active: Boolean, activeBg: Int, activeFg: Int, normalFg: Int) {
        btn.imageTintList = ColorStateList.valueOf(if (active) activeFg else normalFg)
        btn.background = if (active) {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activeBg)
            }
        } else {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
            }
        }
    }

    fun updateStatusDot(active: Boolean, ready: Boolean, stopping: Boolean) {
        val colorRes = when {
            active && ready && !stopping -> R.color.status_running
            active -> R.color.status_busy
            else -> R.color.status_stopped
        }
        val surface = MaterialColors.getColor(host, com.google.android.material.R.attr.colorSurfaceContainerHighest)
        binding.dockOrbStatusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ContextCompat.getColor(context, colorRes))
            setStroke(dp(1.5f).roundToInt().coerceAtLeast(1), surface)
        }
    }

    private fun cancelIdleDim() {
        handler.removeCallbacks(idleDimRunnable)
        host.animate().cancel()
        host.alpha = 1f
    }

    private fun scheduleIdleDim() {
        handler.removeCallbacks(idleDimRunnable)
        handler.postDelayed(idleDimRunnable, 3200L)
    }

    fun release() {
        handler.removeCallbacks(idleDimRunnable)
        springX?.cancel()
        springY?.cancel()
    }
}
