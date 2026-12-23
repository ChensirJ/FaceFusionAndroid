package com.local.facefusionandroid.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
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

    /**
     * Builds a composite FaceFusion mask supporting Oval, Box, 4-side padding, blur, scale, blend, and glasses protection.
     */
    fun makeCompositeFaceMask(size: Int, config: ProcessConfig): Bitmap {
        val pixels = IntArray(size * size)
        val activeTypes = config.maskTypes.ifEmpty { setOf(FaceMaskType.OVAL) }
        val useOval = activeTypes.contains(FaceMaskType.OVAL)
        val useBox = activeTypes.contains(FaceMaskType.BOX) || config.hasCustomMaskPadding

        val s = size.toDouble()
        val cx = s * 0.5
        val cy = s * 0.52
        val rx = s * 0.39 * config.maskScale.toDouble().coerceIn(0.75, 1.25)
        val ry = s * 0.44 * config.maskScale.toDouble().coerceIn(0.75, 1.25)
        val blur = config.maskBlur.toDouble().coerceIn(0.02, 0.80)
        val inner = max(0.20, 1.0 - max(0.05, blur))
        val denom = max(0.05, 1.0 - inner)
        val maxAlpha = config.swapBlend.toDouble().coerceIn(0.0, 1.0)

        val padTop = s * (config.maskPaddingTop.coerceIn(0, 45) / 100.0)
        val padBottom = s * (config.maskPaddingBottom.coerceIn(0, 45) / 100.0)
        val padLeft = s * (config.maskPaddingLeft.coerceIn(0, 45) / 100.0)
        val padRight = s * (config.maskPaddingRight.coerceIn(0, 45) / 100.0)
        val blurPx = max(2.0, s * 0.5 * blur)
        val x0 = padLeft
        val x1 = s - padRight
        val y0 = padTop
        val y1 = s - padBottom
        val protectGlasses = config.protectVideoGlasses

        for (y in 0 until size) {
            val fy = y.toDouble()
            val dyBox = if (useBox) min(fy - y0, y1 - fy) else 1.0
            val ayBox = if (!useBox) 1.0 else if (dyBox <= 0.0) 0.0 else if (dyBox >= blurPx) 1.0 else 0.5 * (1.0 - cos(Math.PI * (dyBox / blurPx)))

            for (x in 0 until size) {
                var a = maxAlpha
                if (useOval) {
                    val dx = (x - cx) / rx
                    val dy = (y - cy) / ry
                    val dist = sqrt(dx * dx + dy * dy)
                    val ovalA = when {
                        dist <= inner -> 1.0
                        dist >= 1.0 -> 0.0
                        else -> {
                            val t = (dist - inner) / denom
                            0.5 * (1.0 + cos(Math.PI * t))
                        }
                    }
                    a *= ovalA
                }
                if (useBox && a > 0.0) {
                    val dxBox = min(x.toDouble() - x0, x1 - x.toDouble())
                    val axBox = if (dxBox <= 0.0) 0.0 else if (dxBox >= blurPx) 1.0 else 0.5 * (1.0 - cos(Math.PI * (dxBox / blurPx)))
                    a *= min(axBox, ayBox)
                }
                if (protectGlasses && a > 0.0) {
                    val horizontal = (x / s - 0.5) / 0.43
                    val vertical = (y / s - 0.405) / 0.135
                    val distance = sqrt(horizontal * horizontal + vertical * vertical)
                    val edge = ((distance - 0.45) / 0.55).coerceIn(0.0, 1.0)
                    a *= 1.0 - 0.8 * 0.5 * (1.0 + cos(Math.PI * edge))
                }
                val aByte = (a * 255.0).toInt().coerceIn(0, 255)
                pixels[y * size + x] = Color.argb(aByte, 255, 255, 255)
            }
        }
        val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        mask.setPixels(pixels, 0, size, 0, 0, size, size)
        return mask
    }

    /**
     * Zero-allocation in-place Reinhard skin-tone & lighting color transfer via 256-entry LUT per channel.
     */
    fun matchColorStatisticsInPlace(srcPixels: IntArray, tgtPixels: IntArray, size: Int, strength: Float) {
        val cx = size * 0.5f
        val cy = size * 0.52f
        val rx = size * 0.34f
        val ry = size * 0.38f
        var sMeanR = 0f; var sMeanG = 0f; var sMeanB = 0f
        var tMeanR = 0f; var tMeanG = 0f; var tMeanB = 0f
        var count = 0f

        for (y in 0 until size step 2) {
            val dy = (y - cy) / ry
            val dy2 = dy * dy
            if (dy2 > 1f) continue
            for (x in 0 until size step 2) {
                val dx = (x - cx) / rx
                if (dx * dx + dy2 > 1f) continue
                val idx = y * size + x
                val sp = srcPixels[idx]
                val tp = tgtPixels[idx]
                sMeanR += (sp shr 16) and 0xFF
                sMeanG += (sp shr 8) and 0xFF
                sMeanB += sp and 0xFF
                tMeanR += (tp shr 16) and 0xFF
                tMeanG += (tp shr 8) and 0xFF
                tMeanB += tp and 0xFF
                count += 1f
            }
        }
        if (count <= 10f) return
        sMeanR /= count; sMeanG /= count; sMeanB /= count
        tMeanR /= count; tMeanG /= count; tMeanB /= count

        var sVarR = 0f; var sVarG = 0f; var sVarB = 0f
        var tVarR = 0f; var tVarG = 0f; var tVarB = 0f
        for (y in 0 until size step 2) {
            val dy = (y - cy) / ry
            val dy2 = dy * dy
            if (dy2 > 1f) continue
            for (x in 0 until size step 2) {
                val dx = (x - cx) / rx
                if (dx * dx + dy2 > 1f) continue
                val idx = y * size + x
                val sp = srcPixels[idx]
                val tp = tgtPixels[idx]
                val sr = ((sp shr 16) and 0xFF) - sMeanR
                val sg = ((sp shr 8) and 0xFF) - sMeanG
                val sb = (sp and 0xFF) - sMeanB
                val tr = ((tp shr 16) and 0xFF) - tMeanR
                val tg = ((tp shr 8) and 0xFF) - tMeanG
                val tb = (tp and 0xFF) - tMeanB
                sVarR += sr * sr; sVarG += sg * sg; sVarB += sb * sb
                tVarR += tr * tr; tVarG += tg * tg; tVarB += tb * tb
            }
        }

        val st = strength.coerceIn(0f, 1f)
        val scaleR = 1f + st * (sqrt(tVarR / max(sVarR, 1f)).coerceIn(0.7f, 1.35f) - 1f)
        val scaleG = 1f + st * (sqrt(tVarG / max(sVarG, 1f)).coerceIn(0.7f, 1.35f) - 1f)
        val scaleB = 1f + st * (sqrt(tVarB / max(sVarB, 1f)).coerceIn(0.7f, 1.35f) - 1f)
        val shiftR = st * (tMeanR - sMeanR)
        val shiftG = st * (tMeanG - sMeanG)
        val shiftB = st * (tMeanB - sMeanB)

        val lutR = IntArray(256) { v -> ((v - sMeanR) * scaleR + sMeanR + shiftR).toInt().coerceIn(0, 255) }
        val lutG = IntArray(256) { v -> ((v - sMeanG) * scaleG + sMeanG + shiftG).toInt().coerceIn(0, 255) }
        val lutB = IntArray(256) { v -> ((v - sMeanB) * scaleB + sMeanB + shiftB).toInt().coerceIn(0, 255) }

        val plane = size * size
        for (i in 0 until plane) {
            val p = srcPixels[i]
            val r = lutR[(p shr 16) and 0xFF]
            val g = lutG[(p shr 8) and 0xFF]
            val b = lutB[p and 0xFF]
            srcPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    /**
     * Composites `crop` directly onto mutable `base` in-place (avoids full-frame Bitmap copy per face!).
     */
    fun pasteBackInPlace(base: Bitmap, crop: Bitmap, mask: Bitmap, forwardMatrix: Matrix) {
        val size = crop.width
        val maskedCrop = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val mc = Canvas(maskedCrop)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        mc.drawBitmap(crop, 0f, 0f, paint)
        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        maskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        mc.drawBitmap(mask, 0f, 0f, maskPaint)

        val inv = Matrix()
        forwardMatrix.invert(inv)
        val rc = Canvas(base)
        rc.drawBitmap(maskedCrop, inv, paint)
        maskedCrop.recycle()
    }

    /**
     * Draws FaceFusion Face Debugger overlay directly onto mutable `base`.
     */
    fun drawFaceDebuggerOverlay(base: Bitmap, faces: List<DetectedFace>, config: ProcessConfig) {
        val items = config.debuggerItems.ifEmpty {
            setOf(FaceDebuggerItem.BOUNDING_BOX, FaceDebuggerItem.LANDMARKS_5, FaceDebuggerItem.FACE_SCORE)
        }
        val canvas = Canvas(base)
        val w = base.width.toFloat()
        val lineW = max(2.5f, w / 360f)
        val dotR = max(4.0f, w / 200f)

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(240, 25, 240, 115)
            strokeWidth = lineW
        }
        val maskFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(55, 240, 50, 190)
        }
        val maskStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(215, 240, 50, 190)
            strokeWidth = lineW * 0.8f
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(255, 0, 230, 255)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(255, 25, 250, 130)
            textSize = max(24f, w / 34f)
            isFakeBoldText = true
        }
        val textBgPaint = Paint().apply {
            color = Color.argb(165, 0, 0, 0)
        }

        faces.forEachIndexed { idx, face ->
            val bb = face.box
            if (items.contains(FaceDebuggerItem.FACE_MASK)) {
                if (config.maskTypes.contains(FaceMaskType.BOX) || config.hasCustomMaskPadding) {
                    val padT = bb.height() * config.maskPaddingTop / 100f
                    val padB = bb.height() * config.maskPaddingBottom / 100f
                    val padL = bb.width() * config.maskPaddingLeft / 100f
                    val padR = bb.width() * config.maskPaddingRight / 100f
                    val r = RectF(
                        bb.left + padL,
                        bb.top + padT,
                        max(bb.left + padL + 4f, bb.right - padR),
                        max(bb.top + padT + 4f, bb.bottom - padB)
                    )
                    canvas.drawRect(r, maskFill)
                    canvas.drawRect(r, maskStroke)
                } else {
                    canvas.drawOval(bb, maskFill)
                    canvas.drawOval(bb, maskStroke)
                }
            }
            if (items.contains(FaceDebuggerItem.BOUNDING_BOX)) {
                canvas.drawRect(bb, boxPaint)
            }
            if (items.contains(FaceDebuggerItem.LANDMARKS_5)) {
                for (pt in face.fivePoints) {
                    canvas.drawCircle(pt.x, pt.y, dotR, dotPaint)
                }
            }
            if (items.contains(FaceDebuggerItem.FACE_SCORE)) {
                val label = "#${idx + 1} ${(face.score * 100).toInt()}%"
                val tw = textPaint.measureText(label)
                val th = textPaint.textSize
                val tx = bb.left
                val ty = max(th + 6f, bb.top - 8f)
                canvas.drawRect(tx - 4f, ty - th, tx + tw + 6f, ty + 6f, textBgPaint)
                canvas.drawText(label, tx, ty, textPaint)
            }
        }
    }
}
