package io.github.ycc1918.livetv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 通过 http(s) 获取 M3U 订阅，带重定向、超时和 10MB 上限。
 * 文本优先按 UTF-8 严格解码，失败后回退 GB18030（兼容国内 GBK 源）。
 */
public final class M3uFetcher {
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final int MAX_REDIRECTS = 5;
    private static final String USER_AGENT = "TVLivePlayer/1.0";

    private M3uFetcher() {
    }

    public static boolean isHttpUrl(String value) {
        if (value == null) return false;
        String s = value.trim();
        String lower = s.toLowerCase(Locale.US);
        if (!(lower.startsWith("http://") || lower.startsWith("https://"))) return false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return false;
        }
        return true;
    }

    public static String fetch(String url) throws IOException {
        String current = url == null ? "" : url.trim();
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            if (!isHttpUrl(current)) {
                throw new MalformedURLException("仅支持 http:// 或 https:// 地址");
            }
            HttpURLConnection conn = null;
            try {
                URL u = new URL(current);
                conn = (HttpURLConnection) u.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Accept", "*/*");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.trim().isEmpty()) {
                        throw new IOException("HTTP " + code + " 重定向缺少地址");
                    }
                    if (redirect == MAX_REDIRECTS) throw new IOException("重定向次数过多");
                    URL next = new URL(u, location.trim());
                    current = next.toString();
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new IOException("HTTP " + code);
                }
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int total = 0;
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        total += n;
                        if (total > MAX_BYTES) throw new IOException("直播源文件超过 10MB 限制");
                        out.write(buf, 0, n);
                    }
                    return decode(out.toByteArray());
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw new IOException("重定向次数过多");
    }

    static String decode(byte[] data) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(data, Charset.forName("GB18030"));
        }
    }
}
