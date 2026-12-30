package dev.subflow.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextUtils
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

@SuppressLint("ClickableViewAccessibility")
internal class SubtitleOverlay(context: Context, private val settings: SubFlowSettings) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        title = "SubFlow subtitles"
    }
    private val panel = GradientDrawable().apply { cornerRadius = dp(6).toFloat() }
    private val history = SubtitleHistory()
    private var pressed = false
    private val view = LinearLayout(context).apply {
        background = panel
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(7), dp(12), dp(7))
    }
    private val captions = List(5) {
        TextView(context).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(2).toFloat(), 1f)
            setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            view.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
        }
    }
    private var attached = false

    init {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var x = 0
        var y = 0
        var dragging = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressed = true
                    downX = event.rawX
                    downY = event.rawY
                    x = params.x
                    y = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (dragging || abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        val bounds = travel()
                        params.x = (x + dx).roundToInt().coerceIn(bounds.left, bounds.right)
                        params.y = (y + dy).roundToInt().coerceIn(bounds.top, bounds.bottom)
                        windows.updateViewLayout(view, params)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pressed = false
                    if (dragging) {
                        val bounds = travel()
                        settings.horizontal = (params.x - bounds.left).toFloat() / bounds.width().coerceAtLeast(1)
                        settings.vertical = (params.y - bounds.top).toFloat() / bounds.height().coerceAtLeast(1)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performClick()
                    }
                }
            }
            true
        }
    }

    fun show(startMs: Long, text: String, onFrame: () -> Unit) {
        if (!history.update(startMs, text, settings.subtitleCount)) return
        refresh()
        if (!attached) {
            windows.addView(view, params)
            attached = true
        }
        view.postOnAnimation(onFrame)
    }

    fun refresh() {
        panel.setColor(Color.argb(settings.opacity * 255 / 100, 15, 15, 15))
        val screen = usableScreen()
        val width = minOf(dp(620), (screen.width() - dp(16)).coerceAtLeast(1))
        val height = (screen.height() * .42f).roundToInt().coerceAtLeast(1)
        val contentWidth = (width - view.paddingLeft - view.paddingRight).coerceAtLeast(1)
        val contentHeight = (height - view.paddingTop - view.paddingBottom).coerceAtLeast(1)
        captions.forEach { it.textSize = settings.fontSize.toFloat() }
        val line = captions.first().lineHeight.coerceAtLeast(1) + dp(2)
        val gap = dp(4)
        val stored = history.visible(settings.subtitleCount)
        val budget = SubtitleRowBudget(contentHeight, line, gap, stored.size)
        val entries = stored.takeLast(budget.rows)
        for (i in captions.indices.reversed()) {
            val caption = captions[i]
            caption.visibility = if (i < entries.size) View.VISIBLE else View.GONE
            if (i >= entries.size) continue
            val newest = i == entries.lastIndex
            caption.setTextColor(if (newest) Color.WHITE else Color.rgb(223, 223, 223))
            caption.text = entries[i].text
            caption.maxLines = budget.limit(i)
            (caption.layoutParams as LinearLayout.LayoutParams).topMargin = if (i == 0) 0 else gap
            caption.measure(atMost(contentWidth), atMost(contentHeight))
            budget.consume(caption.lineCount.coerceIn(1, caption.maxLines))
        }
        view.measure(atMost(width), atMost(height))
        val bounds = travel()
        if (pressed && attached) {
            params.x = params.x.coerceIn(bounds.left, bounds.right)
            params.y = params.y.coerceIn(bounds.top, bounds.bottom)
        } else {
            params.x = bounds.left + (bounds.width() * settings.horizontal).roundToInt()
            params.y = bounds.top + (bounds.height() * settings.vertical).roundToInt()
        }
        if (attached) windows.updateViewLayout(view, params)
    }

    fun close() {
        history.clear()
        captions.forEach { it.text = "" }
        if (attached) windows.removeViewImmediate(view)
        attached = false
    }

    private fun atMost(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.AT_MOST)

    private fun travel(): Rect {
        val screen = usableScreen()
        val margin = dp(8)
        val left = screen.left + margin
        val top = screen.top + margin
        return Rect(left, top, (screen.right - margin - view.measuredWidth).coerceAtLeast(left),
            (screen.bottom - margin - view.measuredHeight).coerceAtLeast(top))
    }

    @Suppress("DEPRECATION")
    private fun usableScreen(): Rect {
        if (Build.VERSION.SDK_INT < 30) {
            val metrics = android.util.DisplayMetrics()
            windows.defaultDisplay.getMetrics(metrics)
            return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        val metrics = windows.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        return Rect(insets.left, insets.top, metrics.bounds.width() - insets.right, metrics.bounds.height() - insets.bottom)
    }

    private fun dp(value: Int) = (value * density).roundToInt()
}
