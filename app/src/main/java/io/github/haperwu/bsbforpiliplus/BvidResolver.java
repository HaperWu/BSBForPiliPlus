package io.github.haperwu.bsbforpiliplus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import android.content.Context;

import android.app.AndroidAppHelper;

/**
 * Resolves a Bilibili {@code cid} (the only identifier PiliPlus exposes through the
 * media session) back to a {@code bvid}, which is what a SponsorBlock server indexes.
 *
 * <p>There is no public cid -&gt; bvid endpoint, so the resolution is heuristic:
 * search by the video title, then verify each candidate by asking for its page list and
 * checking that the candidate really contains the requested cid. The verification step is
 * what keeps false positives out.
 *
 * <p>Order of attempts: manual binding -&gt; disk cache -&gt; title search + cid verification.
 */
public final class BvidResolver {

    private static final String BILI_UA = Http.UA;
    private static final String SEARCH_URL =
            "https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=";
    private static final String PAGELIST_URL =
            "https://api.bilibili.com/x/player/pagelist?bvid=";

    private static final int MAX_CANDIDATES_TO_VERIFY = 6;

    private static final Map<Long, String> MEMORY = new HashMap<>();

    private static final class Candidate {
        String bvid;
        String title;
        String author;
        long durationSec;
        int score;

        @Override
        public String toString() {
            return bvid + " (" + score + ") " + title;
        }
    }

    private BvidResolver() {
    }

    /** Blocking; call from a worker thread. Returns {@code null} when nothing could be resolved. */
    public static synchronized String resolve(long cid, String title, String artist, long durationMs) {
        if (cid <= 0) {
            return null;
        }
        String manual = Prefs.get().manualBvid(cid);
        if (manual != null) {
            XLog.i("cid " + cid + " -> " + manual + " (manual binding)");
            MEMORY.put(cid, manual);
            return manual;
        }
        String cached = MEMORY.get(cid);
        if (cached == null) {
            cached = readDiskCache(cid);
            if (cached != null) {
                MEMORY.put(cid, cached);
            }
        }
        if (cached != null) {
            XLog.i("cid " + cid + " -> " + cached + " (cache)");
            return cached;
        }
        if (title == null || title.trim().isEmpty()) {
            XLog.i("cid " + cid + " has no title yet, cannot search");
            return null;
        }
        try {
            String found = searchAndVerify(cid, title, artist, durationMs);
            if (found != null) {
                MEMORY.put(cid, found);
                writeDiskCache(cid, found, title);
            }
            return found;
        } catch (Throwable t) {
            XLog.e("bvid resolve failed for cid " + cid, t);
            return null;
        }
    }

    /** Public entry kept for the settings screen "resolve now" helpers. */
    public static long totalResolved() {
        return MEMORY.size();
    }

    private static String searchAndVerify(long cid, String title, String artist, long durationMs)
            throws Exception {
        List<Candidate> candidates = search(title);
        if (candidates.isEmpty()) {
            XLog.i("search returned nothing for title=" + title);
            return null;
        }
        sortByScore(candidates, title, artist, durationMs / 1000L);
        int verified = 0;
        for (Candidate c : candidates) {
            if (verified >= MAX_CANDIDATES_TO_VERIFY) {
                break;
            }
            verified++;
            if (containsCid(c.bvid, cid)) {
                XLog.i("cid " + cid + " -> " + c.bvid + " (verified, score " + c.score + ")");
                return c.bvid;
            }
        }
        XLog.i("no candidate of " + candidates.size() + " contains cid " + cid + " (title=" + title + ")");
        return null;
    }

    private static List<Candidate> search(String title) throws Exception {
        List<Candidate> out = new ArrayList<>();
        String keyword = URLEncoder.encode(limit(title, 60), "UTF-8");
        for (int page = 1; page <= 2; page++) {
            Map<String, String> headers = new HashMap<>();
            headers.put("Referer", "https://www.bilibili.com/");
            headers.put("Origin", "https://www.bilibili.com");
            Http.Response resp = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                resp = Http.get(SEARCH_URL + keyword + "&page=" + page, headers);
                if (resp.ok() && resp.body != null && !resp.body.trim().isEmpty()) {
                    break;
                }
                sleep(1200);
            }
            if (resp == null || !resp.ok() || resp.body == null || resp.body.trim().isEmpty()) {
                XLog.w("search page " + page + " failed: " + resp);
                continue;
            }
            JSONObject root = new JSONObject(resp.body);
            JSONObject data = root.optJSONObject("data");
            JSONArray result = data == null ? null : data.optJSONArray("result");
            if (result == null) {
                continue;
            }
            for (int i = 0; i < result.length(); i++) {
                JSONObject item = result.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String bvid = item.optString("bvid", "");
                if (!bvid.startsWith("BV")) {
                    continue;
                }
                Candidate c = new Candidate();
                c.bvid = bvid;
                c.title = stripTags(item.optString("title", ""));
                c.author = stripTags(item.optString("author", ""));
                c.durationSec = parseDuration(item.optString("duration", ""));
                out.add(c);
            }
            if (out.size() >= 20) {
                break;
            }
        }
        return out;
    }

    private static boolean containsCid(String bvid, long cid) throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", "https://www.bilibili.com/");
        Http.Response resp = Http.get(PAGELIST_URL + bvid, headers);
        if (!resp.ok() || resp.body == null) {
            return false;
        }
        JSONObject root = new JSONObject(resp.body);
        JSONArray data = root.optJSONArray("data");
        if (data == null) {
            return false;
        }
        for (int i = 0; i < data.length(); i++) {
            JSONObject page = data.optJSONObject(i);
            if (page != null && page.optLong("cid", -1L) == cid) {
                return true;
            }
        }
        return false;
    }

    private static void sortByScore(List<Candidate> list, final String title,
                                   String artist, final long durationSec) {
        final String wanted = normalize(title);
        final String author = normalize(artist);
        for (Candidate c : list) {
            String ct = normalize(c.title);
            int score = 0;
            if (ct.equals(wanted)) {
                score += 100;
            } else if (ct.startsWith(wanted) || wanted.startsWith(ct)) {
                score += 45;
            } else if (ct.contains(wanted) || wanted.contains(ct)) {
                score += 22;
            }
            String ca = normalize(c.author);
            if (author != null && !author.isEmpty()) {
                if (ca.equals(author)) {
                    score += 30;
                } else if (ca.contains(author) || author.contains(ca)) {
                    score += 12;
                }
            }
            if (durationSec > 0 && c.durationSec > 0) {
                long delta = Math.abs(c.durationSec - durationSec);
                if (delta <= 2) {
                    score += 25;
                } else if (delta <= 10) {
                    score += 10;
                }
            }
            c.score = score;
        }
        Collections.sort(list, new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                return Integer.compare(b.score, a.score);
            }
        });
    }

    private static String normalize(String s) {
        if (s == null) {
            return "";
        }
        return s.replaceAll("[\\s\\p{Punct}，。！？、：；“”‘’（）《》【】…—·]", "").toLowerCase();
    }

    /** Search results wrap matches in {@code <em class="keyword">}; also unescape entities. */
    private static String stripTags(String s) {
        if (s == null) {
            return "";
        }
        return s.replaceAll("<[^>]*>", "")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&#39;", "'");
    }

    /** bilibili search returns durations as {@code mm:ss} or {@code hh:mm:ss}. */
    private static long parseDuration(String s) {
        if (s == null || s.isEmpty()) {
            return 0;
        }
        long total = 0;
        for (String part : s.split(":")) {
            try {
                total = total * 60 + Long.parseLong(part.trim());
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        return total;
    }

    private static String limit(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- disk cache

    private static File cacheFile() {
        try {
            Context ctx = AndroidAppHelper.currentApplication();
            if (ctx == null) {
                return null;
            }
            File dir = new File(ctx.getCacheDir(), "bsb");
            if (!dir.exists() && !dir.mkdirs()) {
                return null;
            }
            return new File(dir, "bvid.tsv");
        } catch (Throwable t) {
            return null;
        }
    }

    private static synchronized String readDiskCache(long cid) {
        File f = cacheFile();
        if (f == null || !f.exists()) {
            return null;
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            String line;
            while ((line = raf.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                if (Long.parseLong(line.substring(0, tab)) == cid) {
                    String rest = line.substring(tab + 1);
                    int tab2 = rest.indexOf('\t');
                    String bvid = tab2 < 0 ? rest : rest.substring(0, tab2);
                    return bvid.startsWith("BV") ? bvid : null;
                }
            }
        } catch (Throwable t) {
            XLog.w("read bvid cache: " + t);
        }
        return null;
    }

    private static synchronized void writeDiskCache(long cid, String bvid, String title) {
        File f = cacheFile();
        if (f == null) {
            return;
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            raf.seek(raf.length());
            raf.write((cid + "\t" + bvid + "\t" + (title == null ? "" : title.replace('\t', ' ')) + "\n")
                    .getBytes("UTF-8"));
        } catch (Throwable t) {
            XLog.w("write bvid cache: " + t);
        }
    }
}
