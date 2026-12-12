#!/usr/bin/env python3
"""Builds the "mouth cover" patches used while Awaken talks (v1.6).

Several expressions (happy, surprised, sleepy, gaming...) already have an open or shaped mouth painted into
the base sprite. When the talking mouth was drawn on top of it, half-transparent and squashed, you could see
two mouths at once, with the talking one wriggling inside the painted one ("like a hand inside her mouth").

For every expression this script paints the base mouth away (inpainting the skin around it) and puts her
soft, closed neutral lip line back. While she talks the app draws this cover first, then the talking mouth,
so only one mouth is ever visible. Output: app/src/main/assets/art/awaken_<expr>_mouth.png and the patch
positions in sprites.json.

    python3 scripts/make_mouth_covers.py
"""
import json
import os

import cv2
import numpy as np
from PIL import Image

ART = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "art")
EXPRS = ["neutral", "happy", "sad", "surprised", "thinking", "sleepy", "angry", "gaming", "shy"]
X0, Y0, X1, Y1 = 492, 438, 622, 522          # patch rectangle in source pixels
IX0, IY0, IX1, IY1 = 508, 447, 610, 514      # where the painted mouths live


def rgba(name):
    return np.asarray(Image.open(os.path.join(ART, f"awaken_{name}.png")).convert("RGBA")).astype(np.float32)


def mouth_mask(region):
    """Pixels that belong to the painted mouth (darker / redder than the skin around them)."""
    rgb = region[..., :3]
    h, w = rgb.shape[:2]
    inner = np.zeros((h, w), bool)
    inner[IY0 - Y0:IY1 - Y0, IX0 - X0:IX1 - X0] = True
    ring = ~inner
    skin = np.median(rgb[ring], axis=0)
    dist = np.abs(rgb - skin).sum(axis=2)
    m = (dist > 34) & inner
    m = cv2.dilate(m.astype(np.uint8), np.ones((5, 5), np.uint8), iterations=2)
    return m, skin


def main():
    with open(os.path.join(ART, "sprites.json")) as f:
        meta = json.load(f)
    neutral = rgba("neutral")[Y0:Y1, X0:X1]
    nm, nskin = mouth_mask(neutral)
    # neutral lip line as an alpha layer (how much darker than skin each pixel is)
    ng = neutral[..., 1]
    lip_a = np.clip((nskin[1] - ng) / 90.0, 0, 1) * nm
    lip_a = cv2.GaussianBlur(lip_a, (0, 0), 0.6)

    h, w = Y1 - Y0, X1 - X0
    yy, xx = np.mgrid[0:h, 0:w]
    for e in EXPRS:
        base = rgba(e)[Y0:Y1, X0:X1]
        m, skin = mouth_mask(base)
        rgb8 = np.clip(base[..., :3], 0, 255).astype(np.uint8)
        filled = cv2.inpaint(rgb8, m, 9, cv2.INPAINT_TELEA).astype(np.float32)
        # soften the inpainted area so no seams remain
        blur = cv2.GaussianBlur(filled, (0, 0), 3.0)
        soft = cv2.GaussianBlur(m.astype(np.float32), (0, 0), 3.0)[..., None]
        filled = filled * (1 - soft) + blur * soft
        # closed lips: her neutral lip line, tinted to this face's skin
        lip_rgb = neutral[..., :3] - nskin + skin
        out = filled
        if e == "neutral":  # her closed lips while talking, faded out as the mouth opens (awaken_lips.png)
            lips = np.dstack([np.clip(lip_rgb, 0, 255), lip_a * 255]).astype(np.uint8)
            Image.fromarray(lips, "RGBA").save(os.path.join(ART, "awaken_lips.png"), optimize=True)
            meta["patches"]["lips"] = [X0, Y0]
        # alpha: solid over the mouth, feathered to 0 at the patch border so it blends into the face
        cover = np.maximum(m.astype(np.float32), (lip_a > 0.02).astype(np.float32))
        cover = cv2.dilate(cover, np.ones((9, 9), np.uint8), iterations=1)
        cover = cv2.GaussianBlur(cover, (0, 0), 4.0)
        edge = np.minimum.reduce([xx, yy, w - 1 - xx, h - 1 - yy]).astype(np.float32)
        cover = np.clip(cover * 1.6, 0, 1) * np.clip(edge / 6.0, 0, 1)
        img = np.dstack([np.clip(out, 0, 255), cover * 255 * (base[..., 3] / 255.0)]).astype(np.uint8)
        Image.fromarray(img, "RGBA").save(os.path.join(ART, f"awaken_{e}_mouth.png"), optimize=True)
        meta["patches"][f"{e}_mouth"] = [X0, Y0]
        print(e, "mouth pixels:", int(m.sum()))
        solid_talk(e, meta)
    with open(os.path.join(ART, "sprites.json"), "w") as f:
        json.dump(meta, f, indent=1)


def solid_talk(e, meta):
    """Some talk frames are hollow (they relied on the painted mouth underneath) or carry a stray lip stroke.
    Flatten each over its own face, fill the holes and keep one solid mouth shape: awaken_<expr>_talk2.png."""
    src = os.path.join(ART, f"awaken_{e}_talk.png")
    talk = np.asarray(Image.open(src).convert("RGBA")).astype(np.float32)
    tx, ty = meta["patches"][f"{e}_talk"]
    h, w = talk.shape[:2]
    base = rgba(e)[ty:ty + h, tx:tx + w]
    a = talk[..., 3:4] / 255.0
    flat = base[..., :3] * (1 - a) + talk[..., :3] * a
    m = (talk[..., 3] > 40).astype(np.uint8)
    m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, np.ones((7, 7), np.uint8))
    n, lab, stats, _ = cv2.connectedComponentsWithStats(m)
    if n > 1:  # drop stray strokes, keep the mouth pieces
        big = stats[1:, cv2.CC_STAT_AREA].max()
        m = np.isin(lab, [i for i in range(1, n) if stats[i, cv2.CC_STAT_AREA] >= 0.12 * big]).astype(np.uint8)
    pts = cv2.findNonZero(m)
    filled = np.zeros_like(m)
    cv2.fillPoly(filled, [cv2.convexHull(pts)], 1)  # one solid shape, holes and gaps closed
    filled = np.maximum(filled, m)
    alpha = cv2.GaussianBlur(filled.astype(np.float32), (0, 0), 0.8)
    out = np.dstack([np.clip(flat, 0, 255), np.clip(alpha, 0, 1) * 255]).astype(np.uint8)
    Image.fromarray(out, "RGBA").save(os.path.join(ART, f"awaken_{e}_talk2.png"), optimize=True)
    meta["patches"][f"{e}_talk2"] = [tx, ty]


if __name__ == "__main__":
    main()
