# 幻颜 · FaceFusionAndroid

<p align="center">
  <strong>简体中文</strong> | <a href="README.en.md">English</a>
</p>

<p align="center">
  <img src="docs/icon.png" width="128" alt="幻颜 MorphoFace 图标" />
</p>

> **纯本地离线 Android 照片 / 视频换脸 & 老照片上色工作台（Kotlin + Jetpack Compose + ONNX Runtime QNN）**，支持高通骁龙 NPU / GPU / NNAPI / CPU 硬件加速，零云端上传、内置本地离线 NSFW 安全拦截。
>
> 📦 [下载 v1.0.3 APK（内置全部离线模型，开箱即用）](https://github.com/ChensirJ/FaceFusionAndroid/releases/tag/v1.0.3) · 配套 macOS 原生版本：[FaceFusionMac](https://github.com/ChensirJ/FaceFusionMac)

---

## ✨ 核心特性（v1.0.3）

- **🎛️ 极简分步 UI + 完整 FaceFusion 参数与场景预设**
  - 顶部 **「图片换脸 / 视频换脸」** 独立切页，主界面精简为 **参考人脸 → 场景预设横滑胶囊 → 目标预览与开始** 三步流。
  - **图片 / 视频独立场景预设**：图片内置 7 套（默认均衡、自然特写精修、老照片上色、高清 512 增强、眼镜/刘海遮挡、多人合影、暗光人像），视频内置 8 套（默认均衡、转场/频繁转头、高清口播特写、眼镜/刘海防遮挡、多人同框、暗光/复杂光影、长视频极速 480p、老视频上色）。支持自定义**另存、覆盖、删除、重置**及 **JSON 导入/导出**。
  - 底部 4 Tab 高级参数抽屉（**效果 / 遮罩 / 人脸 / 导出**）：支持 **Pixel Boost（256 / 512 2× 像素增强）**、换脸融合强度、Reinhard 肤色光影匹配、多图参考人脸均值融合、椭圆/矩形遮罩与四边边距裁剪、眼镜保护、单人/全部/目标人物照锁定、视频时间段裁剪（Trim）、码率画质、分辨率上限与调试叠加。
- **🎨 内置老照片 / 老视频智能上色（DeOldify FP16）**
  - 内置 FP16 量化版 `deoldify_artistic.onnx`（122 MB），推理后保留原图 100% 高清亮度通道（`Y`）并融合预测色度。
  - 支持**无需参考人脸一键单独上色**，也可与换脸串联。
- **⚡ 硬件加速与深度性能优化**
  - 自动适配 **高通 QNN NPU (Hexagon FP16) / Adreno GPU / Android NNAPI / ARM64 XNNPACK**，兼容 Android 8.0+（API 26–35，`arm64-v8a`）。
  - 视频导出 **1 FPS NSFW 抽检** + **批量行缓冲 YUV420 写入** + **YuNet / 换脸引擎零 GC 复用缓冲** + **原地合成贴回**，转场/快速转头首帧即时吸附零闪烁。
- **🛡️ 本地离线 NSFW 安全防护**
  - 内置 Marqo `nsfw_2.onnx`，100% 端侧离线检测，绝不上传任何图片或视频到云端。

---

## 📋 内置模型说明

本仓库不包含大型第三方 ONNX 权重（已加入 `.gitignore`）。编译打包前将以下 **5 个 ONNX 模型** 放入 `app/src/main/assets/models/` 即可打成开箱即用 APK（或在 App 内点击导入）：

| 模型文件名 | 用途 | 约占体积 |
| :--- | :--- | :--- |
| `yunet_2023_mar.onnx` | 人脸检测与 5 点关键点定位 | ~230 KB |
| `arcface_w600k_r50.onnx` | 512 维人脸身份特征提取 | ~166 MB |
| `hyperswap_1a_256.onnx` | 256×256 高保真换脸模型 | ~384 MB |
| `deoldify_artistic.onnx` | FP16 老照片 / 老视频智能上色 | ~122 MB |
| `nsfw_2.onnx` | Marqo 本地离线 NSFW 安全检测 | ~21 MB |

---

## 🛠️ 编译与安装

```bash
git clone https://github.com/ChensirJ/FaceFusionAndroid.git
cd FaceFusionAndroid
gradle assembleDebug   # 或 gradle assembleRelease
```

---

## ⚠️ 合规声明与开源协议

- 本项目源码采用 [MIT License](LICENSE) 开源，不包含第三方模型权重。
- **请严格遵守法律法规，仅限本人自拍娱乐、技术学习与合法授权用途，严禁用于未经授权的肖像处理或违法用途。**

## ☕ 赞赏支持

<p align="center">
  <img src="docs/sponsor.jpg" width="240" alt="赞赏码" />
</p>
