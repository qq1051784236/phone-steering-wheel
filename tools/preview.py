"""按 ControlView 的布局公式渲染界面预览图（用于核对布局/排版，不是最终 UI 效果）。"""
import os
import math
from PIL import Image, ImageDraw, ImageFont

W, H = 2400, 1080
DENSITY = 2.75
DP = DENSITY

FONT = r"C:\Windows\Fonts\msyh.ttc"
FONT_BOLD = r"C:\Windows\Fonts\msyhbd.ttc"


def f(size_px, bold=False):
    try:
        return ImageFont.truetype(FONT_BOLD if bold else FONT, int(size_px))
    except Exception:
        return ImageFont.load_default()


# ---------------------------------------------------------------- 布局（与 Java 一致）
def layout(density=DP, w=W, h=H, left_handed=False, max_angle=180):
    dp = density
    pad = 10 * dp
    pedW = min(106 * dp, w * 0.115)
    pedGap = 12 * dp
    colW = pedW * 2 + pedGap
    if left_handed:
        colLeft, colRight = pad, pad + colW
    else:
        colRight, colLeft = w - pad, w - pad - colW

    bs = 50 * dp
    bgap = 9 * dp
    rowGap = 10 * dp
    for _ in range(10):
        pedTop = pad + 3 * bs + rowGap + bgap + 12 * dp
        if h - pad - pedTop >= 150 * dp:
            break
        if bs <= 33 * dp:
            break
        bs *= 0.93
        bgap = bs * 0.18
        rowGap = bs * 0.2
    pedBot = h - pad
    if pedTop > pedBot - 110 * dp:
        pedTop = pedBot - 110 * dp

    gx0 = colLeft + (colW - (3 * bs + 2 * bgap)) / 2 + bs / 2
    rows = [pad + bs / 2,
            pad + bs / 2 + bs + rowGap,
            pad + bs / 2 + bs + rowGap + bs + bgap]
    labels = ["暂停", "重置", "设置", "手刹", "喇叭", "升挡", "降挡", "左视", "右视"]
    btns, k = [], 0
    for y in rows:
        for i in range(3):
            btns.append((labels[k], gx0 + i * (bs + bgap), y, bs / 2))
            k += 1

    throttle_r = (colRight - pedW, pedTop, colRight, pedBot)
    brake_r = (colRight - pedW * 2 - pedGap, pedTop, colRight - pedW - pedGap, pedBot)

    regionL = (colRight + 14 * dp) if left_handed else pad
    regionR = (w - pad) if left_handed else (colLeft - 14 * dp)
    availW = max(120 * dp, regionR - regionL)
    cx = (regionL + regionR) / 2
    cy = h * 0.5
    R = min(availW * 0.5 * 0.98, h * 0.40)
    return dict(dp=dp, pedW=pedW, bs=bs, btns=btns, throttle=throttle_r, brake=brake_r,
                cx=cx, cy=cy, R=R, max_angle=max_angle)


def vgrad(w, h, c1, c2):
    g = Image.new("RGB", (1, h))
    for y in range(h):
        t = y / max(1, h - 1)
        g.putpixel((0, y), tuple(int(c1[i] + (c2[i] - c1[i]) * t) for i in range(3)))
    return g.resize((w, h))


def ring(d, cx, cy, r, w, color):
    d.ellipse([cx - r - w / 2, cy - r - w / 2, cx + r + w / 2, cy + r + w / 2],
              outline=color, width=max(1, int(w)))


def arc_ring(d, cx, cy, r, w, start, end, color):
    d.arc([cx - r - w / 2, cy - r - w / 2, cx + r + w / 2, cy + r + w / 2],
          start, end, fill=color, width=max(1, int(w)))


# ---------------------------------------------------------------- 绘制
def draw_wheel(img, L, angle_deg=23.0):
    d = ImageDraw.Draw(img, "RGBA")
    cx, cy, R, dp = L["cx"], L["cy"], L["R"], L["dp"]
    ma = L["max_angle"]

    ring(d, cx, cy, R * 1.13, 1.6 * dp, (255, 255, 255, 32))
    arc_ring(d, cx, cy, R * 1.09, 3 * dp, -90 - ma, -90 + ma, (255, 59, 78, 77))
    for deg in range(0, 360, 15):
        a = math.radians(deg - 90)
        r1 = R * 1.13
        r2 = r1 + (9 * dp if deg % 90 == 0 else 5 * dp)
        d.line([cx + math.cos(a) * r1, cy + math.sin(a) * r1,
                cx + math.cos(a) * r2, cy + math.sin(a) * r2],
               fill=(255, 255, 255, 51), width=max(1, int(2 * dp)))

    # 旋转层
    half = int(R * 1.25)
    S = half * 2
    layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    ld = ImageDraw.Draw(layer, "RGBA")
    c = S / 2.0
    rimR = R * 0.90
    rimW = R * 0.19

    ring(ld, c, c, rimR, rimW, (46, 52, 62, 255))
    ring(ld, c, c, rimR - rimW / 2 + 0.8 * dp, 1.4 * dp, (255, 255, 255, 69))
    ring(ld, c, c, rimR + rimW / 2 - 0.8 * dp, 1.4 * dp, (0, 0, 0, 34))
    for a0, a1 in ((-36, 36), (144, 216)):
        arc_ring(ld, c, c, rimR, rimW * 1.30, a0, a1, (31, 36, 44, 255))

    w = R * 0.150
    inner, outer = R * 0.25, R * 0.805
    for ang in (0, 180, 90):
        a = math.radians(ang)
        ca, sa = math.cos(a), math.sin(a)
        pts = [(c + px * ca - py * sa, c + px * sa + py * ca)
               for (px, py) in ((inner, -w / 2), (outer, -w / 2), (outer, w / 2), (inner, w / 2))]
        ld.polygon(pts, fill=(38, 43, 52, 255))

    hr = R * 0.285
    ld.ellipse([c - hr, c - hr, c + hr, c + hr], fill=(34, 40, 50, 255),
               outline=(81, 91, 107, 255), width=max(1, int(2 * dp)))
    ld.ellipse([c - hr * 0.86, c - hr * 0.86, c + hr * 0.86, c + hr * 0.86],
               outline=(255, 255, 255, 51), width=max(1, int(dp)))
    pw, ph = hr * 0.26, hr * 0.34
    for ox in (-hr * 0.85, hr * 0.85):
        ld.rounded_rectangle([c + ox - pw / 2, c - ph / 2, c + ox + pw / 2, c + ph / 2],
                             radius=pw / 2, fill=(42, 48, 57, 255))

    layer = layer.rotate(-angle_deg, resample=Image.BICUBIC, center=(c, c))
    img.paste(layer, (int(cx - c), int(cy - c)), layer)

    # 12 点参考标记
    d.line([cx, cy - R * 1.045], fill=(255, 59, 78, 255), width=max(1, int(4 * dp))) if False else None
    d.line([cx, cy - R * 1.045, cx, cy - R * 1.115], fill=(255, 59, 78, 255), width=max(1, int(4 * dp)))

    ft = f(R * 0.16, True)
    txt = "%d°" % round(angle_deg)
    tw = d.textlength(txt, font=ft)
    d.text((cx - tw / 2, cy - R * 0.06), txt, font=ft, fill=(255, 255, 255, 255))
    fs = f(R * 0.062)
    tw2 = d.textlength("转角", font=fs)
    d.text((cx - tw2 / 2, cy - R * 0.24), "转角", font=fs, fill=(138, 147, 163, 255))


def draw_pedal(d, rect, value, c1, c2, label, dp):
    x0, y0, x1, y1 = rect
    rad = (x1 - x0) * 0.42
    d.rounded_rectangle([x0, y0, x1, y1], radius=rad, fill=(9, 12, 17, 255))
    if value > 0.002:
        top = y1 - (y1 - y0) * value
        hh = max(1, int(y1 - top))
        g = Image.new("RGB", (1, hh))
        for i in range(hh):
            t = i / max(1, hh - 1)
            g.putpixel((0, i), tuple(int(c2[k] + (c1[k] - c2[k]) * t) for k in range(3)))
        gw = max(1, int(x1 - x0 - 4))
        g = g.resize((gw, hh)).convert("RGBA")
        img = d._image
        img.paste(g, (int(x0 + 2), int(top)), g)
        d.rectangle([x0 + 3 * dp, top, x1 - 3 * dp, top + 2 * dp], fill=(255, 255, 255, 179))
    for i in range(1, 4):
        yy = y0 + (y1 - y0) * i / 4
        d.line([x0 + 7 * dp, yy, x0 + 15 * dp, yy], fill=(255, 255, 255, 38), width=max(1, int(dp)))
        d.line([x1 - 15 * dp, yy, x1 - 7 * dp, yy], fill=(255, 255, 255, 38), width=max(1, int(dp)))
    d.rounded_rectangle([x0, y0, x1, y1], radius=rad, outline=(43, 50, 61, 255), width=max(1, int(1.5 * dp)))

    fl = f(12.5 * dp, True)
    tw = d.textlength(label, font=fl)
    d.text(((x0 + x1) / 2 - tw / 2, y0 + 5 * dp), label, font=fl, fill=(255, 255, 255, 255))
    fv = f(15 * dp, True)
    tv = "%d%%" % round(value * 100)
    tw = d.textlength(tv, font=fv)
    d.text(((x0 + x1) / 2 - tw / 2, y1 - 19 * dp), tv, font=fv, fill=(255, 255, 255, 255))


def draw_buttons(d, L, down_labels=()):
    dp = L["dp"]
    for (label, x, y, r) in L["btns"]:
        down = label in down_labels
        d.ellipse([x - r, y - r, x + r, y + r],
                  fill=(255, 85, 102, 255) if down else (21, 25, 34, 255),
                  outline=(255, 255, 255, 255) if down else (43, 50, 61, 255),
                  width=max(1, int(1.4 * dp)))
        fs = f(r * 0.60, True)
        tw = d.textlength(label, font=fs)
        d.text((x - tw / 2, y - r * 0.33), label, font=fs,
               fill=(10, 13, 18, 255) if down else (215, 222, 234, 255))


def render(left_handed=False, angle=23.0, out="preview.png", ip="192.168.31.189"):
    L = layout(left_handed=left_handed)
    img = vgrad(W, H, (12, 16, 23), (3, 5, 10)).convert("RGBA")

    glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    for i in range(40, 0, -1):
        t = i / 40.0
        rad = L["R"] * 1.55 * t
        gd.ellipse([L["cx"] - rad, L["cy"] - rad, L["cx"] + rad, L["cy"] + rad],
                   fill=(32, 58, 110, int(10 * (1 - t))))
    img = Image.alpha_composite(img, glow)

    draw_wheel(img, L, angle_deg=angle)
    d = ImageDraw.Draw(img, "RGBA")
    draw_pedal(d, L["brake"], 0.18, (255, 78, 91), (255, 151, 162), "刹车", L["dp"])
    draw_pedal(d, L["throttle"], 0.72, (43, 208, 126), (156, 255, 196), "油门", L["dp"])
    draw_buttons(d, L, down_labels=("升挡",))

    dp = L["dp"]
    l1, l2 = "已连接 " + ip, "延迟 9ms · 虚拟手柄就绪"
    f1, f2 = f(12.5 * dp, True), f(10.5 * dp)
    ax = W - 16 * dp if left_handed else 16 * dp
    maxW = max(150 * dp, L["R"] * 1.02)
    while d.textlength(l1, font=f1) > maxW and len(l1) > 4:
        l1 = l1[:-2]
    panelW = max(d.textlength(l1, font=f1), d.textlength(l2, font=f2)) + 22 * dp
    panelTop = 17 * dp - 6 * dp
    panelH = 42 * dp
    pl = (ax + 11 * dp - panelW) if left_handed else (ax - 11 * dp)
    d.rounded_rectangle([pl, panelTop, pl + panelW, panelTop + panelH], radius=12 * dp,
                        fill=(0, 0, 0, 179), outline=(255, 255, 255, 31), width=max(1, int(dp)))
    if left_handed:
        d.text((ax - d.textlength(l1, font=f1), panelTop + 5 * dp), l1, font=f1, fill=(59, 227, 139, 255))
        d.text((ax - d.textlength(l2, font=f2), panelTop + 22 * dp), l2, font=f2, fill=(138, 147, 163, 255))
    else:
        d.text((ax, panelTop + 5 * dp), l1, font=f1, fill=(59, 227, 139, 255))
        d.text((ax, panelTop + 22 * dp), l2, font=f2, fill=(138, 147, 163, 255))

    img.convert("RGB").save(out)
    print("saved", out)
    return L


if __name__ == "__main__":
    here = os.path.dirname(os.path.abspath(__file__))
    docs = os.path.join(here, "..", "docs")
    os.makedirs(docs, exist_ok=True)
    L = render(False, 23.0, os.path.join(docs, "preview-right.png"))
    print("R=%.0f cx=%.0f cy=%.0f bs=%.0f pedalY=%.0f..%.0f" %
          (L["R"], L["cx"], L["cy"], L["bs"], L["throttle"][1], L["throttle"][3]))
    L2 = render(True, -40.0, os.path.join(docs, "preview-left.png"))
    print("left R=%.0f cx=%.0f" % (L2["R"], L2["cx"]))
