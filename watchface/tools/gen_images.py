#!/usr/bin/env python3
"""Draws Photo Face's images: icons, the default background and the preview (a faithful mock of the layout)."""
import math, os, sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "src", "main", "res")
D = os.path.join(RES, "drawable-nodpi")  # shared (icons); per-variant images go to src/<variant>/res
FONT = os.path.join(RES, "font")
os.makedirs(D, exist_ok=True)
S = 450
SS = 4  # supersample for smooth edges


def icon_watch(px=22):
    s = px * SS; im = Image.new("RGBA", (s, s), (0, 0, 0, 0)); d = ImageDraw.Draw(im)
    w = s * 0.46; x0 = (s - w) / 2
    d.rounded_rectangle([x0, 0, x0 + w, s], radius=s * 0.08, fill="white")            # strap
    d.rounded_rectangle([s * .16, s * .2, s * .84, s * .8], radius=s * .2, fill="white")  # case
    d.rounded_rectangle([s * .26, s * .3, s * .74, s * .7], radius=s * .12, fill=(0, 0, 0, 0))
    return im.resize((px, px), Image.LANCZOS)


def icon_phone(px=22):
    s = px * SS; im = Image.new("RGBA", (s, s), (0, 0, 0, 0)); d = ImageDraw.Draw(im)
    d.rounded_rectangle([s * .24, s * .04, s * .76, s * .96], radius=s * .12, fill="white")
    d.rounded_rectangle([s * .31, s * .13, s * .69, s * .80], radius=s * .03, fill=(0, 0, 0, 0))
    d.ellipse([s * .45, s * .84, s * .55, s * .92], fill=(0, 0, 0, 0))
    return im.resize((px, px), Image.LANCZOS)


def default_bg():
    """Original abstract art in the Jade & Gold palette: deep jade, a warm gold glow and fine gold arcs."""
    big = S * 2
    im = Image.new("RGB", (big, big))
    px = im.load()
    for y in range(big):
        for x in range(big):
            dx, dy = x / big - .32, y / big - .28
            g = math.exp(-(dx * dx + dy * dy) * 6)           # gold glow upper-left
            t = y / big
            r = int(10 + 18 * t + 200 * g * .55); gg = int(48 + 30 * (1 - t) + 150 * g * .55); b = int(42 + 20 * (1 - t) + 40 * g * .3)
            px[x, y] = (min(r, 255), min(gg, 255), min(b, 255))
    d = ImageDraw.Draw(im, "RGBA")
    for i, rad in enumerate(range(260, 1400, 70)):
        cx, cy = big * 1.05, big * 1.1
        d.ellipse([cx - rad, cy - rad, cx + rad, cy + rad], outline=(244, 197, 66, 26 + (i % 3) * 10), width=3)
    im = im.filter(ImageFilter.GaussianBlur(1.2)).resize((S, S), Image.LANCZOS)
    return im


def arc(d, cx, start, end, color, width, scale):
    # WFF angles: 0 = 12 o'clock, clockwise. PIL: 0 = 3 o'clock, clockwise.
    r = 212 * scale
    box = [cx * scale - r, 225 * scale - r, cx * scale + r, 225 * scale + r]
    a0, a1 = sorted([start - 90, end - 90])
    d.arc(box, a0, a1, fill=color, width=int(width * scale))
    for a in (a0, a1):  # round caps
        x = cx * scale + r * math.cos(math.radians(a)) ; y = 225 * scale + r * math.sin(math.radians(a))
        rr = width * scale / 2
        d.ellipse([x - rr, y - rr, x + rr, y + rr], fill=color)


def preview(bg, theme, watch_pct=82, phone_pct=64, layout="bottom"):
    t_time, t_acc, t_phone, t_label, t_track = theme
    sc = SS
    im = bg.convert("RGBA").resize((S * sc, S * sc), Image.LANCZOS)
    # scrim
    scrim = Image.new("RGBA", im.size, (0, 0, 0, 0)); sd = ImageDraw.Draw(scrim)
    y0, h = (185, 265) if layout == "bottom" else (0, 265)
    for i in range(h * sc):
        a = i / (h * sc) if layout == "bottom" else 1 - i / (h * sc)
        sd.line([(0, y0 * sc + i), (S * sc, y0 * sc + i)], fill=(0, 0, 0, int(179 * a)))
    im = Image.alpha_composite(im, scrim)
    # Draw each ring on its own layer so translucent colors blend like on the watch.
    for spec in ((200, 340, t_track), (200, 200 + 140 * watch_pct / 100, t_acc),
                 (20, 160, t_track), (160 - 140 * phone_pct / 100, 160, t_phone)):
        layer = Image.new("RGBA", im.size, (0, 0, 0, 0))
        arc(ImageDraw.Draw(layer), 225, spec[0], spec[1], spec[2], 7, sc)
        im = Image.alpha_composite(im, layer)
    d = ImageDraw.Draw(im)
    f_time = ImageFont.truetype(os.path.join(FONT, "poppins_semibold.ttf"), 104 * sc)
    f_text = ImageFont.truetype(os.path.join(FONT, "poppins_medium.ttf"), 22 * sc)
    f_pct = ImageFont.truetype(os.path.join(FONT, "poppins_medium.ttf"), 19 * sc)
    ty, dy = (258, 374) if layout == "bottom" else (78, 44)
    d.text((225 * sc, (ty + 58) * sc), "10:08", font=f_time, fill=t_time, anchor="mm")
    d.text((225 * sc, (dy + 18) * sc), "SUN · NOV 29", font=f_text, fill=t_acc, anchor="mm")
    for x, icon, txt, anchor in ((30, icon_watch(22 * sc), f"{watch_pct}%", "lm"), (225 + 105 + 90 - 22, icon_phone(22 * sc), f"{phone_pct}%", "rm")):
        tinted = Image.new("RGBA", icon.size, t_label); tinted.putalpha(icon.getchannel("A"))
        im.alpha_composite(tinted, (x * sc, 188 * sc))
        tx = 30 if anchor == "lm" else 225 + 105 + 90
        d.text((tx * sc, (188 + 22 + 15) * sc), txt, font=f_pct, fill=t_label, anchor=anchor)
    im = im.resize((S, S), Image.LANCZOS)
    mask = Image.new("L", (S, S), 0); ImageDraw.Draw(mask).ellipse([0, 0, S - 1, S - 1], fill=255)
    out = Image.new("RGBA", (S, S), (0, 0, 0, 0)); out.paste(im, (0, 0), mask)
    return out


def hexa(c):  # "#AARRGGBB" -> (r,g,b,a)
    c = c.lstrip("#"); return (int(c[2:4], 16), int(c[4:6], 16), int(c[6:8], 16), int(c[0:2], 16))


if __name__ == "__main__":
    sys.path.insert(0, HERE)
    from gen_watchface import THEMES
    icon_watch().save(os.path.join(D, "ic_watch.png")); icon_phone().save(os.path.join(D, "ic_phone.png"))
    bg = default_bg()
    jade = [hexa(c) for c in THEMES[0][2]]
    for variant, name in (("photo", "default_bg.png"), ("my", "user_bg.png")):
        vd = os.path.join(RES, "..", "..", variant, "res", "drawable-nodpi"); os.makedirs(vd, exist_ok=True)
        bg.save(os.path.join(vd, name))
        preview(bg, jade).save(os.path.join(vd, "preview.png"))
    os.makedirs("/tmp/shots", exist_ok=True)
    preview(bg, jade, layout="top").save("/tmp/shots/face_top.png")
    preview(bg, jade).save("/tmp/shots/face_bottom.png")
    print("images written")
