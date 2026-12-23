package com.local.facefusionandroid.engine

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.hypot

internal class VideoFaceStabilizer {
    private var lastDetection: DetectedFace? = null
    private var smoothedPoints: Array<PointF>? = null
    private var missedFrames = 0

    fun select(faces: List<DetectedFace>, temporalSmoothing: Float = 0.35f): DetectedFace? {
        if (faces.isEmpty()) {
            if (++missedFrames >= 2) {
                lastDetection = null
                smoothedPoints = null
                missedFrames = 0
            }
            return null
        }

        val previous = lastDetection
        if (previous == null) {
            return faces.first().also {
                lastDetection = it
                smoothedPoints = it.fivePoints
                missedFrames = 0
            }
        }

        val match = faces.maxByOrNull { overlap(previous.box, it.box) }!!
        val iou = overlap(previous.box, match.box)

        // Scene cut or rapid face switch/turn: snap IMMEDIATELY on the very first frame (zero unswapped flash!)
        if (iou < 0.20f) {
            val snapped = faces.first()
            lastDetection = snapped
            smoothedPoints = snapped.fivePoints
            missedFrames = 0
            return snapped
        }

        val smooth = temporalSmoothing.coerceIn(0f, 0.85f)
        if (smooth <= 0.01f) {
            lastDetection = match
            smoothedPoints = match.fivePoints
            missedFrames = 0
            return match
        }

        val oldPoints = checkNotNull(smoothedPoints)
        val normalizedMotion = hypot(
            match.box.centerX() - previous.box.centerX(),
            match.box.centerY() - previous.box.centerY()
        ) / previous.box.width().coerceAtLeast(1f)
        // Fast head turn or camera pan -> snap quickly without trailing ghosting
        val baseWeight = (1.0f - smooth).coerceIn(0.15f, 1.0f)
        val weight = if (normalizedMotion > 0.12f) 1.0f else (baseWeight + 4.5f * normalizedMotion).coerceAtMost(0.96f)
        val points = Array(match.fivePoints.size) { index ->
            val before = oldPoints[index]
            val after = match.fivePoints[index]
            PointF(before.x + (after.x - before.x) * weight, before.y + (after.y - before.y) * weight)
        }

        lastDetection = match
        smoothedPoints = points
        missedFrames = 0
        return match.copy(fivePoints = points)
    }

    private fun overlap(first: RectF, second: RectF): Float {
        val width = (minOf(first.right, second.right) - maxOf(first.left, second.left)).coerceAtLeast(0f)
        val height = (minOf(first.bottom, second.bottom) - maxOf(first.top, second.top)).coerceAtLeast(0f)
        val intersection = width * height
        val union = first.width() * first.height() + second.width() * second.height() - intersection
        return if (union > 0f) intersection / union else 0f
    }
}
