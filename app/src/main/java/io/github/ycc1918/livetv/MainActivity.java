package io.github.ycc1918.livetv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 单一 Activity 的电视直播界面：
 * LibVLC 负责播放，频道列表 / 设置 / 首次引导是同一层叠布局上的浮层。
 * 手机或电脑可通过内置局域网配置页更新直播源，主界面轮询存储并热更新。
 */
public class MainActivity extends Activity {
    private static final long WATCH_INTERVAL_MS = 1500L;
    private static final long DIGIT_COMMIT_DELAY_MS = 1200L;
    private static final long OSD_PLAYING_MS = 3500L;
    private static final long LONG_PRESS_OK_MS = 650L;
    private static final long CHANNEL_LIST_AUTO_CLOSE_MS = 10000L;
    private static final String CONFIG_PORT_FALLBACK = "未找到局域网地址";

    private final Handler handler = new Handler(Looper.getMainLooper());

    private SourceStore store;
    private ConfigServer configServer;
    private LibVLC libVLC;
    private MediaPlayer mediaPlayer;
    private WifiManager.MulticastLock multicastLock;
    private boolean multicastHeld;

    private VLCVideoLayout videoLayout;
    private View rootView;
    private View osdInfo;
    private TextView osdTitle;
    private TextView osdHint;
    private View statusBox;
    private ProgressBar statusSpinner;
    private TextView statusText;
    private View wizardOverlay;
    private TextView wizardUrl;
    private TextView wizardNetwork;
    private Button btnWizardSettings;
    private View channelOverlay;
    private HorizontalScrollView groupTabScroll;
    private LinearLayout groupTabs;
    private TextView listGroupInfo;
    private ListView channelList;
    private View settingsOverlay;
    private TextView settingsSourceInfo;
    private EditText editSource;
    private Button btnUpdateSource;
    private Button btnClearSource;
    private TextView settingsProgress;
    private TextView settingsConfigUrls;
    private Button btnCloseSettings;
    private View catchupOverlay;
    private TextView catchupTitle;
    private TextView catchupSubtitle;
    private TextView catchupDate;
    private TextView catchupPrevDate;
    private TextView catchupNextDate;
    private ListView catchupList;
    private TextView catchupEmpty;

    private ChannelAdapter adapter;
    private CatchupSlotAdapter catchupAdapter;
    private final List<Channel> allChannels = new ArrayList<>();
    private final List<String> groups = new ArrayList<>();
    private final List<Channel> visibleChannels = new ArrayList<>();
    private final List<String> catchupSlotLabels = new ArrayList<>();
    private final List<long[]> catchupSlots = new ArrayList<>();
    private int groupIndex = 0;
    private int catchupDays = Catchup.DEFAULT_DAYS;
    private int catchupDayOffset = 0;
    private long catchupSlotStart;
    private long catchupSlotEnd;
    private boolean catchupPlayback;
    private Channel currentChannel;
    private boolean playbackStarted;
    private boolean softwareDecodeFallback;
    private int voutEvents;
    private String loadedM3u = "";
    private int lastLoadedChannelId = Integer.MIN_VALUE;

    private boolean started;
    private boolean watcherRunning;
    private boolean settingsBusy;
    private boolean okLongPressTriggered;
    private final StringBuilder digitBuffer = new StringBuilder();

    private final Runnable longPressOkTask = new Runnable() {
        @Override
        public void run() {
            if (wizardOverlay.getVisibility() == View.VISIBLE
                    || channelOverlay.getVisibility() == View.VISIBLE
                    || settingsOverlay.getVisibility() == View.VISIBLE
                    || catchupOverlay.getVisibility() == View.VISIBLE) {
                return;
            }
            okLongPressTriggered = true;
            openSettings();
        }
    };

    /** 呼出频道列表后 10 秒内无任何操作，自动收起列表并继续播放当前频道。 */
    private final Runnable channelListAutoCloseTask = new Runnable() {
        @Override
        public void run() {
            if (channelOverlay != null && channelOverlay.getVisibility() == View.VISIBLE) {
                closeChannelOverlay();
            }
        }
    };

    private final Runnable hideOsdTask = new Runnable() {
        @Override
        public void run() {
            osdInfo.setVisibility(View.GONE);
        }
    };

    private final Runnable digitCommitTask = new Runnable() {
        @Override
        public void run() {
            commitDigits();
        }
    };

    private final Runnable sourcePollTask = new Runnable() {
        @Override
        public void run() {
            if (!watcherRunning) return;
            checkSourceChange();
            handler.postDelayed(this, WATCH_INTERVAL_MS);
        }
    };

    /** 起播后再主动启用视频轨并刷新画面尺寸，修复部分电视仅出声不出画的问题。 */
    private final Runnable refreshVideoTask = new Runnable() {
        @Override
        public void run() {
            if (!started || mediaPlayer == null) return;
            mediaPlayer.setVideoTrackEnabled(true);
            mediaPlayer.updateVideoSurfaces();
        }
    };

    /** 有视频轨但 4 秒内没有视频输出时，自动退回软件解码重播一次。 */
    private final Runnable videoFallbackTask = new Runnable() {
        @Override
        public void run() {
            if (!started || !playbackStarted || mediaPlayer == null || currentChannel == null) return;
            if (voutEvents > 0 || softwareDecodeFallback) return;
            if (mediaPlayer.getVideoTracksCount() <= 0) return;
            softwareDecodeFallback = true;
            showStatus("视频画面没有出现，正在切换软件解码…", true);
            if (catchupPlayback) {
                playCatchup(currentChannel, catchupSlotStart, catchupSlotEnd);
            } else {
                playChannel(currentChannel);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        store = new SourceStore(this);
        adapter = new ChannelAdapter(this);
        bindViews();
        initVlc();
        initConfigServer();
        initListeners();
        updateSettingsInfo();
        applyStoreSource();
    }

    private void bindViews() {
        rootView = findViewById(R.id.root);
        videoLayout = (VLCVideoLayout) findViewById(R.id.video);
        osdInfo = findViewById(R.id.osdInfo);
        osdTitle = (TextView) findViewById(R.id.osdTitle);
        osdHint = (TextView) findViewById(R.id.osdHint);
        statusBox = findViewById(R.id.statusBox);
        statusSpinner = (ProgressBar) findViewById(R.id.statusSpinner);
        statusText = (TextView) findViewById(R.id.statusText);
        wizardOverlay = findViewById(R.id.wizardOverlay);
        wizardUrl = (TextView) findViewById(R.id.wizardUrl);
        wizardNetwork = (TextView) findViewById(R.id.wizardNetwork);
        btnWizardSettings = (Button) findViewById(R.id.btnWizardSettings);
        channelOverlay = findViewById(R.id.channelOverlay);
        groupTabScroll = (HorizontalScrollView) findViewById(R.id.groupTabScroll);
        groupTabs = (LinearLayout) findViewById(R.id.groupTabs);
        listGroupInfo = (TextView) findViewById(R.id.listGroupInfo);
        channelList = (ListView) findViewById(R.id.channelList);
        settingsOverlay = findViewById(R.id.settingsOverlay);
        settingsSourceInfo = (TextView) findViewById(R.id.settingsSourceInfo);
        editSource = (EditText) findViewById(R.id.editSource);
        btnUpdateSource = (Button) findViewById(R.id.btnUpdateSource);
        btnClearSource = (Button) findViewById(R.id.btnClearSource);
        settingsProgress = (TextView) findViewById(R.id.settingsProgress);
        settingsConfigUrls = (TextView) findViewById(R.id.settingsConfigUrls);
        btnCloseSettings = (Button) findViewById(R.id.btnCloseSettings);
        catchupOverlay = findViewById(R.id.catchupOverlay);
        catchupTitle = (TextView) findViewById(R.id.catchupTitle);
        catchupSubtitle = (TextView) findViewById(R.id.catchupSubtitle);
        catchupDate = (TextView) findViewById(R.id.catchupDate);
        catchupPrevDate = (TextView) findViewById(R.id.catchupPrevDate);
        catchupNextDate = (TextView) findViewById(R.id.catchupNextDate);
        catchupList = (ListView) findViewById(R.id.catchupList);
        catchupEmpty = (TextView) findViewById(R.id.catchupEmpty);
        channelList.setAdapter(adapter);
        catchupAdapter = new CatchupSlotAdapter();
        catchupList.setAdapter(catchupAdapter);
    }

    private void initVlc() {
        try {
            libVLC = new LibVLC(this);
        } catch (Throwable t) {
            libVLC = null;
            showStatus("播放组件初始化失败：" + describeError(t), false);
            return;
        }
        mediaPlayer = new MediaPlayer(libVLC);
        // 用 TextureView 渲染画面，避免部分电视上 SurfaceView 黑屏但声音正常。
        mediaPlayer.attachViews(videoLayout, null, false, true);
        mediaPlayer.setEventListener(new MediaPlayer.EventListener() {
            @Override
            public void onEvent(MediaPlayer.Event event) {
                handlePlayerEvent(event);
            }
        });

        WifiManager wifiManager = (WifiManager) getApplicationContext()
                .getSystemService(WIFI_SERVICE);
        if (wifiManager != null) {
            multicastLock = wifiManager.createMulticastLock("TVLivePlayer");
            multicastLock.setReferenceCounted(false);
        }
    }

    private void initConfigServer() {
        configServer = new ConfigServer(this, new ConfigServer.Listener() {
            @Override
            public void onSourceChanged() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        checkSourceChange();
                    }
                });
            }
        });
    }

    private void initListeners() {
        btnWizardSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettings();
            }
        });
        btnUpdateSource.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveFromSettings();
            }
        });
        btnClearSource.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearSource();
            }
        });
        btnCloseSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSettings();
            }
        });
        channelList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= visibleChannels.size()) return;
                selectFromList(visibleChannels.get(position));
            }
        });
        channelList.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        switchGroup(-1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        switchGroup(1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    case KeyEvent.KEYCODE_BUTTON_A:
                        int pos = channelList.getSelectedItemPosition();
                        if (pos >= 0 && pos < visibleChannels.size()) {
                            selectFromList(visibleChannels.get(pos));
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
        catchupList.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                playCatchupSlot(position);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        configServer.start();
        updateSettingsInfo();
        startWatcher();
        if (!store.getM3u().equals(loadedM3u)) {
            applyStoreSource();
        } else if (currentChannel != null) {
            playChannel(currentChannel);
        } else {
            showNoSourceIfNeeded();
        }
    }

    @Override
    protected void onStop() {
        started = false;
        watcherRunning = false;
        handler.removeCallbacks(sourcePollTask);
        handler.removeCallbacks(longPressOkTask);
        handler.removeCallbacks(channelListAutoCloseTask);
        handler.removeCallbacks(refreshVideoTask);
        handler.removeCallbacks(videoFallbackTask);
        okLongPressTriggered = false;
        if (catchupOverlay != null) catchupOverlay.setVisibility(View.GONE);
        cancelDigitInput();
        hideOsd();
        hideStatus();
        stopPlaybackInternal();
        if (configServer != null) configServer.stop();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        started = false;
        watcherRunning = false;
        if (configServer != null) configServer.stop();
        releaseMulticast();
        if (mediaPlayer != null) {
            try {
                mediaPlayer.stop();
            } catch (Exception ignored) {
            }
            try {
                mediaPlayer.release();
            } catch (Exception ignored) {
            }
            mediaPlayer = null;
        }
        if (libVLC != null) {
            try {
                libVLC.release();
            } catch (Exception ignored) {
            }
            libVLC = null;
        }
        super.onDestroy();
    }

    private void startWatcher() {
        watcherRunning = true;
        handler.removeCallbacks(sourcePollTask);
        handler.postDelayed(sourcePollTask, WATCH_INTERVAL_MS);
    }

    private void checkSourceChange() {
        if (store == null) return;
        if (!store.getM3u().equals(loadedM3u)) {
            applyStoreSource();
        }
    }

    /** 从 SharedPreferences 重新加载当前源，并尽量保留正在看 / 上次看的频道。 */
    private void applyStoreSource() {
        String m3u = store.getM3u();
        loadedM3u = m3u;
        List<Channel> parsed = M3uParser.parse(m3u);
        allChannels.clear();
        allChannels.addAll(parsed);
        rebuildGroups();
        groupIndex = 0;
        if (catchupOverlay != null) catchupOverlay.setVisibility(View.GONE);
        catchupPlayback = false;
        catchupSlotStart = 0L;
        catchupSlotEnd = 0L;
        if (channelOverlay.getVisibility() == View.VISIBLE) {
            cancelChannelListAutoClose();
            channelOverlay.setVisibility(View.GONE);
        }
        cancelDigitInput();

        if (allChannels.isEmpty()) {
            currentChannel = null;
            adapter.setChannels(allChannels);
            adapter.setPlayingId(Integer.MIN_VALUE);
            hideOsd();
            hideStatus();
            if (started) {
                stopPlaybackInternal();
            }
            updateSettingsInfo();
            showNoSourceIfNeeded();
            return;
        }

        Channel pick = null;
        if (currentChannel != null) pick = findChannelById(currentChannel.id);
        if (pick == null) pick = findChannelById(store.getLastChannelId());
        if (pick == null) pick = allChannels.get(0);
        currentChannel = pick;
        lastLoadedChannelId = pick.id;

        wizardOverlay.setVisibility(View.GONE);
        updateSettingsInfo();
        if (started) {
            playChannel(pick);
        } else {
            adapter.setPlayingId(pick.id);
        }
        if (settingsOverlay.getVisibility() != View.VISIBLE) {
            rootView.requestFocus();
        }
    }

    private void rebuildGroups() {
        groups.clear();
        groups.addAll(M3uParser.groupOrder(allChannels));
    }

    private Channel findChannelById(int id) {
        for (Channel channel : allChannels) {
            if (channel.id == id) return channel;
        }
        return null;
    }

    private void playChannel(Channel channel) {
        if (channel == null) return;
        catchupPlayback = false;
        catchupSlotStart = 0L;
        catchupSlotEnd = 0L;
        startPlayback(channel, channel.url);
    }

    private void playCatchup(Channel channel, long startMs, long endMs) {
        if (channel == null) return;
        String url = Catchup.buildUrl(channel, startMs, endMs);
        if (url == null) {
            showChannelOsd(channel, "当前频道不支持回看", 2600);
            return;
        }
        catchupPlayback = true;
        catchupSlotStart = startMs;
        catchupSlotEnd = endMs;
        startPlayback(channel, url);
    }

    private void startPlayback(Channel channel, String url) {
        cancelDigitInput();
        currentChannel = channel;
        playbackStarted = false;
        voutEvents = 0;
        adapter.setPlayingId(channel.id);
        if (!started) return;
        if (libVLC == null || mediaPlayer == null) {
            showStatus("播放组件不可用，请重新打开应用。", false);
            return;
        }

        updateMulticastLock(url);
        try {
            Media media = new Media(libVLC, Uri.parse(url));
            media.setHWDecoderEnabled(!softwareDecodeFallback, false);
            media.addOption(":network-caching=1200");
            if (channel.userAgent != null) {
                media.addOption(":http-user-agent=" + channel.userAgent);
            }
            if (channel.referrer != null) {
                media.addOption(":http-referrer=" + channel.referrer);
            }
            if (url.toLowerCase(Locale.US).startsWith("rtsp://")) {
                media.addOption(":rtsp-tcp");
            }
            mediaPlayer.setMedia(media);
            media.release();
            mediaPlayer.play();
            handler.removeCallbacks(refreshVideoTask);
            handler.removeCallbacks(videoFallbackTask);
            handler.postDelayed(refreshVideoTask, 350);
            handler.postDelayed(refreshVideoTask, 1100);
            store.setLastChannelId(channel.id);
            lastLoadedChannelId = channel.id;
            if (catchupPlayback) {
                showOsd("回看 · " + channel.name, "正在连接…", 0);
                showStatus("正在连接回看「" + channel.name + "」…", true);
            } else {
                showChannelOsd(channel, "正在连接…", 0);
                showStatus("正在连接「" + channel.name + "」…", true);
            }
        } catch (Throwable t) {
            hideOsd();
            showStatus("无法播放「" + channel.name + "」\n" + describeError(t) + "\n" + errorHint(channel), false);
        }
    }

    private void stopPlaybackInternal() {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.stop();
            } catch (Exception ignored) {
            }
        }
        releaseMulticast();
    }

    private void handlePlayerEvent(final MediaPlayer.Event event) {
        if (event == null) return;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!started || isFinishing() || isDestroyed()) return;
                handlePlayerEventOnUi(event);
            }
        });
    }

    private void handlePlayerEventOnUi(MediaPlayer.Event event) {
        final Channel channel = currentChannel;
        switch (event.type) {
            case MediaPlayer.Event.Opening:
                if (channel != null) {
                    showStatus((catchupPlayback ? "正在连接回看「" : "正在连接「")
                            + channel.name + "」…", true);
                }
                break;
            case MediaPlayer.Event.Vout:
                voutEvents++;
                handler.removeCallbacks(videoFallbackTask);
                if (mediaPlayer != null) {
                    mediaPlayer.setVideoTrackEnabled(true);
                    mediaPlayer.updateVideoSurfaces();
                }
                break;
            case MediaPlayer.Event.Buffering: {
                // 已经开始播放后，LibVLC 仍可能持续上报缓冲事件；此时不能弹出中转圈，
                // 否则没有新的 Playing 事件来关闭它，会一直盖在正常播放的画面上。
                if (playbackStarted) break;
                int percent = Math.round(event.getBuffering() * 100f);
                if (percent > 0 && percent < 100) {
                    showStatus("缓冲中 " + percent + "%…", true);
                } else {
                    showStatus("正在缓冲…", true);
                }
                break;
            }
            case MediaPlayer.Event.Playing:
                playbackStarted = true;
                hideStatus();
                if (mediaPlayer != null) {
                    mediaPlayer.setVideoTrackEnabled(true);
                }
                handler.removeCallbacks(refreshVideoTask);
                handler.removeCallbacks(videoFallbackTask);
                handler.post(refreshVideoTask);
                handler.postDelayed(refreshVideoTask, 500);
                handler.postDelayed(videoFallbackTask, 4000);
                if (channel != null) {
                    if (catchupPlayback) {
                        showOsd("回看 · " + channel.name,
                                Catchup.slotLabel(catchupSlotStart, catchupSlotEnd)
                                        + "  |  按返回回到直播", OSD_PLAYING_MS);
                    } else {
                        showChannelOsd(channel, channel.group + " · " + channel.tag
                                + (Catchup.supports(channel) ? "  |  左键回看" : "")
                                + "  |  长按 OK 进入设置", OSD_PLAYING_MS);
                    }
                }
                break;
            case MediaPlayer.Event.EncounteredError:
                playbackStarted = false;
                handler.removeCallbacks(videoFallbackTask);
                hideOsd();
                showStatus("无法播放" + (catchupPlayback ? "回看" : "")
                        + "「" + (channel == null ? "当前频道" : channel.name) + "」\n"
                        + (catchupPlayback
                        ? "请确认该时段还在最大可回看时间内，或按返回回到直播换一个时段。"
                        : errorHint(channel)), false);
                break;
            case MediaPlayer.Event.EndReached:
                playbackStarted = false;
                handler.removeCallbacks(videoFallbackTask);
                hideOsd();
                if (catchupPlayback) {
                    showStatus("回看播放结束\n按返回回到直播", false);
                } else {
                    showStatus("「" + (channel == null ? "当前频道" : channel.name)
                            + "」播放结束\n按 OK 打开频道列表", false);
                }
                break;
            case MediaPlayer.Event.Stopped:
            case MediaPlayer.Event.Paused:
            default:
                break;
        }
    }

    private void updateMulticastLock(String url) {
        if (M3uParser.isMulticastUrl(url)) {
            if (!multicastHeld && multicastLock != null) {
                try {
                    multicastLock.acquire();
                    multicastHeld = true;
                } catch (Exception ignored) {
                }
            }
        } else {
            releaseMulticast();
        }
    }

    private void releaseMulticast() {
        if (multicastHeld && multicastLock != null) {
            try {
                multicastLock.release();
            } catch (Exception ignored) {
            }
        }
        multicastHeld = false;
    }

    private void showStatus(String message, boolean spinner) {
        statusText.setText(message);
        statusSpinner.setVisibility(spinner ? View.VISIBLE : View.GONE);
        statusBox.setVisibility(View.VISIBLE);
    }

    private void hideStatus() {
        statusBox.setVisibility(View.GONE);
    }

    private void showChannelOsd(Channel channel, String hint, long durationMs) {
        if (channel == null) return;
        showOsd(channel.number + "  " + channel.name, hint, durationMs);
    }

    private void showOsd(String title, String hint, long durationMs) {
        handler.removeCallbacks(hideOsdTask);
        osdTitle.setText(title);
        osdHint.setText(hint == null ? "" : hint);
        osdInfo.setVisibility(View.VISIBLE);
        if (durationMs > 0) {
            handler.postDelayed(hideOsdTask, durationMs);
        }
    }

    private void hideOsd() {
        handler.removeCallbacks(hideOsdTask);
        osdInfo.setVisibility(View.GONE);
    }

    private void handleDigit(int digit) {
        if (allChannels.isEmpty()) return;
        if (digitBuffer.length() >= 4) digitBuffer.setLength(0);
        digitBuffer.append((char) ('0' + digit));
        handler.removeCallbacks(digitCommitTask);
        showOsd(digitBuffer.toString(), "输入频道号（1-" + allChannels.size() + "），稍候自动换台", 1500);
        handler.postDelayed(digitCommitTask, DIGIT_COMMIT_DELAY_MS);
    }

    private void commitDigits() {
        handler.removeCallbacks(digitCommitTask);
        if (digitBuffer.length() == 0) return;
        String text = digitBuffer.toString();
        digitBuffer.setLength(0);
        int number;
        try {
            number = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return;
        }
        if (number >= 1 && number <= allChannels.size()) {
            playChannel(allChannels.get(number - 1));
        } else {
            showOsd(text, "没有这个频道（共 " + allChannels.size() + " 个频道）", 1800);
        }
    }

    private void cancelDigitInput() {
        handler.removeCallbacks(digitCommitTask);
        if (digitBuffer.length() > 0) digitBuffer.setLength(0);
    }

    /** 主画面按左键：打开当前频道的回看时段面板（只对带 catchup-source 的频道）。 */
    private void openCatchupOverlay() {
        if (currentChannel == null || allChannels.isEmpty()) return;
        if (!Catchup.supports(currentChannel)) {
            showChannelOsd(currentChannel, "当前频道不支持回看", 2600);
            return;
        }
        cancelDigitInput();
        cancelChannelListAutoClose();
        hideOsd();
        catchupDays = Catchup.days(currentChannel);
        long now = System.currentTimeMillis();
        catchupDayOffset = 0;
        if (catchupDays > 1 && Catchup.slotsForDay(Catchup.dayStart(now, 0), now, catchupDays).isEmpty()) {
            catchupDayOffset = 1;
        }
        catchupTitle.setText("回看 · " + currentChannel.name);
        catchupSubtitle.setText("可回看最近 " + catchupDays + " 天 · 30 分钟一段（无节目单，仅按时段）");
        catchupOverlay.setVisibility(View.VISIBLE);
        updateCatchupSlots();
        catchupList.post(new Runnable() {
            @Override
            public void run() {
                if (catchupList.getVisibility() == View.VISIBLE) {
                    catchupList.requestFocus();
                    catchupList.setSelection(0);
                }
            }
        });
    }

    private void updateCatchupSlots() {
        long now = System.currentTimeMillis();
        int days = Math.max(1, catchupDays);
        if (catchupDayOffset < 0) catchupDayOffset = 0;
        if (catchupDayOffset > days - 1) catchupDayOffset = days - 1;
        long dayStart = Catchup.dayStart(now, catchupDayOffset);
        catchupDate.setText(Catchup.dateLabel(dayStart, catchupDayOffset));
        catchupPrevDate.setAlpha(catchupDayOffset < days - 1 ? 1f : 0.25f);
        catchupNextDate.setAlpha(catchupDayOffset > 0 ? 1f : 0.25f);
        List<long[]> slots = Catchup.slotsForDay(dayStart, now, days);
        catchupSlots.clear();
        catchupSlots.addAll(slots);
        catchupSlotLabels.clear();
        for (long[] slot : slots) {
            catchupSlotLabels.add(Catchup.slotLabel(slot[0], slot[1]));
        }
        catchupAdapter.notifyDataSetChanged();
        boolean empty = slots.isEmpty();
        catchupEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        catchupList.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (!empty) {
            catchupList.setSelection(0);
            catchupList.requestFocus();
        }
    }

    /** 正数向更早的日期翻；负数向今天翻。 */
    private void moveCatchupDate(int olderSteps) {
        if (catchupOverlay.getVisibility() != View.VISIBLE) return;
        int next = catchupDayOffset + olderSteps;
        if (next < 0 || next > catchupDays - 1) return;
        catchupDayOffset = next;
        updateCatchupSlots();
    }

    private void closeCatchupOverlay() {
        catchupOverlay.setVisibility(View.GONE);
        restoreMainFocus();
    }

    private void playSelectedCatchupSlot() {
        int position = catchupList.getSelectedItemPosition();
        if (position >= 0 && position < catchupSlots.size()) {
            playCatchupSlot(position);
        }
    }

    private void playCatchupSlot(int position) {
        if (currentChannel == null || position < 0 || position >= catchupSlots.size()) return;
        long[] slot = catchupSlots.get(position);
        closeCatchupOverlay();
        playCatchup(currentChannel, slot[0], slot[1]);
    }

    private void exitCatchupToLive() {
        if (!catchupPlayback || currentChannel == null) return;
        playChannel(currentChannel);
    }

    private void switchChannel(int delta) {
        if (allChannels.isEmpty()) return;
        int index = currentChannel == null ? -1 : allChannels.indexOf(currentChannel);
        int next;
        if (index < 0) {
            next = delta >= 0 ? 0 : allChannels.size() - 1;
        } else {
            next = (index + delta) % allChannels.size();
            if (next < 0) next += allChannels.size();
        }
        playChannel(allChannels.get(next));
    }

    private void showChannelList() {
        if (allChannels.isEmpty()) return;
        if (currentChannel != null) {
            int currentGroup = groups.indexOf(currentChannel.group);
            if (currentGroup >= 0) groupIndex = currentGroup;
        }
        if (groupIndex < 0 || groupIndex >= groups.size()) groupIndex = 0;
        refreshVisibleChannels();
        hideOsd();
        channelOverlay.setVisibility(View.VISIBLE);
        scheduleChannelListAutoClose();
        final int selected = Math.max(0, visibleChannels.indexOf(currentChannel));
        channelList.post(new Runnable() {
            @Override
            public void run() {
                channelList.requestFocus();
                if (selected < channelList.getCount()) {
                    channelList.setSelection(selected);
                }
                scrollToSelectedGroupTab();
            }
        });
    }

    private void refreshVisibleChannels() {
        visibleChannels.clear();
        if (!groups.isEmpty() && groupIndex >= 0 && groupIndex < groups.size()) {
            String group = groups.get(groupIndex);
            for (Channel channel : allChannels) {
                if (group.equals(channel.group)) visibleChannels.add(channel);
            }
        }
        adapter.setChannels(visibleChannels);
        adapter.setPlayingId(currentChannel == null ? Integer.MIN_VALUE : currentChannel.id);
        rebuildGroupTabs();
        listGroupInfo.setText("共 " + allChannels.size() + " 个频道 · 左右切换分类");
        scrollToSelectedGroupTab();
    }

    /** 顶部横向分类标签：直接用源的 group-title，去掉多余的“频道”后缀。 */
    private void rebuildGroupTabs() {
        if (groupTabs == null) return;
        groupTabs.removeAllViews();
        int padH = dp(10);
        int padV = dp(5);
        for (int i = 0; i < groups.size(); i++) {
            final int index = i;
            TextView tab = new TextView(this);
            tab.setText(cleanGroupName(groups.get(i)));
            tab.setTextSize(13f);
            tab.setSingleLine(true);
            tab.setGravity(Gravity.CENTER);
            tab.setIncludeFontPadding(false);
            tab.setPadding(padH, padV, padH, padV);
            tab.setBackgroundResource(R.drawable.tab_bg);
            tab.setTextColor(getResources().getColorStateList(R.color.tab_text));
            tab.setSelected(i == groupIndex);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(6));
            tab.setLayoutParams(lp);
            tab.setFocusable(false);
            tab.setClickable(true);
            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    scheduleChannelListAutoClose();
                    if (index == groupIndex) return;
                    groupIndex = index;
                    refreshVisibleChannels();
                    channelList.setSelection(0);
                    channelList.requestFocus();
                }
            });
            groupTabs.addView(tab);
        }
    }

    private String cleanGroupName(String group) {
        if (group == null) return "";
        if (group.length() > 2 && group.endsWith("频道")) {
            return group.substring(0, group.length() - 2);
        }
        return group;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void scrollToSelectedGroupTab() {
        if (groupIndex < 0 || groupIndex >= groupTabs.getChildCount()) return;
        final View tab = groupTabs.getChildAt(groupIndex);
        groupTabScroll.post(new Runnable() {
            @Override
            public void run() {
                int viewport = groupTabScroll.getWidth();
                int target = Math.max(0, tab.getLeft() - dp(6));
                if (viewport > 0) {
                    int max = Math.max(0, groupTabs.getWidth() - viewport);
                    target = Math.min(target, max);
                }
                groupTabScroll.smoothScrollTo(target, 0);
            }
        });
    }

    private void switchGroup(int delta) {
        if (groups.isEmpty()) return;
        groupIndex = (groupIndex + delta) % groups.size();
        if (groupIndex < 0) groupIndex += groups.size();
        refreshVisibleChannels();
        channelList.setSelection(0);
    }

    private void scheduleChannelListAutoClose() {
        handler.removeCallbacks(channelListAutoCloseTask);
        if (channelOverlay.getVisibility() == View.VISIBLE) {
            handler.postDelayed(channelListAutoCloseTask, CHANNEL_LIST_AUTO_CLOSE_MS);
        }
    }

    private void cancelChannelListAutoClose() {
        handler.removeCallbacks(channelListAutoCloseTask);
    }

    private void closeChannelOverlay() {
        cancelChannelListAutoClose();
        channelOverlay.setVisibility(View.GONE);
        restoreMainFocus();
    }

    /** 从频道列表选择：选中当前频道时只关闭列表，不打断正在播放的直播。 */
    private void selectFromList(Channel chosen) {
        boolean sameChannel = currentChannel != null && chosen.id == currentChannel.id && !catchupPlayback;
        closeChannelOverlay();
        if (!sameChannel) {
            playChannel(chosen);
        }
    }

    private void openSettings() {
        cancelChannelListAutoClose();
        channelOverlay.setVisibility(View.GONE);
        catchupOverlay.setVisibility(View.GONE);
        updateSettingsInfo();
        settingsProgress.setVisibility(View.GONE);
        settingsProgress.setText("");
        settingsBusy = false;
        btnUpdateSource.setEnabled(true);
        btnClearSource.setEnabled(true);
        String sourceUrl = store.getSourceUrl();
        editSource.setText(sourceUrl == null ? "" : sourceUrl);
        if (sourceUrl != null && !sourceUrl.isEmpty()) {
            editSource.setSelection(editSource.getText().length());
        }
        settingsOverlay.setVisibility(View.VISIBLE);
        btnUpdateSource.requestFocus();
    }

    private void closeSettings() {
        if (settingsBusy) return;
        settingsOverlay.setVisibility(View.GONE);
        hideKeyboard();
        if (allChannels.isEmpty()) {
            showNoSourceIfNeeded();
        } else {
            wizardOverlay.setVisibility(View.GONE);
            rootView.requestFocus();
        }
    }

    private void saveFromSettings() {
        if (settingsBusy) return;
        final String input = editSource.getText().toString().trim();
        if (input.isEmpty()) {
            showSettingsProgress("请先填写订阅地址或粘贴 M3U 内容", true);
            return;
        }
        hideKeyboard();
        setSettingsBusy(true, "正在读取并解析直播源…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                LoadedResult result = new LoadedResult();
                try {
                    SourceLoader.LoadedSource loaded = SourceLoader.load(input);
                    List<Channel> parsed = M3uParser.parse(loaded.m3u);
                    if (parsed.isEmpty()) {
                        throw new IllegalArgumentException("没有解析到任何频道，请检查源内容");
                    }
                    result.loaded = loaded;
                    result.channels = parsed.size();
                    result.groups = M3uParser.groupOrder(parsed).size();
                } catch (Throwable t) {
                    result.error = describeError(t);
                }
                final LoadedResult finalResult = result;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (finalResult.error != null) {
                            setSettingsBusy(false, null);
                            showSettingsProgress("更新失败：" + finalResult.error, true);
                            return;
                        }
                        store.setM3u(finalResult.loaded.m3u,
                                finalResult.loaded.label, finalResult.loaded.sourceUrl);
                        editSource.setText("");
                        setSettingsBusy(false, null);
                        applyStoreSource();
                        showSettingsProgress("已保存：" + finalResult.channels + " 个频道，"
                                + finalResult.groups + " 个分组。关闭设置即可观看。", false);
                    }
                });
            }
        }, "livetv-source-load").start();
    }

    private void confirmClearSource() {
        if (settingsBusy) return;
        if (store.getM3u().isEmpty()) {
            showSettingsProgress("当前没有直播源。", false);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("清空直播源")
                .setMessage("清空后电视将停止播放并回到首次引导页，确定继续吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        store.clear();
                        editSource.setText("");
                        applyStoreSource();
                        showSettingsProgress("已清空直播源。", false);
                    }
                })
                .show();
    }

    private void setSettingsBusy(boolean busy, String message) {
        settingsBusy = busy;
        btnUpdateSource.setEnabled(!busy);
        btnClearSource.setEnabled(!busy);
        if (message != null) {
            showSettingsProgress(message, false);
        }
    }

    private void showSettingsProgress(String message, boolean error) {
        settingsProgress.setText(message);
        settingsProgress.setTextColor(error ? 0xFFFF9A9A : 0xFF7FD0FF);
        settingsProgress.setVisibility(View.VISIBLE);
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(editSource.getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    private void updateSettingsInfo() {
        String sourceInfo;
        if (allChannels.isEmpty()) {
            sourceInfo = "当前没有直播源";
        } else {
            String label = store.getLabel();
            if (label == null || label.isEmpty()) label = "直播源";
            StringBuilder sb = new StringBuilder("当前源：");
            sb.append(label).append(" · ").append(allChannels.size()).append(" 个频道");
            long updated = store.getUpdatedAt();
            if (updated > 0) {
                sb.append(" · 更新于 ").append(new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                        .format(new Date(updated)));
            }
            sourceInfo = sb.toString();
        }
        settingsSourceInfo.setText(sourceInfo);
        updateConfigAddresses();
    }

    private void updateConfigAddresses() {
        List<String> urls = configServer == null ? new ArrayList<String>() : configServer.getBaseUrls();
        boolean running = configServer != null && configServer.isRunning();
        if (!running) {
            wizardUrl.setText("本地配置服务未启动");
            String error = configServer == null ? null : configServer.getLastError();
            wizardNetwork.setText((error == null || error.isEmpty() ? "" : error + "。")
                    + "仍可在“设置”里直接输入直播源");
            settingsConfigUrls.setText("配置服务未启动"
                    + (error == null || error.isEmpty() ? "" : "：" + error));
            return;
        }
        if (urls.isEmpty()) {
            wizardUrl.setText(CONFIG_PORT_FALLBACK);
            wizardNetwork.setText("请把电视连接到与手机 / 电脑相同的 Wi-Fi 或有线网络，或在“设置”里直接输入直播源");
            settingsConfigUrls.setText("未找到局域网地址（请检查电视网络连接；需要时可在电视上直接输入源）");
            return;
        }
        wizardUrl.setText(urls.get(0));
        wizardNetwork.setText(urls.size() > 1
                ? "另有地址见“设置”页。请确保手机 / 电脑与电视连接在同一网络"
                : "请确保手机 / 电脑与电视连接在同一 Wi-Fi 或有线局域网");
        settingsConfigUrls.setText(TextUtils.join("\n", urls));
    }

    private void showNoSourceIfNeeded() {
        if (!allChannels.isEmpty()) {
            wizardOverlay.setVisibility(View.GONE);
            return;
        }
        updateConfigAddresses();
        wizardOverlay.setVisibility(View.VISIBLE);
        if (channelOverlay.getVisibility() == View.VISIBLE) {
            cancelChannelListAutoClose();
            channelOverlay.setVisibility(View.GONE);
        }
        if (catchupOverlay.getVisibility() == View.VISIBLE) {
            catchupOverlay.setVisibility(View.GONE);
        }
        if (settingsOverlay.getVisibility() != View.VISIBLE) {
            btnWizardSettings.requestFocus();
        }
    }

    private void restoreMainFocus() {
        if (channelOverlay.getVisibility() == View.VISIBLE
                || settingsOverlay.getVisibility() == View.VISIBLE
                || catchupOverlay.getVisibility() == View.VISIBLE) {
            return;
        }
        if (allChannels.isEmpty()) {
            if (wizardOverlay.getVisibility() == View.VISIBLE) {
                btnWizardSettings.requestFocus();
            }
        } else {
            rootView.requestFocus();
        }
    }

    private static int digitForKey(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return keyCode - KeyEvent.KEYCODE_0;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return keyCode - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    private static boolean isConfirmKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                || keyCode == KeyEvent.KEYCODE_BUTTON_A;
    }

    private static boolean isNavUpKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_CHANNEL_UP;
    }

    private static boolean isNavDownKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        int action = event.getAction();

        if (okLongPressTriggered && isConfirmKey(keyCode) && action == KeyEvent.ACTION_UP) {
            okLongPressTriggered = false;
            return true;
        }

        if (catchupOverlay != null && catchupOverlay.getVisibility() == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (action == KeyEvent.ACTION_DOWN) moveCatchupDate(1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (action == KeyEvent.ACTION_DOWN) moveCatchupDate(-1);
                return true;
            }
            if (isConfirmKey(keyCode)) {
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    playSelectedCatchupSlot();
                }
                return true;
            }
        }

        // 列表打开期间，任何遥控器按键都算一次操作，重新计时 10 秒。
        if (channelOverlay.getVisibility() == View.VISIBLE) {
            scheduleChannelListAutoClose();
        }

        if (wizardOverlay.getVisibility() == View.VISIBLE
                && channelOverlay.getVisibility() != View.VISIBLE
                && settingsOverlay.getVisibility() != View.VISIBLE) {
            if (action == KeyEvent.ACTION_DOWN
                    && (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS)) {
                openSettings();
                return true;
            }
        }

        boolean mainVisible = wizardOverlay.getVisibility() != View.VISIBLE
                && channelOverlay.getVisibility() != View.VISIBLE
                && settingsOverlay.getVisibility() != View.VISIBLE
                && catchupOverlay.getVisibility() != View.VISIBLE;
        if (mainVisible) {
            if (isConfirmKey(keyCode)) {
                if (action == KeyEvent.ACTION_DOWN) {
                    if (event.getRepeatCount() == 0) {
                        okLongPressTriggered = false;
                        handler.removeCallbacks(longPressOkTask);
                        handler.postDelayed(longPressOkTask, LONG_PRESS_OK_MS);
                    }
                } else if (action == KeyEvent.ACTION_UP) {
                    handler.removeCallbacks(longPressOkTask);
                    if (!okLongPressTriggered) {
                        showChannelList();
                    }
                    okLongPressTriggered = false;
                }
                return true;
            }
            if (action == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    openCatchupOverlay();
                    return true;
                }
                if (isNavUpKey(keyCode)) {
                    switchChannel(-1);
                    return true;
                }
                if (isNavDownKey(keyCode)) {
                    switchChannel(1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) {
                    openSettings();
                    return true;
                }
                int digit = digitForKey(keyCode);
                if (digit >= 0) {
                    handleDigit(digit);
                    return true;
                }
            } else if (action == KeyEvent.ACTION_UP) {
                if (isNavUpKey(keyCode) || isNavDownKey(keyCode) || digitForKey(keyCode) >= 0
                        || keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS
                        || keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (settingsBusy) return;
        if (settingsOverlay.getVisibility() == View.VISIBLE) {
            closeSettings();
            return;
        }
        if (channelOverlay.getVisibility() == View.VISIBLE) {
            closeChannelOverlay();
            return;
        }
        if (catchupOverlay.getVisibility() == View.VISIBLE) {
            closeCatchupOverlay();
            return;
        }
        if (catchupPlayback) {
            exitCatchupToLive();
            return;
        }
        super.onBackPressed();
    }

    private static String describeError(Throwable t) {
        if (t == null) return "未知错误";
        if (t instanceof UnknownHostException) {
            return "无法解析订阅地址的域名，请检查地址和网络";
        }
        if (t instanceof SocketTimeoutException) {
            return "连接订阅地址超时，请检查网络或稍后重试";
        }
        if (t instanceof ConnectException) {
            return "无法连接订阅服务器，请稍后重试";
        }
        String message = t.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return t.getClass().getSimpleName();
        }
        return message;
    }

    private static String errorHint(Channel channel) {
        if (channel == null) return "请按 OK 打开频道列表重试。";
        if (M3uParser.isMulticastUrl(channel.url)) {
            return "请确认电视网口接入了 IPTV 组播网络，且路由器 / 光猫已启用组播代理（IGMP）。";
        }
        return "请检查直播源地址是否有效、网络是否正常。";
    }

    private final class CatchupSlotAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return catchupSlotLabels.size();
        }

        @Override
        public Object getItem(int position) {
            return catchupSlotLabels.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView view;
            if (convertView instanceof TextView) {
                view = (TextView) convertView;
            } else {
                view = (TextView) LayoutInflater.from(MainActivity.this)
                        .inflate(R.layout.item_catchup, parent, false);
            }
            view.setText(catchupSlotLabels.get(position));
            return view;
        }
    }

    private static final class LoadedResult {
        SourceLoader.LoadedSource loaded;
        int channels;
        int groups;
        String error;
    }
}
