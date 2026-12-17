from PIL import Image, ImageDraw, ImageFont
import sys
root = sys.argv[1]
BG=(5,10,5); FG=(51,255,102); DIM=(28,107,51)
bold = root + "/fonts/DejaVuSansMono-Bold.ttf"
def scan(d, w, h):
    for y in range(0, h, 4):
        d.line([(0, y), (w, y)], fill=(8, 16, 9))
def icon(w, h, path, side=False):
    im = Image.new("RGB", (w, h), BG); d = ImageDraw.Draw(im); scan(d, w, h)
    pad = max(4, w // 30)
    d.rectangle([pad, pad, w - pad - 1, h - pad - 1], outline=FG, width=max(2, w // 120))
    f1 = ImageFont.truetype(bold, int(h * 0.36))
    d.text((pad * 3, int(h * 0.12)), ">_", font=f1, fill=FG)
    f2 = ImageFont.truetype(bold, int(h * (0.13 if not side else 0.15)))
    d.text((pad * 3, int(h * 0.62)), "ROKU", font=f2, fill=FG)
    d.text((pad * 3, int(h * 0.62) + int(h * 0.15)), "TERMINAL", font=f2, fill=DIM if side else FG)
    im.save(root + "/images/" + path)
def splash(w, h, path):
    im = Image.new("RGB", (w, h), BG); d = ImageDraw.Draw(im); scan(d, w, h)
    f1 = ImageFont.truetype(bold, int(h * 0.09)); f2 = ImageFont.truetype(bold, int(h * 0.035))
    d.text((int(w * 0.1), int(h * 0.38)), ">_ ROKU TERMINAL", font=f1, fill=FG)
    d.text((int(w * 0.1), int(h * 0.52)), "starting...", font=f2, fill=DIM)
    im.save(root + "/images/" + path)
icon(290, 218, "icon_focus_hd.png"); icon(246, 140, "icon_side_hd.png", True)
icon(540, 405, "icon_focus_fhd.png"); icon(460, 262, "icon_side_fhd.png", True)
splash(1280, 720, "splash_hd.png"); splash(1920, 1080, "splash_fhd.png")
