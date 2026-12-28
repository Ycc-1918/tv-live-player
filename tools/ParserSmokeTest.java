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
        testCatchup();
        testEpg();
        System.out.println("ALL PASSED (" + passed + " assertions)");
    }

    private static void testParseBasics() {
        String m3u = "\uFEFF#EXTM3U\n"
                + "#EXTINF:-1 tvg-id=\"demo1\" group-title=\"演示分类A\",演示频道1\n"
                + "igmp://239.0.0.1:5000\n"
                + "#EXTINF:-1 tvg-name=\"演示频道2\" group-title=\"演示分类A\" http-user-agent=\"UA/1.0\" http-referrer=\"http://ref\"\n"
                + "rtp://239.0.0.2:5002|User-Agent=OptUA&Referer=http%3A%2F%2Fopt\n"
                + "#EXTINF:-1,\n"
                + "rtsp://10.0.0.1/live/ch1\n"
                + "#EXTINF:-1 group-title=\"演示分类C\",演示频道3\n"
                + "#EXTGRP:演示分类B\n"
                + "#EXTVLCOPT:http-user-agent=UA/2.0\n"
                + "http://example.com/hn.m3u8?x=1\n"
                + "#EXTINF:-1 group-title=\"演示分类C\",演示频道3\n"
                + "http://example.com/hn.m3u8?x=1\n"
                + "http://example.com/unnamed.ts\n";

        List<Channel> list = M3uParser.parse(m3u);
        check(list.size() == 5, "channel count should be 5 after dedupe, got " + list.size());
        check(list.get(0).name.equals("演示频道1"), "first name");
        check(list.get(0).url.equals("udp://@239.0.0.1:5000"), "igmp normalized");
        check(list.get(0).group.equals("演示分类A"), "first group");
        check(list.get(0).tag.equals("组播"), "first tag");
        check(list.get(0).number == 1, "first number");

        Channel c2 = list.get(1);
        check(c2.name.equals("演示频道2"), "tvg-name fallback, got " + c2.name);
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
        check(c4.name.equals("演示频道3"), "c4 name");
        check(c4.group.equals("演示分类C"), "group-title wins over EXTGRP");
        check("UA/2.0".equals(c4.userAgent), "EXTVLCOPT UA, got " + c4.userAgent);
        check(c4.tag.equals("HLS"), "hls tag, got " + c4.tag);
        check(c4.number == 4, "fourth number");

        Channel c5 = list.get(4);
        check(c5.name.equals("unnamed.ts"), "name from url, got " + c5.name);
        check(c5.tag.equals("HTTP"), "http tag");
        check(c5.number == 5, "fifth number");

        List<Channel> withExtGroup = M3uParser.parse(
                "#EXTM3U\n#EXTINF:-1,测试台\n#EXTGRP:演示分类B\n#EXTVLCOPT:http-referrer=http://r.example/\nudp://239.9.9.9:1234\n");
        check(withExtGroup.size() == 1, "extgroup count");
        check(withExtGroup.get(0).group.equals("演示分类B"), "EXTGRP used when group-title absent");
        check(withExtGroup.get(0).url.equals("udp://@239.9.9.9:1234"), "udp multicast @ added");
        check(withExtGroup.get(0).tag.equals("组播"), "udp multicast tag");
        check("http://r.example/".equals(withExtGroup.get(0).referrer), "EXTVLCOPT referrer");

        List<Channel> unicast = M3uParser.parse("#EXTM3U\n#EXTINF:-1,UDP 单播\nudp://192.168.1.10:8000\n");
        check(unicast.get(0).url.equals("udp://192.168.1.10:8000"), "unicast udp unchanged");
        check(unicast.get(0).tag.equals("UDP"), "unicast udp tag");
        check(!M3uParser.isMulticastUrl(unicast.get(0).url), "unicast not multicast lock");

        List<String> order = M3uParser.groupOrder(list);
        check(order.equals(Arrays.asList("演示分类A", "未分组", "演示分类C")), "group order, got " + order);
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
        check(!M3uParser.looksLikeHls("#EXTM3U\n#EXTINF:-1,演示频道\nhttp://x/a.m3u8\n"), "iptv m3u is not single hls");
        check(!M3uParser.looksLikeHls(null), "null not hls");
    }

    private static void testSourceLoader() throws Exception {
        SourceLoader.LoadedSource hls = SourceLoader.load("http://example.com/live/demo1.m3u8?token=1");
        check(hls.label.equals("HLS 地址"), "hls label, got " + hls.label);
        check("http://example.com/live/demo1.m3u8?token=1".equals(hls.sourceUrl), "hls sourceUrl");
        List<Channel> hlsChannels = M3uParser.parse(hls.m3u);
        check(hlsChannels.size() == 1, "hls single channel");
        check(hlsChannels.get(0).name.equals("demo1"), "hls name, got " + hlsChannels.get(0).name);
        check(hlsChannels.get(0).group.equals("网络直播"), "hls group");
        check(hlsChannels.get(0).tag.equals("HLS"), "hls tag");

        SourceLoader.LoadedSource local = SourceLoader.load("#EXTM3U\n#EXTINF:-1,演示频道\nhttp://x/a\n");
        check(local.label.equals("本地输入"), "local label");
        check(local.sourceUrl == null, "local sourceUrl null");
        check(!local.m3u.isEmpty(), "local m3u kept");

        expectIae("http://bad url/x", "bad url rejected");
        expectIae("#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg.ts", "pasted HLS rejected");
    }

    private static void testCatchup() {
        List<Channel> list = M3uParser.parse(
                "#EXTM3U\n"
                        + "#EXTINF:-1 catchup=\"default\" catchup-days=\"3\" group-title=\"演示分类A\" "
                        + "catchup-source=\"http://example.com/catchup?startTime=${(b)10}&endTime=${(e)10}\",演示频道1\n"
                        + "http://example.com/live1.m3u8\n"
                        + "#EXTINF:-1 catchup-source=\"http://example.com/play?playseek=${(b)yyyyMMddHHmmss}-${(e)yyyyMMddHHmmss}\",PlaySeek\n"
                        + "http://example.com/live2.m3u8\n"
                        + "#EXTINF:-1 catchup-source=\"http://example.com/zte?startTime=${(b)yyyyMMdd'T'HHmmss'.00Z'|-08:00}&endTime=${(e)yyyyMMdd'T'HHmmss'.00Z'|-08:00}\",ZTE\n"
                        + "http://example.com/live3.m3u8\n"
                        + "#EXTINF:-1 catchup-source=\"http://example.com/unknown?t=${(b)yyyy-MM-dd}\",Unknown\n"
                        + "http://example.com/live4.m3u8\n"
                        + "#EXTINF:-1,NoCatchup\n"
                        + "http://example.com/live5.m3u8\n");
        check(list.size() == 5, "catchup list size");
        Channel epoch = list.get(0);
        check(Catchup.supports(epoch), "epoch catchup supported");
        check(Catchup.days(epoch) == 3, "catchup-days honoured");
        check("http://example.com/catchup?startTime=1700000000&endTime=1700000300"
                        .equals(Catchup.buildUrl(epoch, 1700000000000L, 1700000300000L)),
                "epoch template expanded");

        long start = java.time.Instant.parse("2026-12-28T12:00:00Z").toEpochMilli();
        long end = start + 1800000L;
        Channel playseek = list.get(1);
        check(Catchup.supports(playseek), "playseek supported");
        check("http://example.com/play?playseek=20261228200000-20261228203000"
                        .equals(Catchup.buildUrl(playseek, start, end)),
                "playseek uses Beijing wall time, got " + Catchup.buildUrl(playseek, start, end));
        Channel zte = list.get(2);
        check(Catchup.supports(zte), "zte supported");
        check("http://example.com/zte?startTime=20261228T120000.00Z&endTime=20261228T123000.00Z"
                        .equals(Catchup.buildUrl(zte, start, end)),
                "zte uses UTC time, got " + Catchup.buildUrl(zte, start, end));
        check(!Catchup.supports(list.get(3)), "unknown placeholder unsupported");
        check(Catchup.buildUrl(list.get(3), start, end) == null, "unknown template returns null");
        check(!Catchup.supports(list.get(4)), "no catchup-source unsupported");
        check(Catchup.days(list.get(4)) == Catchup.DEFAULT_DAYS, "default catchup days");

        long now = java.time.Instant.parse("2026-12-28T13:45:00Z").toEpochMilli();
        check("2026-12-28 00:00".equals(Catchup.formatBeijing(Catchup.startOfDay(now), "yyyy-MM-dd HH:mm")),
                "Beijing day start");
        List<long[]> today = Catchup.slotsForDay(Catchup.dayStart(now, 0), now, 7);
        check(today.size() == 43, "today 43 complete slots, got " + today.size());
        check("21:00".equals(Catchup.formatBeijing(today.get(0)[0], "HH:mm")), "today latest slot first");
        check("00:00".equals(Catchup.formatBeijing(today.get(today.size() - 1)[0], "HH:mm")), "today oldest slot last");
        check("21:00 – 21:30".equals(Catchup.slotLabel(today.get(0)[0], today.get(0)[1])), "slot label uses dash");
        List<long[]> yesterday = Catchup.slotsForDay(Catchup.dayStart(now, 1), now, 7);
        check(yesterday.size() == 48, "full past day has 48 slots, got " + yesterday.size());
        List<long[]> boundary = Catchup.slotsForDay(Catchup.dayStart(now, 2), now, 2);
        check(boundary.size() == 4, "2-day window boundary filters earlier slots, got " + boundary.size());
        check("23:30".equals(Catchup.formatBeijing(boundary.get(0)[0], "HH:mm")), "boundary newest slot");
        check("22:00".equals(Catchup.formatBeijing(boundary.get(boundary.size() - 1)[0], "HH:mm")), "boundary oldest slot");
        check(Catchup.dateLabel(Catchup.dayStart(now, 0), 0).endsWith("今天"), "today label");
    }

    private static void testEpg() {
        check("https://example.com/epg.xml.gz".equals(
                        M3uParser.parseEpgUrl("#EXTM3U url-tvg=\"https://example.com/epg.xml.gz\"\n#EXTINF:-1,A\nhttp://a")),
                "parse url-tvg");
        check(M3uParser.parseEpgUrl("#EXTM3U\n#EXTINF:-1,A\nhttp://a") == null, "no epg returns null");
        List<Channel> epgChannels = M3uParser.parse(
                "#EXTM3U url-tvg=\"https://example.com/epg.xml.gz\"\n"
                        + "#EXTINF:-1 tvg-id=\"id1\" tvg-name=\"演示频道1\" group-title=\"演示分类A\",演示频道1\n"
                        + "http://example.com/a.m3u8\n");
        check("id1".equals(epgChannels.get(0).tvgId), "tvg-id preserved");
        check("演示频道1".equals(epgChannels.get(0).tvgName), "tvg-name preserved");
        long t = EpgData.parseXmltvTime("20261228200300 +0800");
        check(t == java.time.Instant.parse("2026-12-28T12:03:00Z").toEpochMilli(), "xmltv +0800 time");
        check(EpgData.parseXmltvTime("20261228200300 +0000")
                        == java.time.Instant.parse("2026-12-28T20:03:00Z").toEpochMilli(),
                "xmltv offset time");
        check("演示频道1".equals(EpgData.normalize("演示频道1")), "epg normalize");
        EpgData epg = new EpgData();
        epg.ensureChannel("演示频道1");
        epg.addAlias("演示频道1", "演示频道1");
        epg.addAlias("演示频道1", "演示频道1");
        long now = java.time.Instant.parse("2026-12-28T14:11:00Z").toEpochMilli(); // 22:11 Beijing
        epg.addProgram("演示频道1", new EpgData.Program("演示节目甲", now - 124 * 60000L, now - 24 * 60000L));
        epg.addProgram("演示频道1", new EpgData.Program("演示节目乙", now - 11 * 60000L, now + 27 * 60000L));
        epg.finish();
        Channel viaAlias = new Channel("演示频道1 HD", "http://example.com/a.m3u8", "演示分类A", "HTTP",
                null, null, 1, null, 0, null, "演示频道1");
        List<EpgData.Program> programs = epg.findPrograms(viaAlias, now - 7 * Catchup.DAY_MS, now);
        check(programs.size() == 1, "epg filter completed within window, got " + programs.size());
        check("演示节目甲".equals(programs.get(0).title), "epg program title");
        check("12月27日 21:35 · 昨天".equals(Catchup.detailedTimeLabel(
                        java.time.Instant.parse("2026-12-27T13:35:00Z").toEpochMilli(), now)),
                "detailed cursor label");
        check("20:07–21:47".equals(Catchup.clockRange(now - 124 * 60000L, now - 24 * 60000L)), "clock range");
        check("12-27 20:07–21:47".equals(Catchup.programRowTime(
                        now - 24 * 3600000L - 124 * 60000L, now - 24 * 3600000L - 24 * 60000L)),
                "program row time");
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
