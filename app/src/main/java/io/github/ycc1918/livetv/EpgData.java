package io.github.ycc1918.livetv;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * 轻量 EPG（XMLTV 节目单）内存模型：只保留频道别名 -> 节目(标题/起止时间)，
 * 不保留简介、图标等大数据，适合在电视端常驻。
 */
public final class EpgData {
    private static final int MAGIC = 0x45504731; // EPG1

    public static final class Program {
        public final String title;
        public final long startMs;
        public final long stopMs;

        public Program(String title, long startMs, long stopMs) {
            this.title = title;
            this.startMs = startMs;
            this.stopMs = stopMs;
        }
    }

    private final Map<String, List<Program>> programsByChannel = new HashMap<>();
    private final Map<String, String> aliasToChannel = new HashMap<>();

    public void ensureChannel(String channelId) {
        if (channelId == null || channelId.isEmpty()) return;
        if (!programsByChannel.containsKey(channelId)) {
            programsByChannel.put(channelId, new ArrayList<Program>());
        }
    }

    public void addAlias(String alias, String channelId) {
        if (alias == null || channelId == null) return;
        String key = normalize(alias);
        if (!key.isEmpty()) aliasToChannel.put(key, channelId);
    }

    public void addProgram(String channelId, Program program) {
        if (channelId == null || program == null) return;
        List<Program> list = programsByChannel.get(channelId);
        if (list == null) {
            list = new ArrayList<>();
            programsByChannel.put(channelId, list);
        }
        list.add(program);
    }

    /** 解析完成后按开始时间排序（XMLTV 多数已排序，但这里不依赖源顺序）。 */
    public void finish() {
        Comparator<Program> byStart = new Comparator<Program>() {
            @Override
            public int compare(Program a, Program b) {
                if (a.startMs < b.startMs) return -1;
                if (a.startMs > b.startMs) return 1;
                if (a.stopMs < b.stopMs) return -1;
                if (a.stopMs > b.stopMs) return 1;
                return 0;
            }
        };
        for (List<Program> list : programsByChannel.values()) Collections.sort(list, byStart);
    }

    public int channelCount() {
        return programsByChannel.size();
    }

    public int programCount() {
        int total = 0;
        for (List<Program> list : programsByChannel.values()) total += list.size();
        return total;
    }

    /**
     * 找该频道在可回看窗口内、且已经播完的节目，按开始时间升序返回。
     * 匹配顺序：tvg-id -> tvg-name -> 频道名；每个候选都支持 EPG channel id 或 display-name。
     */
    public List<Program> findPrograms(Channel channel, long windowStartMs, long nowMs) {
        List<Program> out = new ArrayList<>();
        if (channel == null) return out;
        String[] candidates = new String[]{channel.tvgId, channel.tvgName, channel.name};
        List<String> tried = new ArrayList<>();
        for (String candidate : candidates) {
            String key = normalize(candidate);
            if (key.isEmpty()) continue;
            String channelId = aliasToChannel.get(key);
            if (channelId == null || tried.contains(channelId)) continue;
            tried.add(channelId);
            List<Program> list = programsByChannel.get(channelId);
            if (list == null) continue;
            List<Program> filtered = new ArrayList<>();
            for (Program p : list) {
                if (p.stopMs <= nowMs && p.stopMs > windowStartMs && p.startMs < nowMs) {
                    filtered.add(p);
                }
            }
            if (!filtered.isEmpty()) return filtered;
        }
        return out;
    }

    /** 匹配用的归一化：小写并忽略空白、连字符、下划线、点、间隔号和常见括号。 */
    public static String normalize(String value) {
        if (value == null) return "";
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || c == '-' || c == '_' || c == '.' || c == '·'
                    || c == '•' || c == '(' || c == ')' || c == '（' || c == '）'
                    || c == '[' || c == ']' || c == '【' || c == '】') {
                continue;
            }
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    /**
     * XMLTV 时间形如 "20261228162300 +0800"。
     * 不依赖设备默认时区，严格按字符串中的偏移换算为 UTC 毫秒。
     */
    public static long parseXmltvTime(String value) {
        if (value == null) return 0L;
        String s = value.trim();
        if (s.length() < 14) return 0L;
        try {
            int year = Integer.parseInt(s.substring(0, 4));
            int month = Integer.parseInt(s.substring(4, 6));
            int day = Integer.parseInt(s.substring(6, 8));
            int hour = Integer.parseInt(s.substring(8, 10));
            int minute = Integer.parseInt(s.substring(10, 12));
            int second = Integer.parseInt(s.substring(12, 14));
            int offsetMinutes = 8 * 60; // 当前源没有写偏移时的默认（北京时间）
            int signPos = -1;
            for (int i = 14; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '+' || c == '-') {
                    signPos = i;
                    break;
                }
            }
            if (signPos >= 0 && signPos + 5 <= s.length()) {
                int sign = s.charAt(signPos) == '-' ? -1 : 1;
                int oh = Integer.parseInt(s.substring(signPos + 1, signPos + 3));
                int om = Integer.parseInt(s.substring(signPos + 3, signPos + 5));
                offsetMinutes = sign * (oh * 60 + om);
            }
            GregorianCalendar cal = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
            cal.clear();
            cal.setLenient(false);
            cal.set(year, month - 1, day, hour, minute, second);
            return cal.getTimeInMillis() - offsetMinutes * 60000L;
        } catch (Exception e) {
            return 0L;
        }
    }

    public void writeTo(OutputStream os) throws IOException {
        DataOutputStream out = new DataOutputStream(os);
        out.writeInt(MAGIC);
        out.writeInt(aliasToChannel.size());
        for (Map.Entry<String, String> e : aliasToChannel.entrySet()) {
            out.writeUTF(e.getKey());
            out.writeUTF(e.getValue());
        }
        out.writeInt(programsByChannel.size());
        for (Map.Entry<String, List<Program>> e : programsByChannel.entrySet()) {
            out.writeUTF(e.getKey());
            List<Program> list = e.getValue();
            out.writeInt(list.size());
            for (Program p : list) {
                out.writeUTF(p.title == null ? "" : p.title);
                out.writeLong(p.startMs);
                out.writeLong(p.stopMs);
            }
        }
        out.flush();
    }

    public static EpgData readFrom(InputStream is) throws IOException {
        DataInputStream in = new DataInputStream(is);
        if (in.readInt() != MAGIC) throw new IOException("EPG 缓存版本不匹配");
        EpgData data = new EpgData();
        int aliasCount = in.readInt();
        if (aliasCount < 0 || aliasCount > 200000) throw new IOException("EPG 缓存损坏");
        for (int i = 0; i < aliasCount; i++) {
            String alias = in.readUTF();
            String channelId = in.readUTF();
            data.aliasToChannel.put(alias, channelId);
        }
        int channelCount = in.readInt();
        if (channelCount < 0 || channelCount > 100000) throw new IOException("EPG 缓存损坏");
        for (int c = 0; c < channelCount; c++) {
            String channelId = in.readUTF();
            int count = in.readInt();
            if (count < 0 || count > 2000000) throw new IOException("EPG 缓存损坏");
            List<Program> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String title = in.readUTF();
                long start = in.readLong();
                long stop = in.readLong();
                list.add(new Program(title, start, stop));
            }
            data.programsByChannel.put(channelId, list);
        }
        data.finish();
        return data;
    }
}
