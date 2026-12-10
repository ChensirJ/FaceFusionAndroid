# MorphoFace · FaceFusionAndroid

<p align="center">
  <a href="README.md">简体中文</a> | <strong>English</strong>
</p>

<p align="center">
  <img src="docs/icon.png" width="128" alt="MorphoFace App Icon" />
</p>

> **100% Offline Local Android Photo & Video Face Swap App (Kotlin + Jetpack Compose + ONNX Runtime QNN)** — with Qualcomm Snapdragon NPU / GPU / CPU hardware acceleration, zero cloud uploads, and built-in offline NSFW safety guard.
>
> 📦 [Download Latest Release APK (All-in-One with bundled offline models)](https://github.com/ChensirJ/FaceFusionAndroid/releases/latest) · Companion macOS Native App: [FaceFusionMac](https://github.com/ChensirJ/FaceFusionMac)

---

## ✨ Features

- **🖼️ Offline Photo & 🎬 Video Face Swap**
  - Powered by **HyperSwap 1A 256** face swapper + **YuNet** 5-point face landmark detector + **ArcFace W600K R50** 512-dim identity embeddings
  - Video mode includes temporal landmark stabilization (`VideoFaceStabilizer`) and hardware-accelerated export (`VideoSwapExporter`)
  - Multi-face selection (`Largest`, `All`, `Leftmost`, `Rightmost`) with before/after comparison toggle
- **⚡ Multi-Backend Hardware Acceleration**
  - Built on `onnxruntime-android-qnn:1.29.0` with hot-switchable **QNN NPU / GPU / CPU** backends in the top toolbar
  - Compatible with **Android 8.0+ (API 26–35, `arm64-v8a`)** devices
- **🛡️ Built-in Offline NSFW Guard**
  - Integrates Marqo `nsfw_2.onnx` (Apache-2.0) tuned for standalone high-confidence detection (> 90% probability) to minimize false positives on clothed portraits/swimwear while reliably blocking explicit nudity
  - 100% on-device inference — **never uploads your photos or videos to any server**
- **🔐 Guided Startup Permissions**
  - Automatically adapts to Android 8–16 media/storage permission models on first launch, with one-tap grant, direct shortcut to App Permission Settings if previously denied, and automatic state refresh on return

---

## 📋 Model Preparation (For Building From Source)

Large third-party ONNX model weights are excluded from git (`.gitignore`). If you download the prebuilt APK from [Releases](https://github.com/ChensirJ/FaceFusionAndroid/releases/latest), all 4 models are already bundled inside. To build from source, prepare these **4 ONNX models** (from [FaceFusion](https://github.com/facefusion/facefusion) assets):

| Model File | Purpose | Approx. Size |
| :--- | :--- | :--- |
| `yunet_2023_mar.onnx` | Face detection & 5-point landmarks | ~230 KB |
| `arcface_w600k_r50.onnx` | 512-dim ArcFace identity embedding | ~166 MB |
| `hyperswap_1a_256.onnx` | 256×256 high-fidelity face swapper | ~384 MB |
| `nsfw_2.onnx` | Marqo local offline NSFW safety classifier | ~21 MB |

You can provide the models in either of two ways:
1. **Bundle into APK (out-of-the-box)**: Place all 4 `.onnx` files in `app/src/main/assets/models/` before building;
2. **Import on device (slim APK)**: Build and install without bundled assets, then tap **Import Models** in the app or push via `scripts/deploy_to_phone.sh`.

---

## 🛠️ Build & Install

### 1. Clone the repository
```bash
git clone https://github.com/ChensirJ/FaceFusionAndroid.git
cd FaceFusionAndroid
```

### 2. Build APK (Requires JDK 17+ & Android SDK 35)
```bash
# Debug build
gradle assembleDebug

# Release build (falls back to debug signing automatically if keystore env vars are not set)
export MORPHOFACE_KEYSTORE="/path/to/your_release.jks"
export MORPHOFACE_KEY_ALIAS="your_alias"
export MORPHOFACE_STORE_PASSWORD="your_store_password"
export MORPHOFACE_KEY_PASSWORD="your_key_password"
gradle assembleRelease
```

### 3. Deploy to a connected device via ADB (Optional)
```bash
export FACEFUSION_MODELS_SRC="/path/to/facefusion/.assets/models"
bash scripts/deploy_to_phone.sh
```

---

## 📁 Project Structure

```text
FaceFusionAndroid/
├── app/
│   ├── build.gradle.kts                               # Gradle config & ONNX Runtime QNN dependency
│   └── src/main/
│       ├── AndroidManifest.xml                        # Media permissions & QNN/OpenCL native libs
│       └── java/com/local/facefusionandroid/
│           ├── MainActivity.kt                        # Jetpack Compose UI & startup permission flow
│           ├── StudioViewModel.kt                     # Photo/video state & async pipeline management
│           └── engine/
│               ├── QnnSwapEngine.kt                   # ONNX Runtime (QNN/CPU) swapper + NSFW Guard
│               ├── YuNetDetector.kt                   # YuNet face & 5-point landmark detector
│               ├── VideoFaceStabilizer.kt             # Temporal landmark smoothing for video
│               ├── VideoSwapExporter.kt               # MediaCodec frame-by-frame video exporter
│               ├── ModelSpecs.kt                      # Model metadata & backend options
│               └── MathUtils.kt                       # Umeyama similarity transform & warp templates
└── scripts/
    └── deploy_to_phone.sh                             # ADB install & model push helper script
```

---

## ⚠️ Ethical Use & License

- Source code is licensed under the [MIT License](LICENSE). Third-party pre-trained weights remain subject to their respective licenses and are not distributed in this repository.
- **Do not use this software for any illegal, non-consensual, deceptive, or harmful purpose.** Users are solely responsible for complying with applicable laws and obtaining consent before processing any person's likeness.
