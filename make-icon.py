# Draws the iPad Theme app icon (glasshome/res/mipmap-*/ic_theme*.png) and the demo page's icons (docs/).
# Run from the repo root: python3 make-icon.py   (needs: pip install cairocffi pillow)
import cairocffi as cairo, math
from PIL import Image, ImageFilter
S = 1024

def rrect(c, x, y, w, h, r):
    c.new_sub_path(); c.arc(x+w-r, y+r, r, -math.pi/2, 0); c.arc(x+w-r, y+h-r, r, 0, math.pi/2)
    c.arc(x+r, y+h-r, r, math.pi/2, math.pi); c.arc(x+r, y+r, r, math.pi, 1.5*math.pi); c.close_path()

def hexc(h, a=1.0):
    h = h.lstrip('#'); return tuple(int(h[i:i+2], 16)/255 for i in (0, 2, 4)) + (a,)

# 1) background: soft colour blobs (wallpaper style), blurred
bg = cairo.ImageSurface(cairo.FORMAT_ARGB32, S, S); c = cairo.Context(bg)
c.set_source_rgb(*hexc('#1b1440')[:3]); c.paint()
for (x, y, r, col) in [(250, 230, 520, '#5b3df5'), (820, 260, 470, '#d6358f'), (260, 860, 520, '#0a84ff'), (860, 880, 460, '#ff8a3d')]:
    g = cairo.RadialGradient(x, y, 0, x, y, r); g.add_color_stop_rgba(0, *hexc(col, 0.95)); g.add_color_stop_rgba(1, *hexc(col, 0))
    c.set_source(g); c.paint()
bg.write_to_png('bg.png')
im = Image.open('bg.png').filter(ImageFilter.GaussianBlur(40)); im.save('bg.png')

# 2) foreground: a glass screen with four app tiles and a dock
fg = cairo.ImageSurface(cairo.FORMAT_ARGB32, S, S); c = cairo.Context(fg)
img = cairo.ImageSurface.create_from_png('bg.png'); c.set_source_surface(img, 0, 0); c.paint()
sx, sy, sw, sh, sr = 186, 214, 652, 596, 96                     # the glass screen
c.save(); rrect(c, sx, sy+18, sw, sh, sr); c.set_source_rgba(0, 0, 0, 0.22); c.fill(); c.restore()   # soft shadow
rrect(c, sx, sy, sw, sh, sr)
g = cairo.LinearGradient(0, sy, 0, sy+sh); g.add_color_stop_rgba(0, 1, 1, 1, 0.34); g.add_color_stop_rgba(1, 1, 1, 1, 0.16)
c.set_source(g); c.fill_preserve()
c.set_line_width(7); c.set_source_rgba(1, 1, 1, 0.55); c.stroke()
tiles = ['#0a84ff', '#30d158', '#ff9f0a', '#ff375f']
ts, gap = 178, 52; tx0 = sx + (sw - 2*ts - gap)/2; ty0 = sy + 70
for i, col in enumerate(tiles):
    x = tx0 + (i % 2)*(ts+gap); y = ty0 + (i // 2)*(ts+gap)
    rrect(c, x, y, ts, ts, 46)
    tg = cairo.LinearGradient(0, y, 0, y+ts); tg.add_color_stop_rgba(0, *[min(1, v*1.12) for v in hexc(col)[:3]], 1); tg.add_color_stop_rgba(1, *hexc(col))
    c.set_source(tg); c.fill()
dw, dh = 420, 54; dx = sx + (sw-dw)/2; dy = sy + sh - 92        # dock
rrect(c, dx, dy, dw, dh, dh/2); c.set_source_rgba(1, 1, 1, 0.55); c.fill()
fg.write_to_png('full.png')

# 3) rounded-square app icon (legacy launchers show the PNG as is) + a round one
full = Image.open('full.png').convert('RGBA')
def masked(size, round_):
    big = full.resize((size*4, size*4), Image.LANCZOS)
    m = Image.new('L', big.size, 0); mc = cairo.ImageSurface(cairo.FORMAT_A8, *big.size); cc = cairo.Context(mc)
    if round_: cc.arc(big.size[0]/2, big.size[1]/2, big.size[0]/2, 0, 2*math.pi)
    else: rrect(cc, 0, 0, big.size[0], big.size[1], big.size[0]*0.2237)
    cc.set_source_rgba(0, 0, 0, 1); cc.fill(); mc.flush()
    m = Image.frombuffer('L', big.size, bytes(mc.get_data()), 'raw', 'L', mc.get_stride(), 1)
    big.putalpha(m); return big.resize((size, size), Image.LANCZOS)
import os
for d, px in [('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)]:
    os.makedirs(f'glasshome/res/mipmap-{d}', exist_ok=True)
    masked(px, False).save(f'glasshome/res/mipmap-{d}/ic_theme.png')
    masked(px, True).save(f'glasshome/res/mipmap-{d}/ic_theme_round.png')
masked(512, False).save('docs/icon-512.png'); masked(180, False).save('docs/apple-touch-icon.png'); masked(64, False).save('docs/favicon.png')
for f in ('bg.png', 'full.png'): os.remove(f)
