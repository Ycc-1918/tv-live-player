# 本应用未启用代码混淆（minifyEnabled false）。
# 保留 LibVLC 及其 JNI 类，避免以后开启混淆时出现运行时错误。
-keep class org.videolan.libvlc.** { *; }
-keep class org.videolan.** { *; }
