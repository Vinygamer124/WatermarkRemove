#!/usr/bin/env python3
"""Xoá watermark PixVerse.ai hàng loạt.

- Đọc mọi video trong input/ (không cần đổi tên), ghi ra output/ với CÙNG TÊN (đuôi .mp4).
- Tự chọn mask theo tỉ lệ khung hình của từng video: masks/mask_4x3.mp4 (ngang) hoặc masks/mask_3x4.mp4 (dọc).
- Mask lưu theo toạ độ tương đối nên video độ phân giải thấp hơn/cao hơn vẫn trúng chỗ;
  các tham số px (nới mask, lề, viền...) cũng tự co giãn theo độ phân giải.
- Mask được tra theo THỜI GIAN (đúng cả khi video không phải 24 fps); video dài hơn mask thì mask lặp theo chu kỳ tự dò.
- Kỹ thuật: clone điểm ảnh sạch từ các frame khác (optical flow) + hoà màu, giống bản gốc.

Dùng: python3 xoa_watermark.py [--input input] [--output output] [--masks masks] [--zip output/ket-qua.zip]
"""
import argparse, math, os, subprocess, sys, time, warnings, zipfile
import cv2, numpy as np
warnings.filterwarnings("ignore")

HERE = os.path.dirname(os.path.abspath(__file__))
VIDEO_EXT = {".mp4", ".mov", ".m4v", ".mkv", ".webm", ".avi"}
MASK_FILES = {"4x3": ("mask_4x3.mp4", 4 / 3), "3x4": ("mask_3x4.mp4", 3 / 4)}
ASPECT_TOL = 0.06      # lệch tỉ lệ tối đa so với 4:3 / 3:4 (6%)
REF_SHORT = 768.0      # cạnh ngắn của độ phân giải chuẩn mà các tham số px bên dưới được chỉnh

# ---------------- tham số (ở độ phân giải chuẩn, cạnh ngắn 768) ----------------
MASK_THR   = 100   # ngưỡng nhị phân hoá mask
DILATE     = 5     # nới thêm mask (px) để phủ viền mờ
SAMPLE_PAD = 2     # nới mask khi loại mẫu bẩn (px)
RING       = 8     # bề rộng viền để hiệu chỉnh màu (px)
MARGIN     = 70    # lề quanh vùng watermark để tính flow (px)
MAX_STEPS  = 100   # đi tối đa ... frame mỗi chiều
NSAMP      = 9     # số mẫu giữ lại mỗi điểm ảnh
MIN_SAMP   = 2     # ít hơn thì dùng inpaint Telea
FB_TOL     = 2.2   # sai số flow tới-lui (px)
CRF        = 17

T0 = time.time()
def log(tag, *a): print(f"[{time.time()-T0:6.1f}s] {tag}", *a, flush=True)

def ell(r): return cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2*r+1, 2*r+1))
def dil(m, r): return cv2.dilate(m, ell(r)) if r > 0 else m.copy()


# ---------------- chọn mask theo tỉ lệ ----------------
def pick_mask(W, H, masks_dir):
    ar = W / H
    key = min(MASK_FILES, key=lambda k: abs(math.log(ar / MASK_FILES[k][1])))
    dev = abs(ar / MASK_FILES[key][1] - 1)
    if dev > ASPECT_TOL:
        raise ValueError(f"tỉ lệ {W}x{H} ({ar:.3f}) không phải 4:3 hay 3:4 -> bỏ qua")
    path = os.path.join(masks_dir, MASK_FILES[key][0])
    if not os.path.isfile(path):
        raise FileNotFoundError(f"thiếu {path}")
    return key, path


class MaskSet:
    """Đọc 1 file mask, giữ vùng chứa watermark của từng frame, co giãn theo độ phân giải video."""
    def __init__(self, path):
        cap = cv2.VideoCapture(path)
        self.fps = cap.get(cv2.CAP_PROP_FPS) or 24.0
        self.mw = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)); self.mh = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
        bbs = []
        while True:
            ok, f = cap.read()
            if not ok: break
            ys, xs = np.where(f.max(axis=2) > MASK_THR)
            bbs.append((xs.min(), ys.min(), xs.max()+1, ys.max()+1) if len(xs) else None)
        cap.release()
        if not bbs or all(b is None for b in bbs):
            raise ValueError(f"{path} không có điểm trắng nào")
        self.n = len(bbs); self.bb = bbs
        v = [b for b in bbs if b]
        self.gx0 = max(0, min(b[0] for b in v) - 2); self.gy0 = max(0, min(b[1] for b in v) - 2)
        self.gx1 = min(self.mw, max(b[2] for b in v) + 2); self.gy1 = min(self.mh, max(b[3] for b in v) + 2)
        self.crops = []
        cap = cv2.VideoCapture(path)
        while len(self.crops) < self.n:
            ok, f = cap.read()
            if not ok: break
            self.crops.append(f.max(axis=2)[self.gy0:self.gy1, self.gx0:self.gx1].copy())
        cap.release()
        self.period = self._detect_period()

    def _detect_period(self):
        """Dò chu kỳ lặp của hiệu ứng watermark để kéo dài mask cho video dài hơn mask."""
        n = len(self.crops)
        if n < 48: return None
        sig = np.stack([cv2.resize(c, (32, 16), interpolation=cv2.INTER_AREA).astype(np.float32).ravel() for c in self.crops])
        ps = list(range(12, n // 2 + 1))
        err = np.array([np.abs(sig[:-p] - sig[p:]).mean() for p in ps])
        best = err.min()
        if best > 0.35 * np.median(err): return None
        return next(p for p, e in zip(ps, err) if e <= best * 1.15 + 1e-6)

    def index_for(self, i, vfps):
        k = int(round(i / vfps * self.fps))
        if k < self.n: return k
        if not self.period: return None
        return k - self.period * math.ceil((k - self.n + 1) / self.period)

    def frame(self, k, geo, ox, oy, w, h):
        """mask frame k ở độ phân giải video, cắt theo ROI (ox,oy,w,h); 1 = có watermark"""
        tx0, ty0, tw, th, sx, sy = geo
        c = self.crops[k]
        if tw != c.shape[1] or th != c.shape[0]:
            c = cv2.resize(c, (tw, th), interpolation=cv2.INTER_AREA if sx < 1 else cv2.INTER_LINEAR)
        out = np.zeros((h, w), np.uint8)
        dx, dy = tx0 - ox, ty0 - oy                       # vị trí đặt crop trong ROI
        sx0, sy0 = max(0, -dx), max(0, -dy)               # phần crop bị cắt ở trái/trên
        ex0, ey0 = max(0, dx), max(0, dy)                 # toạ độ đích
        ex1, ey1 = min(w, dx + tw), min(h, dy + th)
        if ex1 > ex0 and ey1 > ey0:
            out[ey0:ey1, ex0:ex1] = c[sy0:sy0 + (ey1 - ey0), sx0:sx0 + (ex1 - ex0)] > MASK_THR
        return out


# ---------------- tiện ích video ----------------
def count_frames(path):
    cap = cv2.VideoCapture(path); n = 0
    while cap.grab(): n += 1
    cap.release(); return n

def audio_codec(path):
    r = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries", "stream=codec_name",
                        "-of", "csv=p=0", path], capture_output=True, text=True)
    return r.stdout.strip()


# ---------------- xử lý 1 video ----------------
def xu_ly(IN, OUT, ms, tag):
    cap = cv2.VideoCapture(IN)
    W = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)); H = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    fps = cap.get(cv2.CAP_PROP_FPS) or 24.0
    cap.release()
    N = count_frames(IN)
    if N < 2: raise ValueError("video quá ngắn")

    # co giãn tham số px theo độ phân giải
    S = min(W, H) / REF_SHORT
    sc = lambda v, lo=1: max(lo, int(round(v * S)))
    dilate, sample_pad, ring_w, margin = sc(DILATE), sc(SAMPLE_PAD), sc(RING), sc(MARGIN, 8)
    fb_tol, rans_thr = FB_TOL * S, 1.5 * S
    sg_fill, sg_ring = 14 * S, 6 * S
    blur_k = 2 * sc(2) + 1
    log(tag, f"{W}x{H} @{fps:.2f}fps, {N} frame, tỉ lệ tham số S={S:.2f}")

    # mask theo thời gian + hình học co giãn
    sx, sy = W / ms.mw, H / ms.mh
    ks = [ms.index_for(i, fps) for i in range(N)]
    if any(k is None for k in ks):
        print(f"CẢNH BÁO [{tag}]: video dài hơn mask và không dò được chu kỳ; frame thừa giữ nguyên.")
    used = [ms.bb[k] for k in ks if k is not None and ms.bb[k]]
    if not used: raise ValueError("mask không có watermark ở các frame của video này")
    ux0, uy0 = min(b[0] for b in used), min(b[1] for b in used)
    ux1, uy1 = max(b[2] for b in used), max(b[3] for b in used)
    x0 = max(0, int(math.floor(ux0 * sx)) - margin); y0 = max(0, int(math.floor(uy0 * sy)) - margin)
    x1 = min(W, int(math.ceil(ux1 * sx)) + margin); y1 = min(H, int(math.ceil(uy1 * sy)) + margin)
    h, w = y1 - y0, x1 - x0
    geo = (int(round(ms.gx0 * sx)), int(round(ms.gy0 * sy)),
           max(1, int(round((ms.gx1 - ms.gx0) * sx))), max(1, int(round((ms.gy1 - ms.gy0) * sy))), sx, sy)
    log(tag, f"ROI x{x0}-{x1} y{y0}-{y1}")

    cap = cv2.VideoCapture(IN)
    F = []
    while len(F) < N:
        ok, f = cap.read()
        if not ok: break
        F.append(f[y0:y1, x0:x1].copy())
    cap.release()
    N = len(F); ks = ks[:N]
    cache = {}
    M = []
    for k in ks:
        if k is None: M.append(np.zeros((h, w), np.uint8)); continue
        if k not in cache: cache[k] = ms.frame(k, geo, x0, y0, w, h)
        M.append(cache[k])
    Mc = [dil(m, dilate) for m in M]                  # mask đã nới
    Ms = [dil(m, sample_pad) for m in Mc]             # mask dùng để loại mẫu bẩn
    has = [bool(m.any()) for m in Mc]
    log(tag, f"{sum(has)}/{N} frame có watermark")

    # ---------------- bước 2: inpaint tạm + optical flow ----------------
    inp_r = sc(5, 2)
    P = [cv2.inpaint(F[i], Mc[i]*255, inp_r, cv2.INPAINT_TELEA) if has[i] else F[i] for i in range(N)]
    G = [cv2.cvtColor(p, cv2.COLOR_BGR2GRAY) for p in P]
    gx, gy = np.meshgrid(np.arange(w, dtype=np.float32), np.arange(h, dtype=np.float32))
    dis = cv2.DISOpticalFlow_create(cv2.DISOPTICAL_FLOW_PRESET_MEDIUM)

    def fb_ok(fa, fb):
        qx, qy = gx + fa[..., 0], gy + fa[..., 1]
        back = cv2.remap(fb, qx, qy, cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)
        err = np.hypot(fa[..., 0] + back[..., 0], fa[..., 1] + back[..., 1])
        inside = (qx >= 0) & (qx <= w-1) & (qy >= 0) & (qy <= h-1)
        return (err < fb_tol) & inside

    def homo_flow(Hm):
        pts = np.stack([gx.ravel(), gy.ravel()], 1).reshape(-1, 1, 2)
        q = cv2.perspectiveTransform(pts, Hm).reshape(h, w, 2)
        return (q - np.stack([gx, gy], -1)).astype(np.float32)

    def fill_flow(flow, ok, U, Hf):
        res = flow - Hf
        wgt = (ok & (U == 0)).astype(np.float32)
        num = cv2.GaussianBlur(res * wgt[..., None], (0, 0), sg_fill)
        den = cv2.GaussianBlur(wgt, (0, 0), sg_fill)
        fill = np.where(den[..., None] > 1e-3, num / np.maximum(den[..., None], 1e-3), 0).astype(np.float32)
        return np.where(wgt[..., None] > 0, flow, Hf + fill).astype(np.float32)

    Fw, Bw = [], []
    for i in range(N-1):
        f = dis.calc(G[i], G[i+1], None); b = dis.calc(G[i+1], G[i], None)
        okf, okb = fb_ok(f, b), fb_ok(b, f)
        U = dil(Mc[i] | Mc[i+1], sc(3))
        good = okf & (U == 0)
        Hm = np.eye(3)
        if good[::3, ::3].sum() >= 60:
            ys_, xs_ = np.where(good); k = np.arange(0, len(xs_), max(1, len(xs_)//4000))
            src = np.stack([xs_[k], ys_[k]], 1).astype(np.float32)
            dst = src + f[ys_[k], xs_[k]]
            Hc, inl = cv2.findHomography(src, dst, cv2.RANSAC, rans_thr)
            if Hc is not None and inl is not None and inl.sum() >= 40: Hm = Hc
        Hf, Hb = homo_flow(Hm), homo_flow(np.linalg.inv(Hm))
        Fw.append(fill_flow(f, okf, U, Hf)); Bw.append(fill_flow(b, okb, U, Hb))
        if i % 40 == 0: log(tag, f"flow {i}/{N-1}")

    # ---------------- bước 3-4: clone điểm ảnh sạch + hoà ----------------
    OUTROI = [f.copy() for f in F]
    todo = [t for t in range(N) if has[t]]
    Mc_f = [m.astype(np.float32) for m in Ms]
    for n_, t in enumerate(todo):
        T = dil(Mc[t], ring_w)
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
        ring = (tgt & (dil(Mc[t], sc(2))[by0:by1, bx0:bx1] == 0) & okc).astype(np.float32)
        if ring.sum() > max(8, 20 * S * S):
            diff = orig - clone
            num = cv2.GaussianBlur(diff * ring[..., None], (0, 0), sg_ring)
            den = cv2.GaussianBlur(ring, (0, 0), sg_ring)
            glob = np.array([np.median(diff[..., c][ring > 0]) for c in range(3)], np.float32)
            off = np.where(den[..., None] > 1e-3, num / np.maximum(den[..., None], 1e-3), glob)
            off = np.clip(off, -30, 30)
            clone = np.where(okc[..., None], clone + off, clone)
        patch = np.where(okc[..., None], clone, fallback)
        a = cv2.GaussianBlur(dil(Mc[t], sc(2))[by0:by1, bx0:bx1].astype(np.float32), (blur_k, blur_k), 0)[..., None]
        a = np.clip(a, 0, 1)
        out = orig * (1-a) + patch * a
        OUTROI[t][by0:by1, bx0:bx1] = np.clip(out, 0, 255).astype(np.uint8)
        if n_ % 20 == 0: log(tag, f"clone {n_+1}/{len(todo)} (frame {t}, mẫu TB {cnt[tgt].mean():.1f}, thiếu mẫu {(~okc & tgt).sum()})")

    # ---------------- bước 5: xuất video (ghi file tạm rồi đổi tên) ----------------
    os.makedirs(os.path.dirname(os.path.abspath(OUT)), exist_ok=True)
    tmp = OUT + ".dang-xu-ly.mp4"
    acodec = audio_codec(IN)
    a_args = [] if not acodec else (["-c:a", "copy"] if acodec in ("aac", "mp3") else ["-c:a", "aac", "-b:a", "192k"])
    cmd = ["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", f"{W}x{H}", "-r", f"{fps}", "-i", "-",
           "-i", IN, "-map", "0:v", "-map", "1:a?", "-c:v", "libx264", "-crf", str(CRF), "-preset", "slow",
           "-pix_fmt", "yuv420p", *a_args, "-t", f"{N / fps:.6f}", "-movflags", "+faststart", tmp]   # cắt theo video, không để âm thanh làm mất frame
    pr = subprocess.Popen(cmd, stdin=subprocess.PIPE)
    cap = cv2.VideoCapture(IN)
    i = 0
    while True:
        ok, f = cap.read()
        if not ok: break
        if i < N and has[i]: f[y0:y1, x0:x1] = OUTROI[i]
        pr.stdin.write(f.tobytes()); i += 1
    cap.release(); pr.stdin.close(); pr.wait()
    if pr.returncode != 0:
        if os.path.exists(tmp): os.remove(tmp)
        raise RuntimeError("ffmpeg lỗi")
    os.replace(tmp, OUT)
    log(tag, f"XONG -> {OUT}")


def main():
    ap = argparse.ArgumentParser(description="Xoá watermark PixVerse.ai hàng loạt")
    ap.add_argument("--input", default=os.path.join(HERE, "input"))
    ap.add_argument("--output", default=os.path.join(HERE, "output"))
    ap.add_argument("--masks", default=os.path.join(HERE, "masks"))
    ap.add_argument("--zip", default=None, help="gói các video vừa xử lý vào file zip này")
    a = ap.parse_args()

    files = sorted(f for f in os.listdir(a.input)
                   if os.path.splitext(f)[1].lower() in VIDEO_EXT and os.path.isfile(os.path.join(a.input, f)))
    if not files:
        sys.exit(f"Thư mục {a.input} không có video nào ({', '.join(sorted(VIDEO_EXT))})")
    os.makedirs(a.output, exist_ok=True)
    if a.zip and os.path.exists(a.zip): os.remove(a.zip)   # tránh nhầm với zip của lần chạy cũ
    print(f"Tìm thấy {len(files)} video trong {a.input}")

    mask_cache, taken, done, failed = {}, set(), [], []
    for idx, name in enumerate(files, 1):
        tag = f"({idx}/{len(files)}) {name}"
        stem, ext = os.path.splitext(name)
        out_name = stem + ".mp4"
        if out_name.lower() in taken: out_name = f"{stem}_{ext[1:].lower()}.mp4"   # trùng tên khác đuôi
        taken.add(out_name.lower())
        src, dst = os.path.join(a.input, name), os.path.join(a.output, out_name)
        try:
            cap = cv2.VideoCapture(src)
            W = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)); H = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT)); cap.release()
            if W <= 0 or H <= 0: raise ValueError("không đọc được video")
            key, mpath = pick_mask(W, H, a.masks)
            if key not in mask_cache: mask_cache[key] = MaskSet(mpath)
            ms = mask_cache[key]
            log(tag, f"dùng mask {key.replace('x', ':')} ({os.path.basename(mpath)}, chu kỳ {ms.period or 'không rõ'} frame)")
            xu_ly(src, dst, ms, tag)
            done.append(dst)
        except Exception as e:
            failed.append((name, str(e)))
            print(f"LỖI [{name}]: {e}", flush=True)

    if a.zip and done:
        os.makedirs(os.path.dirname(os.path.abspath(a.zip)), exist_ok=True)
        with zipfile.ZipFile(a.zip, "w", zipfile.ZIP_STORED) as z:
            for p in done: z.write(p, os.path.basename(p))
        log("zip", f"{len(done)} video -> {a.zip}")

    print(f"\nXong: {len(done)} thành công, {len(failed)} lỗi/bỏ qua")
    for n, e in failed: print(f"  ✗ {n}: {e}")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
