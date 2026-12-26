package io.github.haperwu.bsbforpiliplus.ui.data

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Shared preferences file shared with the hook side.
 *
 * The Xposed entry point reads the very same file through [de.robv.android.xposed.XSharedPreferences]
 * (`Prefs.java`), so every key name below is a wire contract between the two processes:
 * never rename a key without updating `Prefs.java` in the same commit.
 */
object Keys {
    const val FILE = "config"

    const val ENABLE = "enable"
    const val SKIP_MODE = "skip_mode"                 // auto | manual | off
    const val CATEGORY_OPTIONS = "cat_options"        // sponsor:2;intro:0;...
    const val MIN_DURATION_MS = "min_duration_ms"

    const val NOTICE_ENABLED = "notice_enabled"
    const val NOTICE_DURATION_MS = "notice_duration_ms"
    const val ADVANCE_NOTICE_MS = "advance_notice_ms"
    const val NOTICE_STYLE = "notice_style"           // full | mini
    const val SOUND_ENABLED = "sound_enabled"
    const val SOUND_VOLUME = "sound_volume"

    const val MUTE_SEGMENTS = "mute_segments"
    const val FULL_VIDEO = "full_video"
    const val MANUAL_SKIP_ON_FULL = "manual_skip_on_full"
    const val TRACK_VIEW = "track_view"

    const val SERVERS = "servers"
    const val USER_ID = "user_id"
    const val WHITELIST = "whitelist"                 // one uploader name per line
    const val UPLOADER_RULES = "uploader_rules"       // name|seconds|1 per line
    const val BINDINGS = "bindings"                   // cid=bvid per line
    const val VERBOSE = "verbose"
    /** Hide the launcher icon (toggles the LauncherAlias activity-alias). UI-only, never pushed. */
    const val HIDE_ICON = "hide_icon"

    // Overlay progress-bar markers (drawn into the host activity's DecorView, see DecorOverlay.kt)
    const val OVERLAY_ENABLED = "overlay_enabled"
    const val OVERLAY_BOTTOM_DP = "overlay_bottom_dp"
    const val OVERLAY_MODE = "overlay_mode"
    const val OVERLAY_PROFILES = "overlay_profiles"
    const val OVERLAY_HEIGHT_DP = "overlay_height_dp"
    const val OVERLAY_OPACITY = "overlay_opacity"
    const val OVERLAY_PLAYHEAD = "overlay_playhead"
    const val OVERLAY_CALIBRATING = "overlay_calibrating"

    const val STAT_SKIP = "stat_skip"
    const val STAT_SAVED_MS = "stat_saved_ms"
    const val STAT_MUTE = "stat_mute"
    const val STAT_CONTRIBUTED = "stat_contributed"

    const val CUR_CID = "cur_cid"
    const val CUR_BVID = "cur_bvid"
    const val CUR_TITLE = "cur_title"
    const val CUR_ARTIST = "cur_artist"
    const val CUR_SEGMENTS = "cur_segments"
    const val CUR_POS_MS = "cur_pos_ms"
    const val CUR_DURATION_MS = "cur_duration_ms"
    const val CUR_TS = "cur_ts"
    const val CUR_FG = "cur_fg"
}

enum class SkipMode(val wire: String, val label: String) {
    AUTO("auto", "自动跳过"),
    MANUAL("manual", "手动确认"),
    OFF("off", "全部关闭");

    companion object {
        fun fromWire(value: String?) = entries.firstOrNull { it.wire == value } ?: AUTO
    }
}

enum class NoticeStyle(val wire: String, val label: String) {
    FULL("full", "完整提示"),
    MINI("mini", "迷你提示");

    companion object {
        fun fromWire(value: String?) = entries.firstOrNull { it.wire == value } ?: FULL
    }
}

enum class CategoryAction(val value: Int, val label: String) {
    DISABLED(-1, "关闭"),
    PROMPT(0, "只提示"),
    MANUAL(1, "手动跳过"),
    AUTO(2, "自动跳过");

    companion object {
        fun fromValue(value: Int) = entries.firstOrNull { it.value == value } ?: DISABLED
    }
}

data class CategoryMeta(
    val id: String,
    val label: String,
    val actions: List<String>,
    val default: CategoryAction,
)

/** Mirrors `config.json` -> `categoryList` / `categorySupport` of the browser extension. */
object Categories {
    val all: List<CategoryMeta> = listOf(
        CategoryMeta("sponsor", "赞助推广", listOf("skip", "mute", "full"), CategoryAction.AUTO),
        CategoryMeta("selfpromo", "自我推广 / 引流", listOf("skip", "mute", "full"), CategoryAction.AUTO),
        CategoryMeta("exclusive_access", "付费内容", listOf("full"), CategoryAction.AUTO),
        CategoryMeta("interaction", "三连 / 关注 / 互动", listOf("skip", "mute"), CategoryAction.AUTO),
        CategoryMeta("poi_highlight", "高能看点", listOf("poi"), CategoryAction.PROMPT),
        CategoryMeta("intro", "片头", listOf("skip", "mute"), CategoryAction.PROMPT),
        CategoryMeta("outro", "片尾", listOf("skip", "mute"), CategoryAction.PROMPT),
        CategoryMeta("preview", "预览 / 回顾", listOf("skip", "mute"), CategoryAction.DISABLED),
        CategoryMeta("padding", "凑数 / 填充", listOf("skip"), CategoryAction.PROMPT),
        CategoryMeta("filler", "离题 / 闲话", listOf("skip", "mute"), CategoryAction.DISABLED),
        CategoryMeta("jumpscare", "惊吓片段", listOf("mute"), CategoryAction.DISABLED),
        CategoryMeta("music_offtopic", "非音乐部分", listOf("skip"), CategoryAction.DISABLED),
        CategoryMeta("aigc", "AIGC 生成内容", listOf("full"), CategoryAction.DISABLED),
    )

    fun label(id: String): String = all.firstOrNull { it.id == id }?.label ?: id

    fun defaults(): Map<String, CategoryAction> = all.associate { it.id to it.default }
}

data class UploaderRule(val name: String, val seconds: Int, val enabled: Boolean)

data class CurrentVideo(
    val cid: Long = 0L,
    val bvid: String = "",
    val title: String = "",
    val artist: String = "",
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val segments: List<CurrentSegment> = emptyList(),
    val ts: Long = 0L,
)

data class CurrentSegment(
    val category: String,
    val actionType: String,
    val startMs: Long,
    val endMs: Long,
    val uuid: String = "",
    val votes: Int = 0,
)

/**
 * Single source of truth for the module UI. Writes straight into the shared preferences file and
 * keeps it readable for the hooked process.
 */
class Settings(context: Context) {

    private val appContext = context.applicationContext
    val prefs: SharedPreferences = appContext.getSharedPreferences(Keys.FILE, Context.MODE_PRIVATE)

    var enable: Boolean
        get() = prefs.getBoolean(Keys.ENABLE, true)
        set(value) = put { putBoolean(Keys.ENABLE, value) }

    var mode: SkipMode
        get() = SkipMode.fromWire(prefs.getString(Keys.SKIP_MODE, null))
        set(value) = put { putString(Keys.SKIP_MODE, value.wire) }

    var minDurationMs: Int
        get() = prefs.getInt(Keys.MIN_DURATION_MS, 0)
        set(value) = put { putInt(Keys.MIN_DURATION_MS, value) }

    var noticeEnabled: Boolean
        get() = prefs.getBoolean(Keys.NOTICE_ENABLED, true)
        set(value) = put { putBoolean(Keys.NOTICE_ENABLED, value) }

    var noticeDurationMs: Int
        get() = prefs.getInt(Keys.NOTICE_DURATION_MS, 3000)
        set(value) = put { putInt(Keys.NOTICE_DURATION_MS, value) }

    var advanceNoticeMs: Int
        get() = prefs.getInt(Keys.ADVANCE_NOTICE_MS, 0)
        set(value) = put { putInt(Keys.ADVANCE_NOTICE_MS, value) }

    var noticeStyle: NoticeStyle
        get() = NoticeStyle.fromWire(prefs.getString(Keys.NOTICE_STYLE, null))
        set(value) = put { putString(Keys.NOTICE_STYLE, value.wire) }

    var soundEnabled: Boolean
        get() = prefs.getBoolean(Keys.SOUND_ENABLED, false)
        set(value) = put { putBoolean(Keys.SOUND_ENABLED, value) }

    var soundVolume: Int
        get() = prefs.getInt(Keys.SOUND_VOLUME, 40)
        set(value) = put { putInt(Keys.SOUND_VOLUME, value) }

    var muteSegments: Boolean
        get() = prefs.getBoolean(Keys.MUTE_SEGMENTS, true)
        set(value) = put { putBoolean(Keys.MUTE_SEGMENTS, value) }

    var fullVideo: Boolean
        get() = prefs.getBoolean(Keys.FULL_VIDEO, true)
        set(value) = put { putBoolean(Keys.FULL_VIDEO, value) }

    var manualSkipOnFull: Boolean
        get() = prefs.getBoolean(Keys.MANUAL_SKIP_ON_FULL, true)
        set(value) = put { putBoolean(Keys.MANUAL_SKIP_ON_FULL, value) }

    var trackView: Boolean
        get() = prefs.getBoolean(Keys.TRACK_VIEW, true)
        set(value) = put { putBoolean(Keys.TRACK_VIEW, value) }

    var verbose: Boolean
        get() = prefs.getBoolean(Keys.VERBOSE, false)
        set(value) = put { putBoolean(Keys.VERBOSE, value) }

    var hideIcon: Boolean
        get() = prefs.getBoolean(Keys.HIDE_ICON, false)
        set(value) = put { putBoolean(Keys.HIDE_ICON, value) }

    var overlayEnabled: Boolean
        get() = prefs.getBoolean(Keys.OVERLAY_ENABLED, true)
        set(value) = put { putBoolean(Keys.OVERLAY_ENABLED, value) }

    /** Distance in dp from the bottom of the screen to the marker strip. */
    var overlayBottomDp: Int
        get() = prefs.getInt(Keys.OVERLAY_BOTTOM_DP, 96)
        set(value) = put { putInt(Keys.OVERLAY_BOTTOM_DP, value) }

    /** "auto" / "page" / "full" / "bottom": which layout the strip follows. */
    var overlayMode: String
        get() = prefs.getString(Keys.OVERLAY_MODE, "auto") ?: "auto"
        set(value) = put {
            putString(
                Keys.OVERLAY_MODE,
                when (value) {
                    "page", "full", "bottom" -> value
                    else -> "auto"
                },
            )
        }

    /** Per layout offsets as {@code key:dp;key:dp}. */
    var overlayProfiles: String
        get() = prefs.getString(Keys.OVERLAY_PROFILES, "") ?: ""
        set(value) = put { putString(Keys.OVERLAY_PROFILES, value) }

    /** Merges one calibrated offset into {@link #overlayProfiles}. */
    fun mergeProfile(layoutKey: String, dp: Int): String {
        val entries = overlayProfiles.split(';')
            .filter { it.isNotBlank() }
            .filterNot { it.substringBefore(':') == layoutKey || it.startsWith("bottom|") }
            .toMutableList()
        entries.add("$layoutKey:$dp")
        return entries.joinToString(";")
    }

    var overlayHeightDp: Int
        get() = prefs.getInt(Keys.OVERLAY_HEIGHT_DP, 4)
        set(value) = put { putInt(Keys.OVERLAY_HEIGHT_DP, value) }

    /** 0..100, applied to the marker strip only. */
    var overlayOpacity: Int
        get() = prefs.getInt(Keys.OVERLAY_OPACITY, 85)
        set(value) = put { putInt(Keys.OVERLAY_OPACITY, value) }

    var overlayPlayhead: Boolean
        get() = prefs.getBoolean(Keys.OVERLAY_PLAYHEAD, true)
        set(value) = put { putBoolean(Keys.OVERLAY_PLAYHEAD, value) }

    /** While true the volume keys move the strip inside PiliPlus (see DecorOverlay.nudge). */
    var overlayCalibrating: Boolean
        get() = prefs.getBoolean(Keys.OVERLAY_CALIBRATING, false)
        set(value) = put { putBoolean(Keys.OVERLAY_CALIBRATING, value) }

    var userId: String
        get() = prefs.getString(Keys.USER_ID, "").orEmpty()
        set(value) = put { putString(Keys.USER_ID, value.trim()) }

    var serversRaw: String
        get() = prefs.getString(Keys.SERVERS, DEFAULT_SERVERS).orEmpty()
        set(value) = put { putString(Keys.SERVERS, value.trim()) }

    var bindingsRaw: String
        get() = prefs.getString(Keys.BINDINGS, "").orEmpty()
        set(value) = put { putString(Keys.BINDINGS, value) }

    fun servers(): List<String> = serversRaw
        .split(',', ';', '\n', ' ')
        .map { it.trim().trimEnd('/') }
        .filter { it.startsWith("http://") || it.startsWith("https://") }
        .distinct()
        .ifEmpty { DEFAULT_SERVERS.split(",") }

    fun categoryOptions(): Map<String, CategoryAction> {
        val raw = prefs.getString(Keys.CATEGORY_OPTIONS, null)
        val defaults = Categories.defaults()
        if (raw.isNullOrBlank()) {
            return defaults
        }
        val parsed = HashMap<String, CategoryAction>()
        raw.split(';', ',').forEach { entry ->
            val parts = entry.split(':')
            if (parts.size == 2) {
                val id = parts[0].trim()
                val value = parts[1].trim().toIntOrNull()
                if (id.isNotEmpty() && value != null) {
                    parsed[id] = CategoryAction.fromValue(value)
                }
            }
        }
        return defaults + parsed
    }

    /** Same data as [categoryOptions] but in the `sponsor:2;intro:0` form the hook parses. */
    fun categoryOptionsRaw(): String = categoryOptions().entries
        .joinToString(";") { "${it.key}:${it.value.value}" }

    fun setCategoryOption(id: String, action: CategoryAction) {
        val next = categoryOptions().toMutableMap()
        next[id] = action
        val encoded = Categories.all.joinToString(";") { "${it.id}:${(next[it.id] ?: it.default).value}" }
        put { putString(Keys.CATEGORY_OPTIONS, encoded) }
    }

    fun whitelist(): List<String> = prefs.getString(Keys.WHITELIST, "").orEmpty()
        .split('\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    fun setWhitelist(list: List<String>) {
        put { putString(Keys.WHITELIST, list.distinct().joinToString("\n")) }
    }

    fun uploaderRules(): List<UploaderRule> = prefs.getString(Keys.UPLOADER_RULES, "").orEmpty()
        .split('\n')
        .mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size < 2) return@mapNotNull null
            val name = parts[0].trim()
            val seconds = parts[1].trim().toIntOrNull() ?: return@mapNotNull null
            if (name.isEmpty()) return@mapNotNull null
            UploaderRule(name, seconds, parts.getOrNull(2)?.trim() != "0")
        }

    fun setUploaderRules(rules: List<UploaderRule>) {
        val encoded = rules.joinToString("\n") { "${it.name}|${it.seconds}|${if (it.enabled) 1 else 0}" }
        put { putString(Keys.UPLOADER_RULES, encoded) }
    }

    val skipCount: Int get() = prefs.getInt(Keys.STAT_SKIP, 0)
    val savedMs: Long get() = prefs.getLong(Keys.STAT_SAVED_MS, 0L)
    val muteCount: Int get() = prefs.getInt(Keys.STAT_MUTE, 0)
    val contributed: Int get() = prefs.getInt(Keys.STAT_CONTRIBUTED, 0)

    fun resetStats() = put {
        putInt(Keys.STAT_SKIP, 0)
        putLong(Keys.STAT_SAVED_MS, 0L)
        putInt(Keys.STAT_MUTE, 0)
        putInt(Keys.STAT_CONTRIBUTED, 0)
    }

    fun addContribution(delta: Int = 1) = put {
        putInt(Keys.STAT_CONTRIBUTED, prefs.getInt(Keys.STAT_CONTRIBUTED, 0) + delta)
    }

    fun currentVideo(): CurrentVideo {
        val segments = runCatching {
            val raw = prefs.getString(Keys.CUR_SEGMENTS, "") ?: ""
            if (raw.isBlank()) emptyList() else parseSegments(raw)
        }.getOrDefault(emptyList())
        return CurrentVideo(
            cid = prefs.getLong(Keys.CUR_CID, 0L),
            bvid = prefs.getString(Keys.CUR_BVID, "").orEmpty(),
            title = prefs.getString(Keys.CUR_TITLE, "").orEmpty(),
            artist = prefs.getString(Keys.CUR_ARTIST, "").orEmpty(),
            durationMs = prefs.getLong(Keys.CUR_DURATION_MS, 0L),
            positionMs = prefs.getLong(Keys.CUR_POS_MS, 0L),
            segments = segments,
            ts = prefs.getLong(Keys.CUR_TS, 0L),
        )
    }

    private fun parseSegments(raw: String): List<CurrentSegment> {
        val array = JSONArray(raw)
        val out = ArrayList<CurrentSegment>(array.length())
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            out.add(
                CurrentSegment(
                    category = o.optString("category"),
                    actionType = o.optString("actionType"),
                    startMs = o.optLong("startMs"),
                    endMs = o.optLong("endMs"),
                    uuid = o.optString("uuid"),
                    votes = o.optInt("votes"),
                ),
            )
        }
        return out
    }

    fun exportJson(): String {
        val root = JSONObject()
        root.put("version", 2)
        root.put(Keys.ENABLE, enable)
        root.put(Keys.SKIP_MODE, mode.wire)
        root.put(Keys.MIN_DURATION_MS, minDurationMs)
        root.put(Keys.NOTICE_ENABLED, noticeEnabled)
        root.put(Keys.NOTICE_DURATION_MS, noticeDurationMs)
        root.put(Keys.ADVANCE_NOTICE_MS, advanceNoticeMs)
        root.put(Keys.NOTICE_STYLE, noticeStyle.wire)
        root.put(Keys.SOUND_ENABLED, soundEnabled)
        root.put(Keys.SOUND_VOLUME, soundVolume)
        root.put(Keys.MUTE_SEGMENTS, muteSegments)
        root.put(Keys.FULL_VIDEO, fullVideo)
        root.put(Keys.MANUAL_SKIP_ON_FULL, manualSkipOnFull)
        root.put(Keys.TRACK_VIEW, trackView)
        root.put(Keys.SERVERS, serversRaw)
        root.put(Keys.USER_ID, userId)
        root.put(Keys.BINDINGS, bindingsRaw)
        root.put(Keys.WHITELIST, prefs.getString(Keys.WHITELIST, ""))
        root.put(Keys.UPLOADER_RULES, prefs.getString(Keys.UPLOADER_RULES, ""))
        root.put(Keys.CATEGORY_OPTIONS, prefs.getString(Keys.CATEGORY_OPTIONS, ""))
        return root.toString(2)
    }

    fun importJson(text: String): Result<Unit> = runCatching {
        val root = JSONObject(text)
        put {
            if (root.has(Keys.ENABLE)) putBoolean(Keys.ENABLE, root.getBoolean(Keys.ENABLE))
            if (root.has(Keys.SKIP_MODE)) putString(Keys.SKIP_MODE, root.getString(Keys.SKIP_MODE))
            if (root.has(Keys.MIN_DURATION_MS)) putInt(Keys.MIN_DURATION_MS, root.getInt(Keys.MIN_DURATION_MS))
            if (root.has(Keys.NOTICE_ENABLED)) putBoolean(Keys.NOTICE_ENABLED, root.getBoolean(Keys.NOTICE_ENABLED))
            if (root.has(Keys.NOTICE_DURATION_MS)) putInt(Keys.NOTICE_DURATION_MS, root.getInt(Keys.NOTICE_DURATION_MS))
            if (root.has(Keys.ADVANCE_NOTICE_MS)) putInt(Keys.ADVANCE_NOTICE_MS, root.getInt(Keys.ADVANCE_NOTICE_MS))
            if (root.has(Keys.NOTICE_STYLE)) putString(Keys.NOTICE_STYLE, root.getString(Keys.NOTICE_STYLE))
            if (root.has(Keys.SOUND_ENABLED)) putBoolean(Keys.SOUND_ENABLED, root.getBoolean(Keys.SOUND_ENABLED))
            if (root.has(Keys.SOUND_VOLUME)) putInt(Keys.SOUND_VOLUME, root.getInt(Keys.SOUND_VOLUME))
            if (root.has(Keys.MUTE_SEGMENTS)) putBoolean(Keys.MUTE_SEGMENTS, root.getBoolean(Keys.MUTE_SEGMENTS))
            if (root.has(Keys.FULL_VIDEO)) putBoolean(Keys.FULL_VIDEO, root.getBoolean(Keys.FULL_VIDEO))
            if (root.has(Keys.MANUAL_SKIP_ON_FULL)) putBoolean(Keys.MANUAL_SKIP_ON_FULL, root.getBoolean(Keys.MANUAL_SKIP_ON_FULL))
            if (root.has(Keys.TRACK_VIEW)) putBoolean(Keys.TRACK_VIEW, root.getBoolean(Keys.TRACK_VIEW))
            if (root.has(Keys.SERVERS)) putString(Keys.SERVERS, root.getString(Keys.SERVERS))
            if (root.has(Keys.USER_ID)) putString(Keys.USER_ID, root.getString(Keys.USER_ID))
            if (root.has(Keys.BINDINGS)) putString(Keys.BINDINGS, root.getString(Keys.BINDINGS))
            if (root.has(Keys.WHITELIST)) putString(Keys.WHITELIST, root.getString(Keys.WHITELIST))
            if (root.has(Keys.UPLOADER_RULES)) putString(Keys.UPLOADER_RULES, root.getString(Keys.UPLOADER_RULES))
            if (root.has(Keys.CATEGORY_OPTIONS)) putString(Keys.CATEGORY_OPTIONS, root.getString(Keys.CATEGORY_OPTIONS))
        }
        Unit
    }

    fun putInt(key: String, value: Int) {
        put { putInt(key, value) }
    }

    private inline fun put(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        makeReadable()
        push()
    }

    /** Every value the hook side needs, as {@code key=value} lines. */
    fun settingsKv(): String = buildString {
        fun line(key: String, value: Any?) {
            append(key).append('=').append(value ?: "").append('\n')
        }
        line(Keys.ENABLE, enable)
        line(Keys.SKIP_MODE, mode.wire)
        line(Keys.CATEGORY_OPTIONS, categoryOptionsRaw())
        line(Keys.MIN_DURATION_MS, minDurationMs)
        line(Keys.NOTICE_ENABLED, noticeEnabled)
        line(Keys.NOTICE_DURATION_MS, noticeDurationMs)
        line(Keys.ADVANCE_NOTICE_MS, advanceNoticeMs)
        line(Keys.NOTICE_STYLE, noticeStyle.wire)
        line(Keys.SOUND_ENABLED, soundEnabled)
        line(Keys.SOUND_VOLUME, soundVolume)
        line(Keys.MUTE_SEGMENTS, muteSegments)
        line(Keys.FULL_VIDEO, fullVideo)
        line(Keys.MANUAL_SKIP_ON_FULL, manualSkipOnFull)
        line(Keys.TRACK_VIEW, trackView)
        line(Keys.OVERLAY_ENABLED, overlayEnabled)
        line(Keys.OVERLAY_HEIGHT_DP, overlayHeightDp)
        line(Keys.OVERLAY_BOTTOM_DP, overlayBottomDp)
        line(Keys.OVERLAY_MODE, overlayMode)
        line(Keys.OVERLAY_PROFILES, overlayProfiles)
        line(Keys.OVERLAY_OPACITY, overlayOpacity)
        line(Keys.OVERLAY_PLAYHEAD, overlayPlayhead)
        line(Keys.OVERLAY_CALIBRATING, overlayCalibrating)
        line(Keys.SERVERS, servers().joinToString(","))
        line(Keys.USER_ID, userId)
        line(Keys.WHITELIST, whitelist().joinToString("\n"))
        line(Keys.UPLOADER_RULES, uploaderRules().joinToString("\n") {
            "${it.name}|${it.seconds}|${if (it.enabled) 1 else 0}"
        })
        line(Keys.BINDINGS, bindingsRaw)
        line(Keys.VERBOSE, verbose)
    }

    /**
     * SELinux forbids one app reading another app's shared_prefs, so the hook cannot rely on
     * XSharedPreferences alone. Push the whole config over a broadcast (StatsReceiver forwards it
     * into the PiliPlus process) — this is what actually drives the engine at runtime.
     */
    fun push() {
        runCatching {
            val intent = Intent(ACTION_SETTINGS)
                .setPackage(appContext.packageName)
                .putExtra("kv", settingsKv())
            appContext.sendBroadcast(intent)
        }
    }

    /**
     * The hooked process reads this file through XSharedPreferences, which needs the file (and its
     * parent directories) to be traversable by another uid.
     */
    fun makeReadable() {
        runCatching {
            val dataDir = File(appContext.applicationInfo.dataDir)
            val prefsDir = File(dataDir, "shared_prefs")
            val file = File(prefsDir, "${Keys.FILE}.xml")
            dataDir.setExecutable(true, false)
            prefsDir.setExecutable(true, false)
            file.setReadable(true, false)
        }
    }

    companion object {
        const val DEFAULT_SERVERS =
            "https://bsb.mugendaimewtype.com,https://bsb.prts.cc,https://www.bsbsb.top"
        const val TARGET_PKG = "com.example.piliplus"
        const val ACTION_STATS = "io.github.haperwu.bsbforpiliplus.STATS"
        const val ACTION_CURRENT = "io.github.haperwu.bsbforpiliplus.CURRENT"
        const val ACTION_SKIP_NOW = "io.github.haperwu.bsbforpiliplus.SKIP_NOW"
        const val ACTION_FOREGROUND = "io.github.haperwu.bsbforpiliplus.FOREGROUND"
        const val ACTION_SETTINGS = "io.github.haperwu.bsbforpiliplus.SETTINGS"
        const val ACTION_SETTINGS_NATIVE = "io.github.haperwu.bsbforpiliplus.SETTINGS_NATIVE"
        const val ACTION_SKIP_TO = "io.github.haperwu.bsbforpiliplus.SKIP_TO"
        const val ACTION_SKIP_TO_NATIVE = "io.github.haperwu.bsbforpiliplus.SKIP_TO_NATIVE"
        /** Sent by the hooked process after it boots: the module answers with a full SETTINGS push. */
    const val ACTION_SETTINGS_REQUEST = "io.github.haperwu.bsbforpiliplus.SETTINGS_REQUEST"

    const val ACTION_CALIBRATE = "io.github.haperwu.bsbforpiliplus.CALIBRATE"
        const val ACTION_SKIP_NOW_NATIVE = "io.github.haperwu.bsbforpiliplus.SKIP_NOW_NATIVE"

        @Volatile
        private var instance: Settings? = null

        fun get(context: Context): Settings = instance ?: synchronized(this) {
            instance ?: Settings(context).also { instance = it }
        }
    }
}
