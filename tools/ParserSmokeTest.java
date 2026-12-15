package io.github.ycc1918.livetv;

import java.util.Arrays;
import java.util.List;

/** 纯 JVM 冒烟测试：不依赖 Android，用于验证 M3U 解析与输入归一化逻辑。 */
public final class ParserSmokeTest {
    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        testParseBasics();
        testNormalize();
        testHlsDetection();
        testSourceLoader();
        System.out.println("ALL PASSED (" + passed + " assertions)");
    }

    private static void testParseBasics() {
        String m3u = "\uFEFF#EXTM3U\n"
                + "#EXTINF:-1 tvg-id=\"cctv1\" group-title=\"央视\",CCTV-1 综合\n"
                + "igmp://239.0.0.1:5000\n"
                + "#EXTINF:-1 tvg-name=\"CCTV2\" group-title=\"央视\" http-user-agent=\"UA/1.0\" http-referrer=\"http://ref\"\n"
                + "rtp://239.0.0.2:5002|User-Agent=OptUA&Referer=http%3A%2F%2Fopt\n"
                + "#EXTINF:-1,\n"
                + "rtsp://10.0.0.1/live/ch1\n"
                + "#EXTINF:-1 group-title=\"地方\",湖南卫视\n"
                + "#EXTGRP:卫视\n"
                + "#EXTVLCOPT:http-user-agent=UA/2.0\n"
                + "http://example.com/hn.m3u8?x=1\n"
                + "#EXTINF:-1 group-title=\"地方\",湖南卫视\n"
                + "http://example.com/hn.m3u8?x=1\n"
                + "http://example.com/unnamed.ts\n";

        List<Channel> list = M3uParser.parse(m3u);
        check(list.size() == 5, "channel count should be 5 after dedupe, got " + list.size());
        check(list.get(0).name.equals("CCTV-1 综合"), "first name");
        check(list.get(0).url.equals("udp://@239.0.0.1:5000"), "igmp normalized");
        check(list.get(0).group.equals("央视"), "first group");
        check(list.get(0).tag.equals("组播"), "first tag");
        check(list.get(0).number == 1, "first number");

        Channel c2 = list.get(1);
        check(c2.name.equals("CCTV2"), "tvg-name fallback, got " + c2.name);
        check(c2.url.equals("rtp://@239.0.0.2:5002"), "rtp normalized");
        check("OptUA".equals(c2.userAgent), "line option UA wins, got " + c2.userAgent);
        check("http://opt".equals(c2.referrer), "line option referrer decoded, got " + c2.referrer);
        check(c2.tag.equals("组播"), "rtp multicast tag");
        check(c2.number == 2, "second number");

        Channel c3 = list.get(2);
        check(c3.name.equals("频道 3"), "fallback name, got " + c3.name);
        check(c3.group.equals("未分组"), "default group");
        check(c3.tag.equals("RTSP"), "rtsp tag");

        Channel c4 = list.get(3);
        check(c4.name.equals("湖南卫视"), "c4 name");
        check(c4.group.equals("地方"), "group-title wins over EXTGRP");
        check("UA/2.0".equals(c4.userAgent), "EXTVLCOPT UA, got " + c4.userAgent);
        check(c4.tag.equals("HLS"), "hls tag, got " + c4.tag);
        check(c4.number == 4, "fourth number");

        Channel c5 = list.get(4);
        check(c5.name.equals("unnamed.ts"), "name from url, got " + c5.name);
        check(c5.tag.equals("HTTP"), "http tag");
        check(c5.number == 5, "fifth number");

        List<Channel> withExtGroup = M3uParser.parse(
                "#EXTM3U\n#EXTINF:-1,测试台\n#EXTGRP:卫视\n#EXTVLCOPT:http-referrer=http://r.example/\nudp://239.9.9.9:1234\n");
        check(withExtGroup.size() == 1, "extgroup count");
        check(withExtGroup.get(0).group.equals("卫视"), "EXTGRP used when group-title absent");
        check(withExtGroup.get(0).url.equals("udp://@239.9.9.9:1234"), "udp multicast @ added");
        check(withExtGroup.get(0).tag.equals("组播"), "udp multicast tag");
        check("http://r.example/".equals(withExtGroup.get(0).referrer), "EXTVLCOPT referrer");

        List<Channel> unicast = M3uParser.parse("#EXTM3U\n#EXTINF:-1,UDP 单播\nudp://192.168.1.10:8000\n");
        check(unicast.get(0).url.equals("udp://192.168.1.10:8000"), "unicast udp unchanged");
        check(unicast.get(0).tag.equals("UDP"), "unicast udp tag");
        check(!M3uParser.isMulticastUrl(unicast.get(0).url), "unicast not multicast lock");

        List<String> order = M3uParser.groupOrder(list);
        check(order.equals(Arrays.asList("央视", "未分组", "地方")), "group order, got " + order);
    }

    private static void testNormalize() {
        check(M3uParser.normalizeUrl("igmp://239.1.1.1:8000").equals("udp://@239.1.1.1:8000"), "igmp v4");
        check(M3uParser.normalizeUrl("igmp://239.1.1.1:8000/foo").equals("udp://@239.1.1.1:8000/foo"), "igmp v4 with path");
        check(M3uParser.normalizeUrl("igmp://@239.1.1.1:8000").equals("udp://@239.1.1.1:8000"), "igmp already @");
        check(M3uParser.normalizeUrl("igmp://192.168.1.10:8000").equals("udp://192.168.1.10:8000"), "igmp unicast no @");
        check(M3uParser.normalizeUrl("udp://@239.1.1.1:8000").equals("udp://@239.1.1.1:8000"), "udp already @");
        check(M3uParser.normalizeUrl("udp://239.1.1.1:8000").equals("udp://@239.1.1.1:8000"), "udp add @");
        check(M3uParser.normalizeUrl("rtp://239.1.1.1:5000").equals("rtp://@239.1.1.1:5000"), "rtp add @");
        check(M3uParser.normalizeUrl("udp://192.168.1.10:8000").equals("udp://192.168.1.10:8000"), "udp unicast unchanged");
        check(M3uParser.normalizeUrl("igmp://[ff15::1]:8000").equals("udp://@[ff15::1]:8000"), "igmp v6, got " + M3uParser.normalizeUrl("igmp://[ff15::1]:8000"));
        check(M3uParser.normalizeUrl("rtp://ff15::1:5000").equals("rtp://@ff15::1:5000"), "rtp v6 no brackets, got " + M3uParser.normalizeUrl("rtp://ff15::1:5000"));
        check(M3uParser.normalizeUrl("HTTP://Example.com/x").equals("http://Example.com/x"), "scheme lowercased");
        check(M3uParser.normalizeUrl("//example.com/x").equals("http://example.com/x"), "scheme-relative");
        check(M3uParser.normalizeUrl("  \uFEFFhttp://a/b  ").equals("http://a/b"), "trim and bom");
        check(M3uParser.normalizeUrl("").isEmpty(), "empty");

        check(M3uParser.isMulticastUrl("udp://@239.1.1.1:8000"), "multicast udp");
        check(M3uParser.isMulticastUrl("rtp://@239.1.1.1:5000"), "multicast rtp");
        check(M3uParser.isMulticastUrl("igmp://239.1.1.1:8000"), "multicast igmp raw");
        check(!M3uParser.isMulticastUrl("http://239.1.1.1:8000"), "http not multicast");
    }

    private static void testHlsDetection() {
        check(M3uParser.looksLikeHls("#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg.ts"), "hls target duration");
        check(M3uParser.looksLikeHls("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nlow.m3u8"), "hls master");
        check(M3uParser.looksLikeHls("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:1\n"), "hls media sequence");
        check(!M3uParser.looksLikeHls("#EXTM3U\n#EXTINF:-1,CCTV\nhttp://x/a.m3u8\n"), "iptv m3u is not single hls");
        check(!M3uParser.looksLikeHls(null), "null not hls");
    }

    private static void testSourceLoader() throws Exception {
        SourceLoader.LoadedSource hls = SourceLoader.load("http://example.com/live/cctv1.m3u8?token=1");
        check(hls.label.equals("HLS 地址"), "hls label, got " + hls.label);
        check("http://example.com/live/cctv1.m3u8?token=1".equals(hls.sourceUrl), "hls sourceUrl");
        List<Channel> hlsChannels = M3uParser.parse(hls.m3u);
        check(hlsChannels.size() == 1, "hls single channel");
        check(hlsChannels.get(0).name.equals("cctv1"), "hls name, got " + hlsChannels.get(0).name);
        check(hlsChannels.get(0).group.equals("网络直播"), "hls group");
        check(hlsChannels.get(0).tag.equals("HLS"), "hls tag");

        SourceLoader.LoadedSource local = SourceLoader.load("#EXTM3U\n#EXTINF:-1,CCTV\nhttp://x/a\n");
        check(local.label.equals("本地输入"), "local label");
        check(local.sourceUrl == null, "local sourceUrl null");
        check(!local.m3u.isEmpty(), "local m3u kept");

        expectIae("http://bad url/x", "bad url rejected");
        expectIae("#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg.ts", "pasted HLS rejected");
    }

    private static void expectIae(String input, String msg) {
        try {
            SourceLoader.load(input);
            check(false, msg + " (expected IllegalArgumentException)");
        } catch (IllegalArgumentException e) {
            check(true, msg);
        } catch (Exception e) {
            check(false, msg + " (unexpected " + e + ")");
        }
    }

    private static void check(boolean condition, String label) {
        if (condition) {
            passed++;
        } else {
            throw new AssertionError("FAILED: " + label);
        }
    }
}
