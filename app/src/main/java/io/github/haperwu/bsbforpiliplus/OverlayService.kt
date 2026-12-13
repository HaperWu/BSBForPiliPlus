package io.github.haperwu.bsbforpiliplus

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import io.github.haperwu.bsbforpiliplus.ui.data.Keys
import io.github.haperwu.bsbforpiliplus.ui.data.Settings
import org.json.JSONArray

/**
 * Draws the SponsorBlock segments of the current video as coloured marks on a thin strip that sits
 * over PiliPlus' progress bar.
 *
 * <p>Why an accessibility service: PiliPlus renders its player with Flutter, so nothing inside that
 * window can be modified from the outside. An accessibility overlay window is the only way to draw
 * *over* another app's window without asking for `SYSTEM_ALERT_WINDOW`; the strip is
 * `TYPE_ACCESSIBILITY_OVERLAY`, never focusable and never touchable, so it cannot steal input.
 *
 * <p>The data comes from [Settings] (`cur_*` keys), which the hook side refreshes through the
 * `…CURRENT` broadcast roughly every 1.5 s while something is playing.
 */
class OverlayService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var view: MarkerView? = null
    private var params: WindowManager.LayoutParams? = null

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        handler.post(tick)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        detach()
        super.onDestroy()
    }

    private fun refresh() {
        val settings = Settings.get(this)
        if (!settings.overlayEnabled) {
            detach()
            return
        }
        val durationMs = settings.prefs.getLong(Keys.CUR_DURATION_MS, 0L)
        val segmentsJson = settings.prefs.getString(Keys.CUR_SEGMENTS, null)
        val posMs = settings.prefs.getLong(Keys.CUR_POS_MS, 0L)
        val ts = settings.prefs.getLong(Keys.CUR_TS, 0L)
        val foreground = settings.prefs.getBoolean(Keys.CUR_FG, false)
        val now = System.currentTimeMillis()
        // Only draw while PiliPlus is actually on screen: the hook reports its activity lifecycle.
        if (!foreground || durationMs <= 0L || ts <= 0L || now - ts > STALE_MS || segmentsJson.isNullOrBlank()) {
            detach()
            return
        }
        val segments = parseSegments(segmentsJson)
        if (segments.isEmpty()) {
            detach()
            return
        }
        // The hook only reports a position every few ticks; extrapolate so the playhead moves.
        val position = (posMs + (now - ts).coerceIn(0L, 3000L)).coerceIn(0L, durationMs)
        attach(settings, segments, position, durationMs)
    }

    private fun attach(settings: Settings, segments: List<Mark>, positionMs: Long, durationMs: Long) {
        val wm = windowManager ?: return
        var marker = view
        if (marker == null) {
            marker = MarkerView(this)
            val heightPx = dp(settings.overlayHeightDp.coerceIn(2, 20))
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                heightPx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                y = dp(settings.overlayBottomDp.coerceIn(0, 400))
                alpha = settings.overlayOpacity.coerceIn(10, 100) / 100f
            }
            runCatching { wm.addView(marker, lp) }
                .onFailure {
                    XLog.e("overlay attach failed", it)
                    return
                }
            view = marker
            params = lp
        }
        // Live-adjust height/offset/alpha without recreating the window.
        params?.let { lp ->
            val heightPx = dp(settings.overlayHeightDp.coerceIn(2, 20))
            val y = dp(settings.overlayBottomDp.coerceIn(0, 400))
            val alpha = settings.overlayOpacity.coerceIn(10, 100) / 100f
            if (lp.height != heightPx || lp.y != y || lp.alpha != alpha) {
                lp.height = heightPx
                lp.y = y
                lp.alpha = alpha
                runCatching { wm.updateViewLayout(marker, lp) }
            }
        }
        marker.setData(segments, positionMs, durationMs, settings.overlayPlayhead)
    }

    private fun detach() {
        val marker = view ?: return
        runCatching { windowManager?.removeView(marker) }
        view = null
        params = null
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics,
    ).toInt()

    private fun parseSegments(json: String): List<Mark> = runCatching {
        val array = JSONArray(json)
        buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val start = item.optLong("startMs", -1L)
                val end = item.optLong("endMs", -1L)
                if (start < 0L || end <= start) {
                    continue
                }
                add(Mark(start, end, item.optString("category"), item.optString("actionType")))
            }
        }
    }.getOrElse { emptyList() }

    /** One segment, already in milliseconds. */
    data class Mark(
        val startMs: Long,
        val endMs: Long,
        val category: String,
        val actionType: String,
    )

    private class MarkerView(context: Context) : View(context) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private var marks: List<Mark> = emptyList()
        private var positionMs = 0L
        private var durationMs = 0L
        private var playhead = true

        fun setData(marks: List<Mark>, positionMs: Long, durationMs: Long, playhead: Boolean) {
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
            val radius = h / 2f
            for (mark in marks) {
                val left = (mark.startMs.toFloat() / durationMs) * w
                val right = (mark.endMs.toFloat() / durationMs) * w
                val width = (right - left).coerceAtLeast(h * 0.8f)
                rect.set(left, 0f, (left + width).coerceAtMost(w), h)
                paint.color = colorFor(mark)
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

        private fun colorFor(mark: Mark): Int = when (mark.category) {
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

    private companion object {
        const val REFRESH_MS = 400L
        const val STALE_MS = 20_000L
    }
}
