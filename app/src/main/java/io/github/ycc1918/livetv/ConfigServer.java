package io.github.ycc1918.livetv;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 电视内置的局域网配置服务：在 8080-8090 上监听，
 * 提供配置网页以及保存 M3U / 订阅地址 / 清空源的接口。
 */
public final class ConfigServer {
    public interface Listener {
        void onSourceChanged();
    }

    private static final int MAX_BODY = 10 * 1024 * 1024;
    private static final int MAX_HEADER = 16 * 1024;
    private static final int START_PORT = 8080;
    private static final int END_PORT = 8090;

    private final Context appContext;
    private final Listener listener;
    private final Object lock = new Object();

    private ServerSocket serverSocket;
    private ExecutorService executor;
    private Thread acceptThread;
    private volatile boolean running;
    private volatile int port = -1;
    private volatile String lastError;

    public ConfigServer(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean start() {
        synchronized (lock) {
            if (running) return true;
            lastError = null;
            ServerSocket bound = null;
            String bindError = null;
            for (int p = START_PORT; p <= END_PORT; p++) {
                ServerSocket candidate = null;
                try {
                    candidate = new ServerSocket();
                    candidate.setReuseAddress(true);
                    candidate.bind(new InetSocketAddress(p), 8);
                    bound = candidate;
                    port = p;
                    break;
                } catch (IOException e) {
                    bindError = e.toString();
                    if (candidate != null) {
                        try {
                            candidate.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            if (bound == null) {
                lastError = "端口 " + START_PORT + "-" + END_PORT + " 均被占用"
                        + (bindError == null ? "" : "（" + bindError + "）");
                port = -1;
                return false;
            }
            serverSocket = bound;
            running = true;
            executor = Executors.newCachedThreadPool(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "livetv-config");
                    t.setDaemon(true);
                    return t;
                }
            });
            acceptThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    acceptLoop();
                }
            }, "livetv-config-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
            return true;
        }
    }

    public void stop() {
        synchronized (lock) {
            running = false;
            if (serverSocket != null) {
                try {
                    serverSocket.close();
                } catch (IOException ignored) {
                }
                serverSocket = null;
            }
            if (executor != null) {
                executor.shutdownNow();
                executor = null;
            }
            acceptThread = null;
            port = -1;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return port;
    }

    public String getLastError() {
        return lastError;
    }

    /** 本机可供局域网访问的地址，私有网段优先。 */
    public List<String> getBaseUrls() {
        List<Address> addresses = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    NetworkInterface ni = interfaces.nextElement();
                    try {
                        if (ni.isLoopback() || !ni.isUp()) continue;
                    } catch (Exception e) {
                        continue;
                    }
                    Enumeration<InetAddress> inetAddresses = ni.getInetAddresses();
                    while (inetAddresses.hasMoreElements()) {
                        InetAddress address = inetAddresses.nextElement();
                        if (!(address instanceof Inet4Address)) continue;
                        if (address.isLoopbackAddress() || address.isLinkLocalAddress()) continue;
                        String host = address.getHostAddress();
                        if (host == null || host.isEmpty() || host.contains("%")) continue;
                        addresses.add(new Address(host, rank(host), ni.getName()));
                    }
                }
            }
        } catch (Exception e) {
            lastError = e.toString();
        }
        Collections.sort(addresses);
        List<String> urls = new ArrayList<>();
        for (Address address : addresses) {
            if (port <= 0) break;
            String url = "http://" + address.host + ":" + port;
            if (!urls.contains(url)) urls.add(url);
        }
        return urls;
    }

    private static int rank(String host) {
        if (host.startsWith("192.168.")) return 0;
        if (host.startsWith("10.")) return 1;
        if (host.startsWith("172.")) {
            String[] parts = host.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    if (second >= 16 && second <= 31) return 2;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return 3;
    }

    private void acceptLoop() {
        while (running) {
            ServerSocket socket = serverSocket;
            if (socket == null) break;
            try {
                final Socket client = socket.accept();
                ExecutorService pool = executor;
                if (pool == null || pool.isShutdown()) {
                    closeQuietly(client);
                    break;
                }
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        handleClient(client);
                    }
                });
            } catch (IOException e) {
                if (running) {
                    lastError = e.toString();
                } else {
                    break;
                }
            } catch (Exception e) {
                if (running) lastError = e.toString();
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            Headers headers;
            try {
                headers = readHeaders(in);
                String path = stripQuery(headers.target);
                long contentLength = parseContentLength(headers);
                if (contentLength > MAX_BODY) {
                    throw new HttpError(413, "请求内容超过 10MB 限制");
                }
                if (headers.isChunked()) {
                    throw new HttpError(400, "不支持分块传输请求");
                }
                if (headers.method.equals("GET")) {
                    if (path.equals("/") || path.equals("/index.html")) {
                        sendAsset(out, "config.html");
                    } else if (path.equals("/favicon.ico")) {
                        sendEmpty(out, 204);
                    } else {
                        sendJson(out, 404, errorJson("页面不存在"));
                    }
                    return;
                }
                if (!headers.method.equals("POST")) {
                    throw new HttpError(405, "不支持的请求方法");
                }
                byte[] body = readBody(in, contentLength);
                routePost(path, body, out);
            } catch (HttpError e) {
                sendJson(out, e.status, errorJson(e.getMessage()));
            } catch (Exception e) {
                sendJson(out, 500, errorJson("服务器内部错误：" + safeMessage(e)));
            }
        } catch (IOException ignored) {
            // 客户端断开或超时，直接结束该连接
        }
    }

    private void routePost(String path, byte[] body, OutputStream out) throws Exception {
        if (path.equals("/api/m3u")) {
            String text = new String(body, StandardCharsets.UTF_8);
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            if (text.trim().isEmpty()) {
                throw new HttpError(400, "内容为空，请粘贴 m3u 内容或选择 m3u 文件");
            }
            if (M3uParser.looksLikeHls(text)) {
                throw new HttpError(400, "这看起来是单个 HLS 播放列表，不是频道清单；请把地址填到电视“设置”里");
            }
            List<Channel> channels = M3uParser.parse(text);
            if (channels.isEmpty()) {
                throw new HttpError(400, "没有解析到任何频道，请检查 #EXTINF 与频道地址格式");
            }
            int groups = M3uParser.groupOrder(channels).size();
            new SourceStore(appContext).setM3u(text, "局域网配置页", null);
            notifyChanged();
            sendJson(out, 200, saveOkJson(channels.size(), groups));
            return;
        }
        if (path.equals("/api/url")) {
            String url = new String(body, StandardCharsets.UTF_8).trim();
            if (url.isEmpty() || url.length() > 4096 || url.contains("\n") || url.contains("\r")
                    || !M3uFetcher.isHttpUrl(url)) {
                throw new HttpError(400, "请输入单行 http/https 订阅地址");
            }
            SourceLoader.LoadedSource loaded = SourceLoader.load(url);
            List<Channel> channels = M3uParser.parse(loaded.m3u);
            if (channels.isEmpty()) {
                throw new HttpError(400, "订阅内容里没有解析到任何频道");
            }
            int groups = M3uParser.groupOrder(channels).size();
            new SourceStore(appContext).setM3u(loaded.m3u, loaded.label, loaded.sourceUrl);
            notifyChanged();
            sendJson(out, 200, saveOkJson(channels.size(), groups));
            return;
        }
        if (path.equals("/api/clear")) {
            new SourceStore(appContext).clear();
            notifyChanged();
            sendJson(out, 200, "{\"ok\":true,\"channels\":0}");
            return;
        }
        if (path.equals("/") || path.equals("/index.html")) {
            throw new HttpError(405, "此地址仅支持 GET");
        }
        throw new HttpError(404, "接口不存在");
    }

    private void notifyChanged() {
        if (listener == null) return;
        try {
            listener.onSourceChanged();
        } catch (Exception ignored) {
        }
    }

    private void sendAsset(OutputStream out, String name) throws IOException {
        byte[] data;
        try (InputStream asset = appContext.getAssets().open(name)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = asset.read(chunk)) >= 0) {
                buffer.write(chunk, 0, n);
                if (buffer.size() > MAX_BODY) throw new IOException("配置页面过大");
            }
            data = buffer.toByteArray();
        }
        sendBytes(out, 200, "text/html; charset=utf-8", data);
    }

    private static String saveOkJson(int channels, int groups) {
        return "{\"ok\":true,\"channels\":" + channels + ",\"groups\":" + groups + "}";
    }

    private static String errorJson(String message) {
        return "{\"ok\":false,\"error\":\"" + escapeJson(message == null ? "未知错误" : message) + "\"}";
    }

    private static String escapeJson(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private static void sendJson(OutputStream out, int status, String json) throws IOException {
        sendBytes(out, status, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendEmpty(OutputStream out, int status) throws IOException {
        String head = "HTTP/1.1 " + status + " " + reason(status) + "\r\n"
                + "Content-Length: 0\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    private static void sendBytes(OutputStream out, int status, String contentType, byte[] data) throws IOException {
        String head = "HTTP/1.1 " + status + " " + reason(status) + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(data);
        out.flush();
    }

    private static String reason(int status) {
        switch (status) {
            case 200:
                return "OK";
            case 204:
                return "No Content";
            case 400:
                return "Bad Request";
            case 404:
                return "Not Found";
            case 405:
                return "Method Not Allowed";
            case 413:
                return "Payload Too Large";
            case 431:
                return "Request Header Fields Too Large";
            case 502:
                return "Bad Gateway";
            default:
                return "Internal Server Error";
        }
    }

    private static Headers readHeaders(InputStream in) throws IOException, HttpError {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) throw new HttpError(400, "请求不完整");
            buffer.write(b);
            if (buffer.size() > MAX_HEADER) throw new HttpError(431, "请求头过大");
            byte[] data = buffer.toByteArray();
            int n = data.length;
            boolean end = (n >= 4 && data[n - 4] == '\r' && data[n - 3] == '\n'
                    && data[n - 2] == '\r' && data[n - 1] == '\n')
                    || (n >= 2 && data[n - 2] == '\n' && data[n - 1] == '\n');
            if (end) break;
        }
        String headerText = new String(buffer.toByteArray(), StandardCharsets.ISO_8859_1);
        String[] lines = headerText.split("\r?\n");
        if (lines.length == 0) throw new HttpError(400, "请求行为空");
        String[] parts = lines[0].trim().split("\\s+");
        if (parts.length < 3) throw new HttpError(400, "请求行格式不正确");
        Headers headers = new Headers();
        headers.method = parts[0].toUpperCase(Locale.US);
        headers.target = parts[1];
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String key = line.substring(0, colon).trim().toLowerCase(Locale.US);
            String value = line.substring(colon + 1).trim();
            headers.values.put(key, value);
        }
        return headers;
    }

    private static long parseContentLength(Headers headers) throws HttpError {
        String value = headers.values.get("content-length");
        if (value == null || value.isEmpty()) return 0;
        try {
            long length = Long.parseLong(value);
            if (length < 0) throw new NumberFormatException("negative");
            return length;
        } catch (NumberFormatException e) {
            throw new HttpError(400, "Content-Length 不合法");
        }
    }

    private static byte[] readBody(InputStream in, long length) throws IOException, HttpError {
        if (length <= 0) return new byte[0];
        if (length > MAX_BODY) throw new HttpError(413, "请求内容超过 10MB 限制");
        byte[] body = new byte[(int) length];
        int offset = 0;
        while (offset < body.length) {
            int n = in.read(body, offset, body.length - offset);
            if (n < 0) throw new HttpError(400, "请求体不完整");
            offset += n;
        }
        return body;
    }

    private static String stripQuery(String target) {
        int q = target.indexOf('?');
        return q >= 0 ? target.substring(0, q) : target;
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static final class Headers {
        String method;
        String target;
        final Map<String, String> values = new HashMap<>();

        boolean isChunked() {
            String te = values.get("transfer-encoding");
            return te != null && te.toLowerCase(Locale.US).contains("chunked");
        }
    }

    private static final class HttpError extends Exception {
        final int status;

        HttpError(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private static final class Address implements Comparable<Address> {
        final String host;
        final int rank;
        final String name;

        Address(String host, int rank, String name) {
            this.host = host;
            this.rank = rank;
            this.name = name;
        }

        @Override
        public int compareTo(Address other) {
            if (rank != other.rank) return Integer.compare(rank, other.rank);
            return host.compareTo(other.host);
        }
    }
}
