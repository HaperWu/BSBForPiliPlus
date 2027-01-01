package io.github.haperwu.bsbforpiliplus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.XSharedPreferences;

/**
 * Module preferences, read inside the target process through {@link XSharedPreferences}
 * (LSPosed keeps the module prefs file readable for hooked processes).
 *
 * <p>Key names are a wire contract with the Compose UI ({@code ui/data/Settings.kt}, {@link Keys}).
 * Keep both sides in sync when a key is added, renamed or removed.
 */
public final class Prefs {

    public static final String MODULE_PKG = "io.github.haperwu.bsbforpiliplus";
    public static final String FILE = "config";

    public static final String KEY_ENABLE = "enable";
    public static final String KEY_SKIP_MODE = "skip_mode";
    public static final String KEY_CATEGORY_OPTIONS = "cat_options";
    public static final String KEY_MIN_DURATION_MS = "min_duration_ms";

    public static final String KEY_NOTICE_ENABLED = "notice_enabled";
    public static final String KEY_NOTICE_DURATION_MS = "notice_duration_ms";
    public static final String KEY_ADVANCE_NOTICE_MS = "advance_notice_ms";
    public static final String KEY_NOTICE_STYLE = "notice_style";
    public static final String KEY_SOUND_ENABLED = "sound_enabled";
    public static final String KEY_SOUND_VOLUME = "sound_volume";

    public static final String KEY_MUTE_SEGMENTS = "mute_segments";
    public static final String KEY_FULL_VIDEO = "full_video";
    public static final String KEY_MANUAL_SKIP_ON_FULL = "manual_skip_on_full";
    public static final String KEY_TRACK_VIEW = "track_view";

    public static final String KEY_SERVERS = "servers";
    public static final String KEY_USER_ID = "user_id";
    public static final String KEY_WHITELIST = "whitelist";
    public static final String KEY_UPLOADER_RULES = "uploader_rules";
    public static final String KEY_BINDINGS = "bindings";
    public static final String KEY_VERBOSE = "verbose";

    public static final String KEY_STAT_SKIP = "stat_skip";
    public static final String KEY_STAT_SAVED_MS = "stat_saved_ms";
    public static final String KEY_STAT_MUTE = "stat_mute";
    public static final String KEY_STAT_CONTRIBUTED = "stat_contributed";

    public static final String KEY_CUR_CID = "cur_cid";
    public static final String KEY_CUR_BVID = "cur_bvid";
    public static final String KEY_CUR_TITLE = "cur_title";
    public static final String KEY_CUR_ARTIST = "cur_artist";
    public static final String KEY_CUR_SEGMENTS = "cur_segments";
    public static final String KEY_CUR_POS_MS = "cur_pos_ms";
    public static final String KEY_CUR_DURATION_MS = "cur_duration_ms";
    public static final String KEY_CUR_TS = "cur_ts";

    public static final String DEFAULT_SERVERS =
            "https://bsb.mugendaimewtype.com,https://bsb.prts.cc,https://www.bsbsb.top";

    /** Per-category policy values, mirroring {@code CategorySkipOption} of the browser extension. */
    public static final int OPTION_DISABLED = -1;
    public static final int OPTION_PROMPT = 0;
    public static final int OPTION_MANUAL = 1;
    public static final int OPTION_AUTO = 2;

    public static final List<String> ALL_CATEGORIES = Arrays.asList(
            "sponsor", "selfpromo", "exclusive_access", "interaction", "poi_highlight", "intro",
            "outro", "preview", "padding", "filler", "jumpscare", "music_offtopic", "aigc");

    /** Defaults match {@code Categories.all} in the Compose UI. */
    private static final String DEFAULT_CATEGORY_OPTIONS =
            "sponsor:2;selfpromo:2;exclusive_access:2;interaction:2;poi_highlight:0;intro:0;outro:0;"
                    + "preview:-1;padding:0;filler:-1;jumpscare:-1;music_offtopic:-1;aigc:-1";

    private static volatile Prefs instance;

    /**
     * Values pushed from the module UI by broadcast. SELinux blocks one app from reading another
     * app's shared_prefs on modern Android, so XSharedPreferences alone is not reliable: the UI
     * sends the full config over a broadcast (see {@code Settings.push()}) and this map always wins.
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> OVERRIDE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final XSharedPreferences prefs;

    private Prefs() {
        XSharedPreferences p;
        try {
            p = new XSharedPreferences(MODULE_PKG, FILE);
            p.makeWorldReadable();
        } catch (Throwable t) {
            p = new XSharedPreferences(MODULE_PKG, FILE);
        }
        prefs = p;
        reload();
    }

    public static Prefs get() {
        Prefs local = instance;
        if (local == null) {
            synchronized (Prefs.class) {
                local = instance;
                if (local == null) {
                    local = new Prefs();
                    instance = local;
                }
            }
        }
        return local;
    }

    public void reload() {
        try {
            prefs.reload();
        } catch (Throwable ignored) {
        }
        loadFromProvider();
    }

    private long nextProviderRead;
    private boolean providerLogged;
    private boolean providerMissingLogged;
    private boolean cacheLoaded;

    /**
     * Cache of the last pushed config, kept in the host app's own data dir. The module app cannot
     * be started by a broadcast on some ROMs (ColorOS blocks it) and its provider is hidden by
     * package visibility, so without this a restarted host would fall back to defaults whenever the
     * module UI is not alive.
     */
    static final String HOST_CACHE = "bsbforpiliplus_host_cache";

    /**
     * Pulls the module settings through its ContentProvider. XSharedPreferences cannot cross the
     * SELinux boundary and broadcasts only work while the module UI is alive, so this is the path
     * that makes a restarted host use the user's real configuration.
     */
    private void loadFromProvider() {
        // Check the context first: Prefs is created while the hook is being installed, before any
        // Activity exists. Consuming the throttle window at that point would block the reload that
        // DecorOverlay.attach() performs a few milliseconds later, and the host would stay on
        // default settings ("auto" mode) for the rest of the session.
        android.content.Context context = SkipEngine.currentContext();
        if (context == null) {
            return;
        }
        if (!cacheLoaded) {
            cacheLoaded = true;
            try {
                String cached = context.getSharedPreferences(HOST_CACHE, android.content.Context.MODE_PRIVATE)
                        .getString("kv", null);
                if (cached != null && !cached.isEmpty()) {
                    applyKv(cached);
                    XLog.i("settings restored from the host cache (" + OVERRIDE.size() + " keys)");
                }
            } catch (Throwable t) {
                XLog.w("host cache unreadable: " + t);
            }
        }
        if (providerMissingLogged) {
            // Package visibility hides the provider from this host for good; stop issuing queries
            // that only produce "Failed to find provider info" noise in logcat.
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now < nextProviderRead) {
            return;
        }
        nextProviderRead = now + 5000L;
        android.database.Cursor cursor = null;
        try {
            android.net.Uri uri = android.net.Uri.parse(
                    "content://io.github.haperwu.bsbforpiliplus.config/kv");
            cursor = context.getContentResolver().query(uri, null, null, null, null);
            if (cursor == null || !cursor.moveToFirst()) {
                // PiliPlus cannot see this package (Android 11+ package visibility), so the query
                // returns null; the SETTINGS_REQUEST broadcast is what actually delivers the config.
                if (!providerMissingLogged) {
                    providerMissingLogged = true;
                    XLog.i("provider not visible from the host; waiting for the broadcast settings");
                }
                return;
            }
            int count = 0;
            do {
                String key = cursor.getString(0);
                String value = cursor.getString(1);
                if (key != null && value != null) {
                    OVERRIDE.put(key, value);
                    count++;
                }
            } while (cursor.moveToNext());
            if (!providerLogged && count > 0) {
                providerLogged = true;
                XLog.i("settings loaded from the module provider (" + count + " keys)");
            }
        } catch (Throwable t) {
            XLog.w("module provider unavailable: " + t);
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** Applies a {@code key=value} line list pushed by the module UI. */
    public void applyKv(String kv) {
        if (kv == null) {
            return;
        }
        for (String line : kv.split("[\r\n]+")) {
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1);
            if (!key.isEmpty()) {
                OVERRIDE.put(key, value);
            }
        }
        XLog.i("settings pushed from module ui (" + OVERRIDE.size() + " keys)");
        android.content.Context context = SkipEngine.currentContext();
        if (context != null) {
            try {
                context.getSharedPreferences(HOST_CACHE, android.content.Context.MODE_PRIVATE)
                        .edit().putString("kv", kv).apply();
            } catch (Throwable ignored) {
            }
        }
    }

    public String rawString(String key, String def) {
        String override = OVERRIDE.get(key);
        if (override != null) {
            return override;
        }
        String value = prefs.getString(key, def);
        return value == null ? def : value;
    }

    public boolean rawBool(String key, boolean def) {
        String override = OVERRIDE.get(key);
        if (override != null) {
            return "true".equalsIgnoreCase(override.trim()) || "1".equals(override.trim());
        }
        return prefs.getBoolean(key, def);
    }

    public int rawInt(String key, int def) {
        String override = OVERRIDE.get(key);
        if (override != null) {
            try {
                return Integer.parseInt(override.trim());
            } catch (NumberFormatException ignored) {
                return def;
            }
        }
        try {
            return prefs.getInt(key, def);
        } catch (ClassCastException e) {
            return def;
        }
    }

    public boolean enable() {
        return rawBool(KEY_ENABLE, true);
    }

    /** "auto" | "manual" | "off". */
    public String skipMode() {
        String raw = rawString(KEY_SKIP_MODE, "auto");
        if (raw == null) {
            return "auto";
        }
        return raw;
    }

    public boolean autoSkip() {
        return "auto".equals(skipMode());
    }

    public boolean anySkip() {
        return !"off".equals(skipMode());
    }

    public long minDurationMs() {
        return Math.max(0, rawInt(KEY_MIN_DURATION_MS, 0));
    }

    public boolean noticeEnabled() {
        return rawBool(KEY_NOTICE_ENABLED, true);
    }

    public int noticeDurationMs() {
        return Math.max(500, rawInt(KEY_NOTICE_DURATION_MS, 3000));
    }

    public int advanceNoticeMs() {
        return Math.max(0, rawInt(KEY_ADVANCE_NOTICE_MS, 0));
    }

    public boolean fullNoticeStyle() {
        String raw = rawString(KEY_NOTICE_STYLE, "full");
        return raw == null || !"mini".equals(raw);
    }

    public boolean soundEnabled() {
        return rawBool(KEY_SOUND_ENABLED, false);
    }

    public int soundVolume() {
        int v = rawInt(KEY_SOUND_VOLUME, 40);
        return Math.max(0, Math.min(100, v));
    }

    public boolean muteSegments() {
        return rawBool(KEY_MUTE_SEGMENTS, true);
    }

    public boolean fullVideoSegments() {
        return rawBool(KEY_FULL_VIDEO, true);
    }

    public boolean manualSkipOnFullVideo() {
        return rawBool(KEY_MANUAL_SKIP_ON_FULL, true);
    }

    public boolean trackView() {
        return rawBool(KEY_TRACK_VIEW, true);
    }

    public boolean overlayEnabled() {
        return rawBool("overlay_enabled", true);
    }

    public int overlayHeightDp() {
        return Math.max(1, Math.min(24, rawInt("overlay_height_dp", 4)));
    }

    public int overlayBottomDp() {
        return Math.max(0, Math.min(600, rawInt("overlay_bottom_dp", 96)));
    }

    /**
     * Which layout the strip follows: "auto" (detect immersion), "page", "full", or "bottom"
     * (always pinned to the lowest edge of the window).
     */
    public String overlayMode() {
        String mode = rawString("overlay_mode", "auto");
        if ("page".equals(mode) || "full".equals(mode) || "bottom".equals(mode)) {
            return mode;
        }
        return "auto";
    }

    /** Per-layout offsets as {@code key:dp;key:dp}, keyed by the container size, see DecorOverlay. */
    public String overlayProfiles() {
        return rawString("overlay_profiles", "");
    }

    /** Offset for one layout, falling back to the single global value. */
    public int overlayBottomDp(String layoutKey) {
        // "始终置底" means the window edge, full stop: neither the live calibration offset nor a
        // profile remembered from an earlier calibration may lift the strip off the bottom.
        if ("bottom".equals(overlayMode())) {
            return 0;
        }
        if (layoutKey != null && !layoutKey.isEmpty()) {
            String profiles = overlayProfiles();
            if (!profiles.isEmpty()) {
                for (String entry : profiles.split(";")) {
                    int colon = entry.indexOf(':');
                    if (colon <= 0 || colon == entry.length() - 1) {
                        continue;
                    }
                    if (layoutKey.equals(entry.substring(0, colon))) {
                        try {
                            return Math.max(0, Math.min(600,
                                    Integer.parseInt(entry.substring(colon + 1).trim())));
                        } catch (NumberFormatException ignored) {
                            return overlayBottomDp();
                        }
                    }
                }
            }
        }
        return overlayBottomDp();
    }

    public int overlayOpacity() {
        return Math.max(10, Math.min(100, rawInt("overlay_opacity", 85)));
    }

    public boolean overlayCalibrating() {
        return rawBool("overlay_calibrating", false);
    }

    public boolean overlayPlayhead() {
        return rawBool("overlay_playhead", true);
    }

    public boolean verboseLog() {
        return rawBool(KEY_VERBOSE, false);
    }

    public String userId() {
        String raw = rawString(KEY_USER_ID, "");
        return raw == null ? "" : raw.trim();
    }

    /** Ordered list of SponsorBlock servers to try. */
    public String[] servers() {
        String raw = rawString(KEY_SERVERS, DEFAULT_SERVERS);
        if (raw == null || raw.trim().isEmpty()) {
            raw = DEFAULT_SERVERS;
        }
        String[] parts = raw.split("[,;\\s]+");
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String part : parts) {
            String s = part.trim();
            if (s.isEmpty()) {
                continue;
            }
            while (s.endsWith("/")) {
                s = s.substring(0, s.length() - 1);
            }
            if (s.startsWith("http://") || s.startsWith("https://")) {
                out.add(s);
            }
        }
        return out.isEmpty() ? DEFAULT_SERVERS.split(",") : out.toArray(new String[0]);
    }

    /**
     * Category id -&gt; policy, parsed from {@code sponsor:2;intro:0;...}. Unknown ids fall back to
     * {@link #OPTION_DISABLED} so that a category added by the server is never skipped silently.
     */
    public int optionFor(String category) {
        String raw = rawString(KEY_CATEGORY_OPTIONS, DEFAULT_CATEGORY_OPTIONS);
        if (raw == null || raw.isEmpty()) {
            raw = DEFAULT_CATEGORY_OPTIONS;
        }
        for (String entry : raw.split("[;,]")) {
            int colon = entry.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            if (!entry.substring(0, colon).trim().equals(category)) {
                continue;
            }
            try {
                return Integer.parseInt(entry.substring(colon + 1).trim());
            } catch (NumberFormatException e) {
                return OPTION_DISABLED;
            }
        }
        return OPTION_DISABLED;
    }

    /** Uploader names whose videos are never handled. */
    public Set<String> whitelist() {
        Set<String> out = new LinkedHashSet<>();
        String raw = rawString(KEY_WHITELIST, "");
        if (raw == null) {
            return out;
        }
        for (String line : raw.split("[\\r\\n]+")) {
            String v = line.trim();
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
        return out;
    }

    /** One rule per element: {@code {name, seconds}}. */
    public List<String[]> uploaderRules() {
        List<String[]> out = new ArrayList<>();
        String raw = rawString(KEY_UPLOADER_RULES, "");
        if (raw == null) {
            return out;
        }
        for (String line : raw.split("[\\r\\n]+")) {
            String[] parts = line.split("\\|");
            if (parts.length < 2) {
                continue;
            }
            String name = parts[0].trim();
            if (name.isEmpty()) {
                continue;
            }
            boolean enabled = parts.length < 3 || !"0".equals(parts[2].trim());
            if (!enabled) {
                continue;
            }
            try {
                int seconds = Integer.parseInt(parts[1].trim());
                if (seconds > 0) {
                    out.add(new String[] { name, String.valueOf(seconds) });
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    /** Seconds to skip for this uploader, or 0. */
    public int uploaderSkipSeconds(String artist) {
        if (artist == null || artist.isEmpty()) {
            return 0;
        }
        for (String[] rule : uploaderRules()) {
            if (artist.contains(rule[0])) {
                return Integer.parseInt(rule[1]);
            }
        }
        return 0;
    }

    /** Manual cid -&gt; bvid bindings, stored as {@code cid=bvid} lines. */
    public String bindingsRaw() {
        String raw = rawString(KEY_BINDINGS, "");
        return raw == null ? "" : raw;
    }

    public String manualBvid(long cid) {
        String raw = bindingsRaw();
        if (raw.isEmpty()) {
            return null;
        }
        for (String line : raw.split("[\\r\\n]+")) {
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            try {
                if (Long.parseLong(line.substring(0, eq).trim()) == cid) {
                    String bvid = line.substring(eq + 1).trim();
                    if (bvid.startsWith("BV")) {
                        return bvid;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }
}
