#!/usr/bin/env bash
# Xoá watermark PixVerse.ai: dùng mask.mp4 (cố định theo từng frame) + clone điểm ảnh sạch từ frame khác.
# Dùng: bash xoa_watermark.sh [input.mp4] [mask.mp4] [output/output.mp4]
set -euo pipefail
cd "$(dirname "$0")"
IN="${1:-input.mp4}"; MASK="${2:-mask.mp4}"; OUT="${3:-output/output.mp4}"
[ -f "$IN" ]   || { echo "Thiếu file $IN";   exit 1; }
[ -f "$MASK" ] || { echo "Thiếu file $MASK"; exit 1; }
command -v ffmpeg >/dev/null || { sudo apt-get update -qq && sudo apt-get install -y -qq ffmpeg; }
python3 -c "import cv2, numpy" 2>/dev/null || python3 -m pip install -q opencv-python-headless numpy
python3 - "$IN" "$MASK" "$OUT" <<'PY'
import sys, os, subprocess, time, warnings
import cv2, numpy as np
warnings.filterwarnings("ignore")

IN, MASK, OUT = sys.argv[1], sys.argv[2], sys.argv[3]

# ---------------- tham số ----------------
MASK_THR   = 100   # ngưỡng nhị phân hoá mask.mp4
DILATE     = 5     # nới thêm mask (px) để phủ viền mờ
SAMPLE_PAD = 2     # nới mask khi loại mẫu bẩn (px)
RING       = 8     # bề rộng viền để hiệu chỉnh màu (px)
MARGIN     = 70    # lề quanh vùng watermark để tính flow (px)
MAX_STEPS  = 100   # đi tối đa ... frame mỗi chiều
NSAMP      = 9     # số mẫu giữ lại mỗi điểm ảnh
MIN_SAMP   = 2     # ít hơn thì dùng inpaint Telea
FB_TOL     = 2.2   # sai số flow tới-lui (px)
CRF        = 17
t0 = time.time()
def log(*a): print(f"[{time.time()-t0:6.1f}s]", *a, flush=True)

def ell(r): return cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2*r+1, 2*r+1))
def dil(m, r): return cv2.dilate(m, ell(r)) if r > 0 else m.copy()

# ---------------- đọc video ----------------
cap = cv2.VideoCapture(IN)
W = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)); H = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
fps = cap.get(cv2.CAP_PROP_FPS) or 24.0
cap.release()

def mask_frames():
    c = cv2.VideoCapture(MASK)
    while True:
        ok, f = c.read()
        if not ok: break
        if f.shape[1] != W or f.shape[0] != H:
            f = cv2.resize(f, (W, H), interpolation=cv2.INTER_NEAREST)
        yield (f.max(axis=2) > MASK_THR).astype(np.uint8)
    c.release()

# vùng ROI = hợp của mọi mask + lề
x0, y0, x1, y1 = W, H, 0, 0
nmask = 0
for m in mask_frames():
    nmask += 1
    ys, xs = np.where(m)
    if len(xs):
        x0 = min(x0, xs.min()); x1 = max(x1, xs.max()); y0 = min(y0, ys.min()); y1 = max(y1, ys.max())
if x1 <= x0: sys.exit("mask.mp4 không có điểm trắng nào")
x0 = max(0, x0-MARGIN); y0 = max(0, y0-MARGIN); x1 = min(W, x1+MARGIN+1); y1 = min(H, y1+MARGIN+1)
h, w = y1-y0, x1-x0
log(f"video {W}x{H} @{fps:.2f}fps, mask {nmask} frame, ROI x{x0}-{x1} y{y0}-{y1}")

cap = cv2.VideoCapture(IN)
F = []
while True:
    ok, f = cap.read()
    if not ok: break
    F.append(f[y0:y1, x0:x1].copy())
cap.release()
N = len(F)
M = []
for i, m in enumerate(mask_frames()):
    if i >= N: break
    M.append(m[y0:y1, x0:x1].copy())
if len(M) < N:
    print(f"CẢNH BÁO: video {N} frame nhưng mask chỉ {len(M)} frame; frame thừa giữ nguyên.")
    M += [np.zeros((h, w), np.uint8)] * (N - len(M))
Mc  = [dil(m, DILATE) for m in M]                 # mask đã nới
Ms  = [dil(m, DILATE+SAMPLE_PAD) for m in Mc[:0]] # (placeholder)
Ms  = [dil(m, SAMPLE_PAD) for m in Mc]            # mask dùng để loại mẫu bẩn
has = [bool(m.any()) for m in Mc]
log(f"{N} frame, {sum(has)} frame có watermark")

# ---------------- bước 2: inpaint tạm + optical flow ----------------
P = [cv2.inpaint(F[i], Mc[i]*255, 5, cv2.INPAINT_TELEA) if has[i] else F[i] for i in range(N)]
G = [cv2.cvtColor(p, cv2.COLOR_BGR2GRAY) for p in P]
gx, gy = np.meshgrid(np.arange(w, dtype=np.float32), np.arange(h, dtype=np.float32))
dis = cv2.DISOpticalFlow_create(cv2.DISOPTICAL_FLOW_PRESET_MEDIUM)

def fb_ok(fa, fb):
    """điểm tin cậy của flow fa (a->b) dựa trên flow ngược fb (b->a)"""
    qx, qy = gx + fa[..., 0], gy + fa[..., 1]
    back = cv2.remap(fb, qx, qy, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
    err = np.hypot(fa[..., 0] + back[..., 0], fa[..., 1] + back[..., 1])
    inside = (qx >= 0) & (qx <= w-1) & (qy >= 0) & (qy <= h-1)
    return (err < FB_TOL) & inside

def homo_flow(Hm):
    pts = np.stack([gx.ravel(), gy.ravel()], 1).reshape(-1, 1, 2)
    q = cv2.perspectiveTransform(pts, Hm).reshape(h, w, 2)
    return (q - np.stack([gx, gy], -1)).astype(np.float32)

def fill_flow(flow, ok, U, Hf):
    """vùng bị che: lấy flow homography camera + phần dư nội suy từ ngoài mask"""
    res = flow - Hf
    wgt = (ok & (U == 0)).astype(np.float32)
    num = cv2.GaussianBlur(res * wgt[..., None], (0, 0), 14)
    den = cv2.GaussianBlur(wgt, (0, 0), 14)
    fill = np.where(den[..., None] > 1e-3, num / np.maximum(den[..., None], 1e-3), 0).astype(np.float32)
    return np.where(wgt[..., None] > 0, flow, Hf + fill).astype(np.float32)

Fw, Bw = [], []
for i in range(N-1):
    if not (has[i] or has[i+1] or any(has)):  # luôn tính để đi xuyên thời gian
        pass
    f = dis.calc(G[i], G[i+1], None); b = dis.calc(G[i+1], G[i], None)
    okf, okb = fb_ok(f, b), fb_ok(b, f)
    U = dil(Mc[i] | Mc[i+1], 3)
    good = okf & (U == 0)
    Hm = np.eye(3)
    sel = good[::3, ::3]
    if sel.sum() >= 60:
        ys_, xs_ = np.where(good); k = np.arange(0, len(xs_), max(1, len(xs_)//4000))
        src = np.stack([xs_[k], ys_[k]], 1).astype(np.float32)
        dst = src + f[ys_[k], xs_[k]]
        Hc, inl = cv2.findHomography(src, dst, cv2.RANSAC, 1.5)
        if Hc is not None and inl is not None and inl.sum() >= 40: Hm = Hc
    Hf, Hb = homo_flow(Hm), homo_flow(np.linalg.inv(Hm))
    Fw.append(fill_flow(f, okf, U, Hf)); Bw.append(fill_flow(b, okb, U, Hb))
    if i % 40 == 0: log(f"flow {i}/{N-1}")

# ---------------- bước 3-4: clone điểm ảnh sạch + hoà ----------------
OUTROI = [f.copy() for f in F]
todo = [t for t in range(N) if has[t]]
Mc_f = [m.astype(np.float32) for m in Ms]
for n_, t in enumerate(todo):
    T = dil(Mc[t], RING)
    ys, xs = np.where(T)
    bx0, bx1 = max(0, xs.min()-3), min(w, xs.max()+4)
    by0, by1 = max(0, ys.min()-3), min(h, ys.max()+4)
    bh, bw = by1-by0, bx1-bx0
    px0, py0 = gx[by0:by1, bx0:bx1].copy(), gy[by0:by1, bx0:bx1].copy()
    pos = {-1: [px0.copy(), py0.copy()], 1: [px0.copy(), py0.copy()]}
    alive = {-1: np.ones((bh, bw), bool), 1: np.ones((bh, bw), bool)}
    arr = np.full((NSAMP, bh, bw, 3), np.nan, np.float32)
    cnt = np.zeros((bh, bw), np.int32)
    tgt = T[by0:by1, bx0:bx1] > 0
    for k in range(1, MAX_STEPS+1):
        for d in (-1, 1):
            c, nx = t + d*(k-1), t + d*k
            if nx < 0 or nx >= N: continue
            flow = Bw[nx] if d == -1 else Fw[c]
            px, py = pos[d]
            fl = cv2.remap(flow, px, py, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
            px += fl[..., 0]; py += fl[..., 1]
            alive[d] &= (px >= 0) & (px <= w-1) & (py >= 0) & (py <= h-1)
            col = cv2.remap(F[nx], px, py, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE).astype(np.float32)
            mk = cv2.remap(Mc_f[nx], px, py, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
            valid = alive[d] & (mk < 0.02) & (cnt < NSAMP)
            yy, xx = np.where(valid)
            arr[cnt[yy, xx], yy, xx] = col[yy, xx]
            cnt[yy, xx] += 1
        if (cnt[tgt] >= NSAMP).all(): break
    clone = np.nan_to_num(np.nanmedian(arr, axis=0)).astype(np.float32)
    okc = cnt >= MIN_SAMP
    orig = F[t][by0:by1, bx0:bx1].astype(np.float32)
    fallback = P[t][by0:by1, bx0:bx1].astype(np.float32)
    # hiệu chỉnh màu theo chênh lệch ở viền mask
    ring = (tgt & (dil(Mc[t], 2)[by0:by1, bx0:bx1] == 0) & okc).astype(np.float32)
    if ring.sum() > 20:
        diff = orig - clone
        num = cv2.GaussianBlur(diff * ring[..., None], (0, 0), 6)
        den = cv2.GaussianBlur(ring, (0, 0), 6)
        glob = np.array([np.median(diff[..., c][ring > 0]) for c in range(3)], np.float32)
        off = np.where(den[..., None] > 1e-3, num / np.maximum(den[..., None], 1e-3), glob)
        off = np.clip(off, -30, 30)
        clone = np.where(okc[..., None], clone + off, clone)
    patch = np.where(okc[..., None], clone, fallback)
    a = cv2.GaussianBlur(dil(Mc[t], 2)[by0:by1, bx0:bx1].astype(np.float32), (5, 5), 0)[..., None]
    a = np.clip(a, 0, 1)
    out = orig * (1-a) + patch * a
    OUTROI[t][by0:by1, bx0:bx1] = np.clip(out, 0, 255).astype(np.uint8)
    if n_ % 20 == 0: log(f"clone {n_+1}/{len(todo)} (frame {t}, mẫu TB {cnt[tgt].mean():.1f}, thiếu mẫu {(~okc & tgt).sum()})")

# ---------------- bước 5: xuất video ----------------
os.makedirs(os.path.dirname(os.path.abspath(OUT)), exist_ok=True)
cmd = ["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", f"{W}x{H}", "-r", f"{fps}", "-i", "-",
       "-i", IN, "-map", "0:v", "-map", "1:a?", "-c:v", "libx264", "-crf", str(CRF), "-preset", "slow",
       "-pix_fmt", "yuv420p", "-c:a", "copy", "-shortest", "-movflags", "+faststart", OUT]
pr = subprocess.Popen(cmd, stdin=subprocess.PIPE)
cap = cv2.VideoCapture(IN)
i = 0
while True:
    ok, f = cap.read()
    if not ok: break
    if i < N and has[i]: f[y0:y1, x0:x1] = OUTROI[i]
    pr.stdin.write(f.tobytes()); i += 1
cap.release(); pr.stdin.close(); pr.wait()
if pr.returncode != 0: sys.exit("ffmpeg lỗi")
log(f"XONG -> {OUT}")
PY
echo "Đã xong: $OUT"
