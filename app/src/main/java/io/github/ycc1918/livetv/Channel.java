package io.github.ycc1918.livetv;

/**
 * 一个直播频道。url 已经过归一化（igmp:// / 裸组播地址补 @），
 * userAgent / referrer 可能为 null；catchupSource 是带时间占位符的回看模板。
 */
public final class Channel {
    public final String name;
    public final String url;
    public final String group;
    public final String tag;
    public final String userAgent;
    public final String referrer;
    /** 在完整播放列表中的序号，从 1 开始。 */
    public final int number;
    /** 用于记住上次播放的频道。 */
    public final int id;
    /** M3U 的 catchup-source 模板；不支持回看时为 null。 */
    public final String catchupSource;
    /** M3U 的 catchup-days；0 表示源里没有写，使用默认最大可回看天数。 */
    public final int catchupDays;

    public Channel(String name, String url, String group, String tag,
                   String userAgent, String referrer, int number) {
        this(name, url, group, tag, userAgent, referrer, number, null, 0);
    }

    public Channel(String name, String url, String group, String tag,
                   String userAgent, String referrer, int number,
                   String catchupSource, int catchupDays) {
        this.name = name;
        this.url = url;
        this.group = group;
        this.tag = tag;
        this.userAgent = userAgent;
        this.referrer = referrer;
        this.number = number;
        this.id = (name + "\n" + url).hashCode();
        this.catchupSource = catchupSource;
        this.catchupDays = catchupDays;
    }
}
