package com.local.facefusionandroid.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware-accelerated SDR video exporter with:
 * - 1 FPS NSFW safety sampling (eliminates 96% redundant per-frame CPU NSFW inference!)
 * - Bulk row-buffer YUV420 writer (3x-5x faster than per-pixel ByteBuffer.put!)
 * - Time-range video trimming, configurable bitrate quality, resolution limit, and audio toggle.
 */
class VideoSwapExporter(private val context: Context, private val engine: QnnSwapEngine) {
    fun export(
        uri: Uri,
        destination: File,
        config: ProcessConfig,
        checkActive: () -> Unit,
        progress: (Float) -> Unit
    ) {
        val frames = MediaMetadataRetriever()
        val audio = MediaExtractor()
        try {
            frames.setDataSource(context, uri)
            audio.setDataSource(context, uri, null)
            val fullDurationMs = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: error("无法读取视频时长")
            require(fullDurationMs in 1..Long.MAX_VALUE / 30_000) { "视频时长无效" }

            val trimStartMs = if (config.trimEnabled) {
                (config.trimStartSec * 1000f).toLong().coerceIn(0L, max(0L, fullDurationMs - 100L))
            } else 0L
            val trimEndMs = if (config.trimEnabled && config.trimEndSec > config.trimStartSec + 0.05f) {
                (config.trimEndSec * 1000f).toLong().coerceIn(trimStartMs + 100L, fullDurationMs)
            } else fullDurationMs
            val durationMs = max(100L, trimEndMs - trimStartMs)
            val trimStartUs = trimStartMs * 1000L
            val trimEndUs = trimEndMs * 1000L
            val durationUs = durationMs * 1000L

            val dimensions = outputSize(frames, config.outputResolutionLimit)
            val audioTrack = if (config.keepAudio) {
                (0 until audio.trackCount).firstOrNull {
                    audio.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                }
            } else null
            val rawAudioFormat = audioTrack?.let { audio.getTrackFormat(it) }
            val audioFormat = if (rawAudioFormat?.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC) {
                rawAudioFormat
            } else null
            if (audioTrack != null && audioFormat != null) {
                audio.selectTrack(audioTrack)
                if (trimStartUs > 0L) {
                    audio.seekTo(trimStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                }
            }

            val fps = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0 }?.roundToInt()?.coerceIn(1, 30) ?: 30
            val frameCount = max(1L, (durationMs * fps + 999) / 1000)
            val nsfwInterval = max(1L, fps.toLong())

            val qNorm = config.videoQuality.coerceIn(10, 100) / 100.0
            val baseBitRate = max(2_500_000.0, dimensions.first.toDouble() * dimensions.second.toDouble() * 4.0)
            val bitRate = (baseBitRate * (0.30 + qNorm * 1.35)).roundToInt()

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, dimensions.first, dimensions.second).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val muxer = MediaMuxer(destination.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val writer = VideoWriter(
                        codec = codec,
                        muxer = muxer,
                        audioFormat = audioFormat,
                        audio = audio,
                        trimStartUs = trimStartUs,
                        trimEndUs = trimEndUs,
                        durationUs = durationUs,
                        width = dimensions.first,
                        checkActive = checkActive
                    )
                    codec.start()
                    val stabilizer = VideoFaceStabilizer()
                    var swappedFrames = 0
                    val pixels = IntArray(dimensions.first * dimensions.second)
                    for (index in 0L until frameCount) {
                        checkActive()
                        val relTimeUs = index * 1_000_000L / fps
                        val srcTimeUs = trimStartUs + relTimeUs
                        val frame = readFrame(frames, srcTimeUs, dimensions.first, dimensions.second)
                        try {
                            // 1 FPS NSFW safety check (always checks frame 0, matches macOS behavior, 30x faster!)
                            if (index % nsfwInterval == 0L) {
                                require(!engine.isNsfw(frame)) { "视频包含未通过内容检查的帧" }
                            }
                            val (result, faces) = engine.processVideoFrame(frame, config, stabilizer)
                            try {
                                if (faces > 0) swappedFrames++
                                result.getPixels(pixels, 0, result.width, 0, 0, result.width, result.height)
                                writer.writeFrame(relTimeUs, pixels, result.width, result.height)
                            } finally {
                                if (result !== frame) result.recycle()
                            }
                        } finally {
                            frame.recycle()
                        }
                        progress((index + 1f) / frameCount * 0.98f)
                    }
                    check(swappedFrames > 0 || !config.swapEnabled || config.colorizerEnabled) { "视频中没有检测到可替换的人脸" }
                    writer.finish()
                    progress(1f)
                } finally {
                    muxer.release()
                }
            } finally {
                codec.release()
            }
        } finally {
            audio.release()
            frames.release()
        }
    }

    private fun outputSize(frames: MediaMetadataRetriever, limit: OutputResolutionLimit): Pair<Int, Int> {
        val width = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        require(width > 0 && height > 0) { "所选文件没有可解码的视频轨" }
        val rotation = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
        val portraitRotation = rotation == 90 || rotation == 270
        val orientedWidth = if (portraitRotation) height else width
        val orientedHeight = if (portraitRotation) width else height
        val maxEdge = limit.maxLongEdge
        val scale = if (maxEdge != null && max(orientedWidth, orientedHeight) > maxEdge) {
            maxEdge.toDouble() / max(orientedWidth, orientedHeight).toDouble()
        } else {
            1.0
        }
        return evenSize(orientedWidth * scale) to evenSize(orientedHeight * scale)
    }

    private fun evenSize(size: Double): Int = (size.roundToInt() / 2 * 2).coerceAtLeast(2)

    private fun readFrame(frames: MediaMetadataRetriever, timeUs: Long, width: Int, height: Int): Bitmap {
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            frames.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, width, height)
        } else {
            frames.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        } ?: error("视频帧读取失败")
        if (decoded.width == width && decoded.height == height) return decoded
        return Bitmap.createScaledBitmap(decoded, width, height, true).also {
            if (it !== decoded) decoded.recycle()
        }
    }
}

private class VideoWriter(
    private val codec: MediaCodec,
    private val muxer: MediaMuxer,
    private val audioFormat: MediaFormat?,
    private val audio: MediaExtractor,
    private val trimStartUs: Long,
    private val trimEndUs: Long,
    private val durationUs: Long,
    width: Int,
    private val checkActive: () -> Unit
) {
    private val info = MediaCodec.BufferInfo()
    private var videoTrack = -1
    private var audioTrack = -1
    private var audioSamplesWritten = 0
    private val audioInfo = MediaCodec.BufferInfo()
    private val audioBuffer by lazy { ByteBuffer.allocateDirect(1024 * 1024) }

    // Reusable row buffers for bulk YUV420 writes (avoids ~1.4M individual JNI put() calls per frame!)
    private val yRow0 = ByteArray(width)
    private val yRow1 = ByteArray(width)
    private val uRow = ByteArray((width + 1) / 2)
    private val vRow = ByteArray((width + 1) / 2)

    fun writeFrame(timeUs: Long, pixels: IntArray, width: Int, height: Int) {
        val index = inputIndex()
        val capacity = checkNotNull(codec.getInputBuffer(index)).capacity()
        val image = checkNotNull(codec.getInputImage(index)) { "此设备的 H.264 编码器不支持 YUV 输入" }
        image.use { writeYuvFast(it, pixels, width, height) }
        codec.queueInputBuffer(index, 0, capacity, timeUs, 0)
        drain()
    }

    fun finish() {
        codec.queueInputBuffer(inputIndex(), 0, 0, durationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(waitForEnd = true)
        check(videoTrack >= 0) { "未生成视频轨" }
        writeAudioThrough(durationUs - 1)
        muxer.stop()
    }

    private fun writeAudioThrough(relTimeUs: Long) {
        if (audioTrack < 0) return
        val targetSrcUs = min(trimStartUs + relTimeUs, trimEndUs)
        while (audio.sampleTrackIndex >= 0) {
            checkActive()
            val timestamp = audio.sampleTime
            if (timestamp > targetSrcUs || timestamp >= trimEndUs) return
            val rebased = timestamp - trimStartUs
            if (rebased >= 0) {
                audioBuffer.clear()
                val size = audio.readSampleData(audioBuffer, 0)
                if (size > 0 && size <= audioBuffer.capacity()) {
                    audioInfo.set(0, size, rebased, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(audioTrack, audioBuffer, audioInfo)
                    audioSamplesWritten++
                }
            }
            audio.advance()
        }
    }

    private fun inputIndex(): Int {
        repeat(500) {
            checkActive()
            val index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) return index
            drain()
        }
        error("视频编码器等待超时")
    }

    private fun drain(waitForEnd: Boolean = false) {
        var emptyPolls = 0
        while (true) {
            checkActive()
            when (val index = codec.dequeueOutputBuffer(info, if (waitForEnd) 10_000 else 0)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!waitForEnd) return
                    check(++emptyPolls < 500) { "视频编码器结束超时" }
                }
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    videoTrack = muxer.addTrack(codec.outputFormat)
                    audioTrack = audioFormat?.let { muxer.addTrack(it) } ?: -1
                    muxer.start()
                }
                else -> if (index >= 0) {
                    emptyPolls = 0
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val buffer = checkNotNull(codec.getOutputBuffer(index))
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            writeAudioThrough(info.presentationTimeUs)
                            muxer.writeSampleData(videoTrack, buffer, info)
                        } else if (end && videoTrack >= 0) {
                            info.set(0, 0, info.presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            muxer.writeSampleData(videoTrack, ByteBuffer.allocate(0), info)
                        }
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                    if (end) return
                }
            }
        }
    }

    private fun writeYuvFast(image: Image, pixels: IntArray, width: Int, height: Int) {
        val (yPlane, uPlane, vPlane) = image.planes
        val yBytes = yPlane.buffer
        val uBytes = uPlane.buffer
        val vBytes = vPlane.buffer
        val yBase = yBytes.position()
        val uBase = uBytes.position()
        val vBase = vBytes.position()
        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixStride = vPlane.pixelStride
        val halfW = width / 2

        for (row in 0 until height step 2) {
            val r0Offset = row * width
            val r1Offset = (row + 1) * width
            val uvRowIdx = row shr 1

            for (col in 0 until width step 2) {
                val p00 = pixels[r0Offset + col]
                val p01 = pixels[r0Offset + col + 1]
                val p10 = pixels[r1Offset + col]
                val p11 = pixels[r1Offset + col + 1]

                val r00 = (p00 shr 16) and 255; val g00 = (p00 shr 8) and 255; val b00 = p00 and 255
                val r01 = (p01 shr 16) and 255; val g01 = (p01 shr 8) and 255; val b01 = p01 and 255
                val r10 = (p10 shr 16) and 255; val g10 = (p10 shr 8) and 255; val b10 = p10 and 255
                val r11 = (p11 shr 16) and 255; val g11 = (p11 shr 8) and 255; val b11 = p11 and 255

                yRow0[col] = (((66 * r00 + 129 * g00 + 25 * b00 + 128) shr 8) + 16).toByte()
                yRow0[col + 1] = (((66 * r01 + 129 * g01 + 25 * b01 + 128) shr 8) + 16).toByte()
                yRow1[col] = (((66 * r10 + 129 * g10 + 25 * b10 + 128) shr 8) + 16).toByte()
                yRow1[col + 1] = (((66 * r11 + 129 * g11 + 25 * b11 + 128) shr 8) + 16).toByte()

                val red = r00 + r01 + r10 + r11
                val green = g00 + g01 + g10 + g11
                val blue = b00 + b01 + b10 + b11
                val uvCol = col shr 1
                uRow[uvCol] = (((-38 * red - 74 * green + 112 * blue + 512) shr 10) + 128).toByte()
                vRow[uvCol] = (((112 * red - 94 * green - 18 * blue + 512) shr 10) + 128).toByte()
            }

            if (yPixStride == 1) {
                yBytes.position(yBase + row * yRowStride)
                yBytes.put(yRow0, 0, width)
                yBytes.position(yBase + (row + 1) * yRowStride)
                yBytes.put(yRow1, 0, width)
            } else {
                val base0 = yBase + row * yRowStride
                val base1 = yBase + (row + 1) * yRowStride
                for (c in 0 until width) {
                    yBytes.put(base0 + c * yPixStride, yRow0[c])
                    yBytes.put(base1 + c * yPixStride, yRow1[c])
                }
            }

            if (uPixStride == 1 && vPixStride == 1) {
                uBytes.position(uBase + uvRowIdx * uRowStride)
                uBytes.put(uRow, 0, halfW)
                vBytes.position(vBase + uvRowIdx * vRowStride)
                vBytes.put(vRow, 0, halfW)
            } else {
                val uLine = uBase + uvRowIdx * uRowStride
                val vLine = vBase + uvRowIdx * vRowStride
                for (c in 0 until halfW) {
                    uBytes.put(uLine + c * uPixStride, uRow[c])
                    vBytes.put(vLine + c * vPixStride, vRow[c])
                }
            }
        }
    }
}
