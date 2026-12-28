# Changelog

## 1.0.11
- Fix the channel list appearing together with the catch-up screen when confirming a catch-up time or a programme with OK. The same key-up event that ended the catch-up overlay was reaching the main screen; the confirm key is now consumed until release after being handled by the catch-up overlay.

## 1.0.10
- Limit the catch-up timeline to the latest 12 hours (short tick labels in hours/minutes).
- Keep the translucent programme list to the bottom-left half of the screen (width 50%, height <= 1/4).
- Update unit-independent layout logic and README for both changes.

## 1.0.9
- Redesign catch-up: press LEFT on the main screen to open a bottom timeline
  slider (7-day window by default, 1-minute steps, hold to accelerate).
- While the slider is open, press UP to open the translucent programme guide
  inside the bottom quarter of the screen. Select a programme with OK to play
  it from its start; the guide auto-closes after 10 seconds of inactivity.
- Load XMLTV EPG from the `url-tvg` attribute in the M3U header, match
  channels by tvg-id / tvg-name / display names, and cache the parsed guide.
- Channels without EPG still use the timeline slider; channels without a
  `catchup-source` template are rejected with a message.

## 1.0.8
- Add catch-up playback for channels whose M3U entry contains a
  `catchup-source` template: press LEFT on the main screen to open a panel
  with dates and 30-minute slots (newest first), then press OK to play.
- Look-back window defaults to 7 days and honours `catchup-days` when present
  (clamped to 1..30 days); templates for epoch seconds, Beijing wall time and
  UTC are supported. BACK returns to the live channel.
- Channels without a usable `catchup-source` are rejected with a short notice.
- Add JVM unit checks for template expansion, window boundaries and slot lists.

## 1.0.7
- Auto-close the channel list after 10 seconds without any remote input and
  keep playing the current channel. Key presses and category-tab selections
  reset the timer; the list is also closed cleanly when the activity stops or
  the source changes.

## 1.0.6
- Fix audio-only / black-screen playback on some Android TV devices: attach the
  LibVLC video output with a `TextureView`, explicitly enable the video track
  and refresh surfaces, and automatically fall back to software decoding if no
  video frame is rendered within 4 seconds.
- Avoid relying on non-ASCII APK filenames when sideloading.

## 1.0.5
- Replace the list title with a horizontally scrollable category tab row at the
  top of the channel sidebar; category names drop the trailing "频道".

## 1.0.4
- Shrink the translucent channel sidebar from 500dp to 320dp, with tighter
  typography and row heights.

## 1.0.3
- Fix the "正在缓冲…" spinner staying on screen after playback has started:
  ignore late LibVLC buffering events once video is playing.

## 1.0.2
- Turn the channel list into a translucent left sidebar so the current live
  video and audio keep running while browsing channels.
- Selecting the already-playing channel only closes the list and does not
  restart playback.

## 1.0.1
- Fix network streams failing to play: construct LibVLC `Media` with a `Uri`
  instead of a `String` (the String constructor treats URLs as local files).

## 1.0.0
- Initial release: M3U/M3U8 parsing, LAN web configuration server, LibVLC
  playback (HTTP/HLS/RTSP/UDP/RTP), D-pad channel switching and channel list.
