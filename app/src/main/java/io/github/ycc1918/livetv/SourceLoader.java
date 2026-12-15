package io.github.ycc1918.livetv;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.Locale;

/**
 * 把用户/配置网页输入统一转换成可保存的 M3U 文本。
 * 支持：http(s) 订阅地址（下载 M3U）、直接填写的单个 HLS 地址（.m3u8 或内容为 HLS）、
 * 以及直接粘贴的 M3U 内容。
 */
public final class SourceLoader {
    public static final class LoadedSource {
        public final String m3u;
        public final String label;
        public final String sourceUrl;

        LoadedSource(String m3u, String label, String sourceUrl) {
            this.m3u = m3u;
            this.label = label;
            this.sourceUrl = sourceUrl;
        }
    }

    private SourceLoader() {
    }

    public static LoadedSource load(String input) throws IOException {
        String value = input == null ? "" : input.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("内容为空");
        boolean singleLine = value.indexOf('\n') < 0 && value.indexOf('\r') < 0;
        if (singleLine && M3uFetcher.isHttpUrl(value)) {
            if (isHlsUrl(value)) return singleHls(value, "HLS 地址");
            String text = M3uFetcher.fetch(value);
            if (M3uParser.looksLikeHls(text)) return singleHls(value, "订阅地址（HLS）");
            return new LoadedSource(text, "订阅地址", value);
        }
        if (singleLine && value.toLowerCase(Locale.US).startsWith("http")) {
            throw new IllegalArgumentException("订阅地址格式不正确，或地址中包含空格");
        }
        if (M3uParser.looksLikeHls(value)) {
            throw new IllegalArgumentException("检测到单个 HLS 播放列表：请填写它的播放地址，而不是粘贴播放列表内容");
        }
        return new LoadedSource(value, "本地输入", null);
    }

    private static boolean isHlsUrl(String url) {
        try {
            String path = new URI(url).getPath();
            return path != null && path.toLowerCase(Locale.US).endsWith(".m3u8");
        } catch (Exception e) {
            String u = url.toLowerCase(Locale.US);
            int q = u.indexOf('?');
            if (q >= 0) u = u.substring(0, q);
            return u.endsWith(".m3u8");
        }
    }

    private static LoadedSource singleHls(String url, String label) {
        String name = nameFromUrl(url);
        String m3u = "#EXTM3U\n#EXTINF:-1 group-title=\"网络直播\"," + cleanM3uName(name) + "\n" + url + "\n";
        return new LoadedSource(m3u, label, url);
    }

    private static String nameFromUrl(String url) {
        String name = "";
        try {
            String path = new URI(url).getPath();
            if (path != null) {
                while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
                int slash = path.lastIndexOf('/');
                name = slash >= 0 ? path.substring(slash + 1) : path;
                if (name.toLowerCase(Locale.US).endsWith(".m3u8")) {
                    name = name.substring(0, name.length() - 5);
                }
                name = URLDecoder.decode(name.replace("+", "%2B"), "UTF-8");
            }
        } catch (Exception ignored) {
        }
        name = cleanM3uName(name);
        return name.isEmpty() ? "网络直播" : name;
    }

    private static String cleanM3uName(String name) {
        if (name == null) return "";
        return name.replace(',', ' ').replace('\r', ' ').replace('\n', ' ').trim();
    }
}
