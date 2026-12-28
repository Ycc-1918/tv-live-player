package io.github.ycc1918.livetv;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * IPTV 回看（catchup）的时间窗口与 URL 生成。
 *
 * 当前山东移动单播源的实际保留时间实测为 7 天（144 小时可取，168 小时边缘，
 * 192 小时返回 404）；源里没有 catchup-days 时默认按最大可回看 7 天处理。
 * 如果 M3U 明确写了 catchup-days，则使用该值（限制在 1..30 天）。
 */
public final class Catchup {
    public static final int DEFAULT_DAYS = 7;
    public static final int MAX_DAYS = 30;
    public static final int SLOT_MINUTES = 30;
    public static final long SLOT_MS = SLOT_MINUTES * 60L * 1000L;
    public static final long DAY_MS = 24L * 60L * 60L * 1000L;
    private static final TimeZone BEIJING = TimeZone.getTimeZone("Asia/Shanghai");
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    private Catchup() {
    }

    /** 频道是否带有可展开的回看模板。 */
    public static boolean supports(Channel channel) {
        return buildUrl(channel, 1700000000000L, 1700000300000L) != null;
    }

    /** 可回看天数：M3U 的 catchup-days 优先，否则按实测最大 7 天。 */
    public static int days(Channel channel) {
        if (channel == null) return DEFAULT_DAYS;
        int d = channel.catchupDays > 0 ? channel.catchupDays : DEFAULT_DAYS;
        if (d < 1) d = 1;
        if (d > MAX_DAYS) d = MAX_DAYS;
        return d;
    }

    /**
     * 把 catchup-source 模板展开为指定时间段的回看 URL。
     * 已覆盖当前源里出现的三种模板；遇到未知模板或无法解析时返回 null。
     */
    public static String buildUrl(Channel channel, long startMs, long endMs) {
        if (channel == null || channel.catchupSource == null) return null;
        String s = channel.catchupSource.trim();
        if (s.isEmpty()) return null;
        s = s.replace("&amp;", "&");
        s = s.replace("${(b)10}", String.valueOf(startMs / 1000L));
        s = s.replace("${(e)10}", String.valueOf(endMs / 1000L));
        s = s.replace("${(b)yyyyMMddHHmmss}", formatBeijing(startMs, "yyyyMMddHHmmss"));
        s = s.replace("${(e)yyyyMMddHHmmss}", formatBeijing(endMs, "yyyyMMddHHmmss"));
        // 该模板在实测源里用 UTC 时间加 ".00Z"（模板字面量后缀 |-08:00 是源格式标记）。
        s = s.replace("${(b)yyyyMMdd'T'HHmmss'.00Z'|-08:00}",
                formatUtc(startMs, "yyyyMMdd'T'HHmmss'.00Z'"));
        s = s.replace("${(e)yyyyMMdd'T'HHmmss'.00Z'|-08:00}",
                formatUtc(endMs, "yyyyMMdd'T'HHmmss'.00Z'"));
        if (s.contains("${(")) return null;
        return M3uParser.normalizeUrl(s);
    }

    public static String formatBeijing(long ms, String pattern) {
        return format(ms, pattern, BEIJING, Locale.CHINA);
    }

    public static String formatUtc(long ms, String pattern) {
        return format(ms, pattern, UTC, Locale.US);
    }

    private static String format(long ms, String pattern, TimeZone zone, Locale locale) {
        SimpleDateFormat f = new SimpleDateFormat(pattern, locale);
        f.setTimeZone(zone);
        return f.format(new Date(ms));
    }

    /** 北京时间的某一天 00:00:00.000。 */
    public static long startOfDay(long ms) {
        Calendar c = Calendar.getInstance(BEIJING, Locale.CHINA);
        c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** daysAgo=0 是今天，1 是昨天…… */
    public static long dayStart(long nowMs, int daysAgo) {
        return startOfDay(nowMs) - daysAgo * DAY_MS;
    }

    /**
     * 某一天可回看的 30 分钟时段，按最新到最旧排序。
     * 只返回已经完整结束、且落在「最近 days 天」窗口内的时段。
     */
    public static List<long[]> slotsForDay(long dayStartMs, long nowMs, int days) {
        List<long[]> slots = new ArrayList<>();
        long windowStart = nowMs - days * DAY_MS;
        long dayEnd = dayStartMs + DAY_MS;
        for (long start = dayStartMs; start + SLOT_MS <= dayEnd && start + SLOT_MS <= nowMs;
             start += SLOT_MS) {
            if (start >= windowStart) {
                slots.add(new long[]{start, start + SLOT_MS});
            }
        }
        Collections.reverse(slots);
        return slots;
    }

    public static String slotLabel(long startMs, long endMs) {
        return formatBeijing(startMs, "HH:mm") + " – " + formatBeijing(endMs, "HH:mm");
    }

    public static String dateLabel(long dayStartMs, int daysAgo) {
        String date = formatBeijing(dayStartMs, "MM-dd EEE");
        String relative = daysAgo == 0 ? "今天" : (daysAgo == 1 ? "昨天" : daysAgo + "天前");
        return date + " · " + relative;
    }

    /** "今天 / 昨天 / 前天"（其他日期返回空串）。 */
    public static String relativeDayLabel(long ms, long nowMs) {
        long diff = Math.round((double) (startOfDay(nowMs) - startOfDay(ms)) / DAY_MS);
        if (diff == 0) return "今天";
        if (diff == 1) return "昨天";
        if (diff == 2) return "前天";
        return "";
    }

    /** 进度条光标的完整描述："12月27日 21:35 · 昨天"。 */
    public static String detailedTimeLabel(long ms, long nowMs) {
        String base = formatBeijing(ms, "M月d日 HH:mm");
        String rel = relativeDayLabel(ms, nowMs);
        return rel.isEmpty() ? base : base + " · " + rel;
    }

    /** 一段时间的起止时钟，例如 "20:07–21:47"。 */
    public static String clockRange(long startMs, long endMs) {
        return formatBeijing(startMs, "HH:mm") + "–" + formatBeijing(endMs, "HH:mm");
    }

    /** 节目单一行的时间前缀，例如 "12-27 20:07–21:47"。 */
    public static String programRowTime(long startMs, long endMs) {
        return formatBeijing(startMs, "MM-dd HH:mm") + "–" + formatBeijing(endMs, "HH:mm");
    }

    /** 回看播放 OSD 用的时间范围，例如 "12-27 20:07 – 21:47"。 */
    public static String rangeLabel(long startMs, long endMs) {
        return formatBeijing(startMs, "MM-dd HH:mm") + " – " + formatBeijing(endMs, "HH:mm");
    }
}
