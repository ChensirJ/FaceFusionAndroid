package com.local.facefusionandroid.engine

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.hypot

internal class VideoFaceStabilizer {
    private var lastDetection: DetectedFace? = null
    private var smoothedPoints: Array<PointF>? = null
    private var missedFrames = 0

    fun select(faces: List<DetectedFace>): DetectedFace? {
        val previous = lastDetection
        if (previous == null) {
            return faces.firstOrNull()?.also {
                lastDetection = it
                smoothedPoints = it.fivePoints
            }
        }

        val match = faces.maxByOrNull { overlap(previous.box, it.box) }
        if (match == null || overlap(previous.box, match.box) < 0.25f) {
            if (++missedFrames >= 3) {
                lastDetection = null
                smoothedPoints = null
                missedFrames = 0
            }
            return null
        }

        val oldPoints = checkNotNull(smoothedPoints)
        val normalizedMotion = hypot(
            match.box.centerX() - previous.box.centerX(),
            match.box.centerY() - previous.box.centerY()
        ) / previous.box.width().coerceAtLeast(1f)
        val weight = (0.36f + 4f * normalizedMotion).coerceAtMost(0.9f)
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
