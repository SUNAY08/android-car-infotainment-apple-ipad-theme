# Draws the iPad Theme app icon (glasshome/res/mipmap-*/ic_theme*.png) and the demo page's icons (docs/).
# Style: layered Liquid Glass like iOS 27 icons (an original design, no Apple artwork): a vivid gradient,
# a frosted glass screen, four glass app tiles and a glass dock, each its own layer with a rim light and a soft shadow.
# Run from the repo root: python3 make-icon.py   (needs: pip install cairocffi pillow)
import math, os
import cairocffi as cairo
from PIL import Image, ImageFilter

S = 1024                                   # drawn at 1024 px, scaled down for each screen density


def hexc(h, a=1.0):
    h = h.lstrip('#')
    return tuple(int(h[i:i + 2], 16) / 255 for i in (0, 2, 4)) + (a,)


def rrect(c, x, y, w, h, r):
    c.new_sub_path()
    c.arc(x + w - r, y + r, r, -math.pi / 2, 0)
    c.arc(x + w - r, y + h - r, r, 0, math.pi / 2)
    c.arc(x + r, y + h - r, r, math.pi / 2, math.pi)
    c.arc(x + r, y + r, r, math.pi, 1.5 * math.pi)
    c.close_path()


def squircle(c, size, n=5.0, steps=360):
    """iOS-style continuous-corner outline (superellipse) filling a size x size square."""
    a = size / 2
    for i in range(steps + 1):
        t = 2 * math.pi * i / steps
        ct, st = math.cos(t), math.sin(t)
        x = a + a * math.copysign(abs(ct) ** (2 / n), ct)
        y = a + a * math.copysign(abs(st) ** (2 / n), st)
        c.move_to(x, y) if i == 0 else c.line_to(x, y)
    c.close_path()


def shadow(layer_fn, blur, alpha, dy):
    """A soft shadow for one glass layer: the layer's shape, blurred, drawn under it."""
    s = cairo.ImageSurface(cairo.FORMAT_ARGB32, S, S)
    c = cairo.Context(s)
    c.translate(0, dy)
    layer_fn(c)
    c.set_source_rgba(0, 0, 0, alpha)
    c.fill()
    s.write_to_png('_sh.png')
    im = Image.open('_sh.png').filter(ImageFilter.GaussianBlur(blur))
    os.remove('_sh.png')
    return im


def glass(c, shape, tint, top_light=0.42, rim=0.75):
    """One Liquid Glass layer: tinted body, light falling from the top, a crisp rim lit at the top-left."""
    shape(c)
    x0, y0, x1, y1 = c.fill_extents()
    g = cairo.LinearGradient(0, y0, 0, y1)
    r, gg, b, a = tint
    g.add_color_stop_rgba(0, min(1, r + 0.10), min(1, gg + 0.10), min(1, b + 0.10), a)
    g.add_color_stop_rgba(1, r * 0.92, gg * 0.92, b * 0.92, a)
    c.set_source(g)
    c.fill()
    # light on the upper part only (iOS 27: reflections where they help, not all over)
    c.save()
    shape(c)
    c.clip()
    h = cairo.LinearGradient(0, y0, 0, y0 + (y1 - y0) * 0.55)
    h.add_color_stop_rgba(0, 1, 1, 1, top_light)
    h.add_color_stop_rgba(1, 1, 1, 1, 0)
    c.set_source(h)
    c.paint()
    c.restore()
    # rim: bright at the top-left, fading towards the bottom-right
    shape(c)
    rg = cairo.LinearGradient(x0, y0, x1, y1)
    rg.add_color_stop_rgba(0, 1, 1, 1, rim)
    rg.add_color_stop_rgba(0.5, 1, 1, 1, rim * 0.25)
    rg.add_color_stop_rgba(1, 1, 1, 1, rim * 0.55)
    c.set_source(rg)
    c.set_line_width(max(4, (x1 - x0) * 0.018))
    c.stroke()


# ---- background: a vivid, deep gradient with two soft glows
bg = cairo.ImageSurface(cairo.FORMAT_ARGB32, S, S)
c = cairo.Context(bg)
g = cairo.LinearGradient(0, 0, S, S)
g.add_color_stop_rgba(0, *hexc('#1d4ed8'))
g.add_color_stop_rgba(0.55, *hexc('#4c1d95'))
g.add_color_stop_rgba(1, *hexc('#be185d'))
c.set_source(g)
c.paint()
for x, y, r, col, a in [(170, 120, 560, '#38bdf8', 0.75), (900, 950, 520, '#fb923c', 0.55)]:
    rgd = cairo.RadialGradient(x, y, 0, x, y, r)
    rgd.add_color_stop_rgba(0, *hexc(col, a))
    rgd.add_color_stop_rgba(1, *hexc(col, 0))
    c.set_source(rgd)
    c.paint()
bg.write_to_png('_bg.png')
art = Image.open('_bg.png').filter(ImageFilter.GaussianBlur(18)).convert('RGBA')
os.remove('_bg.png')

# ---- layer shapes
SX, SY, SW, SH, SR = 150, 196, 724, 632, 112                     # the glass screen
def screen(c): rrect(c, SX, SY, SW, SH, SR)
TS, GAP = 196, 56
TX, TY = SX + (SW - 2 * TS - GAP) / 2, SY + 66
TILES = ['#0a84ff', '#30d158', '#ff9f0a', '#ff375f']
def tile(i):
    x, y = TX + (i % 2) * (TS + GAP), TY + (i // 2) * (TS + GAP)
    return lambda c: rrect(c, x, y, TS, TS, 54)
DW, DH = 452, 64
DX, DY = SX + (SW - DW) / 2, SY + SH - 104
def dock(c): rrect(c, DX, DY, DW, DH, DH / 2)

# ---- compose: background, then each glass layer on its own shadow
art = Image.alpha_composite(art, shadow(screen, 30, 0.35, 22))
s = cairo.ImageSurface.create_for_data(bytearray(art.tobytes('raw', 'BGRA')), cairo.FORMAT_ARGB32, S, S)
c = cairo.Context(s)
glass(c, screen, (1, 1, 1, 0.20), top_light=0.22, rim=0.85)
s.flush()
art = Image.frombuffer('RGBA', (S, S), bytes(s.get_data()), 'raw', 'BGRA', 0, 1)
for i, col in enumerate(TILES):
    art = Image.alpha_composite(art, shadow(tile(i), 14, 0.35, 10))
art = Image.alpha_composite(art, shadow(dock, 10, 0.25, 6))
s = cairo.ImageSurface.create_for_data(bytearray(art.tobytes('raw', 'BGRA')), cairo.FORMAT_ARGB32, S, S)
c = cairo.Context(s)
for i, col in enumerate(TILES):
    glass(c, tile(i), hexc(col), top_light=0.45, rim=0.8)
glass(c, dock, (1, 1, 1, 0.42), top_light=0.35, rim=0.9)
s.flush()
art = Image.frombuffer('RGBA', (S, S), bytes(s.get_data()), 'raw', 'BGRA', 0, 1).copy()


def masked(size, round_):
    """The icon at one size: the art cut to a squircle (or a circle for launchers that ask for round icons)."""
    big = art.resize((size * 4, size * 4), Image.LANCZOS)
    m = cairo.ImageSurface(cairo.FORMAT_A8, *big.size)
    mc = cairo.Context(m)
    if round_:
        mc.arc(big.size[0] / 2, big.size[1] / 2, big.size[0] / 2, 0, 2 * math.pi)
    else:
        squircle(mc, big.size[0])
    mc.set_source_rgba(0, 0, 0, 1)
    mc.fill()
    m.flush()
    mask = Image.frombuffer('L', big.size, bytes(m.get_data()), 'raw', 'L', m.get_stride(), 1)
    big.putalpha(mask)
    return big.resize((size, size), Image.LANCZOS)


for d, px in [('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)]:
    os.makedirs(f'glasshome/res/mipmap-{d}', exist_ok=True)
    masked(px, False).save(f'glasshome/res/mipmap-{d}/ic_theme.png')
    masked(px, True).save(f'glasshome/res/mipmap-{d}/ic_theme_round.png')
masked(512, False).save('docs/icon-512.png')
masked(180, False).save('docs/apple-touch-icon.png')
masked(64, False).save('docs/favicon.png')
