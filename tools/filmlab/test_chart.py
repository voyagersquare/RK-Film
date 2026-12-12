#!/usr/bin/env python3
"""Sintetička testna slika (sivi klin, gradijenti, boje kože/neba/lišća) za provjeru filmova.

    python3 tools/filmlab/test_chart.py out/test_chart.png
"""
import sys

import numpy as np
from PIL import Image

W, H = 2400, 1800


def main(path):
    img = np.zeros((H, W, 3))
    x = np.linspace(0, 1, W)
    # gornja traka: glatki sivi gradijent
    img[0:300] = x[None, :, None]
    # sivi klin u 12 koraka
    steps = 12
    for i in range(steps):
        v = i / (steps - 1)
        img[300:600, i * W // steps:(i + 1) * W // steps] = v
    # gradijent boja (ton) x svjetlina
    hue = np.linspace(0, 1, W)
    val = np.linspace(1, 0.05, 500)[:, None]
    h6 = hue * 6
    r = np.clip(np.abs(h6 - 3) - 1, 0, 1)
    g = np.clip(2 - np.abs(h6 - 2), 0, 1)
    b = np.clip(2 - np.abs(h6 - 4), 0, 1)
    rainbow = np.stack([r, g, b], -1)[None, :, :] * val[:, :, None]
    img[600:1100] = rainbow
    # tipične "memorijske" boje
    patches = [(224, 172, 145), (198, 134, 105), (141, 85, 62), (110, 160, 220), (70, 110, 170),
               (90, 130, 50), (60, 90, 40), (200, 40, 40), (230, 200, 60), (240, 240, 235),
               (128, 128, 128), (25, 25, 28)]
    pw = W // len(patches)
    for i, c in enumerate(patches):
        img[1100:1450, i * pw:(i + 1) * pw] = np.array(c) / 255
    # donji dio: tamna pozadina s jakim svjetlima (za halaciju) i finim detaljima
    img[1450:] = 0.06
    yy, xx = np.mgrid[1450:H, 0:W]
    for cx in (300, 900, 1500, 2100):
        d = np.hypot(xx - cx, yy - 1625)
        img[1450:][d < 40] = 1.0
    stripes = ((xx // 3) % 2 == 0) & (xx > 1700) & (xx < 1900)
    img[1450:][stripes] = 0.8
    Image.fromarray((np.clip(img, 0, 1) * 255 + 0.5).astype(np.uint8)).save(path)
    print(path)


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "test_chart.png")
