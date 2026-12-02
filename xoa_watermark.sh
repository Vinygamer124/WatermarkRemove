#!/usr/bin/env bash
# Xoá watermark PixVerse.ai hàng loạt: input/ -> output/ (giữ nguyên tên file).
# Dùng: bash xoa_watermark.sh [--input input] [--output output] [--zip output/ket-qua.zip]
set -euo pipefail
cd "$(dirname "$0")"
command -v ffmpeg >/dev/null || { sudo apt-get update -qq && sudo apt-get install -y -qq ffmpeg; }
python3 -c "import cv2, numpy" 2>/dev/null || python3 -m pip install -q opencv-python-headless numpy
exec python3 xoa_watermark.py "$@"
