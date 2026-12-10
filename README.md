# 幻颜 · FaceFusionAndroid

<p align="center">
  <strong>简体中文</strong> | <a href="README.en.md">English</a>
</p>

<p align="center">
  <img src="docs/icon.png" width="128" alt="幻颜 MorphoFace 图标" />
</p>

> **纯本地离线 Android 照片 & 视频换脸工具（Kotlin + Jetpack Compose + ONNX Runtime QNN）**，支持高通骁龙 NPU / GPU / CPU 硬件加速，零云端上传、内置本地离线 NSFW 安全拦截。
>
> 📦 [下载最新版 APK（内置全部离线模型，开箱即用）](https://github.com/ChensirJ/FaceFusionAndroid/releases/latest) · 配套 macOS 原生版本：[FaceFusionMac](https://github.com/ChensirJ/FaceFusionMac)

---

## ✨ 核心特性

- **🖼️ 照片 & 🎬 视频全离线换脸**
  - 内置 **HyperSwap 1A 256** 高清换脸模型 + **YuNet** 人脸关键点检测 + **ArcFace W600K R50** 512 维身份特征提取
  - 视频模式内置时序关键点防抖稳定器（`VideoFaceStabilizer`）与硬件编解码导出（`VideoSwapExporter`）
  - 支持多脸选择策略（最大脸 / 全部人脸 / 最左 / 最右）与处理前后对比
- **⚡ 多后端硬件加速（自动适配机型）**
  - 集成 `onnxruntime-android-qnn:1.29.0`，右上角支持切换 **QNN NPU / GPU / CPU** 推理后端
  - 兼容 **Android 8.0+（API 26–35，`arm64-v8a`）** 主流安卓手机
- **🛡️ 内置本地离线 NSFW 安全防护**
  - 集成 Marqo `nsfw_2.onnx`（Apache-2.0），阈值针对单模型调优（高置信度 > 90% 才拦截），避免泳装/露肩/普通人像误杀，同时稳定拦截违规裸露内容
  - 全程 100% 端侧推理，**绝不上传任何照片或视频到服务器**
- **🔐 贴心权限引导**
  - 首次启动自动适配 Android 8~16 权限差异，弹窗说明隐私并一键拉起授权；若被系统拦截可一键直达系统设置页，返回 App 自动生效

---

## 📋 环境与模型准备

本开源仓库不包含大型第三方 ONNX 权重文件（已加入 `.gitignore`）。编译打包前，请准备好以下 **4 个 ONNX 模型**（来源：[FaceFusion](https://github.com/facefusion/facefusion) 模型资产）：

| 模型文件名 | 用途 | 约占体积 |
| :--- | :--- | :--- |
| `yunet_2023_mar.onnx` | 人脸检测与 5 点关键点定位 | ~230 KB |
| `arcface_w600k_r50.onnx` | 512 维人脸身份特征提取 | ~166 MB |
| `hyperswap_1a_256.onnx` | 256×256 高保真换脸模型 | ~384 MB |
| `nsfw_2.onnx` | Marqo 本地离线 NSFW 安全检测 | ~21 MB |

有两种使用模型的方式（任选其一）：
1. **打进安装包（开箱即用）**：将 4 个 `.onnx` 文件放入 `app/src/main/assets/models/` 后再执行打包；
2. **手机端导入（瘦身 APK）**：直接编译安装空壳 APK，打开 App 后点「从手机文件导入模型」，或用 `scripts/deploy_to_phone.sh` 通过 `adb` 推送到手机。

---

## 🛠️ 编译与安装

### 1. 克隆项目
```bash
git clone https://github.com/ChensirJ/FaceFusionAndroid.git
cd FaceFusionAndroid
```

### 2. 编译 APK（需要 JDK 17+ 与 Android SDK 35）
```bash
# 编译调试版（默认使用 debug 签名）
gradle assembleDebug

# 编译发布版（可通过环境变量指定自己的签名密钥，未指定时自动回退 debug 签名）
export MORPHOFACE_KEYSTORE="/path/to/your_release.jks"
export MORPHOFACE_KEY_ALIAS="your_alias"
export MORPHOFACE_STORE_PASSWORD="your_store_password"
export MORPHOFACE_KEY_PASSWORD="your_key_password"
gradle assembleRelease
```

### 3. 一键部署到真机（可选）
```bash
export FACEFUSION_MODELS_SRC="/path/to/facefusion/.assets/models"
bash scripts/deploy_to_phone.sh
```

---

## 📁 项目结构

```text
FaceFusionAndroid/
├── app/
│   ├── build.gradle.kts                               # Gradle 构建与 QNN ONNX Runtime 依赖
│   └── src/main/
│       ├── AndroidManifest.xml                        # 权限声明与 QNN/OpenCL 原生库配置
│       └── java/com/local/facefusionandroid/
│           ├── MainActivity.kt                        # Jetpack Compose 主界面与初始化权限引导
│           ├── StudioViewModel.kt                     # 照片/视频状态管理与异步调度
│           └── engine/
│               ├── QnnSwapEngine.kt                   # ONNX Runtime (QNN/CPU) 换脸 + NSFW 安全引擎
│               ├── YuNetDetector.kt                   # YuNet 人脸与关键点检测
│               ├── VideoFaceStabilizer.kt             # 视频帧关键点防抖平滑
│               ├── VideoSwapExporter.kt               # MediaCodec 视频逐帧换脸导出
│               ├── ModelSpecs.kt                      # 模型元数据与后端配置
│               └── MathUtils.kt                       # Umeyama 相似变换与图像对齐
└── scripts/
    └── deploy_to_phone.sh                             # ADB 真机安装与模型推送脚本
```

---

## ⚠️ 合规声明与开源协议

- 本项目源码采用 [MIT License](LICENSE) 开源；第三方预训练模型权重归原作者所有并受其各自协议约束，本仓库不直接分发权重文件。
- **请严格遵守法律法规！本项目仅限本人自拍娱乐、技术学习与合法授权的创意用途，严禁用于任何未经他人授权的肖像处理、恶搞、造谣、低俗或违法用途。**

---

## ☕ 请作者喝杯咖啡

如果这个免费开源的本地离线换脸 App 帮到了你，欢迎扫码赞赏支持持续更新和维护，感谢各位大佬！

<p align="center">
  <img src="docs/sponsor.jpg" width="260" alt="赞赏码" />
</p>
