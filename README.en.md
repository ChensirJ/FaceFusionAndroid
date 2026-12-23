# MorphoFace · FaceFusionAndroid

<p align="center">
  <a href="README.md">简体中文</a> | <strong>English</strong>
</p>

<p align="center">
  <img src="docs/icon.png" width="128" alt="MorphoFace Icon" />
</p>

> **100% Offline Android Photo / Video Face Swap & Old Photo Colorization Studio (Kotlin + Jetpack Compose + ONNX Runtime QNN)** with Qualcomm Snapdragon NPU / GPU / NNAPI / CPU acceleration and built-in offline NSFW Guard.
>
> 📦 [Download v1.0.3 APK (All Offline Models Bundled)](https://github.com/ChensirJ/FaceFusionAndroid/releases/tag/v1.0.3) · Companion macOS Native App: [FaceFusionMac](https://github.com/ChensirJ/FaceFusionMac)

---

## ✨ Features (v1.0.3)

- **🎛️ Streamlined Mobile UI + Full FaceFusion Controls & Scenario Presets**
  - Clean **Photo Swap / Video Swap** top tabs with a 3-step workflow: Reference Faces → Horizontal Preset Chips → Preview & Run.
  - **Separate Photo & Video Presets**: 7 built-in Photo presets + 8 built-in Video presets (including Fast Cuts & Head Turns, Old Photo/Video Colorizer, 512 Pixel Boost, Glasses Protection, Multi-Person, Low-Light, Fast 480p), plus **Save New, Overwrite, Delete, Reset, and JSON Import/Export**.
  - 4-tab BottomSheet (**Effects / Mask / Face / Export**): **Pixel Boost (`256×256` / `512×512`)**, swap blend, Reinhard color transfer, multi-source ArcFace blending, combinable Oval/Box masks with 4-side padding, glasses protection, `One / Many / Reference Match` face selection, video time-range trimming, bitrate/resolution cap, and Face Debugger overlay.
- **🎨 Built-in Old Photo & Video Colorizer (DeOldify FP16)**
  - Bundles FP16 `deoldify_artistic.onnx` (~122 MB), preserving 100% original high-resolution luminance (`Y`) while blending predicted chrominance.
  - Works **standalone without a reference face** or chained with Face Swap.
- **⚡ Hardware Acceleration & Performance Optimizations**
  - Auto-selects **Qualcomm QNN NPU (Hexagon FP16) / Adreno GPU / Android NNAPI / ARM64 XNNPACK** on Android 8.0+ (`arm64-v8a`).
  - **1 FPS video NSFW sampling**, **bulk row YUV420 encoder writes**, **zero-GC reusable YuNet & swap buffers**, **in-place compositing**, and instant scene-cut/head-turn landmark snapping with zero dropped frames.
- **🛡️ Offline NSFW Guard**
  - Built-in Marqo `nsfw_2.onnx` running 100% on-device with zero cloud uploads.

---

## 📋 Bundled Models

Place the 5 ONNX models in `app/src/main/assets/models/` before building a self-contained APK:

| Model File | Purpose | Approx. Size |
| :--- | :--- | :--- |
| `yunet_2023_mar.onnx` | Face & 5-point landmark detection | ~230 KB |
| `arcface_w600k_r50.onnx` | 512-dim ArcFace identity embedding | ~166 MB |
| `hyperswap_1a_256.onnx` | 256×256 high-fidelity face swapper | ~384 MB |
| `deoldify_artistic.onnx` | FP16 old photo / video colorizer | ~122 MB |
| `nsfw_2.onnx` | Marqo offline NSFW safety guard | ~21 MB |

---

## 🛠️ Build From Source

```bash
git clone https://github.com/ChensirJ/FaceFusionAndroid.git
cd FaceFusionAndroid
gradle assembleDebug   # or gradle assembleRelease
```

---

## ⚠️ Ethical Use & License

- Licensed under the [MIT License](LICENSE). Third-party model weights are not distributed in this repository.
- **Do not use this software for any illegal, non-consensual, deceptive, or harmful purpose.**
