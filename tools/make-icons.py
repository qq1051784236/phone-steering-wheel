"""生成各密度启动图标（深色底 + 白色方向盘 + 红色轮心）。"""
import os
import math
from PIL import Image, ImageDraw

SS = 8  # 超采样倍数
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "android", "res")
DENSITIES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}


def render(size):
    s = size * SS
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    # 圆角底
    r = s * 0.22
    d.rounded_rectangle([0, 0, s - 1, s - 1], radius=r, fill=(13, 17, 25, 255))
    # 中心径向微光（用几个同心圆近似）
    steps = 26
    for i in range(steps):
        t = i / float(steps)
        rad = s * 0.62 * (1 - t)
        a = int(14 * t)
        d.ellipse([s / 2 - rad, s / 2 - rad, s / 2 + rad, s / 2 + rad],
                  fill=(58, 92, 168, a))

    cx = cy = s / 2.0
    ring_r = s * 0.325
    ring_w = s * 0.085

    # 外圈
    d.ellipse([cx - ring_r - ring_w / 2, cy - ring_r - ring_w / 2,
               cx + ring_r + ring_w / 2, cy + ring_r + ring_w / 2],
              outline=(232, 237, 245, 255), width=int(ring_w))

    # 三根辐条（左 / 右 / 下）
    hub_r = s * 0.095
    for ang in (0, 180, 90):
        a = math.radians(ang)
        x1 = cx + math.cos(a) * hub_r * 0.9
        y1 = cy + math.sin(a) * hub_r * 0.9
        x2 = cx + math.cos(a) * (ring_r - ring_w * 0.3)
        y2 = cy + math.sin(a) * (ring_r - ring_w * 0.3)
        d.line([(x1, y1), (x2, y2)], fill=(232, 237, 245, 255), width=int(s * 0.062))

    # 红色轮心
    d.ellipse([cx - hub_r, cy - hub_r, cx + hub_r, cy + hub_r], fill=(255, 59, 78, 255))
    d.ellipse([cx - hub_r * 0.45, cy - hub_r * 0.45, cx + hub_r * 0.45, cy + hub_r * 0.45],
              fill=(255, 255, 255, 235))

    return img.resize((size, size), Image.LANCZOS)


def main():
    for name, size in DENSITIES.items():
        folder = os.path.join(OUT, "mipmap-" + name)
        os.makedirs(folder, exist_ok=True)
        path = os.path.join(folder, "ic_launcher.png")
        render(size).save(path)
        print("written", path, size)


if __name__ == "__main__":
    main()
