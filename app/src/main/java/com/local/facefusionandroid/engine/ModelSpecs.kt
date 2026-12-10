package com.local.facefusionandroid.engine

enum class ComputeBackend(val label: String, val shortTag: String) {
    AUTO("智能硬件加速 (自动适配高通/联发科/通用)", "自动"),
    QNN_NPU("高通 NPU (Hexagon HTP · FP16)", "NPU"),
    QNN_GPU("高通 GPU (Adreno OpenCL)", "GPU"),
    NNAPI("安卓通用 NNAPI (天玑/麒麟/三星/通用)", "NNAPI"),
    CPU_XNNPACK("CPU 多线程 (ARM64 XNNPACK)", "CPU")
}

enum class SwapModel(
    val displayName: String,
    val onnxFile: String,
    val inputSize: Int,
    val mean: FloatArray,
    val std: FloatArray,
    val denormOutput: Boolean
) {
    HYPERSWAP_1A(
        displayName = "HyperSwap 1A 256",
        onnxFile = "hyperswap_1a_256.onnx",
        inputSize = 256,
        mean = floatArrayOf(0.5f, 0.5f, 0.5f),
        std = floatArrayOf(0.5f, 0.5f, 0.5f),
        denormOutput = true
    )
}

enum class FaceSelector(val label: String) {
    LARGEST("最大人脸"),
    ALL("全部人脸")
}

data class ProcessConfig(
    val backend: ComputeBackend = ComputeBackend.AUTO,
    val faceSelector: FaceSelector = FaceSelector.LARGEST,
    val protectVideoGlasses: Boolean = false
)
