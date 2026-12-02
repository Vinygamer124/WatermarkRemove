#!/usr/bin/env python3
"""Bake mask_34.mp4 / mask_43.mp4 -> app/src/main/assets/masks/*.bin.gz (+ .json).
Moi frame: nhi phan hoa (max kenh > 100, y het script goc), cat theo hop union cua moi frame.
App scale theo TI LE (nearest) nen chay duoc moi do phan giai (kể cả 360p).
Dung: python3 tools/make_masks.py   (can ffmpeg, numpy)"""
import subprocess, gzip, json, os, numpy as np
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "app", "src", "main", "assets", "masks")
for name, w, h in (("mask_34", 768, 1024), ("mask_43", 1024, 768)):
    p = subprocess.Popen(["ffmpeg", "-v", "error", "-i", os.path.join(HERE, "masks_src", name + ".mp4"),
                          "-f", "rawvideo", "-pix_fmt", "gray", "-"], stdout=subprocess.PIPE)
    fr = []
    while True:
        b = p.stdout.read(w * h)
        if len(b) < w * h: break
        fr.append((np.frombuffer(b, np.uint8).reshape(h, w) > 100))
    a = np.stack(fr)
    ys, xs = np.where(a.any(axis=0))
    x0, x1, y0, y1 = int(xs.min()), int(xs.max()), int(ys.min()), int(ys.max())
    crop = (a[:, y0:y1 + 1, x0:x1 + 1].astype(np.uint8) * 255)
    os.makedirs(OUT, exist_ok=True)
    with gzip.open(os.path.join(OUT, name + ".bin.gz"), "wb", 9) as f: f.write(crop.tobytes())
    meta = dict(maskW=w, maskH=h, frames=int(a.shape[0]), x0=x0, y0=y0, x1=x1, y1=y1,
                hasFrames=[bool(a[i].any()) for i in range(a.shape[0])].count(True))
    json.dump(meta, open(os.path.join(OUT, name + ".json"), "w"))
    print(name, meta, "bytes", os.path.getsize(os.path.join(OUT, name + ".bin.gz")))
