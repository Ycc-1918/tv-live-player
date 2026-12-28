# TV Live Player · 电视直播

一个轻量、无内置直播源的 **Android TV / 电视端 IPTV 播放器**。使用 Java 和 LibVLC 构建，只依赖平台 Activity/ListView，没有 AppCompat、Compose 或播放器封装库。

A lightweight, bring-your-own-source live TV player for Android TV, written in Java with LibVLC. It supports M3U/M3U8 playlists, an in-app LAN configuration page, D-pad friendly channel switching, and HTTP/HLS/RTSP/UDP/RTP playback.

![主界面示意图](docs/screenshots/main-screen.png)

> 上图为按 v1.0.6 起的界面布局参数绘制的示意图（非实机截图）；v1.0.10 的回看进度条与底部透明节目单见下方说明。

---

## 功能特性

- **M3U / M3U8 频道列表**
  - 支持 `#EXTINF`、`group-title`、`#EXTGRP`、`tvg-name`、`tvg-id`；
  - 支持 `#EXTVLCOPT:http-user-agent` / `http-referrer` 以及行尾 `|User-Agent=...&Referer=...`；
  - `igmp://`、`udp://`、`rtp://` 组播地址自动归一化，支持 IPv4 与 IPv6；
  - 自动识别 UTF-8 / GB18030 编码。
- **电视端自带配置网页**
  - App 在前台时启动局域网 HTTP 服务（端口 8080–8090 自动选择）；
  - 电脑或手机浏览器可以粘贴 M3U、上传 `.m3u` 文件、填写订阅地址，或添加单个 HLS 地址；
  - 保存后约 1.5 秒内自动加载并播放，无需 ADB 或外部工具。
- **为遥控器设计的交互**
  - 上下 / 频道键按总频道号快速换台（首尾循环）；
  - OK 短按呼出左侧 **320dp 半透明频道列表**，浏览时当前直播继续播放，不中断声音和画面；**10 秒无操作自动收起列表并继续播放当前频道**；
  - 上下移动只改变高亮，按 OK 才真正切换；选中当前频道不会重新加载；
  - 列表顶部为可横向滚动的分类标签（由 M3U 的 group-title 自动生成），左右键切换分类；
  - 数字键输入频道号，长按 OK 或 MENU/SETTINGS 打开设置；
  - 记住上次播放的频道。
- **可回看频道支持时移回看（v1.0.10）**
  - 主画面按 **左键** 呼出底部回看进度条，窗口固定为**最近 12 小时**，左端最早、右端是“现在”；每按一次左键回退 1 分钟，长按加速，右键往回调；
  - 按 OK 从光标时间开始回看（单次约 1 小时、最多到当前时间）；返回取消，回看播放中按返回回到直播；
  - 回看选择中按 **上键**，在屏幕**底部左侧半屏**（宽 50%、高不超过屏高 1/4）打开半透明 **EPG 节目单**：上下选节目，OK 从节目开头回看，10 秒无操作自动关闭；没有匹配到 EPG 的频道仍可用进度条；
  - EPG 来自 M3U 的 `url-tvg` / `x-tvg-url` XMLTV，缓存 6 小时并在失败时回退旧缓存，按 tvg-id / tvg-name / 频道名匹配；不支持 `catchup-source` 的频道提示“当前频道不支持回看”。
- **广泛的协议与格式支持**
  - 基于 LibVLC 3.6.5：HTTP/HTTPS、HLS、RTSP、UDP/RTP 组播与单播等；
  - 播放组播地址时持有 Android `MulticastLock`。
- **针对实际电视问题的播放可靠性修复**
  - 使用 `Uri` 而不是 `String` 构造 `Media`，避免 LibVLC 把 HTTP 地址当本地文件；
  - 使用 `TextureView` 承载视频，起播后主动启用视频轨并刷新画面；
  - 4 秒内没有视频输出时自动切换到软件解码并重试一次；
  - 起播后忽略迟到的缓冲事件，避免“正在缓冲…”转圈一直盖住正在播放的画面。

## 遥控器操作

| 操作 | 作用 |
|---|---|
| 上 / 下 或 频道 +/- | 按总频道顺序立即换台，跨分类、头尾循环 |
| 左键（主画面） | 呼出底部回看进度条（12 小时窗口）；回看选择中按上键打开底部透明节目单 |
| OK（主画面） | 呼出左侧半透明频道列表；当前直播继续播放 |
| 上 / 下（列表内） | 移动高亮，不改变正在播放的频道 |
| OK（列表内） | 播放高亮频道并关闭列表（当前频道只关闭） |
| 10 秒无操作（列表内） | 自动收起列表，不切换频道，继续播放当前频道 |
| 左 / 右（列表内） | 切换分类 |
| 返回 | 关闭列表/设置；主画面按返回退出 |
| 长按 OK（约 0.65 秒） | 打开设置 |
| MENU / SETTINGS | 打开设置 |
| 数字键（主画面） | 输入总频道号，停顿约 1.2 秒后跳转 |

## 回看（Catch-up · v1.0.10）

- 仅带 `catchup-source` 的频道可用；**回看进度条只显示最近 12 小时**：左端 12 小时前，右端现在。每按一次左键退 1 分钟，长按加速（5/15/30/60 分钟），右键往回调；OK 从光标时刻回看约 1 小时，返回取消。
- **回看选择中按上键**：屏幕**底部左侧**弹出透明节目单（宽为屏幕一半 50%，高 124dp 且不超过屏高 1/4），按 EPG 节目排列：上下选择、OK 从节目开头回看并关闭列表；10 秒无操作自动关闭回到进度条；返回关闭列表。
- 节目单来自 M3U 的 `url-tvg` / `x-tvg-url` XMLTV EPG，按 `tvg-id`、`tvg-name`、频道名匹配；缓存 6 小时，网络失败回退旧缓存。无 EPG 的频道仍可用进度条。
- 回看播放中按返回键回到直播；按左键重新呼出进度条，按 OK 仍可呼出频道列表。

## 界面预览

- 左侧半透明侧栏宽度 320dp，约占 960dp 逻辑屏宽的三分之一；
- 分类标签位于列表顶部，当前分类下方显示频道总数；
- 频道行只有序号、名称与“播放中”标记，无台标和 EPG；
- 当前频道画面和声音在列表浏览期间不中断。

## 技术栈

- Java 17，Android `minSdk 21` / `targetSdk 34` / `compileSdk 35`
- LibVLC for Android `3.6.5`
- AndroidX Annotation `1.7.1`
- Android Gradle Plugin `8.6.1` + Gradle `8.7`
- 仅支持 ARM：`arm64-v8a`、`armeabi-v7a`

> LibVLC 固定在 3.6.5：3.7.8 的 AAR 要求 `compileSdk 36`，这个项目暂时使用 AGP 8.6.1 / SDK 35。

## 项目结构

```text
app/src/main/java/io/github/ycc1918/livetv/
├── MainActivity.java      # 主界面、遥控器按键、LibVLC 播放与回调
├── Channel.java           # 频道数据模型
├── Catchup.java           # 回看时间窗口与 catchup-source 模板展开
├── EpgData.java           # XMLTV 节目单模型、时间解析与频道匹配
├── EpgRepository.java     # EPG 下载/解析/缓存（可回退旧缓存）
├── ChannelAdapter.java    # 频道列表适配器
├── M3uParser.java         # M3U 解析与 URL 归一化
├── M3uFetcher.java        # HTTP(S) 订阅下载（重定向、超时、编码探测）
├── SourceLoader.java      # 输入类型判断（文本 / 订阅 / 单 HLS）
├── SourceStore.java       # SharedPreferences 持久化
└── ConfigServer.java      # 局域网 HTTP 配置服务
app/src/main/assets/config.html   # 配置网页
app/src/main/res/                  # 布局、主题、图标、横幅
tools/ParserSmokeTest.java         # 纯 JVM 解析器冒烟测试
tools/gen_assets.py                # 图标与 TV banner 生成脚本
```

## 下载 APK

- 最新 Release APK：[Releases · TV Live Player](https://github.com/Ycc-1918/tv-live-player/releases/latest)
- 文件名：`TVLivePlayer-1.0.10.apk`
- SHA-256：`72808899FAD11252D2FCBBBE3EE00E7F1EDC379B43E93774166A5EE0CBDF306F`
- 适用：Android TV 5.0+、ARM（`arm64-v8a` / `armeabi-v7a`）
- 这是干净的公开版，包名 `io.github.ycc1918.livetv`；不包含任何直播源，首次打开需自行导入 M3U / 订阅地址

## 从源码构建

环境要求：

- JDK 17
- Android SDK Platform 35、Build-Tools 35.0.1
- Gradle Wrapper（仓库自带；首次运行会下载 Gradle 8.7）

配置 Android SDK 路径（任选其一）：

- 设置环境变量 `ANDROID_HOME`；
- 或在仓库根目录创建 `local.properties`：

  ```properties
  sdk.dir=C:/path/to/android-sdk
  ```

构建 Debug APK：

```bash
# Windows
gradlew.bat assembleDebug

# macOS / Linux
./gradlew assembleDebug
```

输出：`app/build/outputs/apk/debug/app-debug.apk`。

构建 Release APK（可选，需自己的签名）：

```bash
cp keystore.properties.example keystore.properties
# 编辑 keystore.properties，填入自己的 keystore 路径与密码
./gradlew assembleRelease
```

`keystore.properties`、`*.keystore`、`*.jks` 已加入 `.gitignore`，**不要提交签名文件**。如果没有配置 `keystore.properties`，Release 构建会生成未签名 APK，Debug 构建不受影响。

## 测试

M3U 解析、地址归一化和输入判断有纯 JVM 冒烟测试（不依赖 Android）：

```bash
javac -encoding UTF-8 -d build/parser-test \
  app/src/main/java/io/github/ycc1918/livetv/Channel.java \
  app/src/main/java/io/github/ycc1918/livetv/Catchup.java \
  app/src/main/java/io/github/ycc1918/livetv/EpgData.java \
  app/src/main/java/io/github/ycc1918/livetv/M3uFetcher.java \
  app/src/main/java/io/github/ycc1918/livetv/M3uParser.java \
  app/src/main/java/io/github/ycc1918/livetv/SourceLoader.java \
  tools/ParserSmokeTest.java
java -cp build/parser-test io.github.ycc1918.livetv.ParserSmokeTest
```

## 使用方式

1. 安装并打开 App（首次启动提示“未配置直播源”）。
2. 手机或电脑连接同一局域网，在浏览器打开电视上显示的地址（如 `http://192.168.1.50:8080`）。
3. 粘贴 M3U 内容、上传 `.m3u` 文件，或填写订阅地址并保存。
4. 返回电视即可用遥控器换台；换源或清空源可在设置或配置网页中操作。

> 配置服务是明文 HTTP 且没有密码，仅应在可信家庭局域网内使用，不要将端口暴露到公网。

## 已知限制

- 不内置任何频道或直播源，也不包含、不破解运营商加密内容；需要自备合法且可访问的 M3U / 直播地址；
- 没有时移（暂停/倒带）、录制、收藏、搜索、频道级编辑；回看只对带 `catchup-source` 的频道开放，节目单依赖 M3U 的 url-tvg EPG（未匹配到 EPG 的频道只能用进度条）；
- 订阅地址保存的是下载后的 M3U 文本，不会定时后台刷新；
- 无台标图、频道缩略图或列表内小窗试看；EPG 没有节目简介、分类或海报；
- 仅支持横屏 Android TV / ARM ABI；
- 组播源依赖电视所在网络具备相应组播能力（IPTV VLAN、IGMP 代理、udpxy/msd_lite 等），App 只能申请 `MulticastLock`，无法替代网络配置。

## 致谢与许可

- 本项目源码采用 [MIT License](LICENSE)。
- 播放内核为 VideoLAN 的 [LibVLC for Android](https://www.videolan.org/vlc/libvlc.html)（LGPL-2.1-or-later）；AndroidX Annotation 采用 Apache-2.0。发布二进制前请阅读并遵守 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 中的许可说明。
- 本项目与任何电视品牌、运营商或机顶盒厂商无关。

## 合规声明（Disclaimer）

- 本项目仅是一个通用的本地 M3U/M3U8 播放器：**不内置、不提供、不托管、不推荐任何直播源、订阅地址、EPG 地址或频道列表**，仓库和 APK 中都不包含任何真实频道。
- 软件中的示例频道、分类和节目名称均为虚构演示数据；界面截图为按布局绘制的示意图，不包含真实节目画面或台标。
- 使用者需自行确保所导入的直播源、EPG 及节目内容拥有合法授权并遵守当地法律法规；作者不对第三方内容的合法性、可用性或使用后果负责。
- 本项目不破解、不绕过任何 DRM/CAS 或运营商认证，与任何电视品牌、运营商、广播机构或机顶盒厂商无关。
- 请勿将本项目用于传播未经授权的广播内容或任何违法用途。

## English overview

TV Live Player is a small Android TV live-streaming player written in Java with LibVLC. It accepts user-supplied M3U/M3U8 playlists through a built-in LAN web page (paste, file upload, or subscription URL), supports HTTP/HLS/RTSP/UDP/RTP, and is designed for D-pad remotes. The OK button opens a 320dp translucent sidebar with scrollable category tabs while the current stream keeps playing. For channels whose playlist entries include a `catchup-source` template, LEFT opens a 12-hour timeline slider at the bottom, and UP opens a translucent EPG programme guide in the bottom-left quarter (at most quarter-screen height). EPG data comes from the playlist's `url-tvg` XMLTV entry and is cached locally. No channels, streams, or EPG feeds are bundled; the project is a generic player and does not endorse or facilitate access to unauthorized content. Use it only with sources you are authorized to access.
