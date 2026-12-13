package io.github.haperwu.bsbforpiliplus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Fetches segments from a SponsorBlock (Bilibili flavour) server.
 *
 * <p>Two API shapes are supported, both seen in the wild:
 * <ul>
 *   <li>{@code GET /api/skipSegments/<sha256(videoID)[0:4]>} -&gt; {@code [{videoID, segments:[...]}]}</li>
 *   <li>{@code GET /api/skipSegments?videoID=&lt;bvid&gt;&amp;cid=&lt;cid&gt;} -&gt; {@code [{...segment...}]}</li>
 * </ul>
 */
public final class SegmentRepository {

    private static final long CACHE_TTL_MS = 10 * 60 * 1000L;

    private static final class Entry {
        final long fetchedAt;
        final List<Segment> segments;

        Entry(List<Segment> segments) {
            this.fetchedAt = android.os.SystemClock.elapsedRealtime();
            this.segments = segments;
        }

        boolean fresh() {
            return android.os.SystemClock.elapsedRealtime() - fetchedAt < CACHE_TTL_MS;
        }
    }

    private static final Map<String, Entry> CACHE = new HashMap<>();

    private SegmentRepository() {
    }

    public static synchronized List<Segment> cached(String bvid) {
        Entry e = CACHE.get(bvid);
        return e != null && e.fresh() ? e.segments : null;
    }

    public static void invalidate(String bvid) {
        synchronized (SegmentRepository.class) {
            CACHE.remove(bvid);
        }
    }

    /**
     * Blocking fetch; call from a worker thread. Returns an empty list when nothing is available.
     *
     * <p>Every segment of an enabled category is kept, including {@code mute}/{@code full}/{@code poi}
     * ones: the per-category policy ({@link Prefs#optionFor(String)}) and the action-specific toggles are
     * applied by {@link SkipEngine} at playback time, so changing a setting does not need a refetch.
     */
    public static List<Segment> fetch(String bvid, long cid) {
        String[] servers = Prefs.get().servers();
        String hash = Http.sha256Hex(bvid).substring(0, 4);
        for (String server : servers) {
            try {
                List<Segment> byHash = fetchByHash(server, hash, bvid);
                if (byHash != null && !byHash.isEmpty()) {
                    cache(bvid, byHash);
                    return byHash;
                }
                List<Segment> legacy = fetchLegacy(server, bvid, cid);
                if (legacy != null && !legacy.isEmpty()) {
                    cache(bvid, legacy);
                    return legacy;
                }
            } catch (Throwable t) {
                XLog.w("segment fetch failed on " + server + ": " + t);
            }
        }
        cache(bvid, Collections.<Segment>emptyList());
        return Collections.emptyList();
    }

    private static void cache(String bvid, List<Segment> segments) {
        synchronized (SegmentRepository.class) {
            CACHE.put(bvid, new Entry(segments));
        }
    }

    private static List<Segment> fetchByHash(String server, String hash, String bvid) throws Exception {
        Http.Response resp = Http.get(server + "/api/skipSegments/" + hash, null);
        if (!resp.ok()) {
            return null;
        }
        JSONArray root = new JSONArray(resp.body);
        List<Segment> out = new ArrayList<>();
        for (int i = 0; i < root.length(); i++) {
            JSONObject item = root.optJSONObject(i);
            if (item == null) {
                continue;
            }
            JSONArray segments = item.optJSONArray("segments");
            if (segments == null) {
                continue;
            }
            String videoId = item.optString("videoID", "");
            if (!videoId.isEmpty() && !videoId.equalsIgnoreCase(bvid)) {
                continue;
            }
            collect(segments, out);
        }
        sort(out);
        return out;
    }

    private static List<Segment> fetchLegacy(String server, String bvid, long cid) throws Exception {
        String url = server + "/api/skipSegments?videoID=" + bvid;
        if (cid > 0) {
            url += "&cid=" + cid;
        }
        Http.Response resp = Http.get(url, null);
        if (!resp.ok()) {
            return null;
        }
        JSONArray root = new JSONArray(resp.body);
        List<Segment> out = new ArrayList<>();
        for (int i = 0; i < root.length(); i++) {
            JSONObject item = root.optJSONObject(i);
            if (item == null) {
                continue;
            }
            Segment s = parse(item);
            if (s != null) {
                out.add(s);
            }
        }
        sort(out);
        return out;
    }

    private static void collect(JSONArray segments, List<Segment> out) {
        for (int j = 0; j < segments.length(); j++) {
            JSONObject obj = segments.optJSONObject(j);
            if (obj == null) {
                continue;
            }
            Segment s = parse(obj);
            if (s != null) {
                out.add(s);
            }
        }
    }

    private static Segment parse(JSONObject obj) {
        String category = obj.optString("category", "sponsor");
        if (Prefs.get().optionFor(category) == Prefs.OPTION_DISABLED) {
            return null;
        }
        JSONArray range = obj.optJSONArray("segment");
        if (range == null || range.length() < 2) {
            return null;
        }
        double startSec = range.optDouble(0, 0);
        double endSec = range.optDouble(1, 0);
        Segment s = new Segment(
                obj.optString("UUID", ""),
                category,
                obj.optString("actionType", "skip"),
                Math.round(startSec * 1000.0),
                Math.round(endSec * 1000.0),
                Math.round(obj.optDouble("videoDuration", 0) * 1000.0),
                obj.optInt("votes", 0));
        return s;
    }

    private static void sort(List<Segment> list) {
        Collections.sort(list, new Comparator<Segment>() {
            @Override
            public int compare(Segment a, Segment b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
    }
}
