package com.local.facefusionandroid.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.providers.NNAPIFlags
import android.content.Context
import android.graphics.Bitmap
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
            "hyperswap_1a_256.onnx"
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
    private val mask256: Bitmap = MathUtils.makeFeatheredOvalMask(256)
    private val glassesMask256 by lazy { MathUtils.makeFeatheredOvalMask(256, protectGlasses = true) }
    private var lastBackendNote: String = ""

    fun getLastBackendNote(): String = lastBackendNote

    fun hasAllRequiredModels(): Boolean {
        return File(modelsDir, "yunet_2023_mar.onnx").exists() &&
            File(modelsDir, "arcface_w600k_r50.onnx").exists() &&
            File(modelsDir, SwapModel.HYPERSWAP_1A.onnxFile).exists()
    }

    /**
     * Automatically extract bundled ONNX models from APK assets into private internal storage
     * on first launch (100% zero-config, zero Scoped Storage permission issues on all Android phones).
     */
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
     * Threshold tuned to high-confidence explicit nudity only (logit diff > 2.2 -> P(NSFW) > 90%),
     * avoiding false positives on clothed portraits, swimwear, bare shoulders, or fitness photos.
     */
    @Synchronized
    fun isNsfw(bitmap: Bitmap): Boolean {
        val file = File(modelsDir, "nsfw_2.onnx")
        if (!file.exists()) return false
        val sess = getOrLoadSession("nsfw_2.onnx", preferCpu = true)
        val size = 384

        // Fit-contain letterbox into 384x384 black canvas
        val scale = min(size.toFloat() / bitmap.width, size.toFloat() / bitmap.height)
        val sw = max(1, (bitmap.width * scale).toInt())
        val sh = max(1, (bitmap.height * scale).toInt())
        val dx = (size - sw) * 0.5f
        val dy = (size - sh) * 0.5f

        val letterboxed = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(letterboxed)
        canvas.drawColor(android.graphics.Color.BLACK)
        val scaled = Bitmap.createScaledBitmap(bitmap, sw, sh, true)
        canvas.drawBitmap(scaled, dx, dy, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        if (scaled !== bitmap) scaled.recycle()

        val inputData = bitmapToNCHW(letterboxed, size, floatArrayOf(0.5f, 0.5f, 0.5f), floatArrayOf(0.5f, 0.5f, 0.5f))
        letterboxed.recycle()

        val inName = sess.inputNames.first()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), longArrayOf(1, 3, 384, 384)).use { t ->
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
        sessions[fileName]?.let { return it }
        val file = File(modelsDir, fileName)
        require(file.exists()) { "缺少模型文件：$fileName" }

        val backendToUse = if (preferCpu) ComputeBackend.CPU_XNNPACK else activeBackend
        val session = createSessionSmart(file.absolutePath, backendToUse)
        sessions[fileName] = session
        return session
    }

    private fun isQualcommSoc(): Boolean {
        val hw = (Build.HARDWARE + " " + Build.BOARD + " " + Build.SOC_MANUFACTURER).lowercase()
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

    /** Extract 512-dim normalized ArcFace embedding from a single source reference face photo. */
    @Synchronized
    fun setSourceBitmap(bitmap: Bitmap): Boolean {
        val det = getDetector()
        val arcSess = getOrLoadSession("arcface_w600k_r50.onnx")
        val face = det.detect(bitmap).firstOrNull() ?: run {
            sourceEmbeddingNorm = null
            return false
        }

        val dstPts = WarpTemplates.scaled(WarpTemplates.arcface112v2, 112)
        val m = MathUtils.estimateSimilarityMatrix(face.fivePoints, dstPts)
        val crop = MathUtils.warpBitmap(bitmap, m, 112)
        val input = bitmapToNCHW(crop, 112, floatArrayOf(0.5f, 0.5f, 0.5f), floatArrayOf(0.5f, 0.5f, 0.5f))
        crop.recycle()

        val inName = arcSess.inputNames.first()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, 112, 112)).use { t ->
            arcSess.run(mapOf(inName to t)).use { res ->
                val emb = (res[0].value as Array<FloatArray>)[0]
                sourceEmbeddingNorm = l2Normalize(emb)
            }
        }
        return true
    }

    @Synchronized
    fun clearSource() {
        sourceEmbeddingNorm = null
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
        val faces = getDetector().detect(input)
        val targetFaces = when {
            stabilizer != null -> listOfNotNull(stabilizer.select(faces))
            config.faceSelector == FaceSelector.LARGEST -> faces.take(1)
            else -> faces
        }
        if (targetFaces.isEmpty()) return Pair(input.copy(Bitmap.Config.ARGB_8888, false), 0)
        val mask = if (stabilizer != null && config.protectVideoGlasses) glassesMask256 else mask256

        var current = input.copy(Bitmap.Config.ARGB_8888, true)
        val emb = sourceEmbeddingNorm
        if (emb != null) {
            val model = SwapModel.HYPERSWAP_1A
            val swapSess = getOrLoadSession(model.onnxFile)
            for (face in targetFaces) {
                val next = applySwap(current, face, model, swapSess, emb, mask)
                if (next !== current) {
                    current.recycle()
                    current = next
                }
            }
        }
        return Pair(current, targetFaces.size)
    }

    private fun applySwap(
        base: Bitmap,
        face: DetectedFace,
        model: SwapModel,
        sess: OrtSession,
        sourceEmb: FloatArray,
        mask: Bitmap
    ): Bitmap {
        val size = model.inputSize
        val dstPts = WarpTemplates.scaled(WarpTemplates.arcface128, size)
        val m = MathUtils.estimateSimilarityMatrix(face.fivePoints, dstPts)
        val crop = MathUtils.warpBitmap(base, m, size)
        val targetData = bitmapToNCHW(crop, size, model.mean, model.std)
        crop.recycle()

        val targetName = sess.inputNames.firstOrNull { it.contains("target", true) }
            ?: sess.inputNames.first()
        val sourceName = sess.inputNames.firstOrNull { it.contains("source", true) }
            ?: sess.inputNames.last()

        val swappedCrop = OnnxTensor.createTensor(
            env, FloatBuffer.wrap(targetData), longArrayOf(1, 3, size.toLong(), size.toLong())
        ).use { tTarget ->
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(sourceEmb), longArrayOf(1, 512)
            ).use { tSource ->
                sess.run(mapOf(targetName to tTarget, sourceName to tSource)).use { res ->
                    val outTensor = res[0] as OnnxTensor
                    nchwBufferToBitmap(outTensor.floatBuffer, size, model.denormOutput)
                }
            }
        }

        val pasted = MathUtils.pasteBack(base, swappedCrop, mask, m)
        swappedCrop.recycle()
        return pasted
    }

    private fun bitmapToNCHW(bmp: Bitmap, size: Int, mean: FloatArray, std: FloatArray): FloatArray {
        val plane = size * size
        val pixels = IntArray(plane)
        bmp.getPixels(pixels, 0, size, 0, 0, size, size)
        val out = FloatArray(3 * plane)
        val inv255 = 1.0f / 255.0f
        val invS0 = 1.0f / std[0]; val invS1 = 1.0f / std[1]; val invS2 = 1.0f / std[2]
        val m0 = mean[0]; val m1 = mean[1]; val m2 = mean[2]
        for (i in 0 until plane) {
            val px = pixels[i]
            val r = ((px shr 16) and 0xFF) * inv255
            val g = ((px shr 8) and 0xFF) * inv255
            val b = (px and 0xFF) * inv255
            out[i] = (r - m0) * invS0
            out[plane + i] = (g - m1) * invS1
            out[2 * plane + i] = (b - m2) * invS2
        }
        return out
    }

    private fun nchwBufferToBitmap(buf: FloatBuffer, size: Int, denorm: Boolean): Bitmap {
        buf.rewind()
        val plane = size * size
        val data = FloatArray(3 * plane)
        buf.get(data)
        val pixels = IntArray(plane)
        for (i in 0 until plane) {
            var r = data[i]
            var g = data[plane + i]
            var b = data[2 * plane + i]
            if (denorm) {
                r = r * 0.5f + 0.5f
                g = g * 0.5f + 0.5f
                b = b * 0.5f + 0.5f
            }
            val ri = (min(max(r, 0f), 1f) * 255f).toInt()
            val gi = (min(max(g, 0f), 1f) * 255f).toInt()
            val bi = (min(max(b, 0f), 1f) * 255f).toInt()
            pixels[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, size, 0, 0, size, size)
        return bmp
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
    }
}
