package com.local.facefusionandroid.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

data class DetectedFace(
    val box: RectF,
    val score: Float,
    val fivePoints: Array<PointF>
) {
    val area: Float get() = box.width() * box.height()
    val centerX: Float get() = box.centerX()
    val centerY: Float get() = box.centerY()
}

/**
 * Native ONNX YuNet (640x640) 5-point Face Detector with reusable zero-GC scratch buffers.
 */
class YuNetDetector(
    private val env: OrtEnvironment,
    private val session: OrtSession
) {
    private val inputSize = 640
    private val plane = inputSize * inputSize
    private val strides = intArrayOf(8, 16, 32)
    private val nmsThreshold = 0.4f

    // Reusable per-instance buffers (eliminates ~6.5 MB/frame GC allocations in video export!)
    private val paddedBitmap = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
    private val paddedCanvas = Canvas(paddedBitmap)
    private val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dstRect = Rect()
    private val pixels = IntArray(plane)
    private val inputData = FloatArray(3 * plane)
    private val inputName = session.inputNames.first()

    fun detect(
        bitmap: Bitmap,
        scoreThreshold: Float = 0.45f,
        minSizeRatio: Float = 0.0f
    ): List<DetectedFace> {
        val origW = bitmap.width
        val origH = bitmap.height
        if (origW <= 0 || origH <= 0) return emptyList()

        val scale = min(inputSize.toFloat() / origW, inputSize.toFloat() / origH)
        val scaledW = max(1, (origW * scale).toInt())
        val scaledH = max(1, (origH * scale).toInt())

        // Draw directly into reusable 640x640 letterbox canvas (no intermediate createScaledBitmap!)
        paddedCanvas.drawColor(Color.BLACK)
        dstRect.set(0, 0, scaledW, scaledH)
        paddedCanvas.drawBitmap(bitmap, null, dstRect, filterPaint)
        paddedBitmap.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)

        // BGR [0, 255] NCHW float32
        val p1 = plane
        val p2 = plane * 2
        for (i in 0 until plane) {
            val px = pixels[i]
            inputData[i] = (px and 0xFF).toFloat()
            inputData[p1 + i] = ((px shr 8) and 0xFF).toFloat()
            inputData[p2 + i] = ((px shr 16) and 0xFF).toFloat()
        }

        val candidates = ArrayList<DetectedFace>()
        val minW = origW * minSizeRatio
        val minH = origH * minSizeRatio

        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(inputData),
            longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong())
        ).use { t ->
            session.run(mapOf(inputName to t)).use { results ->
                val invScale = 1.0f / scale
                for (sIdx in strides.indices) {
                    val stride = strides[sIdx]
                    val gridW = inputSize / stride
                    val gridH = inputSize / stride

                    val clsArr = (results[sIdx].value as Array<Array<FloatArray>>)[0]
                    val objArr = (results[sIdx + 3].value as Array<Array<FloatArray>>)[0]
                    val boxArr = (results[sIdx + 6].value as Array<Array<FloatArray>>)[0]
                    val kpsArr = (results[sIdx + 9].value as Array<Array<FloatArray>>)[0]

                    var idx = 0
                    for (row in 0 until gridH) {
                        val ay = row * stride.toFloat()
                        for (col in 0 until gridW) {
                            val score = clsArr[idx][0] * objArr[idx][0]
                            if (score >= scoreThreshold) {
                                val ax = col * stride.toFloat()
                                val cx = (boxArr[idx][0] * stride + ax) * invScale
                                val cy = (boxArr[idx][1] * stride + ay) * invScale
                                val bw = (exp(boxArr[idx][2].toDouble()).toFloat() * stride) * invScale
                                val bh = (exp(boxArr[idx][3].toDouble()).toFloat() * stride) * invScale

                                if (minSizeRatio <= 0.001f || max(bw, bh) >= max(minW, minH)) {
                                    val rect = RectF(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f)
                                    val pts = Array(5) { k ->
                                        val kx = (kpsArr[idx][k * 2] * stride + ax) * invScale
                                        val ky = (kpsArr[idx][k * 2 + 1] * stride + ay) * invScale
                                        PointF(kx, ky)
                                    }
                                    candidates.add(DetectedFace(rect, score, pts))
                                }
                            }
                            idx++
                        }
                    }
                }
            }
        }

        return applyNms(candidates).sortedByDescending { it.area }
    }

    fun sortFaces(faces: List<DetectedFace>, order: FaceSelectorOrder): List<DetectedFace> = when (order) {
        FaceSelectorOrder.LARGE_SMALL -> faces.sortedByDescending { it.area }
        FaceSelectorOrder.SMALL_LARGE -> faces.sortedBy { it.area }
        FaceSelectorOrder.LEFT_RIGHT -> faces.sortedBy { it.centerX }
        FaceSelectorOrder.RIGHT_LEFT -> faces.sortedByDescending { it.centerX }
        FaceSelectorOrder.TOP_BOTTOM -> faces.sortedBy { it.centerY }
        FaceSelectorOrder.BOTTOM_TOP -> faces.sortedByDescending { it.centerY }
        FaceSelectorOrder.BEST_WORST -> faces.sortedByDescending { it.score }
        FaceSelectorOrder.WORST_BEST -> faces.sortedBy { it.score }
    }

    private fun applyNms(faces: List<DetectedFace>): List<DetectedFace> {
        val sorted = faces.sortedByDescending { it.score }
        val kept = ArrayList<DetectedFace>()
        val suppressed = BooleanArray(sorted.size)
        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val a = sorted[i]
            kept.add(a)
            for (j in i + 1 until sorted.size) {
                if (suppressed[j]) continue
                if (iou(a.box, sorted[j].box) > nmsThreshold) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    private fun iou(a: RectF, b: RectF): Float {
        val ix1 = max(a.left, b.left)
        val iy1 = max(a.top, b.top)
        val ix2 = min(a.right, b.right)
        val iy2 = min(a.bottom, b.bottom)
        val iw = max(0f, ix2 - ix1)
        val ih = max(0f, iy2 - iy1)
        val inter = iw * ih
        val union = a.width() * a.height() + b.width() * b.height() - inter
        return if (union > 0f) inter / union else 0f
    }
}
