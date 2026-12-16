# Watermark Remove (Android, Kotlin + OpenGL ES 3.0 + ONNX Runtime)

Formerly "PixVerse Remover". The original PixVerse pipeline is kept and extended.

## Mask sources (per video, tap a video in the list)
* **Template** – the built-in PixVerse watermark masks (3:4 and 4:3 only, resolution independent).
* **Custom mask** – any ratio:
  * **Draw / Eraser** brush (pinch to zoom, two fingers to move).
  * **MobileSAM**: tap + (include), tap − (exclude) or drag a box. **"Expand SAM mask"** grows the selection
    because SAM masks hug the object border. "Add selection" merges it into the mask.
  * "Apply to all similar videos" copies the mask to every video with the same aspect ratio.

## Inpainting engines (Settings card on the main screen)
* **Built-in (temporal)** – the original GPU pipeline (optical flow, multi-frame clone, colour match). No model needed.
* **ONNX model** – MI-GAN, LaMa or any imported `.onnx` inpainting model. The app crops a square region around the
  mask, runs the model (CPU, ONNX Runtime), and blends the result back through a feathered mask on the GPU.
  Detected automatically: input size (fixed square or 512), image/mask layout (NCHW/NHWC), float/uint8, which mask
  value means "hole" (calibrated once by running the model both ways on the first frame) and the output range.

## Models (Models button)
Downloaded into the app's private folder, or imported from a file:
* MobileSAM: `mobile_sam_encoder.onnx` + `mobile_sam_decoder.onnx` (standard SAM ONNX decoder inputs).
* MI-GAN: `migan.onnx`, LaMa: `lama.onnx`; anything else via "Import .onnx".
Default download URLs live in `ml/ModelStore.kt` (`CATALOG`) – edit them if a host moves.

## Languages
English (default) and Vietnamese (`values-vi`). Follows the system language; override from the menu on the main screen.

## Unchanged
Folder or multi-file picking, background foreground-service processing, battery-optimisation prompt, temp output folder,
H.264/HEVC export, audio copy, original duration / name / resolution, preview-and-compare then confirm to replace.
Fixed signing key: `app/keystore/pixverse-fixed.jks` (pass `pixverse123`, alias `pixverse`) – same applicationId
`com.pixverse.remover`, so the new build installs over the old one.

Push to `main` → GitHub Actions builds the APK (artifact + release `latest`).
