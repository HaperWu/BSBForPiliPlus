package io.github.haperwu.bsbforpiliplus

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout

/**
 * Draws the SponsorBlock marks for the current video on a thin strip over PiliPlus' progress bar.
 *
 * <p>This runs **inside** the hooked process, so it does not need an accessibility service or
 * `SYSTEM_ALERT_WINDOW`: on every `Activity#onResume` we take the activity's `DecorView` (a
 * `FrameLayout`) and add a plain child view to it. The view is not clickable, not focusable and not
 * a11y relevant, so all input still goes to Flutter underneath.
 *
 * <p>Data comes straight from {@link SkipEngine} (same process, no broadcast round trip), and the
 * look is configured through {@link Prefs}, which already receives the module UI settings via the
 * `…SETTINGS` broadcast.
 */
object DecorOverlay {

    private const val TAG = "bsb_overlay"
    private const val REFRESH_MS = 300L

    private val handler = Handler(Looper.getMainLooper())
    private val markers = ArrayList<MarkerView>()
    private var looping = false

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            if (markers.isEmpty()) {
                looping = false
                return
            }
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    /** Adds the strip to [activity]'s DecorView (idempotent per decor view). */
    @JvmStatic
    fun attach(activity: Activity) {
        val decor = decorOf(activity) ?: return
        if (decor.findViewWithTag<View>(TAG) == null) {
            val marker = MarkerView(activity)
            marker.tag = TAG
            runCatching { decor.addView(marker, layoutParams(activity)) }
                .onSuccess {
                    markers.add(marker)
                    XLog.i("overlay strip added to ${activity.javaClass.simpleName} decorView")
                }
                .onFailure { XLog.e("overlay addView failed", it) }
        }
        startLoop()
    }

    /** Removes the strip from [activity]; the view belongs to that activity's decor view. */
    @JvmStatic
    fun detach(activity: Activity) {
        val decor = decorOf(activity) ?: return
        val marker = decor.findViewWithTag<View>(TAG) ?: return
        (marker as? MarkerView)?.let { markers.remove(it) }
        runCatching { decor.removeView(marker) }
    }

    @JvmStatic
    fun detachAll() {
        for (marker in markers.toList()) {
            runCatching { (marker.parent as? ViewGroup)?.removeView(marker) }
        }
        markers.clear()
        handler.removeCallbacks(tick)
        looping = false
    }

    private fun decorOf(activity: Activity): ViewGroup? =
        runCatching { activity.window?.decorView as? ViewGroup }.getOrNull()

    private fun startLoop() {
        if (!looping) {
            looping = true
            handler.post(tick)
        }
    }

    private fun refresh() {
        val prefs = Prefs.get()
        val engine = SkipEngine.get()
        val enabled = prefs.overlayEnabled()
        val segments = if (enabled) engine.overlaySegments() else emptyList()
        val durationMs = engine.overlayDurationMs()
        val positionMs = engine.overlayPositionMs()
        val show = enabled && durationMs > 0L && segments.isNotEmpty()

        val iterator = markers.iterator()
        while (iterator.hasNext()) {
            val marker = iterator.next()
            if (marker.parent == null) {
                iterator.remove()
                continue
            }
            if (!show) {
                marker.visibility = View.GONE
                continue
            }
            marker.visibility = View.VISIBLE
            marker.alpha = prefs.overlayOpacity() / 100f

            val heightPx = dp(marker.context, prefs.overlayHeightDp())
            val bottomPx = dp(marker.context, prefs.overlayBottomDp()) + navigationBarHeight(marker)
            val lp = marker.layoutParams
            if (lp is FrameLayout.LayoutParams && (lp.height != heightPx || lp.bottomMargin != bottomPx)) {
                lp.height = heightPx
                lp.bottomMargin = bottomPx
                marker.layoutParams = lp
            }
            marker.setData(segments, positionMs, durationMs, prefs.overlayPlayhead())
        }
    }

    private fun layoutParams(activity: Activity): FrameLayout.LayoutParams {
        val prefs = Prefs.get()
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(activity, prefs.overlayHeightDp()),
            Gravity.BOTTOM,
        ).apply { bottomMargin = dp(activity, prefs.overlayBottomDp()) }
    }

    /** The navigation bar overlaps the decor view on gesture-nav devices; keep the strip above it. */
    private fun navigationBarHeight(view: View): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return 0
        }
        val insets = runCatching { view.rootWindowInsets }.getOrNull() ?: return 0
        return insets.getInsets(WindowInsets.Type.navigationBars()).bottom
    }

    private fun dp(context: Context, value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics,
    ).toInt()

    /** Thin strip of coloured marks; never draws anything for the whole-video markers. */
    private class MarkerView(context: Context) : View(context) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private var marks: List<Segment> = emptyList()
        private var positionMs = 0L
        private var durationMs = 0L
        private var playhead = true

        init {
            isClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            isSoundEffectsEnabled = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setWillNotDraw(false)
        }

        fun setData(marks: List<Segment>, positionMs: Long, durationMs: Long, playhead: Boolean) {
            this.marks = marks
            this.positionMs = positionMs
            this.durationMs = durationMs
            this.playhead = playhead
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (durationMs <= 0L) {
                return
            }
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) {
                return
            }
            val radius = h / 2f
            for (mark in marks) {
                if (mark.endMs <= mark.startMs) {
                    continue
                }
                val left = (mark.startMs.toFloat() / durationMs) * w
                val right = (mark.endMs.toFloat() / durationMs) * w
                val minWidth = h * 0.8f
                val drawWidth = (right - left).coerceAtLeast(minWidth)
                rect.set(left, 0f, (left + drawWidth).coerceAtMost(w), h)
                paint.color = colorFor(mark.category)
                paint.style = if (mark.actionType == "full") Paint.Style.STROKE else Paint.Style.FILL
                paint.strokeWidth = if (mark.actionType == "full") h * 0.35f else 0f
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
            if (playhead) {
                val x = (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) * w
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                canvas.drawRoundRect(
                    RectF(x - h * 0.35f, 0f, x + h * 0.35f, h),
                    radius,
                    radius,
                    paint,
                )
            }
        }

        private fun colorFor(category: String): Int = when (category) {
            "sponsor" -> 0xFF00C853.toInt()
            "selfpromo" -> 0xFFFFC107.toInt()
            "exclusive_access" -> 0xFF9C27B0.toInt()
            "interaction" -> 0xFF03A9F4.toInt()
            "poi_highlight" -> 0xFFFF5722.toInt()
            "intro", "outro", "preview" -> 0xFF78909C.toInt()
            "padding" -> 0xFF795548.toInt()
            "jumpscare" -> 0xFFF44336.toInt()
            "music_offtopic" -> 0xFF8BC34A.toInt()
            "aigc" -> 0xFFE91E63.toInt()
            else -> 0xFF9E9E9E.toInt()
        }
    }
}
