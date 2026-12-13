package io.github.haperwu.bsbforpiliplus;

import android.app.AndroidAppHelper;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.media.session.MediaController;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * SponsorBlock skip engine living inside the PiliPlus process.
 *
 * <p>PiliPlus is a Flutter app: playback, networking and the SponsorBlock client all run in Dart,
 * so the only reachable Java surface is the platform {@link MediaSession} that
 * {@code audio_service} publishes for the notification / PiP / media buttons. We hook
 * {@link MediaSession#setMetadata} and {@link MediaSession#setPlaybackState}, reconstruct the
 * playhead by extrapolating {@code position + (now - updateTime) * speed}, and move the playhead
 * with {@link MediaController.TransportControls#seekTo} - which audio_service forwards to
 * {@code PlPlayerController.seekToIfExists}.
 *
 * <p>Everything here is best effort: a missing session, a null metadata or an unresolvable cid
 * simply means this tick does nothing.
 */
public final class SkipEngine {

    private static final int STATE_PLAYING = 3;
    private static final int STATE_FAST_FORWARDING = 4;
    private static final int STATE_REWINDING = 5;

    private static final long TICK_MS = 300L;
    private static final long SEGMENT_END_PADDING_MS = 200L;
    private static final long SKIP_COOLDOWN_MS = 6000L;
    private static final long RETRY_RESOLVE_MS = 12000L;

    /** How often (in ticks) the settings file is re-read, so UI changes apply without a restart. */
    private static final int PREFS_RELOAD_TICKS = 10;
    /** How often (in ticks) the current playback state is published to the module UI. */
    private static final int CURRENT_BROADCAST_TICKS = 5;

    private static final SkipEngine INSTANCE = new SkipEngine();

    public static SkipEngine get() {
        return INSTANCE;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService ticker =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "bsb-skip");
                t.setDaemon(true);
                return t;
            });

    /** UUID -&gt; elapsedRealtime of the last seek, used to avoid re-skipping the same segment. */
    private final Map<String, Long> recentSkips = new HashMap<>();
    private final Set<String> manualNotified = new HashSet<>();
    private final Set<String> advanceNotified = new HashSet<>();
    private final Set<String> promptNotified = new HashSet<>();

    private volatile MediaSession sessionRef;
    private volatile java.lang.ref.WeakReference<MediaController> controllerRef =
            new java.lang.ref.WeakReference<>(null);
    private volatile MediaSession.Token controllerToken;

    private volatile long cid;
    private volatile String bvid;
    private volatile String title = "";
    private volatile String artist = "";
    private volatile long durationMs;
    private volatile List<Segment> segments = new ArrayList<>();

    private volatile boolean playing;
    private volatile long basePositionMs;
    private volatile long baseElapsed;
    private volatile float speed = 1f;
    private volatile long lastKnownPositionMs;
    private volatile long lastResolveAttempt;
    private volatile boolean resolving;
    private volatile int tickCount;
    private volatile int lastStateCode = -1;
    private volatile Set<String> whitelist = Collections.emptySet();
    private volatile boolean uploaderSkipDone;

    private SkipEngine() {
        ticker.scheduleWithFixedDelay(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
    }

    // ---------------------------------------------------------------- hooks

    public void onSession(MediaSession session) {
        if (session == null) {
            return;
        }
        sessionRef = session;
    }


    private volatile boolean manualReceiverRegistered;

    /**
     * Registers the notification action receiver lazily: at {@code handleLoadPackage} time
     * {@link android.app.AndroidAppHelper#currentApplication()} is still null, but by the first
     * media session callback the host application exists.
     */
    public void ensureManualSkipReceiver() {
        if (manualReceiverRegistered) {
            return;
        }
        Context context = currentContext();
        if (context == null) {
            return;
        }
        try {
            IntentFilter filter = new IntentFilter(Prefs.MODULE_PKG + ".SKIP_NOW_NATIVE");
            filter.addAction(Prefs.MODULE_PKG + ".SKIP_TO_NATIVE");
            filter.addAction(Prefs.MODULE_PKG + ".SETTINGS_NATIVE");
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (intent == null) {
                        return;
                    }
                    String action = intent.getAction();
                    if (action != null && action.endsWith(".SETTINGS_NATIVE")) {
                        String kv = intent.getStringExtra("kv");
                        if (kv != null) {
                            Prefs.get().applyKv(kv);
                        }
                        return;
                    }
                    if (action != null && action.endsWith(".SKIP_TO_NATIVE")) {
                        long target = intent.getLongExtra("positionMs", -1L);
                        if (target >= 0L) {
                            XLog.i("jump to " + target + "ms requested from segment list");
                            seekTo(target);
                        }
                        return;
                    }
                    XLog.i("manual skip requested from notification");
                    requestManualSkip();
                }
            };
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            manualReceiverRegistered = true;
            XLog.i("manual skip receiver registered");
            requestSettings(context);
        } catch (Throwable t) {
            XLog.e("manual skip receiver failed", t);
        }
    }

    /**
     * Asks the module UI for a fresh config: XSharedPreferences cannot cross the SELinux boundary, so
     * a restarted host would otherwise run on defaults until the user opens the module app.
     */
    private void requestSettings(Context context) {
        try {
            Intent intent = new Intent(Prefs.MODULE_PKG + ".SETTINGS_REQUEST");
            intent.setPackage(Prefs.MODULE_PKG);
            intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            context.sendBroadcast(intent);
            XLog.i("asked the module for its settings");
        } catch (Throwable t) {
            XLog.e("settings request failed", t);
        }
    }

    // Starts false so the first Activity#onResume publishes the transition to the overlay.
    private volatile boolean foreground = false;
    private long lastForegroundBroadcast;

    /** Called from the activity lifecycle hooks so the overlay knows whether PiliPlus is visible. */
    /** Segments of the video currently loaded, for the progress-bar overlay. */
    public java.util.List<Segment> overlaySegments() {
        return segments;
    }

    public long overlayDurationMs() {
        return durationMs;
    }

    public long overlayPositionMs() {
        return currentPosition(android.os.SystemClock.elapsedRealtime());
    }

    public boolean overlayPlaying() {
        return playing;
    }

    public void setForeground(boolean value) {
        if (foreground == value) {
            return;
        }
        foreground = value;
        long now = SystemClock.elapsedRealtime();
        if (now - lastForegroundBroadcast < 500L) {
            return;
        }
        lastForegroundBroadcast = now;
        try {
            Context ctx = currentContext();
            if (ctx == null) {
                return;
            }
            Intent intent = new Intent(Prefs.MODULE_PKG + ".FOREGROUND");
            intent.setPackage(Prefs.MODULE_PKG);
            intent.putExtra("foreground", value);
            ctx.sendBroadcast(intent);
        } catch (Throwable t) {
            XLog.e("foreground broadcast failed", t);
        }
    }

    public void onMetadata(MediaMetadata metadata) {
        if (metadata == null) {
            return;
        }
        ensureManualSkipReceiver();
        String mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID);
        long parsedCid = MediaIds.parseCid(mediaId);
        String newTitle = safe(metadata.getString(MediaMetadata.METADATA_KEY_TITLE));
        String newArtist = safe(metadata.getString(MediaMetadata.METADATA_KEY_ARTIST));
        long newDuration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);

        boolean changed = parsedCid != cid || !newTitle.equals(title) || !newArtist.equals(artist);
        title = newTitle;
        artist = newArtist;
        durationMs = newDuration > 0 ? newDuration : durationMs;

        if (parsedCid > 0 && parsedCid != cid) {
            cid = parsedCid;
            bvid = null;
            segments = new ArrayList<>();
            recentSkips.clear();
            manualNotified.clear();
            advanceNotified.clear();
            promptNotified.clear();
            uploaderSkipDone = false;
            lastResolveAttempt = 0L;
            XLog.i("new media cid=" + cid + " title=" + title + " durationMs=" + durationMs);
            resolveAsync(true);
        } else if (changed && Prefs.get().verboseLog()) {
            XLog.i("media title=" + title + " artist=" + artist + " cid=" + cid);
        }
    }

    public void onPlaybackState(MediaSession session, PlaybackState state) {
        if (session != null) {
            sessionRef = session;
        }
        if (state == null) {
            return;
        }
        int code = state.getState();
        long position = state.getPosition();
        float newSpeed = state.getPlaybackSpeed();
        long updateTime = state.getLastPositionUpdateTime();
        long now = SystemClock.elapsedRealtime();

        // audio_service forwards Dart's wall clock as updateTime; anything that is not a plausible
        // elapsedRealtime mark (zero, epoch millis, future) is clamped to "now".
        if (updateTime <= 0L || updateTime > now) {
            updateTime = now;
        }

        playing = code == STATE_PLAYING || code == STATE_FAST_FORWARDING || code == STATE_REWINDING;
        speed = newSpeed > 0f ? newSpeed : 1f;
        basePositionMs = Math.max(0L, position);
        baseElapsed = updateTime;
        lastKnownPositionMs = basePositionMs;

        if (code != lastStateCode) {
            lastStateCode = code;
            XLog.i("state=" + code + " pos=" + position + " speed=" + speed
                    + " playing=" + playing + " cid=" + cid + " segments=" + segments.size());
        }
        if (cid > 0 && segments.isEmpty()) {
            maybeRetryResolve(now);
        }
    }

    // ---------------------------------------------------------------- loop

    private void tick() {
        try {
            if (++tickCount % PREFS_RELOAD_TICKS == 0) {
                Prefs.get().reload();
                whitelist = Prefs.get().whitelist();
            }
            if (tickCount % CURRENT_BROADCAST_TICKS == 0) {
                broadcastCurrent(currentPosition(SystemClock.elapsedRealtime()));
            }
            if (!Prefs.get().enable() || cid <= 0) {
                return;
            }
            if (segments.isEmpty()) {
                maybeRetryResolve(SystemClock.elapsedRealtime());
                return;
            }
            if (isWhitelisted()) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            long pos = currentPosition(now);
            lastKnownPositionMs = pos;

            applyUploaderRule(pos);
            evaluateSegments(pos, now);
        } catch (Throwable t) {
            XLog.e("tick failed", t);
        }
    }

    private boolean isWhitelisted() {
        Set<String> names = whitelist;
        if (names == null || names.isEmpty() || artist.isEmpty()) {
            return false;
        }
        for (String name : names) {
            if (!name.isEmpty() && artist.contains(name)) {
                return true;
            }
        }
        return false;
    }

    /** Skips the opening seconds of configured uploaders (plugin: {@code uploaderSkipRules}). */
    private void applyUploaderRule(long pos) {
        if (uploaderSkipDone || !Prefs.get().anySkip()) {
            return;
        }
        int seconds = Prefs.get().uploaderSkipSeconds(artist);
        if (seconds <= 0) {
            return;
        }
        long target = seconds * 1000L;
        if (pos >= 0 && pos < target - 1000L) {
            uploaderSkipDone = true;
            XLog.i("uploader rule: skip to " + target + "ms for " + artist);
            seekTo(target);
        }
    }

    private void evaluateSegments(long pos, long now) {
        Prefs prefs = Prefs.get();
        String mode = prefs.skipMode();
        long minDuration = prefs.minDurationMs();
        int advance = prefs.advanceNoticeMs();

        for (Segment seg : segments) {
            if (seg.isPoi()) {
                continue;
            }
            int option = prefs.optionFor(seg.category);
            if (option == Prefs.OPTION_DISABLED) {
                continue;
            }
            if (seg.isFullVideo()) {
                if (prefs.fullVideoSegments() && prefs.manualSkipOnFullVideo()
                        && !manualNotified.contains(seg.uuid)) {
                    manualNotified.add(seg.uuid);
                    showManualNotice(seg, 0);
                }
                continue;
            }
            boolean mute = seg.isMute();
            if (mute && !prefs.muteSegments()) {
                continue;
            }
            if (!mute && seg.durationMs() < minDuration) {
                continue;
            }
            if (advance > 0 && prefs.noticeEnabled()
                    && pos >= seg.startMs - advance && pos < seg.startMs
                    && advanceNotified.add(seg.uuid)) {
                notice("即将跳过" + seg.label() + " " + seconds(seg.durationMs()), prefs.noticeDurationMs());
                if (prefs.soundEnabled()) {
                    beep();
                }
            }
            if (pos < seg.startMs || pos >= seg.endMs) {
                continue;
            }
            long remaining = seg.endMs - pos;
            if (remaining <= 250L) {
                continue;
            }
            Long last = recentSkips.get(seg.uuid);
            if (last != null && now - last < SKIP_COOLDOWN_MS) {
                continue;
            }
            if ("off".equals(mode)) {
                continue;
            }
            if (option == Prefs.OPTION_PROMPT) {
                if (promptNotified.add(seg.uuid)) {
                    notice(seg.label() + " " + seconds(seg.durationMs()) + "（仅提示）",
                            prefs.noticeDurationMs());
                }
                continue;
            }
            boolean manual = option == Prefs.OPTION_MANUAL || "manual".equals(mode);
            if (manual) {
                if (manualNotified.add(seg.uuid)) {
                    showManualNotice(seg, remaining);
                }
                continue;
            }
            doSkip(seg, remaining, now);
        }
    }

    private void doSkip(Segment seg, long remaining, long now) {
        Prefs prefs = Prefs.get();
        recentSkips.put(seg.uuid, now);
        manualNotified.remove(seg.uuid);
        long target = seg.endMs + SEGMENT_END_PADDING_MS;
        seekTo(target);
        XLog.i("skipped " + seg + " (" + remaining + "ms)");
        if (prefs.noticeEnabled()) {
            notifySkipped(seg, remaining);
        }
        if (prefs.soundEnabled()) {
            beep();
        }
        broadcastStats("skip", remaining, seg.category);
    }

    /** Called by the manual-skip notification action. */
    public void requestManualSkip() {
        try {
            long pos = currentPosition(SystemClock.elapsedRealtime());
            long now = SystemClock.elapsedRealtime();
            List<Segment> snapshot = segments;
            for (Segment seg : snapshot) {
                if (seg.isPoi() || Prefs.get().optionFor(seg.category) == Prefs.OPTION_DISABLED) {
                    continue;
                }
                if (seg.isFullVideo()) {
                    if (durationMs > 0L) {
                        seekTo(Math.max(0L, durationMs - 1000L));
                        return;
                    }
                    continue;
                }
                if (pos >= seg.startMs - 800L && pos < seg.endMs) {
                    doSkip(seg, Math.max(0L, seg.endMs - pos), now);
                    return;
                }
            }
        } catch (Throwable t) {
            XLog.e("manual skip failed", t);
        }
    }

    private long currentPosition(long now) {
        if (!playing) {
            return basePositionMs;
        }
        long pos = basePositionMs + (long) ((now - baseElapsed) * (double) speed);
        if (pos < 0L) {
            pos = 0L;
        }
        if (durationMs > 0L && pos > durationMs) {
            pos = durationMs;
        }
        basePositionMs = pos;
        baseElapsed = now;
        return pos;
    }

    private void seekTo(long positionMs) {
        MediaSession session = sessionRef;
        if (session == null) {
            XLog.w("seekTo without session");
            return;
        }
        final long target = Math.max(0L, positionMs);
        basePositionMs = target;
        baseElapsed = SystemClock.elapsedRealtime();
        lastKnownPositionMs = target;
        main.post(() -> {
            try {
                MediaSession.Token token = session.getSessionToken();
                MediaController controller = controllerRef.get();
                if (controller == null || controllerToken == null || !controllerToken.equals(token)) {
                    controller = new MediaController(currentContext(), token);
                    controllerRef = new java.lang.ref.WeakReference<>(controller);
                    controllerToken = token;
                }
                controller.getTransportControls().seekTo(target);
                XLog.i("seekTo " + target + "ms");
            } catch (Throwable t) {
                XLog.e("seekTo failed", t);
            }
        });
    }

    // ---------------------------------------------------------------- resolve

    private void maybeRetryResolve(long now) {
        if (resolving) {
            return;
        }
        if (lastResolveAttempt != 0L && now - lastResolveAttempt < RETRY_RESOLVE_MS) {
            return;
        }
        resolveAsync(false);
    }

    private void resolveAsync() {
        resolveAsync(true);
    }

    private void resolveAsync(boolean force) {
        if (cid <= 0 || resolving) {
            return;
        }
        if (!force) {
            String known = bvid;
            if (known != null && known.startsWith("BV")) {
                return;
            }
        }
        resolving = true;
        lastResolveAttempt = SystemClock.elapsedRealtime();
        final long requestCid = cid;
        final String requestTitle = title;
        final String requestArtist = artist;
        final long requestDuration = durationMs;
        ticker.execute(() -> {
            try {
                String resolved = BvidResolver.resolve(requestCid, requestTitle, requestArtist, requestDuration);
                if (resolved == null || !resolved.startsWith("BV")) {
                    XLog.w("cid " + requestCid + " -> bvid unresolved");
                    return;
                }
                if (requestCid != cid) {
                    return;
                }
                bvid = resolved;
                List<Segment> fetched = SegmentRepository.fetch(resolved, requestCid);
                segments = fetched;
                XLog.i("cid " + requestCid + " has " + fetched.size() + " segment(s)");
                for (Segment seg : fetched) {
                    XLog.i("  " + seg + (seg.isMute() ? " mute" : "") + (seg.isFullVideo() ? " full" : ""));
                }
                broadcastCurrent(currentPosition(SystemClock.elapsedRealtime()));
            } catch (Throwable t) {
                XLog.e("resolve failed", t);
            } finally {
                resolving = false;
            }
        });
    }

    // ---------------------------------------------------------------- notices

    private void notifySkipped(Segment seg, long skippedMs) {
        Prefs prefs = Prefs.get();
        if (prefs.fullNoticeStyle()) {
            notice("已跳过" + seg.label() + " " + seconds(skippedMs), prefs.noticeDurationMs());
        } else {
            notice("跳过 " + seconds(skippedMs), Math.min(1500, prefs.noticeDurationMs()));
        }
    }

    private void showManualNotice(Segment seg, long remaining) {
        Context ctx = currentContext();
        if (ctx == null) {
            return;
        }
        String body = seg.isFullVideo()
                ? "整片标记为" + seg.label()
                : seg.label() + " " + seconds(seg.durationMs()) + "，点按跳过";
        Notifier.showManual(ctx, title, body, remaining);
        if (Prefs.get().soundEnabled()) {
            beep();
        }
        XLog.i("manual notice for " + seg);
    }

    private void notice(String text, int durationMs) {
        Context ctx = currentContext();
        if (ctx == null || !Prefs.get().noticeEnabled()) {
            return;
        }
        Notifier.showHint(ctx, title, text, durationMs);
    }

    private void beep() {
        try {
            int volume = Prefs.get().soundVolume();
            ToneGenerator tone = new ToneGenerator(AudioManager.STREAM_MUSIC, volume);
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120);
            ticker.schedule(tone::release, 600, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            XLog.w("beep failed: " + t);
        }
    }

    // ---------------------------------------------------------------- broadcasts

    private void broadcastStats(String kind, long savedMs, String category) {
        try {
            Context ctx = currentContext();
            if (ctx == null) {
                return;
            }
            Intent intent = new Intent(Prefs.MODULE_PKG + ".STATS");
            intent.setPackage(Prefs.MODULE_PKG);
            intent.putExtra("kind", kind);
            intent.putExtra("savedMs", savedMs);
            intent.putExtra("category", category);
            ctx.sendBroadcast(intent);
        } catch (Throwable t) {
            XLog.w("stats broadcast failed: " + t);
        }
    }

    private void broadcastCurrent(long positionMs) {
        try {
            Context ctx = currentContext();
            if (ctx == null || cid <= 0) {
                return;
            }
            Intent intent = new Intent(Prefs.MODULE_PKG + ".CURRENT");
            intent.setPackage(Prefs.MODULE_PKG);
            intent.putExtra("cid", cid);
            intent.putExtra("bvid", bvid == null ? "" : bvid);
            intent.putExtra("title", title);
            intent.putExtra("artist", artist);
            intent.putExtra("durationMs", durationMs);
            intent.putExtra("positionMs", positionMs);
            intent.putExtra("segments", segmentsJson());
            ctx.sendBroadcast(intent);
        } catch (Throwable t) {
            XLog.w("current broadcast failed: " + t);
        }
    }

    private String segmentsJson() {
        JSONArray array = new JSONArray();
        for (Segment seg : segments) {
            JSONObject o = new JSONObject();
            try {
                o.put("category", seg.category);
                o.put("actionType", seg.actionType);
                o.put("startMs", seg.startMs);
                o.put("endMs", seg.endMs);
                o.put("uuid", seg.uuid);
                o.put("votes", seg.votes);
            } catch (Throwable ignored) {
            }
            array.put(o);
        }
        return array.toString();
    }

    // ---------------------------------------------------------------- utils

    /** Filled from the first Activity we attach to: AndroidAppHelper is null on Android 16. */
    public static volatile Context APP_CONTEXT;

    public static Context currentContext() {
        Context cached = APP_CONTEXT;
        if (cached != null) {
            return cached;
        }
        try {
            Context app = AndroidAppHelper.currentApplication();
            if (app != null) {
                APP_CONTEXT = app;
            }
            return app;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Context unusedCurrentContext() {
        try {
            return AndroidAppHelper.currentApplication();
        } catch (Throwable t) {
            return null;
        }
    }

    static String seconds(long ms) {
        return String.format(java.util.Locale.US, "%.0f秒", ms / 1000.0);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    static String formatDuration(long ms) {
        long seconds = Math.max(0L, ms / 1000L);
        long minutes = seconds / 60L;
        long rest = seconds % 60L;
        return minutes > 0 ? minutes + "分" + rest + "秒" : rest + "秒";
    }
}
