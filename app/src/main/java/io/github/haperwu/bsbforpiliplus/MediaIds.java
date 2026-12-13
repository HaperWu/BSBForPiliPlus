package io.github.haperwu.bsbforpiliplus;

/**
 * Pure helper for the media id PiliPlus publishes through its media session.
 *
 * <p>PiliPlus builds it in {@code lib/services/audio_handler.dart} as
 * {@code id = "$cid$herotag"} where {@code herotag = Utils.makeHeroTag(cid) =
 * cid.toString() + Random().nextInt(9999)}. The id therefore repeats the cid and appends
 * 1-4 random digits, e.g. cid 137649199 might become
 * {@code 137649199} + {@code 1376491994532}. Plain numeric ids are accepted as well.
 *
 * <p>Kept free of Android imports so it can be exercised by {@code tools/MediaIdsTest.java}.
 */
public final class MediaIds {

    private MediaIds() {
    }

    /** Returns the cid encoded in the media id, or {@code 0} when it cannot be derived. */
    public static long parseCid(String mediaId) {
        if (mediaId == null) {
            return 0;
        }
        String s = mediaId.trim();
        if (s.isEmpty()) {
            return 0;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return 0;
            }
        }
        int len = s.length();
        // Prefer the longest cid whose repetition is followed by 1..4 random digits.
        for (int size = Math.min(len / 2, 12); size >= 6; size--) {
            int tail = len - size * 2;
            if (tail < 1 || tail > 4) {
                continue;
            }
            if (s.substring(0, size).equals(s.substring(size, size * 2))) {
                return parseLong(s.substring(0, size));
            }
        }
        if (len >= 6 && len <= 12) {
            return parseLong(s);
        }
        return 0;
    }

    private static long parseLong(String digits) {
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
