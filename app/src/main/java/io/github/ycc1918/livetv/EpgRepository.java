package io.github.ycc1918.livetv;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.GZIPInputStream;

/**
 * 从 M3U 的 url-tvg 指定的 XMLTV(.xml.gz) 加载节目单。
 * 仅保留标题和起止时间；解析后在 cacheDir 缓存二进制数据（fresh 6 小时内直接复用），
 * 网络失败时回退到旧的本地缓存。全部在后台线程执行，结果回调到主线程。
 */
public final class EpgRepository {
    public interface Listener {
        void onEpgLoaded(EpgData data, String error);
    }

    private static final long CACHE_TTL_MS = 6L * 60L * 60L * 1000L;
    private static final long STALE_MAX_MS = 10L * 24L * 60L * 60L * 1000L;
    private static final String USER_AGENT = "TVLivePlayer/1.0";

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile EpgData memoryData;
    private volatile String memoryUrl = "";
    private volatile long memoryLoadedAt;
    private volatile long generation;

    public EpgRepository(Context context) {
        this.appContext = context.getApplicationContext();
    }

    /** 内存里是否已有同一 URL 的新鲜数据。 */
    public EpgData getFreshData(String epgUrl) {
        if (epgUrl == null || memoryData == null) return null;
        if (!epgUrl.equals(memoryUrl)) return null;
        if (System.currentTimeMillis() - memoryLoadedAt > CACHE_TTL_MS) return null;
        return memoryData;
    }

    public void loadAsync(final String epgUrl, final Listener listener) {
        if (epgUrl == null || epgUrl.trim().isEmpty()) {
            listener.onEpgLoaded(null, "没有 EPG 地址");
            return;
        }
        EpgData fresh = getFreshData(epgUrl);
        if (fresh != null) {
            listener.onEpgLoaded(fresh, null);
            return;
        }
        final long myGeneration = ++generation;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                EpgData result = null;
                String error = null;
                File cache = new File(appContext.getCacheDir(), "epg_cache.bin");
                File meta = new File(appContext.getCacheDir(), "epg_cache.meta");
                String[] cachedMeta = readMeta(meta);
                boolean sameUrl = cachedMeta != null && epgUrl.equals(cachedMeta[0]);
                long cachedTs = cachedMeta == null ? 0L : parseLong(cachedMeta[1]);
                long now = System.currentTimeMillis();
                if (sameUrl && cachedTs > 0 && now - cachedTs < CACHE_TTL_MS) {
                    try {
                        result = readCache(cache);
                    } catch (Throwable ignored) {
                        result = null;
                    }
                }
                if (result == null) {
                    File tmp = new File(appContext.getCacheDir(), "epg_download.tmp");
                    try {
                        download(epgUrl, tmp);
                        result = parseXml(tmp);
                        if (result.channelCount() == 0 || result.programCount() == 0) {
                            throw new IOException("EPG 内容为空或格式不正确");
                        }
                        try {
                            writeCache(cache, result);
                            writeMeta(meta, epgUrl, System.currentTimeMillis());
                        } catch (Throwable ignored) {
                            // 缓存写入失败不影响本次解析结果
                        }
                    } catch (Throwable t) {
                        error = describeError(t);
                        if (sameUrl && cachedTs > 0 && System.currentTimeMillis() - cachedTs < STALE_MAX_MS) {
                            try {
                                EpgData stale = readCache(cache);
                                if (stale != null) {
                                    result = stale;
                                    error = null;
                                }
                            } catch (Throwable ignored) {
                                result = null;
                            }
                        }
                    } finally {
                        try {
                            if (tmp.exists()) tmp.delete();
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (result != null) {
                    error = null;
                    memoryData = result;
                    memoryUrl = epgUrl;
                    memoryLoadedAt = System.currentTimeMillis();
                }
                final EpgData finalResult = result;
                final String finalError = error;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (myGeneration != generation) return;
                        listener.onEpgLoaded(finalResult, finalError);
                    }
                });
            }
        }, "tv-live-epg");
        t.setDaemon(true);
        t.start();
    }

    private static String describeError(Throwable t) {
        if (t == null) return "节目单加载失败";
        String msg = t.getMessage();
        if (msg != null && !msg.trim().isEmpty()) return msg;
        return t.getClass().getSimpleName();
    }

    private static void download(String urlStr, File outFile) throws IOException {
        URL url = new URL(urlStr);
        for (int i = 0; i <= 6; i++) {
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(45000);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Accept", "*/*");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.trim().isEmpty()) {
                        throw new IOException("EPG 重定向缺少地址");
                    }
                    url = new URL(url, location);
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new IOException("EPG 服务器返回 HTTP " + code);
                }
                InputStream in = conn.getInputStream();
                FileOutputStream fos = new FileOutputStream(outFile);
                try {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
                    fos.flush();
                } finally {
                    try { fos.close(); } catch (Throwable ignored) { }
                    try { in.close(); } catch (Throwable ignored) { }
                }
                return;
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("EPG 地址重定向次数过多");
    }

    private static EpgData parseXml(File rawFile) throws Exception {
        EpgData data = new EpgData();
        InputStream raw = new BufferedInputStream(new FileInputStream(rawFile), 65536);
        raw.mark(2);
        int b1 = raw.read();
        int b2 = raw.read();
        raw.reset();
        InputStream in = (b1 == 0x1f && b2 == 0x8b) ? new GZIPInputStream(raw, 65536) : raw;
        Reader reader = new InputStreamReader(in, "UTF-8");
        try {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(reader);
            int event = parser.getEventType();
            String currentChannel = null;
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    String tag = parser.getName();
                    if ("channel".equals(tag)) {
                        String id = trimToNull(parser.getAttributeValue(null, "id"));
                        currentChannel = id;
                        if (id != null) {
                            data.ensureChannel(id);
                            data.addAlias(id, id);
                        }
                    } else if ("display-name".equals(tag) && currentChannel != null) {
                        String dn = parser.nextText();
                        if (dn != null && !dn.trim().isEmpty()) data.addAlias(dn.trim(), currentChannel);
                    } else if ("programme".equals(tag)) {
                        String channelId = trimToNull(parser.getAttributeValue(null, "channel"));
                        String start = parser.getAttributeValue(null, "start");
                        String stop = parser.getAttributeValue(null, "stop");
                        String title = "";
                        while (true) {
                            int e = parser.next();
                            if (e == XmlPullParser.END_DOCUMENT) break;
                            if (e == XmlPullParser.END_TAG && "programme".equals(parser.getName())) break;
                            if (e == XmlPullParser.START_TAG && "title".equals(parser.getName())) {
                                String t = parser.nextText();
                                if (t != null) title = t.trim();
                            }
                        }
                        if (channelId != null && !title.isEmpty()) {
                            long startMs = EpgData.parseXmltvTime(start);
                            long stopMs = EpgData.parseXmltvTime(stop);
                            if (startMs > 0 && stopMs > startMs
                                    && (channelId.length() > 0)) {
                                data.addProgram(channelId, new EpgData.Program(title, startMs, stopMs));
                            }
                        }
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    if ("channel".equals(parser.getName())) currentChannel = null;
                }
                event = parser.next();
            }
        } finally {
            try { reader.close(); } catch (Throwable ignored) { }
        }
        data.finish();
        return data;
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String s = value.trim();
        return s.isEmpty() ? null : s;
    }

    private static void writeCache(File cache, EpgData data) throws IOException {
        File tmp = new File(cache.getAbsolutePath() + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        BufferedOutputStream bos = new BufferedOutputStream(fos, 65536);
        try {
            data.writeTo(bos);
            bos.flush();
        } finally {
            try { bos.close(); } catch (Throwable ignored) { }
        }
        if (cache.exists() && !cache.delete()) {
            // Windows 上被占用时不能直接替换；下次重新生成。
            tmp.delete();
            throw new IOException("无法替换 EPG 缓存");
        }
        if (!tmp.renameTo(cache)) {
            tmp.delete();
            throw new IOException("无法写入 EPG 缓存");
        }
    }

    private static EpgData readCache(File cache) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(cache), 65536);
        try {
            return EpgData.readFrom(in);
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static String[] readMeta(File meta) {
        if (meta == null || !meta.exists()) return null;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(meta), "UTF-8"));
            String url = br.readLine();
            String ts = br.readLine();
            if (url == null || ts == null) return null;
            return new String[]{url, ts};
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (br != null) try { br.close(); } catch (Throwable ignored) { }
        }
    }

    private static void writeMeta(File meta, String url, long ts) throws IOException {
        Writer w = new OutputStreamWriter(new FileOutputStream(meta), "UTF-8");
        try {
            w.write(url);
            w.write("\n");
            w.write(String.valueOf(ts));
            w.write("\n");
            w.flush();
        } finally {
            try { w.close(); } catch (Throwable ignored) { }
        }
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable ignored) {
            return 0L;
        }
    }
}
