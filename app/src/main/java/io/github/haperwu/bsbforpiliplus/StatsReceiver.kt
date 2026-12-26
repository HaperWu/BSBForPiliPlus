package io.github.haperwu.bsbforpiliplus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.haperwu.bsbforpiliplus.ui.data.Keys
import io.github.haperwu.bsbforpiliplus.ui.data.Settings

/**
 * Receives the three broadcasts the hooked PiliPlus process sends to this package, and the
 * manual-skip action of the skip notification.
 *
 * - `…STATS`   → bump `stat_*` counters (read by the stats card)
 * - `…CURRENT` → remember what is playing, so the UI can show the resolved cid/bvid and segments
 * - `…SKIP_NOW` (from the notification) → forward `…SKIP_NOW_NATIVE` back into PiliPlus, where the
 *   dynamically registered receiver calls `SkipEngine.requestManualSkip()`
 *
 * Declared in the manifest, so it must stay `exported`: the sender is the PiliPlus process, which has
 * a different uid.
 */
class StatsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val settings = Settings.get(context)
        when (intent.action) {
            Settings.ACTION_STATS -> handleStats(settings, intent)
            Settings.ACTION_CURRENT -> handleCurrent(settings, intent)
            Settings.ACTION_SKIP_NOW -> forwardSkip(context)
            Settings.ACTION_SETTINGS -> forwardSettings(context, intent)

            Settings.ACTION_SETTINGS_REQUEST -> settings.push()

            Settings.ACTION_FOREGROUND -> settings.prefs.edit()
                .putBoolean(Keys.CUR_FG, intent.getBooleanExtra("foreground", false))
                .apply()

            Settings.ACTION_SKIP_TO -> forwardSkipTo(context, intent)

            Settings.ACTION_CALIBRATE -> {
                val dp = intent.getIntExtra("dp", -1)
                if (dp >= 0) {
                    settings.putInt(Keys.OVERLAY_BOTTOM_DP, dp)
                    val layout = intent.getStringExtra("layout")
                    // "始终置底" never stores a bottom profile any more: that mode ignores offsets.
                    if (!layout.isNullOrEmpty() && !layout.startsWith("bottom|")) {
                        settings.overlayProfiles = settings.mergeProfile(layout, dp)
                    }
                } else {
                    // negative value = the host gave up waiting for input
                    settings.overlayCalibrating = false
                }
                settings.push()
            }
        }
    }

    private fun handleStats(settings: Settings, intent: Intent) {
        val savedMs = intent.getLongExtra("savedMs", 0L)
        val kind = intent.getStringExtra("kind").orEmpty()
        settings.prefs.edit().apply {
            when (kind) {
                "skip" -> {
                    putInt(Keys.STAT_SKIP, settings.skipCount + 1)
                    putLong(Keys.STAT_SAVED_MS, settings.savedMs + savedMs)
                }

                "mute" -> putInt(Keys.STAT_MUTE, settings.muteCount + 1)
            }
        }.apply()
    }

    private fun handleCurrent(settings: Settings, intent: Intent) {
        settings.prefs.edit().apply {
            putLong(Keys.CUR_CID, intent.getLongExtra("cid", 0L))
            putString(Keys.CUR_BVID, intent.getStringExtra("bvid").orEmpty())
            putString(Keys.CUR_TITLE, intent.getStringExtra("title").orEmpty())
            putString(Keys.CUR_ARTIST, intent.getStringExtra("artist").orEmpty())
            putLong(Keys.CUR_DURATION_MS, intent.getLongExtra("durationMs", 0L))
            putLong(Keys.CUR_POS_MS, intent.getLongExtra("positionMs", 0L))
            putString(Keys.CUR_SEGMENTS, intent.getStringExtra("segments").orEmpty())
            putLong(Keys.CUR_TS, System.currentTimeMillis())
        }.apply()
        settings.makeReadable()
    }

    /** "Jump to this position" requested from the segment list in the UI. */
    private fun forwardSettings(context: Context, intent: Intent) {
    val kv = intent.getStringExtra("kv") ?: return
    val forward = Intent(Settings.ACTION_SETTINGS_NATIVE)
        .setPackage(Settings.TARGET_PKG)
        .putExtra("kv", kv)
    runCatching { context.sendBroadcast(forward) }
}

private fun forwardSkipTo(context: Context, intent: Intent) {
        val forward = Intent(Settings.ACTION_SKIP_TO_NATIVE).setPackage(Settings.TARGET_PKG)
            .putExtra("positionMs", intent.getLongExtra("positionMs", 0L))
        runCatching { context.sendBroadcast(forward) }
    }

    private fun forwardSkip(context: Context) {
        val forward = Intent(Settings.ACTION_SKIP_NOW_NATIVE).setPackage(Settings.TARGET_PKG)
        runCatching { context.sendBroadcast(forward) }
    }
}
