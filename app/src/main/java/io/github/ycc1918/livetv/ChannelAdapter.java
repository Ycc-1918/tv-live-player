package io.github.ycc1918.livetv;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 频道列表适配器：显示总序号、频道名和协议标签，并标记正在播放的频道。
 */
public final class ChannelAdapter extends BaseAdapter {
    private static final int COLOR_TEXT = 0xFFE8EEF7;
    private static final int COLOR_NUMBER = 0xFF7FB8FF;
    private static final int COLOR_TAG = 0xFF8EA3BD;
    private static final int COLOR_ACTIVE = 0xFF7FD0FF;

    private final LayoutInflater inflater;
    private final List<Channel> items = new ArrayList<>();
    private int playingId = Integer.MIN_VALUE;

    public ChannelAdapter(Context context) {
        inflater = LayoutInflater.from(context);
    }

    public void setChannels(List<Channel> channels) {
        items.clear();
        if (channels != null) items.addAll(channels);
        notifyDataSetChanged();
    }

    public void setPlayingId(int id) {
        if (playingId != id) {
            playingId = id;
            notifyDataSetChanged();
        }
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Channel getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).id;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_channel, parent, false);
            holder = new ViewHolder();
            holder.number = (TextView) convertView.findViewById(R.id.channelNumber);
            holder.name = (TextView) convertView.findViewById(R.id.channelName);
            holder.tag = (TextView) convertView.findViewById(R.id.channelTag);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }
        Channel channel = items.get(position);
        boolean playing = channel.id == playingId;
        holder.number.setText(String.valueOf(channel.number));
        holder.name.setText(channel.name);
        holder.tag.setText(playing ? "播放中" : channel.tag);
        holder.number.setTextColor(playing ? COLOR_ACTIVE : COLOR_NUMBER);
        holder.name.setTextColor(COLOR_TEXT);
        holder.tag.setTextColor(playing ? COLOR_ACTIVE : COLOR_TAG);
        return convertView;
    }

    private static final class ViewHolder {
        TextView number;
        TextView name;
        TextView tag;
    }
}
