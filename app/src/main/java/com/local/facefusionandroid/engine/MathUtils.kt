package com.local.facefusionandroid.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import kotlin.math.cos
import kotlin.math.sqrt

object WarpTemplates {
    val arcface112v2 = arrayOf(
        PointF(0.34191607f, 0.46157411f),
        PointF(0.65653393f, 0.45983393f),
        PointF(0.50022500f, 0.64050536f),
        PointF(0.37097589f, 0.82469196f),
        PointF(0.63151696f, 0.82325089f)
    )

    val arcface112v1 = arrayOf(
        PointF(0.35473214f, 0.45658929f),
        PointF(0.64526786f, 0.45658929f),
        PointF(0.50000000f, 0.61154464f),
        PointF(0.37913393f, 0.77687500f),
        PointF(0.62086607f, 0.77687500f)
    )

    val arcface128 = arrayOf(
        PointF(0.36167656f, 0.40387734f),
        PointF(0.63696719f, 0.40235469f),
        PointF(0.50019687f, 0.56044219f),
        PointF(0.38710391f, 0.72160547f),
        PointF(0.61507734f, 0.72034453f)
    )

    val mtcnn512 = arrayOf(
        PointF(0.36562865f, 0.46733799f),
        PointF(0.63305391f, 0.46585885f),
        PointF(0.50019127f, 0.61942959f),
        PointF(0.39032951f, 0.77598822f),
        PointF(0.61178945f, 0.77476328f)
    )

    val ffhq512 = arrayOf(
        PointF(0.37691676f, 0.46864664f),
        PointF(0.62285697f, 0.46912813f),
        PointF(0.50123859f, 0.61331904f),
        PointF(0.39308822f, 0.72541100f),
        PointF(0.61150205f, 0.72490465f)
    )

    fun forModel(model: SwapModel): Array<PointF> = arcface128

    fun scaled(template: Array<PointF>, size: Int): Array<PointF> {
        val s = size.toFloat()
        return Array(template.size) { i -> PointF(template[i].x * s, template[i].y * s) }
    }
}

object MathUtils {
    /**
     * Closed-form 2D similarity transform (rotation + uniform scale + translation) matching cv2.estimateAffinePartial2D.
     * Maps `src` -> `dst` in top-left pixel coordinates.
     */
    fun estimateSimilarityMatrix(src: Array<PointF>, dst: Array<PointF>): Matrix {
        val n = src.size.toDouble()
        var meanSrcX = 0.0; var meanSrcY = 0.0
        var meanDstX = 0.0; var meanDstY = 0.0
        for (i in src.indices) {
            meanSrcX += src[i].x; meanSrcY += src[i].y
            meanDstX += dst[i].x; meanDstY += dst[i].y
        }
        meanSrcX /= n; meanSrcY /= n
        meanDstX /= n; meanDstY /= n

        var denom = 0.0
        var numA = 0.0
        var numB = 0.0
        for (i in src.indices) {
            val sx = src[i].x - meanSrcX
            val sy = src[i].y - meanSrcY
            val dx = dst[i].x - meanDstX
            val dy = dst[i].y - meanDstY
            denom += sx * sx + sy * sy
            numA += sx * dx + sy * dy
            numB += sx * dy - sy * dx
        }
        val m = Matrix()
        if (denom < 1e-9) return m
        val a = (numA / denom).toFloat()
        val b = (numB / denom).toFloat()
        val tx = (meanDstX - (a * meanSrcX - b * meanSrcY)).toFloat()
        val ty = (meanDstY - (b * meanSrcX + a * meanSrcY)).toFloat()
        m.setValues(floatArrayOf(
            a, -b, tx,
            b, a, ty,
            0f, 0f, 1f
        ))
        return m
    }

    fun warpBitmap(src: Bitmap, matrix: Matrix, outputSize: Int): Bitmap {
        val out = Bitmap.createBitmap(outputSize, outputSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, matrix, paint)
        return out
    }

    fun makeFeatheredOvalMask(size: Int, protectGlasses: Boolean = false): Bitmap {
        val pixels = IntArray(size * size)
        val cx = size * 0.5
        val cy = size * 0.52
        val rx = size * 0.39
        val ry = size * 0.44
        for (y in 0 until size) {
            for (x in 0 until size) {
                val dx = (x - cx) / rx
                val dy = (y - cy) / ry
                val dist = sqrt(dx * dx + dy * dy)
                val alpha = when {
                    dist <= 0.72 -> 1.0
                    dist >= 1.0 -> 0.0
                    else -> {
                        val t = (dist - 0.72) / 0.28
                        0.5 * (1.0 + cos(Math.PI * t))
                    }
                }
                // The aligned crop places both eyes at about 40% of its height.
                val eyeBlend = if (protectGlasses) {
                    val horizontal = (x / size.toDouble() - 0.5) / 0.43
                    val vertical = (y / size.toDouble() - 0.405) / 0.135
                    val distance = sqrt(horizontal * horizontal + vertical * vertical)
                    val edge = ((distance - 0.45) / 0.55).coerceIn(0.0, 1.0)
                    1.0 - 0.8 * 0.5 * (1.0 + cos(Math.PI * edge))
                } else 1.0
                val aByte = (alpha * eyeBlend * 255.0).toInt().coerceIn(0, 255)
                pixels[y * size + x] = Color.argb(aByte, 255, 255, 255)
            }
        }
        val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        mask.setPixels(pixels, 0, size, 0, 0, size, size)
        return mask
    }

    /**
     * Composite `crop` back onto `base` using inverse affine transform and feathered oval mask.
     */
    fun pasteBack(base: Bitmap, crop: Bitmap, mask: Bitmap, forwardMatrix: Matrix): Bitmap {
        val size = crop.width
        // Apply alpha mask to crop
        val maskedCrop = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val mc = Canvas(maskedCrop)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        mc.drawBitmap(crop, 0f, 0f, paint)
        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        maskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        mc.drawBitmap(mask, 0f, 0f, maskPaint)

        val inv = Matrix()
        forwardMatrix.invert(inv)
        val result = base.copy(Bitmap.Config.ARGB_8888, true)
        val rc = Canvas(result)
        rc.drawBitmap(maskedCrop, inv, paint)
        maskedCrop.recycle()
        return result
    }
}
