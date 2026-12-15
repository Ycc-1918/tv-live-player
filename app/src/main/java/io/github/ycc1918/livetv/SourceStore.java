package io.github.ycc1918.livetv;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 直播源与上次播放频道的持久化存储。
 * 配置服务与主界面在同一个进程内，apply() 会立刻更新内存中的值，
 * 所以主界面的轮询能立即看到配置网页写入的新源。
 */
public final class SourceStore {
    private static final String PREFS = "tv_live_player";
    private static final String KEY_M3U = "m3u";
    private static final String KEY_LABEL = "source_label";
    private static final String KEY_URL = "source_url";
    private static final String KEY_UPDATED = "updated_at";
    private static final String KEY_LAST_CHANNEL = "last_channel_id";

    private final SharedPreferences prefs;

    public SourceStore(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public String getM3u() {
        String value = prefs.getString(KEY_M3U, "");
        return value == null ? "" : value;
    }

    public void setM3u(String m3u, String label, String sourceUrl) {
        prefs.edit()
                .putString(KEY_M3U, m3u == null ? "" : m3u)
                .putString(KEY_LABEL, label == null ? "" : label)
                .putString(KEY_URL, sourceUrl == null ? "" : sourceUrl)
                .putLong(KEY_UPDATED, System.currentTimeMillis())
                .apply();
    }

    public void clear() {
        prefs.edit()
                .remove(KEY_M3U)
                .remove(KEY_LABEL)
                .remove(KEY_URL)
                .putLong(KEY_UPDATED, System.currentTimeMillis())
                .apply();
    }

    public String getLabel() {
        String value = prefs.getString(KEY_LABEL, "");
        return value == null ? "" : value;
    }

    public String getSourceUrl() {
        String value = prefs.getString(KEY_URL, "");
        return value == null ? "" : value;
    }

    public long getUpdatedAt() {
        return prefs.getLong(KEY_UPDATED, 0L);
    }

    public int getLastChannelId() {
        return prefs.getInt(KEY_LAST_CHANNEL, Integer.MIN_VALUE);
    }

    public void setLastChannelId(int id) {
        prefs.edit().putInt(KEY_LAST_CHANNEL, id).apply();
    }
}
