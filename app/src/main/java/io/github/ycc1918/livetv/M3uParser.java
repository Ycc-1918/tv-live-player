package io.github.ycc1918.livetv;

import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 M3U / M3U8 直播源（#EXTINF + 频道地址）。
 * 支持 group-title / #EXTGRP、#EXTVLCOPT 的 UA/Referer、
 * 行尾 |User-Agent=...&Referer=... 选项，以及组播地址归一化。
 */
public final class M3uParser {
    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9_-]+)=\"([^\"]*)\"");
    private static final Pattern EPG_ATTR = Pattern.compile("(?:url-tvg|x-tvg-url)\\s*=\\s*\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final String DEFAULT_GROUP = "未分组";

    private M3uParser() {
    }

    /** 读取 #EXTM3U 头部的 url-tvg（或 x-tvg-url）；没有则返回 null。 */
    public static String parseEpgUrl(String text) {
        if (text == null) return null;
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.startsWith("\uFEFF")) line = line.substring(1).trim();
            if (!line.startsWith("#EXTM3U")) continue;
            Matcher m = EPG_ATTR.matcher(line);
            if (m.find()) {
                String value = unescapeHtml(m.group(1)).trim();
                for (String token : value.split("[\\s,]+")) {
                    if (token.startsWith("http://") || token.startsWith("https://")) return token;
                }
            }
        }
        return null;
    }

    public static List<Channel> parse(String text) {
        List<Channel> out = new ArrayList<>();
        if (text == null) return out;
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        String[] lines = text.split("\\r?\\n");
        Set<String> seen = new HashSet<>();

        boolean pending = false;
        String pendingName = null;
        String pendingGroup = null;
        String extGroup = null;
        String extUserAgent = null;
        String extReferrer = null;
        String pendingCatchupSource = null;
        int pendingCatchupDays = 0;
        String pendingTvgId = null;
        String pendingTvgName = null;

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;

            if (line.startsWith("#")) {
                if (line.startsWith("#EXTINF:")) {
                    int comma = findNameComma(line);
                    String meta = comma >= 0 ? line.substring(0, comma) : line;
                    String name = comma >= 0 ? line.substring(comma + 1).trim() : "";
                    Map<String, String> attrs = new HashMap<>();
                    Matcher m = ATTR.matcher(meta);
                    while (m.find()) {
                        attrs.put(m.group(1).toLowerCase(Locale.US), m.group(2));
                    }
                    if (name.isEmpty()) name = unescapeHtml(attrs.get("tvg-name"));
                    if (name == null || name.isEmpty()) name = unescapeHtml(attrs.get("tvg-id"));
                    pendingName = cleanName(name);
                    String group = attrs.get("group-title");
                    pendingGroup = group != null ? unescapeHtml(group).trim() : null;
                    extGroup = null;
                    extUserAgent = null;
                    extReferrer = null;
                    pendingCatchupSource = null;
                    pendingCatchupDays = 0;
                    pendingTvgId = emptyToNull(unescapeHtml(attrs.get("tvg-id")) == null
                            ? null : unescapeHtml(attrs.get("tvg-id")).trim());
                    pendingTvgName = emptyToNull(unescapeHtml(attrs.get("tvg-name")) == null
                            ? null : unescapeHtml(attrs.get("tvg-name")).trim());
                    String catchupSource = unescapeHtml(attrs.get("catchup-source"));
                    if (catchupSource != null) {
                        pendingCatchupSource = emptyToNull(catchupSource.trim());
                    }
                    pendingCatchupDays = parsePositiveInt(attrs.get("catchup-days"));
                    pending = true;
                } else if (line.startsWith("#EXTGRP:")) {
                    if (pending) {
                        String g = unescapeHtml(line.substring("#EXTGRP:".length()).trim());
                        if (!g.isEmpty()) extGroup = g;
                    }
                } else if (line.startsWith("#EXTVLCOPT:")) {
                    if (pending) {
                        String opt = line.substring("#EXTVLCOPT:".length());
                        int eq = opt.indexOf('=');
                        if (eq > 0) {
                            String key = opt.substring(0, eq).trim().toLowerCase(Locale.US);
                            String value = opt.substring(eq + 1).trim();
                            if (key.equals("http-user-agent")) extUserAgent = value;
                            else if (key.equals("http-referrer") || key.equals("http-referer")) extReferrer = value;
                        }
                    }
                }
                continue;
            }

            // 频道地址行
            String[] split = splitOptions(line);
            String url = normalizeUrl(split[0]);
            if (url.isEmpty()) {
                pending = false;
                continue;
            }
            String name = pending ? pendingName : nameFromUrl(line);
            if (name == null || name.isEmpty()) name = "频道 " + (out.size() + 1);

            Map<String, String> options = parseOptions(split[1]);
            String ua = firstNonEmpty(options.get("user-agent"), options.get("ua"), extUserAgent);
            String referrer = firstNonEmpty(options.get("referer"), options.get("referrer"), extReferrer);
            String group = pendingGroup != null && !pendingGroup.isEmpty()
                    ? pendingGroup
                    : (extGroup != null && !extGroup.isEmpty() ? extGroup : DEFAULT_GROUP);

            String key = name + "\n" + url;
            if (seen.add(key)) {
                out.add(new Channel(name, url, group, tagFor(url),
                        emptyToNull(ua), emptyToNull(referrer), out.size() + 1,
                        pendingCatchupSource, pendingCatchupDays, pendingTvgId, pendingTvgName));
            }

            pending = false;
            pendingName = null;
            pendingGroup = null;
            extGroup = null;
            extUserAgent = null;
            extReferrer = null;
            pendingCatchupSource = null;
            pendingCatchupDays = 0;
            pendingTvgId = null;
            pendingTvgName = null;
        }
        return out;
    }

    private static int parsePositiveInt(String value) {
        if (value == null) return 0;
        try {
            return Math.max(0, Integer.parseInt(value.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 判断内容是否是单个 HLS 播放列表（而不是 IPTV 的频道清单）。 */
    public static boolean looksLikeHls(String text) {
        if (text == null) return false;
        return text.contains("#EXT-X-TARGETDURATION")
                || text.contains("#EXT-X-STREAM-INF")
                || text.contains("#EXT-X-MEDIA-SEQUENCE")
                || text.contains("#EXT-X-PLAYLIST-TYPE");
    }

    /**
     * 归一化播放地址：
     * igmp:// -> udp://@；udp/rtp 的组播地址缺少 @ 时补上 @。
     */
    public static String normalizeUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.startsWith("\uFEFF")) s = s.substring(1).trim();
        if (s.isEmpty()) return "";
        int sep = s.indexOf("://");
        if (sep <= 0) {
            return s.startsWith("//") ? "http:" + s : s;
        }
        String scheme = s.substring(0, sep).toLowerCase(Locale.US);
        String rest = s.substring(sep + 3);
        if (scheme.equals("igmp")) {
            boolean hasAt = rest.startsWith("@");
            String authAndTail = hasAt ? rest.substring(1) : rest;
            int slash = indexOfAny(authAndTail, "/?#");
            String authority = slash >= 0 ? authAndTail.substring(0, slash) : authAndTail;
            String tail = slash >= 0 ? authAndTail.substring(slash) : "";
            if (!hasAt && isMulticastAuthority(authority)) hasAt = true;
            return "udp://" + (hasAt ? "@" : "") + authority + tail;
        }
        if (scheme.equals("udp") || scheme.equals("rtp")) {
            if (rest.startsWith("@")) return scheme + "://" + rest;
            int slash = indexOfAny(rest, "/?#");
            String authority = slash >= 0 ? rest.substring(0, slash) : rest;
            String tail = slash >= 0 ? rest.substring(slash) : "";
            boolean multicast = isMulticastAuthority(authority);
            return scheme + "://" + (multicast ? "@" : "") + authority + tail;
        }
        return scheme + "://" + rest;
    }

    /** 传入归一化后的 url：判断是否需要 MulticastLock。 */
    public static boolean isMulticastUrl(String url) {
        if (url == null) return false;
        String s = url.trim().toLowerCase(Locale.US);
        return s.startsWith("udp://@") || s.startsWith("rtp://@") || s.startsWith("igmp://");
    }

    static boolean isMulticastHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String h = host.toLowerCase(Locale.US);
        if (h.indexOf(':') < 0) {
            int dot = h.indexOf('.');
            if (dot <= 0) return false;
            String first = h.substring(0, dot);
            if (!first.matches("\\d{1,3}")) return false;
            // 只检查首个字节前先确保是 IPv4
            if (!h.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return false;
            try {
                int value = Integer.parseInt(first);
                return value >= 224 && value <= 239;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return h.startsWith("ff");
    }

    private static boolean isMulticastAuthority(String authority) {
        String h = authority;
        int at = h.lastIndexOf('@');
        if (at >= 0) h = h.substring(at + 1);
        if (isMulticastHost(hostOfAuthority(h))) return true;
        // 某些源里 IPv6 地址没有加方括号，如 rtp://ff15::1:5000
        int colons = 0;
        for (int i = 0; i < h.length(); i++) {
            if (h.charAt(i) == ':') colons++;
        }
        return colons >= 2 && h.toLowerCase(Locale.US).startsWith("ff");
    }

    private static String hostOfAuthority(String authority) {
        String h = authority;
        int at = h.lastIndexOf('@');
        if (at >= 0) h = h.substring(at + 1);
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            return end > 0 ? h.substring(1, end) : h.substring(1);
        }
        int colon = h.indexOf(':');
        if (colon >= 0) h = h.substring(0, colon);
        return h;
    }

    private static int indexOfAny(String s, String chars) {
        int best = -1;
        for (int i = 0; i < s.length(); i++) {
            if (chars.indexOf(s.charAt(i)) >= 0) {
                best = i;
                break;
            }
        }
        return best;
    }

    private static int findNameComma(String line) {
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') inQuotes = !inQuotes;
            else if (c == ',' && !inQuotes) return i;
        }
        return -1;
    }

    private static String[] splitOptions(String raw) {
        int pipe = raw.indexOf('|');
        if (pipe < 0) return new String[]{raw, null};
        String url = raw.substring(0, pipe).trim();
        String opts = raw.substring(pipe + 1).trim();
        if (opts.isEmpty()) return new String[]{url, null};
        return new String[]{url, opts.replace("&amp;", "&")};
    }

    private static Map<String, String> parseOptions(String opts) {
        Map<String, String> map = new HashMap<>();
        if (opts == null || opts.isEmpty()) return map;
        for (String part : opts.split("&")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String key = part.substring(0, eq).trim().toLowerCase(Locale.US);
            String value = decodeOption(part.substring(eq + 1).trim());
            if (!value.isEmpty()) map.put(key, value);
        }
        return map;
    }

    private static String decodeOption(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    private static String nameFromUrl(String raw) {
        String main = splitOptions(raw)[0];
        int q = main.indexOf('?');
        if (q >= 0) main = main.substring(0, q);
        while (main.endsWith("/")) main = main.substring(0, main.length() - 1);
        int slash = main.lastIndexOf('/');
        String last = slash >= 0 ? main.substring(slash + 1) : main;
        int scheme = last.indexOf("://");
        if (scheme >= 0) last = last.substring(scheme + 3);
        try {
            last = URLDecoder.decode(last.replace("+", "%2B"), "UTF-8");
        } catch (Exception ignored) {
        }
        last = cleanName(last);
        return last.isEmpty() ? "" : last;
    }

    private static String tagFor(String url) {
        String s = url.toLowerCase(Locale.US);
        if (s.startsWith("rtp://")) return s.startsWith("rtp://@") ? "组播" : "RTP";
        if (s.startsWith("udp://")) return s.startsWith("udp://@") ? "组播" : "UDP";
        if (s.startsWith("igmp://")) return "组播";
        if (s.startsWith("rtsp://")) return "RTSP";
        if (s.startsWith("http://") || s.startsWith("https://")) {
            String path = s;
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            return path.endsWith(".m3u8") ? "HLS" : "HTTP";
        }
        return "直播";
    }

    private static String cleanName(String value) {
        if (value == null) return "";
        String s = value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static String unescapeHtml(String value) {
        if (value == null) return null;
        return value.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&amp;", "&");
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isEmpty()) return v;
        }
        return null;
    }

    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /** 供未来扩展/测试使用：返回分组出现的顺序。 */
    static List<String> groupOrder(List<Channel> channels) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (Channel ch : channels) set.add(ch.group);
        return new ArrayList<>(set);
    }
}
