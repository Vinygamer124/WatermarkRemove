# PixVerseRemove

Xoá watermark PixVerse.ai hàng loạt, tự nhận video 4:3 (ngang) hoặc 3:4 (dọc), mọi độ phân giải.

## Cách dùng
1. Bỏ video (mp4/mov/m4v/mkv/webm/avi) vào `input/` — **không cần đổi tên**.
2. Vào tab **Actions**, chọn 1 trong 3 workflow rồi bấm **Run workflow**:

| Workflow | Làm gì |
|---|---|
| **1 - Xoá watermark** | `input/` → `output/` (cùng tên file, đuôi `.mp4`), commit `output/`, giữ `input/` |
| **2 - Xoá watermark → xuất ZIP** | Gói thành `output/ket-qua.zip` (commit vào repo) + Artifacts, giữ `input/` |
| **3 - … dọn sạch input/output** | Kết quả lên Artifacts (tải về là 1 file zip), rồi xoá `input/` và `output/` khỏi repo. Có video lỗi thì không xoá gì |

Chạy tay trên máy: `bash xoa_watermark.sh` (thêm `--zip output/ket-qua.zip` nếu muốn zip).

## Mask
`masks/mask_4x3.mp4` (ngang) và `masks/mask_3x4.mp4` (dọc) lưu theo toạ độ tương đối nên video 480p hay 1536p đều trúng chỗ.
Tỉ lệ khác 4:3/3:4 (lệch quá 6%) sẽ bị bỏ qua và báo lỗi. Tạo mask mới từ video chỉ có watermark (nền đen):
`python3 tools/tao_mask.py video_watermark.mp4 masks/mask_4x3.mp4`
