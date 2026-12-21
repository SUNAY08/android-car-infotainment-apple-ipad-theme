# Makes every size of the iPad Theme app icon from the master pictures in art/:
#   glasshome/res/mipmap-*/ic_theme.png (the app, round launchers too), docs/icon-512.png, favicon.png, apple-touch-icon.png (the demo).
# To change the icon, replace art/icon-master.png (1024 x 1024, transparent corners), then run
# from the repo root:  python3 make-icon.py   (needs: pip install pillow)
import os
from PIL import Image

master = Image.open('art/icon-master.png').convert('RGBA')
for d, px in [('mdpi', 48), ('hdpi', 72), ('xhdpi', 96), ('xxhdpi', 144), ('xxxhdpi', 192)]:
    os.makedirs(f'glasshome/res/mipmap-{d}', exist_ok=True)
    master.resize((px, px), Image.LANCZOS).save(f'glasshome/res/mipmap-{d}/ic_theme.png')
master.resize((512, 512), Image.LANCZOS).save('docs/icon-512.png')
master.resize((180, 180), Image.LANCZOS).save('docs/apple-touch-icon.png')
master.resize((64, 64), Image.LANCZOS).save('docs/favicon.png')
