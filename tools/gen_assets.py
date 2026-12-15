# -*- coding: utf-8 -*-
"""生成电视直播应用的图标与 Android TV 横幅（纯 Pillow，不依赖外部素材）。"""
import os
from PIL import Image, ImageDraw, ImageFont
import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")


def make_gradient(w, h, start, end, diagonal=True):
    """start/end 为 (r,g,b)。"""
    y = np.linspace(0.0, 1.0, h)[:, None]
    x = np.linspace(0.0, 1.0, w)[None, :]
    t = (x + y) / 2.0 if diagonal else y
    c0 = np.array(start, dtype=np.float32)
    c1 = np.array(end, dtype=np.float32)
    arr = c0[None, None, :] + (c1 - c0)[None, None, :] * t[:, :, None]
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGB")


def draw_tv(draw, cx, cy, half_w, half_h, stroke, screen_color=None, play_color=(255, 255, 255)):
    """在 (cx, cy) 处画一台带天线、屏幕和播放三角的电视。"""
    left = cx - half_w
    top = cy - half_h
    right = cx + half_w
    bottom = cy + half_h
    radius = int(half_w * 0.16)
    if screen_color is not None:
        draw.rounded_rectangle([left, top, right, bottom], radius=radius, fill=screen_color)
    draw.rounded_rectangle([left, top, right, bottom], radius=radius, outline=(255, 255, 255, 255), width=stroke)
    # 天线
    antenna_w = max(2, int(stroke * 0.8))
    draw.line([(cx - half_w * 0.42, top - half_h * 0.10), (cx - half_w * 0.64, top - half_h * 0.48)],
              fill=(255, 255, 255, 255), width=antenna_w)
    draw.line([(cx + half_w * 0.42, top - half_h * 0.10), (cx + half_w * 0.64, top - half_h * 0.48)],
              fill=(255, 255, 255, 255), width=antenna_w)
    # 底座
    base_y = bottom + half_h * 0.26
    draw.line([(cx, bottom), (cx, base_y)], fill=(255, 255, 255, 255), width=max(2, stroke))
    draw.line([(cx - half_w * 0.34, base_y), (cx + half_w * 0.34, base_y)],
              fill=(255, 255, 255, 255), width=max(2, stroke))
    # 播放三角
    tri = [
        (cx - half_w * 0.24, cy - half_h * 0.42),
        (cx - half_w * 0.24, cy + half_h * 0.42),
        (cx + half_w * 0.38, cy),
    ]
    draw.polygon(tri, fill=play_color)


def make_icon():
    size = 512
    gradient = make_gradient(size, size, (47, 125, 246), (86, 204, 255))
    icon = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, size - 1, size - 1], radius=116, fill=255)
    icon.paste(gradient, (0, 0), mask)
    overlay = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay)
    # 屏幕半透明底
    draw.rounded_rectangle([106, 162, 406, 366], radius=30, fill=(255, 255, 255, 38))
    draw.rounded_rectangle([106, 162, 406, 366], radius=30, outline=(255, 255, 255, 255), width=22)
    # 天线
    draw.line([(202, 146), (158, 86)], fill=(255, 255, 255, 255), width=18)
    draw.line([(310, 146), (354, 86)], fill=(255, 255, 255, 255), width=18)
    # 底座
    draw.line([(256, 366), (256, 410)], fill=(255, 255, 255, 255), width=20)
    draw.line([(204, 414), (308, 414)], fill=(255, 255, 255, 255), width=20)
    # 播放三角
    draw.polygon([(232, 212), (232, 316), (318, 264)], fill=(255, 255, 255, 255))
    icon = Image.alpha_composite(icon, overlay)
    # 限制在圆角内
    final = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    final.paste(icon, (0, 0), mask)
    return final


def make_banner():
    w, h = 640, 360
    img = make_gradient(w, h, (18, 42, 82), (7, 15, 30)).convert("RGBA")
    draw = ImageDraw.Draw(img, "RGBA")
    # 左侧淡淡的圆形光晕
    draw.ellipse([-140, -80, 340, 400], fill=(77, 163, 255, 26))
    draw.ellipse([420, 180, 760, 520], fill=(77, 208, 255, 18))
    # 电视图形
    draw_tv(draw, 128, 178, 66, 46, 10, screen_color=(255, 255, 255, 30))
    # 标题与副标题
    bold_path = r"C:\Windows\Fonts\msyhbd.ttc"
    regular_path = r"C:\Windows\Fonts\msyh.ttc"
    try:
        font_title = ImageFont.truetype(bold_path, 72)
    except Exception:
        font_title = ImageFont.truetype(r"C:\Windows\Fonts\simhei.ttf", 72)
    try:
        font_sub = ImageFont.truetype(regular_path, 27)
    except Exception:
        font_sub = ImageFont.load_default()
    draw.text((232, 102), "电视直播", font=font_title, fill=(255, 255, 255, 255))
    draw.rectangle([236, 196, 300, 202], fill=(77, 163, 255, 255))
    draw.text((234, 218), "M3U · 直播源播放", font=font_sub, fill=(178, 203, 234, 255))
    return img.convert("RGB")


def main():
    icon = make_icon()
    icon_dir = os.path.join(ROOT, "tools")
    os.makedirs(icon_dir, exist_ok=True)
    icon.save(os.path.join(icon_dir, "icon_master.png"))

    sizes = {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }
    for folder, px in sizes.items():
        out_dir = os.path.join(RES, folder)
        os.makedirs(out_dir, exist_ok=True)
        resized = icon.resize((px, px), Image.LANCZOS)
        path = os.path.join(out_dir, "ic_launcher.png")
        resized.save(path)
        print("icon", path, resized.size)

    banner = make_banner().resize((320, 180), Image.LANCZOS)
    banner_dir = os.path.join(RES, "drawable-xhdpi")
    os.makedirs(banner_dir, exist_ok=True)
    banner_path = os.path.join(banner_dir, "tv_banner.png")
    banner.save(banner_path)
    print("banner", banner_path, banner.size)

    # 横幅预览大图（用于交付文档）
    preview = make_banner()
    preview.save(os.path.join(icon_dir, "tv_banner_preview.png"))
    print("banner preview", os.path.join(icon_dir, "tv_banner_preview.png"), preview.size)


if __name__ == "__main__":
    main()
