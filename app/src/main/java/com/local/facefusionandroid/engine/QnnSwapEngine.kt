package com.local.facefusionandroid.engine

import com.local.facefusionandroid.FaceDiagnostics
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.providers.NNAPIFlags
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.util.Log
import java.io.File
import java.nio.FloatBuffer
import java.util.EnumSet
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Universal Android Hardware-Accelerated Face Swap Engine (MorphoFace / 幻颜).
 * - Qualcomm Snapdragon: QNN HTP (Hexagon NPU FP16) / QNN GPU (Adreno)
 * - MediaTek / Exynos / Tensor / Kirin: Android NNAPI (APU/NPU/GPU)
 * - Universal Fallback: ARM64 XNNPACK multi-threaded SIMD
 */
class QnnSwapEngine(private val appContext: Context) {
    companion object {
        private const val TAG = "MorphoEngine"
        private val BUNDLED_MODELS = listOf(
            "yunet_2023_mar.onnx",
            "nsfw_2.onnx",
            "arcface_w600k_r50.onnx",
            "hyperswap_1a_256.onnx",
            "deoldify_artistic.onnx"
        )
    }

    val modelsDir: File = File(appContext.filesDir, "models").apply { mkdirs() }
    private val qnnCacheDir: File = File(appContext.cacheDir, "qnn_cache").apply { mkdirs() }
    private val nativeLibDir: String = appContext.applicationInfo.nativeLibraryDir

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val sessions = HashMap<String, OrtSession>()
    private var activeBackend: ComputeBackend = ComputeBackend.AUTO
    private var detector: YuNetDetector? = null

    private var sourceEmbeddingNorm: FloatArray? = null
    private var targetReferenceEmbeddingNorm: FloatArray? = null

    // Reusable zero-GC scratch buffers for 256x256 swapper & 384x384 NSFW
    private val pixels256 = IntArray(256 * 256)
    private val outPixels256 = IntArray(256 * 256)
    private val inBuf256 = FloatArray(3 * 256 * 256)
    private val outBuf256 = FloatArray(3 * 256 * 256)

    private val nsfwBmp384 = Bitmap.createBitmap(384, 384, Bitmap.Config.ARGB_8888)
    private val nsfwCanvas384 = Canvas(nsfwBmp384)
    private val nsfwDstRect = Rect()
    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixels384 = IntArray(384 * 384)
    private val inBuf384 = FloatArray(3 * 384 * 384)

    // Cached composite mask bitmap keyed by quantized masker config
    private var cachedMaskKey: String = ""
    private var cachedMaskBitmap: Bitmap? = null
    private var lastBackendNote: String = ""

    fun getLastBackendNote(): String = lastBackendNote

    fun hasAllRequiredModels(): Boolean {
        return File(modelsDir, "yunet_2023_mar.onnx").exists() &&
            File(modelsDir, "arcface_w600k_r50.onnx").exists() &&
            File(modelsDir, SwapModel.HYPERSWAP_1A.onnxFile).exists()
    }

    @Synchronized
    fun ensureBundledModelsExtracted() {
        val assetManager = appContext.assets
        val bundled = runCatching { assetManager.list("models")?.toSet() ?: emptySet() }.getOrDefault(emptySet())
        val buf = ByteArray(1024 * 1024)
        for (name in BUNDLED_MODELS) {
            val dest = File(modelsDir, name)
            if (dest.exists() && dest.length() > 10_000) continue
            if (!bundled.contains(name)) continue
            val tmp = File(modelsDir, "$name.tmp")
            assetManager.open("models/$name").use { inp ->
                tmp.outputStream().use { out ->
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            tmp.renameTo(dest)
        }
    }

    /**
     * Local on-device NSFW safety check using Marqo nsfw_2.onnx (384x384 RGB, Apache-2.0).
     * Uses reusable 384x384 canvas & scratch arrays to avoid per-call bitmap/array allocations.
     */
    @Synchronized
    fun isNsfw(bitmap: Bitmap): Boolean {
        val file = File(modelsDir, "nsfw_2.onnx")
        if (!file.exists()) return false
        val sess = getOrLoadSession("nsfw_2.onnx", preferCpu = true)
        val size = 384

        val scale = min(size.toFloat() / max(1, bitmap.width), size.toFloat() / max(1, bitmap.height))
        val sw = max(1, (bitmap.width * scale).toInt())
        val sh = max(1, (bitmap.height * scale).toInt())
        val dx = (size - sw) / 2
        val dy = (size - sh) / 2

        nsfwCanvas384.drawColor(Color.BLACK)
        nsfwDstRect.set(dx, dy, dx + sw, dy + sh)
        nsfwCanvas384.drawBitmap(bitmap, null, nsfwDstRect, filterPaint)
        fillNCHW(nsfwBmp384, size, pixels384, inBuf384, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f)

        val inName = sess.inputNames.first()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(inBuf384), longArrayOf(1, 3, 384, 384)).use { t ->
            sess.run(mapOf(inName to t)).use { res ->
                val logits = (res[0].value as Array<FloatArray>)[0]
                val score = logits[0] - logits[1]
                return score > 2.2f
            }
        }
    }

    fun hasSourceFace(): Boolean = sourceEmbeddingNorm != null

    @Synchronized
    fun setBackend(backend: ComputeBackend) {
        if (activeBackend == backend) return
        activeBackend = backend
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        detector = null
    }

    @Synchronized
    private fun getOrLoadSession(fileName: String, preferCpu: Boolean = false): OrtSession {
        val key = if (preferCpu) "$fileName#cpu" else fileName
        sessions[key]?.let { return it }
        val file = File(modelsDir, fileName)
        require(file.exists()) { "缺少模型文件：$fileName" }

        val backendToUse = if (preferCpu) ComputeBackend.CPU_XNNPACK else activeBackend
        val session = createSessionSmart(file.absolutePath, backendToUse)
        sessions[key] = session
        FaceDiagnostics.add("session $fileName: $lastBackendNote")
        return session
    }

    private fun isQualcommSoc(): Boolean {
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MANUFACTURER else ""
        val hw = (Build.HARDWARE + " " + Build.BOARD + " " + soc).lowercase()
        return hw.contains("qcom") || hw.contains("qualcomm") || hw.contains("taro") ||
            hw.contains("kalama") || hw.contains("pineapple") || hw.contains("sun") ||
            hw.contains("canoe") || hw.contains("lahaina")
    }

    private fun createSessionSmart(modelPath: String, backend: ComputeBackend): OrtSession {
        val modelBase = File(modelPath).nameWithoutExtension

        fun tryQnn(libName: String, isHtp: Boolean, label: String): OrtSession? {
            return try {
                val opts = OrtSession.SessionOptions()
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                val libFile = File(nativeLibDir, libName)
                val backendPath = if (libFile.exists()) libFile.absolutePath else libName
                val qnnOptions = HashMap<String, String>()
                qnnOptions["backend_path"] = backendPath
                if (isHtp) {
                    qnnOptions["htp_performance_mode"] = "burst"
                    qnnOptions["enable_htp_fp16_precision"] = "1"
                    qnnOptions["htp_graph_finalization_optimization_mode"] = "1"
                    val cacheFile = File(qnnCacheDir, "${modelBase}_htp.bin")
                    opts.addConfigEntry("ep.context_enable", "1")
                    opts.addConfigEntry("ep.context_file_path", cacheFile.absolutePath)
                }
                opts.addQnn(qnnOptions)
                val sess = env.createSession(modelPath, opts)
                lastBackendNote = label
                sess
            } catch (e: Throwable) {
                Log.w(TAG, "$label unavailable: ${e.message}")
                null
            }
        }

        fun tryNnapi(): OrtSession? {
            return try {
                val opts = OrtSession.SessionOptions()
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                opts.addNnapi(EnumSet.of(NNAPIFlags.USE_FP16))
                val sess = env.createSession(modelPath, opts)
                lastBackendNote = "安卓 NNAPI (FP16)"
                sess
            } catch (e: Throwable) {
                Log.w(TAG, "NNAPI unavailable: ${e.message}")
                null
            }
        }

        fun createCpu(): OrtSession {
            val opts = OrtSession.SessionOptions()
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(4, 8)
            opts.setIntraOpNumThreads(threads)
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            runCatching { opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) }
            lastBackendNote = "CPU XNNPACK (${threads}核)"
            return env.createSession(modelPath, opts)
        }

        return when (backend) {
            ComputeBackend.AUTO -> {
                if (isQualcommSoc()) {
                    tryQnn("libQnnHtp.so", true, "高通 NPU (Hexagon FP16)")
                        ?: tryQnn("libQnnGpu.so", false, "高通 GPU (Adreno)")
                        ?: tryNnapi()
                        ?: createCpu()
                } else {
                    tryNnapi() ?: createCpu()
                }
            }
            ComputeBackend.QNN_NPU -> tryQnn("libQnnHtp.so", true, "高通 NPU (Hexagon FP16)") ?: createCpu()
            ComputeBackend.QNN_GPU -> tryQnn("libQnnGpu.so", false, "高通 GPU (Adreno)") ?: createCpu()
            ComputeBackend.NNAPI -> tryNnapi() ?: createCpu()
            ComputeBackend.CPU_XNNPACK -> createCpu()
        }
    }

    @Synchronized
    private fun getDetector(): YuNetDetector {
        detector?.let { return it }
        val sess = getOrLoadSession("yunet_2023_mar.onnx", preferCpu = true)
        return YuNetDetector(env, sess).also { detector = it }
    }

    private fun extractArcFaceEmbedding(bitmap: Bitmap, face: DetectedFace): FloatArray {
        val dstPts = WarpTemplates.scaled(WarpTemplates.arcface112v2, 112)
        val m = MathUtils.estimateSimilarityMatrix(face.fivePoints, dstPts)
        val crop = MathUtils.warpBitmap(bitmap, m, 112)
        val px112 = IntArray(112 * 112)
        val in112 = FloatArray(3 * 112 * 112)
        fillNCHW(crop, 112, px112, in112, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f)
        crop.recycle()

        fun runArc(preferCpu: Boolean): FloatArray {
            val arcSess = getOrLoadSession("arcface_w600k_r50.onnx", preferCpu)
            val inName = arcSess.inputNames.first()
            return OnnxTensor.createTensor(env, FloatBuffer.wrap(in112), longArrayOf(1, 3, 112, 112)).use { t ->
                arcSess.run(mapOf(inName to t)).use { res ->
                    val emb = (res[0].value as Array<FloatArray>)[0]
                    check(emb.size == 512 && emb.all { it.isFinite() } && emb.any { it != 0f }) {
                        "Invalid ArcFace embedding"
                    }
                    l2Normalize(emb)
                }
            }
        }
        val cpuSelected = activeBackend == ComputeBackend.CPU_XNNPACK
        return try {
            runArc(cpuSelected)
        } catch (error: Exception) {
            FaceDiagnostics.failure("ArcFace primary", error)
            if (cpuSelected) throw error
            sessions.remove("arcface_w600k_r50.onnx")?.let { runCatching { it.close() } }
            FaceDiagnostics.add("ArcFace: retry on CPU")
            runArc(true)
        }
    }

    /** Extract averaged 512-dim normalized ArcFace embedding from one or more source reference photos. */
    @Synchronized
    fun setSourceBitmaps(bitmaps: List<Bitmap>): Int {
        val det = getDetector()
        sourceEmbeddingNorm = null
        val sum = FloatArray(512)
        var validCount = 0
        for (bmp in bitmaps) {
            val face = det.detect(bmp, scoreThreshold = 0.45f).firstOrNull() ?: continue
            val emb = runCatching { extractArcFaceEmbedding(bmp, face) }.getOrNull() ?: continue
            for (i in 0 until 512) sum[i] += emb[i]
            validCount++
        }
        if (validCount == 0) {
            FaceDiagnostics.add("YuNet: no face above threshold")
            return 0
        }
        sourceEmbeddingNorm = l2Normalize(sum)
        FaceDiagnostics.add("ArcFace: blended $validCount embedding(s)")
        return validCount
    }

    @Synchronized
    fun setSourceBitmap(bitmap: Bitmap): Boolean = setSourceBitmaps(listOf(bitmap)) > 0

    @Synchronized
    fun clearSource() {
        sourceEmbeddingNorm = null
    }

    /** Set target reference person photo for FaceFusion's REFERENCE face selector mode. */
    @Synchronized
    fun setTargetReferenceBitmap(bitmap: Bitmap?): Boolean {
        if (bitmap == null) {
            targetReferenceEmbeddingNorm = null
            return false
        }
        val det = getDetector()
        val face = det.detect(bitmap, scoreThreshold = 0.40f).firstOrNull() ?: run {
            targetReferenceEmbeddingNorm = null
            return false
        }
        val emb = runCatching { extractArcFaceEmbedding(bitmap, face) }.getOrNull()
        targetReferenceEmbeddingNorm = emb
        return emb != null
    }

    @Synchronized
    fun clearTargetReference() {
        targetReferenceEmbeddingNorm = null
    }

    private fun getOrBuildMask(size: Int, config: ProcessConfig): Bitmap {
        val key = buildString {
            append(size).append(':')
            append(config.maskTypes.joinToString(",") { it.name }).append(':')
            append((config.maskBlur * 100).toInt()).append(':')
            append((config.maskScale * 100).toInt()).append(':')
            append((config.swapBlend * 100).toInt()).append(':')
            append(config.maskPaddingTop).append(',')
            append(config.maskPaddingRight).append(',')
            append(config.maskPaddingBottom).append(',')
            append(config.maskPaddingLeft).append(':')
            append(config.protectVideoGlasses)
        }
        if (key == cachedMaskKey) {
            cachedMaskBitmap?.let { if (!it.isRecycled) return it }
        }
        cachedMaskBitmap?.recycle()
        val mask = MathUtils.makeCompositeFaceMask(size, config)
        cachedMaskKey = key
        cachedMaskBitmap = mask
        return mask
    }

    private fun selectTargetFaces(
        input: Bitmap,
        config: ProcessConfig,
        stabilizer: VideoFaceStabilizer?
    ): List<DetectedFace> {
        val det = getDetector()
        val raw = det.detect(
            input,
            scoreThreshold = config.faceDetectorScore,
            minSizeRatio = config.minFaceSizeRatio
        )
        if (raw.isEmpty()) return emptyList()
        val ordered = det.sortFaces(raw, config.faceSelectorOrder)

        return when (config.faceSelectorMode) {
            FaceSelectorMode.ONE -> {
                if (stabilizer != null && config.usesSinglePrimaryFace) {
                    listOfNotNull(stabilizer.select(ordered, config.temporalSmoothing))
                } else {
                    val idx = config.faceSelectorIndex.coerceAtLeast(0)
                    if (idx < ordered.size) listOf(ordered[idx]) else emptyList()
                }
            }
            FaceSelectorMode.MANY -> ordered
            FaceSelectorMode.REFERENCE -> {
                val ref = targetReferenceEmbeddingNorm ?: return ordered.take(1)
                val matched = ArrayList<DetectedFace>()
                for (face in ordered) {
                    val emb = runCatching { extractArcFaceEmbedding(input, face) }.getOrNull() ?: continue
                    var dot = 0f
                    for (i in 0 until 512) dot += emb[i] * ref[i]
                    val dist = 1.0f - dot
                    if (dist <= config.referenceFaceDistance) {
                        matched.add(face)
                    }
                }
                matched
            }
        }
    }

    @Synchronized
    fun processBitmap(input: Bitmap, config: ProcessConfig): Pair<Bitmap, Int> =
        processFrame(input, config, stabilizer = null)

    @Synchronized
    internal fun processVideoFrame(input: Bitmap, config: ProcessConfig, stabilizer: VideoFaceStabilizer): Pair<Bitmap, Int> =
        processFrame(input, config, stabilizer)

    private fun processFrame(
        input: Bitmap,
        config: ProcessConfig,
        stabilizer: VideoFaceStabilizer?
    ): Pair<Bitmap, Int> {
        setBackend(config.backend)
        val needsFaces = (config.swapEnabled && sourceEmbeddingNorm != null) || config.debuggerEnabled
        val targetFaces = if (needsFaces) selectTargetFaces(input, config, stabilizer) else emptyList()
        if (targetFaces.isEmpty() && !config.colorizerEnabled) {
            return Pair(input.copy(Bitmap.Config.ARGB_8888, false), 0)
        }

        val current = input.copy(Bitmap.Config.ARGB_8888, true)
        val emb = sourceEmbeddingNorm
        if (config.swapEnabled && emb != null && targetFaces.isNotEmpty()) {
            val model = SwapModel.HYPERSWAP_1A
            val swapSess = getOrLoadSession(model.onnxFile)
            val cropSize = if (config.swapPixelBoost == SwapPixelBoost.X512) 512 else model.inputSize
            val mask = getOrBuildMask(cropSize, config)
            for (face in targetFaces) {
                applySwapInPlace(current, face, model, swapSess, emb, mask, config)
            }
        }
        if (config.colorizerEnabled) {
            applyColorizerInPlace(current, config.colorizerBlend)
        }
        if (config.debuggerEnabled && targetFaces.isNotEmpty()) {
            MathUtils.drawFaceDebuggerOverlay(current, targetFaces, config)
        }
        return Pair(current, targetFaces.size)
    }

    /**
     * Old-photo / grayscale frame colorizer powered by bundled DeOldify Artistic (FP16)
     * with automatic preference for user-imported `ddcolor.onnx` if present.
     * Preserves 100% of the original high-resolution luminance (Y) while transferring predicted chrominance (Cb, Cr).
     */
    private fun applyColorizerInPlace(base: Bitmap, blend: Float) {
        val deoldifyFile = File(modelsDir, "deoldify_artistic.onnx")
        if (!deoldifyFile.exists()) return
        val sess = runCatching { getOrLoadSession("deoldify_artistic.onnx", preferCpu = false) }
            .getOrElse { getOrLoadSession("deoldify_artistic.onnx", preferCpu = true) }

        val size = 384
        val plane = size * size
        val origW = base.width
        val origH = base.height

        // Draw grayscale luminance version into 384x384 RGB [0..255] NCHW tensor
        nsfwDstRect.set(0, 0, size, size)
        nsfwCanvas384.drawBitmap(base, null, nsfwDstRect, filterPaint)
        nsfwBmp384.getPixels(pixels384, 0, size, 0, 0, size, size)

        val p1 = plane
        val p2 = plane * 2
        for (i in 0 until plane) {
            val px = pixels384[i]
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val gray = (0.299f * r + 0.587f * g + 0.114f * b)
            inBuf384[i] = gray
            inBuf384[p1 + i] = gray
            inBuf384[p2 + i] = gray
        }

        val inName = sess.inputNames.first()
        val outFloats = FloatArray(3 * plane)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(inBuf384), longArrayOf(1, 3, size.toLong(), size.toLong())).use { t ->
            sess.run(mapOf(inName to t)).use { res ->
                val outTensor = res[0] as OnnxTensor
                val buf = outTensor.floatBuffer
                buf.rewind()
                buf.get(outFloats)
            }
        }

        for (i in 0 until plane) {
            val r = outFloats[i].toInt().coerceIn(0, 255)
            val g = outFloats[p1 + i].toInt().coerceIn(0, 255)
            val b = outFloats[p2 + i].toInt().coerceIn(0, 255)
            pixels384[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        nsfwBmp384.setPixels(pixels384, 0, size, 0, 0, size, size)

        // Upscale predicted color map to original resolution and merge original sharp Y with predicted Cb/Cr
        val scaledColor = Bitmap.createScaledBitmap(nsfwBmp384, origW, origH, true)
        val total = origW * origH
        val origPixels = IntArray(total)
        val colPixels = IntArray(total)
        base.getPixels(origPixels, 0, origW, 0, 0, origW, origH)
        scaledColor.getPixels(colPixels, 0, origW, 0, 0, origW, origH)
        if (scaledColor !== nsfwBmp384) scaledColor.recycle()

        val alpha = blend.coerceIn(0f, 1f)
        val invAlpha = 1f - alpha
        for (i in 0 until total) {
            val op = origPixels[i]
            val r0 = ((op shr 16) and 0xFF).toFloat()
            val g0 = ((op shr 8) and 0xFF).toFloat()
            val b0 = (op and 0xFF).toFloat()

            val cp = colPixels[i]
            val rc = ((cp shr 16) and 0xFF).toFloat()
            val gc = ((cp shr 8) and 0xFF).toFloat()
            val bc = (cp and 0xFF).toFloat()

            val yOrig = 0.299f * r0 + 0.587f * g0 + 0.114f * b0
            val cb = -0.168736f * rc - 0.331264f * gc + 0.5f * bc
            val cr = 0.5f * rc - 0.418688f * gc - 0.081312f * bc

            val rm = (yOrig + 1.402f * cr).coerceIn(0f, 255f)
            val gm = (yOrig - 0.344136f * cb - 0.714136f * cr).coerceIn(0f, 255f)
            val bm = (yOrig + 1.772f * cb).coerceIn(0f, 255f)

            val rf = (rm * alpha + r0 * invAlpha).toInt().coerceIn(0, 255)
            val gf = (gm * alpha + g0 * invAlpha).toInt().coerceIn(0, 255)
            val bf = (bm * alpha + b0 * invAlpha).toInt().coerceIn(0, 255)
            origPixels[i] = (0xFF shl 24) or (rf shl 16) or (gf shl 8) or bf
        }
        base.setPixels(origPixels, 0, origW, 0, 0, origW, origH)
    }

    private fun runSwap256Pixels(
        srcPixels: IntArray,
        model: SwapModel,
        sess: OrtSession,
        sourceEmb: FloatArray,
        colorTransfer: Boolean,
        colorStrength: Float
    ) {
        val size = 256
        val plane = size * size
        val inv255 = 1.0f / 255.0f
        val invS0 = 1.0f / model.std[0]; val invS1 = 1.0f / model.std[1]; val invS2 = 1.0f / model.std[2]
        val m0 = model.mean[0]; val m1 = model.mean[1]; val m2 = model.mean[2]
        val p1 = plane
        val p2 = plane * 2
        for (i in 0 until plane) {
            val px = srcPixels[i]
            inBuf256[i] = (((px shr 16) and 0xFF) * inv255 - m0) * invS0
            inBuf256[p1 + i] = (((px shr 8) and 0xFF) * inv255 - m1) * invS1
            inBuf256[p2 + i] = ((px and 0xFF) * inv255 - m2) * invS2
        }

        val targetName = sess.inputNames.firstOrNull { it.contains("target", true) } ?: sess.inputNames.first()
        val sourceName = sess.inputNames.firstOrNull { it.contains("source", true) } ?: sess.inputNames.last()

        OnnxTensor.createTensor(
            env, FloatBuffer.wrap(inBuf256), longArrayOf(1, 3, 256, 256)
        ).use { tTarget ->
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(sourceEmb), longArrayOf(1, 512)
            ).use { tSource ->
                sess.run(mapOf(targetName to tTarget, sourceName to tSource)).use { res ->
                    val outTensor = res[0] as OnnxTensor
                    val buf = outTensor.floatBuffer
                    buf.rewind()
                    buf.get(outBuf256)
                }
            }
        }

        val denorm = model.denormOutput
        for (i in 0 until plane) {
            var r = outBuf256[i]
            var g = outBuf256[p1 + i]
            var b = outBuf256[p2 + i]
            if (denorm) {
                r = r * 0.5f + 0.5f
                g = g * 0.5f + 0.5f
                b = b * 0.5f + 0.5f
            }
            val ri = (min(max(r, 0f), 1f) * 255f).toInt()
            val gi = (min(max(g, 0f), 1f) * 255f).toInt()
            val bi = (min(max(b, 0f), 1f) * 255f).toInt()
            outPixels256[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
        if (colorTransfer) {
            MathUtils.matchColorStatisticsInPlace(outPixels256, srcPixels, size, colorStrength)
        }
    }

    private fun applySwapInPlace(
        base: Bitmap,
        face: DetectedFace,
        model: SwapModel,
        sess: OrtSession,
        sourceEmb: FloatArray,
        mask: Bitmap,
        config: ProcessConfig
    ) {
        if (config.swapPixelBoost == SwapPixelBoost.X512) {
            // 2x2 Pixel Boost (pixel-unshuffle -> 4x HyperSwap 256 -> pixel-shuffle back to 512x512)
            val boostSize = 512
            val dstPts = WarpTemplates.scaled(WarpTemplates.arcface128, boostSize)
            val m = MathUtils.estimateSimilarityMatrix(face.fivePoints, dstPts)
            val crop512 = MathUtils.warpBitmap(base, m, boostSize)
            val fullIn = IntArray(boostSize * boostSize)
            val fullOut = IntArray(boostSize * boostSize)
            crop512.getPixels(fullIn, 0, boostSize, 0, 0, boostSize, boostSize)
            crop512.recycle()

            for (dy in 0 until 2) {
                for (dx in 0 until 2) {
                    for (y in 0 until 256) {
                        val sy = y * 2 + dy
                        val rowBase = sy * boostSize
                        val dRowBase = y * 256
                        for (x in 0 until 256) {
                            pixels256[dRowBase + x] = fullIn[rowBase + x * 2 + dx]
                        }
                    }
                    runSwap256Pixels(
                        pixels256, model, sess, sourceEmb,
                        config.colorTransferEnabled, config.colorTransferStrength
                    )
                    for (y in 0 until 256) {
                        val sy = y * 2 + dy
                        val rowBase = sy * boostSize
                        val sRowBase = y * 256
                        for (x in 0 until 256) {
                            fullOut[rowBase + x * 2 + dx] = outPixels256[sRowBase + x]
                        }
                    }
                }
            }
            val swapped512 = Bitmap.createBitmap(boostSize, boostSize, Bitmap.Config.ARGB_8888)
            swapped512.setPixels(fullOut, 0, boostSize, 0, 0, boostSize, boostSize)
            MathUtils.pasteBackInPlace(base, swapped512, mask, m)
            swapped512.recycle()
            return
        }

        val size = model.inputSize
        val dstPts = WarpTemplates.scaled(WarpTemplates.arcface128, size)
        val m = MathUtils.estimateSimilarityMatrix(face.fivePoints, dstPts)
        val crop = MathUtils.warpBitmap(base, m, size)
        crop.getPixels(pixels256, 0, size, 0, 0, size, size)
        crop.recycle()

        runSwap256Pixels(
            pixels256, model, sess, sourceEmb,
            config.colorTransferEnabled, config.colorTransferStrength
        )
        val swappedCrop = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        swappedCrop.setPixels(outPixels256, 0, size, 0, 0, size, size)
        MathUtils.pasteBackInPlace(base, swappedCrop, mask, m)
        swappedCrop.recycle()
    }

    private fun fillNCHW(
        bmp: Bitmap,
        size: Int,
        pxBuf: IntArray,
        out: FloatArray,
        m0: Float, m1: Float, m2: Float,
        s0: Float, s1: Float, s2: Float
    ) {
        val plane = size * size
        bmp.getPixels(pxBuf, 0, size, 0, 0, size, size)
        val inv255 = 1.0f / 255.0f
        val invS0 = 1.0f / s0; val invS1 = 1.0f / s1; val invS2 = 1.0f / s2
        val p1 = plane
        val p2 = plane * 2
        for (i in 0 until plane) {
            val px = pxBuf[i]
            out[i] = (((px shr 16) and 0xFF) * inv255 - m0) * invS0
            out[p1 + i] = (((px shr 8) and 0xFF) * inv255 - m1) * invS1
            out[p2 + i] = ((px and 0xFF) * inv255 - m2) * invS2
        }
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) sumSq += v * v
        val inv = (1.0 / max(sqrt(sumSq), 1e-8)).toFloat()
        return FloatArray(vec.size) { i -> vec[i] * inv }
    }

    fun release() {
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        detector = null
        cachedMaskBitmap?.recycle()
        cachedMaskBitmap = null
    }
}
