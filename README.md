# PixVerse Watermark Remover (Android, Kotlin + OpenGL ES 3.0)

Port cua `reference/xoa_watermark.sh` sang Android: giu nguyen quy trinh (mask → dilate → inpaint tam →
optical flow + kiem tra toi/lui + homography camera → di theo flow lay toi da 9 mau sach → median →
hieu chinh mau theo vien → hoa tron), chay tren GPU bang OpenGL ES 3.0.

* Chon thu muc (de quy) hoac nhieu video rieng le (SAF).
* Chi xu ly video **3:4** va **4:3** (mask theo TI LE nen chay duoc ca ban 360p); ti le khac bi bo qua.
* Chay nen bang foreground service + WakeLock, nut tat toi uu pin.
* Xuat ra thu muc tam `Android/data/com.pixverse.remover/files/temp` (khong phai cache).
* Xem tung video, bam nut doi qua lai ban goc / ban da xoa; xong bam **Xac nhan** moi ghi de file goc.
* Giu ten file, do phan giai, PTS/thoi luong, audio (copy nguyen ban), creation_time trong header MP4; xuat H.264 hoac HEVC.
* Chu ky co dinh: `app/keystore/pixverse-fixed.jks` (pass `pixverse123`, alias `pixverse`).

`tools/make_masks.py` bake `tools/masks_src/mask_34.mp4` / `mask_43.mp4` thanh asset.
Push len `main` → GitHub Actions build APK (artifact + release `latest`).
