package io.github.haperwu.bsbforpiliplus

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.FrameLayout

/**
 * Draws the SponsorBlock marks for the current video as a thin strip inside PiliPlus' own window.
 *
 * <p>The module runs in the hooked process, so this needs neither an accessibility service nor
 * `SYSTEM_ALERT_WINDOW`: on `Activity#onResume` we add a plain child view to the decor view and
 * remove it again in `onPause`. The view is not clickable, not focusable and not a11y relevant, so
 * every touch still reaches Flutter underneath.
 *
 * <p>Alignment: PiliPlus' progress bar is a Flutter widget, so it has no `View` bounds of its own —
 * but Flutter does publish a semantics tree, and its slider shows up there as an
 * `android.widget.SeekBar` node (content description like `1%, 进度条`). [isEnabled] is forced to
 * `true` for this process (see `MainHook`), which makes Flutter build that tree, and the provider
 * gives us the bar's exact screen rect. The strip is parked on top of it; if the node is missing
 * (older PiliPlus, player without semantics) we fall back to the configured bottom offset.
 */
object DecorOverlay {

    private const val TAG = "bsb_overlay"
    private const val REFRESH_MS = 300L
    private const val SEEK_LOOKUP_MS = 500L

    private val handler = Handler(Looper.getMainLooper())
    private val markers = ArrayList<MarkerView>()
    private var looping = false

    /** Last known progress-bar rect, in decor coordinates; kept while the controls are hidden. */
    private var seekRect: Rect? = null
    private var seekDecor: ViewGroup? = null
    private var lastSeekLookup = 0L
    private var reportedAlignment = false
    private var lastDiag = 0L
    private var semanticsForced = false
    private var calibrationDp: Int? = null

    /** Which container the current calibration belongs to, see {@link #layoutKey}. */
    private var lastLayoutKey: String? = null
    private var lastDecor: ViewGroup? = null
    private var touchedDecor: ViewGroup? = null
    private var lastNudge = 0L
    private var wasCalibrating = false
    private var calibrationIdleReported = false
    private var forceAttempts = 0
    private var dumpBudget = 0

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

    /** Adds the strip to [activity]'s decor view (idempotent per decor view). */
    @JvmStatic
    fun attach(activity: Activity) {
        SkipEngine.APP_CONTEXT = activity.applicationContext
        Prefs.get().reload()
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

    /**
     * Moves the strip while calibration is armed and reports whether the key was consumed.
     *
     * <p>Flutter draws its progress bar, so there is no view to measure; the honest way to line the
     * strip up is to let the user move it by eye with the volume keys (no touch goes to the video,
     * and the value is pushed back to the module for persistence).
     */
    @JvmStatic
    fun nudge(deltaDp: Int): Boolean {
        val prefs = Prefs.get()
        if (!prefs.overlayCalibrating()) {
            return false
        }
        // "始终置底" is fixed to the window edge; the volume keys stay ordinary volume keys there.
        if (prefs.overlayMode() == "bottom") {
            return false
        }
        val key = touchedDecor?.let { layoutKey(it, prefs) } ?: lastLayoutKey
        val base = calibrationDp ?: prefs.overlayBottomDp(key)
        val value = (base + deltaDp).coerceIn(0, 600)
        calibrationDp = value
        lastNudge = android.os.SystemClock.elapsedRealtime()
        calibrationIdleReported = false
        val context = SkipEngine.currentContext() ?: return true
        android.widget.Toast.makeText(context, "色带距底部 $value dp", android.widget.Toast.LENGTH_SHORT)
            .show()
        runCatching {
            val intent = android.content.Intent(Prefs.MODULE_PKG + ".CALIBRATE")
                .setPackage(Prefs.MODULE_PKG)
                .putExtra("dp", value)
            if (key != null) {
                intent.putExtra("layout", key)
            }
            context.sendBroadcast(intent)
        }
        XLog.i("calibration: offset $value dp on " + (key ?: "unknown layout"))
        return true
    }

    @JvmStatic
    fun detachAll() {
        for (marker in markers.toList()) {
            runCatching { (marker.parent as? ViewGroup)?.removeView(marker) }
        }
        markers.clear()
        handler.removeCallbacks(tick)
        looping = false
        seekRect = null
        seekDecor = null
    }

    private fun decorOf(activity: Activity): ViewGroup? =
        runCatching { activity.window?.decorView as? ViewGroup }.getOrNull()

    private fun startLoop() {
        if (!looping) {
            looping = true
            handler.post(tick)
        }
    }

    /** Safety net: a forgotten calibration would keep hijacking the volume keys. */
    private fun stopIdleCalibration(prefs: Prefs, now: Long) {
        if (!prefs.overlayCalibrating() || now - lastNudge < 120_000L) {
            return
        }
        if (calibrationIdleReported) {
            return
        }
        calibrationIdleReported = true
        val context = SkipEngine.currentContext() ?: return
        runCatching {
            context.sendBroadcast(
                android.content.Intent(Prefs.MODULE_PKG + ".CALIBRATE")
                    .setPackage(Prefs.MODULE_PKG)
                    .putExtra("dp", -1),
            )
        }
        XLog.i("calibration idle for 2 minutes, disarming")
    }

    private fun refresh() {
        val prefs = Prefs.get()
        val engine = SkipEngine.get()
        val calibrating = prefs.overlayCalibrating()
        val now = android.os.SystemClock.elapsedRealtime()
        if (calibrating && !wasCalibrating) {
            // Calibration was just armed (possibly before this process started, so lastNudge is 0):
            // start the idle clock now instead of treating boot time as the last nudge.
            lastNudge = now
        }
        wasCalibrating = calibrating
        stopIdleCalibration(prefs, now)
        val enabled = prefs.overlayEnabled()
        val segments = if (enabled) engine.overlaySegments() else emptyList()
        val durationMs = engine.overlayDurationMs()
        val positionMs = engine.overlayPositionMs()
        val show = enabled && durationMs > 0L && segments.isNotEmpty()

        val iterator = markers.iterator()
        while (iterator.hasNext()) {
            val marker = iterator.next()
            val decor = marker.parent as? ViewGroup
            if (decor == null) {
                iterator.remove()
                continue
            }
            if (!show) {
                marker.visibility = View.GONE
                continue
            }
            marker.visibility = View.VISIBLE
            marker.alpha = prefs.overlayOpacity() / 100f
            place(decor, marker, prefs)
            marker.setData(segments, positionMs, durationMs, prefs.overlayPlayhead())
        }
    }

    /** Sits the strip on the real progress bar when we can find it, else on the configured offset. */
    /**
     * Layout identity used to keep one calibrated offset per container: the upright player uses the
     * user chosen mode (detail page vs. immersive), landscape always means the immersive one.
     */
    private fun layoutKey(decor: View, prefs: Prefs = Prefs.get()): String {
        val landscape = decor.width > decor.height
        val declared = prefs.overlayMode()
        if (declared == "bottom") {
            return "bottom|${decor.width}x${decor.height}"
        }
        val immersive = if (declared == "auto") {
            // The player hides the status bar when it takes over the screen, which is the only signal
            // Java gets about which of the two upright layouts is on screen right now.
            landscape || !statusBarVisible(decor)
        } else {
            landscape || declared == "full"
        }
        return (if (immersive) "full" else "page") + "|${decor.width}x${decor.height}"
    }

    private fun statusBarVisible(view: View): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            return true
        }
        return runCatching {
            val insets = view.rootWindowInsets ?: return@runCatching true
            insets.isVisible(android.view.WindowInsets.Type.statusBars())
        }.getOrDefault(true)
    }

    /** Drops the live calibration when the container changes, so each layout keeps its own value. */
    private fun syncLayout(decor: ViewGroup, prefs: Prefs) {
        val key = layoutKey(decor, prefs)
        if (key == lastLayoutKey && lastDecor === decor) {
            return
        }
        val calibrated = calibrationDp
        calibrationDp = null
        lastLayoutKey = key
        lastDecor = decor
        XLog.i("layout is now " + key + (if (calibrated != null) " (calibrated offset $calibrated dp)" else ""))
    }

    private fun place(decor: ViewGroup, marker: MarkerView, prefs: Prefs) {
        syncLayout(decor, prefs)
        touchedDecor = decor
        val heightPx = dp(marker.context, prefs.overlayHeightDp())
        val pinned = prefs.overlayMode() == "bottom"
        val lp = marker.layoutParams as? FrameLayout.LayoutParams ?: return
        if (pinned) {
            // 始终置底：直接贴父容器下沿（FrameLayout 的 BOTTOM 重力会避开 DecorView 的 padding）。
            // 不走校准值、不走历史存档，所以任何时候都在底部。
            if (lp.gravity != Gravity.BOTTOM || lp.height != heightPx ||
                lp.topMargin != 0 || lp.bottomMargin != 0
            ) {
                lp.gravity = Gravity.BOTTOM
                lp.height = heightPx
                lp.topMargin = 0
                lp.bottomMargin = 0
                marker.layoutParams = lp
            }
            return
        }
        val manual = calibrationDp
        // Only a live calibration may override the measured bar; a pinned strip never reads it.
        val bar: Rect? = if (manual == null) progressBarRect(decor) else null
        if (!reportedAlignment && bar != null) {
            reportedAlignment = true
            XLog.i("aligned to the progress bar at $bar")
        }
        val topPx = if (bar != null && bar.height() > 0) {
            bar.centerY() - heightPx / 2
        } else {
            val fallbackFromBottom = dp(marker.context, manual ?: prefs.overlayBottomDp(layoutKey(decor, prefs))) +
                navigationBarHeight(marker)
            decor.height - fallbackFromBottom - heightPx
        }
        if (lp.gravity != Gravity.TOP || lp.height != heightPx ||
            lp.topMargin != topPx || lp.bottomMargin != 0
        ) {
            lp.gravity = Gravity.TOP
            lp.height = heightPx
            lp.topMargin = topPx
            lp.bottomMargin = 0
            marker.layoutParams = lp
        }
    }

    /**
     * Screen rect of PiliPlus' progress bar, translated into decor coordinates.
     *
     * <p>Flutter publishes the slider as a semantics node of class `android.widget.SeekBar`; we walk
     * the provider of the `FlutterView` looking for it. Lookups are throttled and the last hit is
     * cached, because PiliPlus hides the whole control bar (and with it the node) after a few
     * seconds of playback.
     */
    private fun progressBarRect(decor: ViewGroup): Rect? {
        val now = android.os.SystemClock.elapsedRealtime()
        if (seekDecor !== decor) {
            seekDecor = decor
            seekRect = null
            lastSeekLookup = 0L
        }
        if (now - lastSeekLookup < SEEK_LOOKUP_MS) {
            return seekRect
        }
        lastSeekLookup = now
        val semanticsView = findSemanticsView(decor)
        if (semanticsView == null) {
            diag("no view with an AccessibilityNodeProvider under ${decor.javaClass.simpleName}")
            return seekRect
        }
        val provider = runCatching { semanticsView.accessibilityNodeProvider }.getOrNull()
        if (provider == null) {
            diag("provider null on ${semanticsView.javaClass.name}")
            return seekRect
        }
        // Flutter publishes its semantics tree under virtual id 0, not under HOST_VIEW_ID.
        val roots = listOf(0, AccessibilityNodeProvider.HOST_VIEW_ID)
        for (id in roots) {
            val root = runCatching { provider.createAccessibilityNodeInfo(id) }.getOrNull()
            if (root == null) {
                diag("root node $id is null")
                continue
            }
            val node = findSeekBar(root, 0)
            if (node != null) {
                return remember(node, decor)
            }
            diag("root node $id has ${root.childCount} children, no slider")
            if (id == 0) {
                for (probe in listOf("返回", "发弹幕", "播放")) {
                    val hits = runCatching {
                        provider.findAccessibilityNodeInfosByText(probe, 0)?.toList().orEmpty()
                    }.getOrDefault(emptyList())
                    XLog.i("probe \"$probe\" -> ${hits.size}: " + hits.take(3).joinToString { "${it.className}/${it.text}/${it.contentDescription}" })
                }
            }
            forceSemantics()
            if (System.getenv("BSB_DUMP") != null || dumpBudget > 0) {
                dumpBudget--
                dumpTree(root, 0, StringBuilder())
            }
        }
        for (text in listOf("进度条", "进度", "%")) {
            val hits = runCatching {
                provider.findAccessibilityNodeInfosByText(text, 0)?.toList().orEmpty()
            }.getOrDefault(emptyList())
            for (hit in hits) {
                if (hit.className?.toString() == "android.widget.SeekBar") {
                    return remember(hit, decor)
                }
            }
            diag("findByText(\"$text\") -> ${hits.size} hits")
        }
        return seekRect
    }

    private fun remember(node: android.view.accessibility.AccessibilityNodeInfo, decor: ViewGroup): Rect? {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val location = IntArray(2)
        decor.getLocationOnScreen(location)
        rect.offset(-location[0], -location[1])
        if (rect.height() > 0 && rect.width() > 0 && rect.top >= 0) {
            if (seekRect != rect) {
                XLog.i("progress bar rect $rect (${node.className} \"${node.contentDescription}\")")
            }
            seekRect = Rect(rect)
        }
        return seekRect
    }

    private fun dumpTree(node: android.view.accessibility.AccessibilityNodeInfo, depth: Int, out: StringBuilder) {
        if (depth > 8) {
            return
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        XLog.i(
            "sem ${"  ".repeat(depth)}${node.className} desc=\"${node.contentDescription}\" text=\"${node.text}\" $rect",
        )
        for (i in 0 until node.childCount) {
            runCatching { node.getChild(i) }?.getOrNull()?.let { dumpTree(it, depth + 1, out) }
        }
    }

    /**
     * Flutter builds semantics only after the accessibility state changes; faking
     * `AccessibilityManager#isEnabled` alone leaves the tree empty. The bridge object is captured in
     * {@code MainHook} while Flutter registers it, so we can simply tell it "accessibility is on".
     */
    private fun forceSemantics() {
        if (semanticsForced || forceAttempts >= 3) {
            return
        }
        forceAttempts++
        if (forceAttempts >= 3) {
            semanticsForced = true
        }
        var signalled = 0
        for (listener in MainHook.A11Y_LISTENERS.toList()) {
            val method = runCatching {
                listener.javaClass.methods.firstOrNull { it.name == "onAccessibilityStateChanged" }
            }.getOrNull() ?: continue
            runCatching { method.invoke(listener, true) }
                .onSuccess {
                    signalled++
                    XLog.i("accessibility listener ${listener.javaClass.name} -> true")
                }
                .onFailure { XLog.e("accessibility listener call failed", it) }
        }
        XLog.i("signalled $signalled accessibility listener(s) to build semantics")
    }

    private fun diag(message: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastDiag < 10_000L) {
            return
        }
        lastDiag = now
        XLog.i("progress bar lookup: $message")
    }

    private fun findSeekBar(node: android.view.accessibility.AccessibilityNodeInfo?, depth: Int):
        android.view.accessibility.AccessibilityNodeInfo? {
        if (node == null || depth > 24) {
            return null
        }
        val className = node.className?.toString()
        if (className == "android.widget.SeekBar" || className == "android.widget.ProgressBar") {
            val text = node.contentDescription?.toString().orEmpty()
            // PiliPlus labels it "<n>%, 进度条"; a bare Slider elsewhere is still good enough.
            if (text.contains("进度") || text.contains("%")) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            val hit = findSeekBar(child, depth + 1)
            if (hit != null) {
                return hit
            }
        }
        return null
    }

    /**
     * The view that publishes a semantics tree — Flutter's view, whatever its class got renamed to.
     *
     * <p>R8 renames the embedding classes in a minified host, so matching `io.flutter...FlutterView`
     * is not reliable; having an `AccessibilityNodeProvider` is the actual property we need.
     */
    private fun findSemanticsView(view: View): View? {
        if (runCatching { view.accessibilityNodeProvider }.getOrNull() != null) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val hit = findSemanticsView(view.getChildAt(i))
                if (hit != null) {
                    return hit
                }
            }
        }
        return null
    }

    private fun layoutParams(activity: Activity): FrameLayout.LayoutParams {
        val prefs = Prefs.get()
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(activity, prefs.overlayHeightDp()),
            Gravity.TOP,
        )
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
