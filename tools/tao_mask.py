#!/usr/bin/env python3
"""Tạo mask từ video "chỉ có watermark" (nền đen, chữ trắng) cùng tỉ lệ khung hình.

Dùng: python3 tools/tao_mask.py video_watermark.mp4 masks/mask_4x3.mp4
Tên file mask phải là mask_4x3.mp4 (ngang) hoặc mask_3x4.mp4 (dọc) để xoa_watermark.py tự nhận.
"""
import subprocess, sys
import cv2, numpy as np

src, dst = sys.argv[1], sys.argv[2]
THR, GROW, CLOSE = 60, 4, 5   # ngưỡng chữ trắng, nới nét chữ (px), nối các chữ lại (px)

cap = cv2.VideoCapture(src)
W, H = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)), int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
fps = cap.get(cv2.CAP_PROP_FPS) or 24.0
e = lambda r: cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2*r+1, 2*r+1))
ff = subprocess.Popen(["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "gray", "-s", f"{W}x{H}",
                       "-r", f"{fps}", "-i", "-", "-c:v", "libx264", "-crf", "10", "-pix_fmt", "yuv420p", dst],
                      stdin=subprocess.PIPE)
n = 0
while True:
    ok, f = cap.read()
    if not ok: break
    m = ((f.max(axis=2) > THR) * 255).astype(np.uint8)
    if m.any():
        m = cv2.dilate(m, e(GROW))
        m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, e(CLOSE))
    ff.stdin.write(m.tobytes()); n += 1
ff.stdin.close(); ff.wait()
print(f"Xong {n} frame, {W}x{H} @{fps:.2f}fps -> {dst}")
