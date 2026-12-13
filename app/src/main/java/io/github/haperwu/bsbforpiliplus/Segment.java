package io.github.haperwu.bsbforpiliplus;

/** One SponsorBlock segment, times in milliseconds. */
public final class Segment {

    public final String uuid;
    public final String category;
    public final String actionType;
    public final long startMs;
    public final long endMs;
    public final long videoDurationMs;
    public final int votes;

    public Segment(String uuid, String category, String actionType,
                   long startMs, long endMs, long videoDurationMs, int votes) {
        this.uuid = uuid == null ? "" : uuid;
        this.category = category == null ? "sponsor" : category;
        this.actionType = actionType == null ? "skip" : actionType;
        this.startMs = startMs;
        this.endMs = endMs;
        this.videoDurationMs = videoDurationMs;
        this.votes = votes;
    }

    /**
     * A segment is skippable when it has a real range. {@code actionType=full}
     * segments carry {@code [0,0]} and mark the whole video, so they are never skipped,
     * and {@code mute} segments only make sense when the user opted into treating them as skips.
     */
    public boolean isSkippable(boolean muteAsSkip) {
        if (endMs <= startMs) {
            return false;
        }
        if ("full".equals(actionType)) {
            return false;
        }
        if ("mute".equals(actionType)) {
            return muteAsSkip;
        }
        return "skip".equals(actionType);
    }

    /** {@code mute} segments silence audio without seeking. */
    public boolean isMute() {
        return "mute".equals(actionType) && endMs > startMs;
    }

    /** {@code full} segments (usually {@code [0,0]}) mark the whole video. */
    public boolean isFullVideo() {
        return "full".equals(actionType);
    }

    /** {@code poi} segments are points of interest: they never move the playhead. */
    public boolean isPoi() {
        return "poi".equals(actionType);
    }

    public long durationMs() {
        return Math.max(0L, endMs - startMs);
    }

    public String label() {
        switch (category) {
            case "sponsor":
                return "赞助";
            case "selfpromo":
                return "自我推广";
            case "interaction":
                return "三连/互动";
            case "intro":
                return "片头";
            case "outro":
                return "片尾";
            case "preview":
                return "预览";
            case "filler":
                return "离题";
            case "music_offtopic":
                return "非音乐部分";
            case "exclusive_access":
                return "付费内容";
            case "poi_highlight":
                return "高能看点";
            case "padding":
                return "凑数";
            case "jumpscare":
                return "惊吓";
            case "aigc":
                return "AIGC";
            default:
                return category;
        }
    }

    @Override
    public String toString() {
        return category + "/" + actionType + " [" + (startMs / 1000.0) + " -> " + (endMs / 1000.0) + "]";
    }
}
