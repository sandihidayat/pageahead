#!/usr/bin/env python3
"""Generate PageAhead launcher icons (stacked pages + orange next arrow)."""
import os
from PIL import Image, ImageDraw

base = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "res")
sizes = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for dens, s in sizes.items():
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    u = s / 192.0
    d.rounded_rectangle([4*u, 4*u, 188*u, 188*u], radius=40*u, fill=(18, 20, 28, 255))
    for i, off in enumerate([26, 14, 2]):
        x0, y0 = (44-off)*u, (34+off)*u
        x1, y1 = (132-off)*u, (158+off)*u
        col = (58, 64, 84, 255) if i < 2 else (240, 242, 248, 255)
        d.rounded_rectangle([x0, y0, x1, y1], radius=10*u, fill=col)
    for j in range(3):
        y = (58 + j*30) * u
        d.rounded_rectangle([58*u, y, 118*u, y + 14*u], radius=6*u, fill=(196, 204, 222, 255))
    d.ellipse([112*u, 112*u, 172*u, 172*u], fill=(255, 122, 26, 255))
    d.polygon([(132*u, 128*u), (132*u, 156*u), (156*u, 142*u)], fill=(255, 255, 255, 255))
    os.makedirs(os.path.join(base, f"mipmap-{dens}"), exist_ok=True)
    img.save(os.path.join(base, f"mipmap-{dens}", "ic_launcher.png"))
print("icons done")
