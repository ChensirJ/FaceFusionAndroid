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

enum class SwapPixelBoost(val label: String, val factor: Int) {
    X256("256×256 (标准极速)", 1),
    X512("512×512 (2× 像素增强)", 2)
}

enum class FaceSelectorMode(val label: String) {
    ONE("单人 (按排序)"),
    MANY("全部人脸"),
    REFERENCE("指定目标人脸")
}

enum class FaceSelectorOrder(val label: String) {
    LARGE_SMALL("从大到小"),
    SMALL_LARGE("从小到大"),
    LEFT_RIGHT("从左到右"),
    RIGHT_LEFT("从右到左"),
    TOP_BOTTOM("从上到下"),
    BOTTOM_TOP("从下到上"),
    BEST_WORST("置信度高→低"),
    WORST_BEST("置信度低→高")
}

enum class FaceMaskType(val label: String) {
    OVAL("椭圆羽化"),
    BOX("矩形边距")
}

enum class FaceDebuggerItem(val label: String) {
    BOUNDING_BOX("人脸框"),
    LANDMARKS_5("5点关键点"),
    FACE_MASK("遮罩范围"),
    FACE_SCORE("置信度/序号")
}

enum class OutputResolutionLimit(val label: String, val maxLongEdge: Int?) {
    ORIGINAL("保持原分辨率", null),
    P1080("限制 1080p", 1920),
    P720("限制 720p", 1280),
    P480("480p 极速", 854)
}

enum class PhotoExportFormat(val label: String) {
    PNG("PNG (无损)"),
    JPEG("JPEG (高压缩)")
}

data class ProcessConfig(
    // Hardware backend
    val backend: ComputeBackend = ComputeBackend.AUTO,

    // 1. Face Swapper & Photo Colorizer
    val swapEnabled: Boolean = true,
    val swapPixelBoost: SwapPixelBoost = SwapPixelBoost.X256,
    val swapBlend: Float = 1.0f,                    // 0.05 .. 1.0
    val colorTransferEnabled: Boolean = false,
    val colorTransferStrength: Float = 0.65f,       // 0.10 .. 1.0
    val colorizerEnabled: Boolean = false,          // DeOldify / DDColor old photo colorization
    val colorizerBlend: Float = 1.0f,               // 0.10 .. 1.0

    // 2. Face Masker
    val maskTypes: Set<FaceMaskType> = setOf(FaceMaskType.OVAL),
    val maskBlur: Float = 0.28f,                    // 0.02 .. 0.80
    val maskScale: Float = 1.0f,                    // 0.75 .. 1.25
    val maskPaddingTop: Int = 0,                    // 0 .. 45 (%)
    val maskPaddingRight: Int = 0,                  // 0 .. 45 (%)
    val maskPaddingBottom: Int = 0,                 // 0 .. 45 (%)
    val maskPaddingLeft: Int = 0,                   // 0 .. 45 (%)
    val protectVideoGlasses: Boolean = false,

    // 3. Face Detector & Selector
    val faceSelectorMode: FaceSelectorMode = FaceSelectorMode.ONE,
    val faceSelectorOrder: FaceSelectorOrder = FaceSelectorOrder.LARGE_SMALL,
    val faceSelectorIndex: Int = 0,                 // 0 .. 7
    val referenceFaceDistance: Float = 0.60f,       // 0.15 .. 1.40
    val faceDetectorScore: Float = 0.45f,           // 0.15 .. 0.95
    val minFaceSizeRatio: Float = 0.0f,             // 0.0 .. 0.25
    val temporalSmoothing: Float = 0.35f,           // 0.0 .. 0.85

    // 4. Face Debugger
    val debuggerEnabled: Boolean = false,
    val debuggerItems: Set<FaceDebuggerItem> = setOf(
        FaceDebuggerItem.BOUNDING_BOX,
        FaceDebuggerItem.LANDMARKS_5,
        FaceDebuggerItem.FACE_SCORE
    ),

    // 5. Output & Video Trim
    val videoQuality: Int = 80,                     // 10 .. 100
    val outputResolutionLimit: OutputResolutionLimit = OutputResolutionLimit.P720,
    val keepAudio: Boolean = true,
    val trimEnabled: Boolean = false,
    val trimStartSec: Float = 0f,
    val trimEndSec: Float = 0f,                     // 0 = full duration
    val photoExportFormat: PhotoExportFormat = PhotoExportFormat.PNG,
    val photoExportQuality: Int = 94                // 50 .. 100
) {
    val hasCustomMaskPadding: Boolean
        get() = maskPaddingTop > 0 || maskPaddingRight > 0 || maskPaddingBottom > 0 || maskPaddingLeft > 0

    val usesSinglePrimaryFace: Boolean
        get() = faceSelectorMode == FaceSelectorMode.ONE &&
            faceSelectorOrder == FaceSelectorOrder.LARGE_SMALL &&
            faceSelectorIndex == 0
}
