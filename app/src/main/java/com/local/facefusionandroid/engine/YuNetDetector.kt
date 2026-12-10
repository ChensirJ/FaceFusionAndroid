package com.local.facefusionandroid.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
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
}

/**
 * Native ONNX YuNet (640x640) 5-point Face Detector matching FaceFusion's exact alignment landmarks.
 */
class YuNetDetector(
    private val env: OrtEnvironment,
    private val session: OrtSession
) {
    private val inputSize = 640
    private val strides = intArrayOf(8, 16, 32)
    private val scoreThreshold = 0.5f
    private val nmsThreshold = 0.4f

    fun detect(bitmap: Bitmap): List<DetectedFace> {
        val origW = bitmap.width
        val origH = bitmap.height
        val scale = min(inputSize.toFloat() / origW, inputSize.toFloat() / origH)
        val scaledW = max(1, (origW * scale).toInt())
        val scaledH = max(1, (origH * scale).toInt())

        // Letterbox into 640x640 top-left
        val padded = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(padded)
        canvas.drawColor(Color.BLACK)
        val scaledBmp = Bitmap.createScaledBitmap(bitmap, scaledW, scaledH, true)
        canvas.drawBitmap(scaledBmp, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        if (scaledBmp !== bitmap) scaledBmp.recycle()

        // BGR [0, 255] NCHW float32
        val plane = inputSize * inputSize
        val pixels = IntArray(plane)
        padded.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        padded.recycle()

        val inputData = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val px = pixels[i]
            val r = ((px shr 16) and 0xFF).toFloat()
            val g = ((px shr 8) and 0xFF).toFloat()
            val b = (px and 0xFF).toFloat()
            inputData[i] = b
            inputData[plane + i] = g
            inputData[2 * plane + i] = r
        }

        val inputName = session.inputNames.first()
        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(inputData),
            longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong())
        )

        val candidates = ArrayList<DetectedFace>()
        tensor.use { t ->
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

                                val rect = RectF(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f)
                                val pts = Array(5) { k ->
                                    val kx = (kpsArr[idx][k * 2] * stride + ax) * invScale
                                    val ky = (kpsArr[idx][k * 2 + 1] * stride + ay) * invScale
                                    PointF(kx, ky)
                                }
                                candidates.add(DetectedFace(rect, score, pts))
                            }
                            idx++
                        }
                    }
                }
            }
        }

        return applyNms(candidates).sortedByDescending { it.area }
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
