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
import kotlin.math.roundToInt

/** A frame-at-a-time exporter for SDR clips. */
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
            val durationMs = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: error("无法读取视频时长")
            require(durationMs in 1..Long.MAX_VALUE / 30_000) { "视频时长无效" }
            val dimensions = outputSize(frames)
            val audioTrack = (0 until audio.trackCount).firstOrNull {
                audio.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            val audioFormat = audioTrack?.let { audio.getTrackFormat(it) }
            require(audioFormat == null || audioFormat.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC) {
                "暂只支持 AAC 音轨，请先将视频转换为 H.264 / AAC MP4"
            }
            if (audioTrack != null) audio.selectTrack(audioTrack)

            val fps = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0 }?.roundToInt()?.coerceIn(1, 30) ?: 30
            val durationUs = durationMs * 1000
            val frameCount = (durationMs * fps + 999) / 1000
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, dimensions.first, dimensions.second).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val muxer = MediaMuxer(destination.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val writer = VideoWriter(codec, muxer, audioFormat, audio, durationUs, checkActive)
                    codec.start()
                    val stabilizer = VideoFaceStabilizer()
                    var swappedFrames = 0
                    val pixels = IntArray(dimensions.first * dimensions.second)
                    for (index in 0L until frameCount) {
                        checkActive()
                        val timeUs = index * 1_000_000L / fps
                        val frame = readFrame(frames, timeUs, dimensions.first, dimensions.second)
                        try {
                            require(!engine.isNsfw(frame)) { "视频包含未通过内容检查的帧" }
                            val (result, faces) = engine.processVideoFrame(frame, config, stabilizer)
                            try {
                                if (faces > 0) swappedFrames++
                                result.getPixels(pixels, 0, result.width, 0, 0, result.width, result.height)
                                writer.writeFrame(timeUs, pixels, result.width, result.height)
                            } finally {
                                if (result !== frame) result.recycle()
                            }
                        } finally {
                            frame.recycle()
                        }
                        progress((index + 1f) / frameCount * 0.98f)
                    }
                    check(swappedFrames > 0) { "视频中没有检测到可替换的人脸" }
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

    private fun outputSize(frames: MediaMetadataRetriever): Pair<Int, Int> {
        val width = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val height = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        require(width > 0 && height > 0) { "所选文件没有可解码的视频轨" }
        val rotation = frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
        val portraitRotation = rotation == 90 || rotation == 270
        val orientedWidth = if (portraitRotation) height else width
        val orientedHeight = if (portraitRotation) width else height
        val scale = minOf(1.0, 1280.0 / maxOf(width, height), 720.0 / minOf(width, height))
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
    private val durationUs: Long,
    private val checkActive: () -> Unit
) {
    private val info = MediaCodec.BufferInfo()
    private var videoTrack = -1
    private var audioTrack = -1
    private var audioSamplesWritten = 0
    private val audioInfo = MediaCodec.BufferInfo()
    private val audioBuffer by lazy { ByteBuffer.allocateDirect(1024 * 1024) }

    fun writeFrame(timeUs: Long, pixels: IntArray, width: Int, height: Int) {
        val index = inputIndex()
        val capacity = checkNotNull(codec.getInputBuffer(index)).capacity()
        val image = checkNotNull(codec.getInputImage(index)) { "此设备的 H.264 编码器不支持 YUV 输入" }
        image.use { writeYuv(it, pixels, width, height) }
        codec.queueInputBuffer(index, 0, capacity, timeUs, 0)
        drain()
    }

    fun finish() {
        codec.queueInputBuffer(inputIndex(), 0, 0, durationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(waitForEnd = true)
        check(videoTrack >= 0) { "未生成视频轨" }
        writeAudioThrough(durationUs - 1)
        check(audioFormat == null || audioSamplesWritten > 0) {
            "无法保留原视频声音，已停止导出"
        }
        muxer.stop()
    }

    private fun writeAudioThrough(timeUs: Long) {
        if (audioTrack < 0) return
        while (audio.sampleTrackIndex >= 0) {
            checkActive()
            val timestamp = audio.sampleTime
            if (timestamp > timeUs || timestamp >= durationUs) return
            // A source may include negative-time audio priming samples before playback.
            if (timestamp >= 0) {
                audioBuffer.clear()
                val size = audio.readSampleData(audioBuffer, 0)
                check(size > 0 && size <= audioBuffer.capacity()) { "原视频音轨读取失败" }
                audioInfo.set(0, size, timestamp, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(audioTrack, audioBuffer, audioInfo)
                audioSamplesWritten++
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
                            // An empty EOS sample sets the final video sample's duration.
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

    private fun writeYuv(image: Image, pixels: IntArray, width: Int, height: Int) {
        val (yPlane, uPlane, vPlane) = image.planes
        val yBytes = yPlane.buffer
        val uBytes = uPlane.buffer
        val vBytes = vPlane.buffer
        val yOffset = yBytes.position()
        val uOffset = uBytes.position()
        val vOffset = vBytes.position()
        for (row in 0 until height step 2) {
            for (column in 0 until width step 2) {
                var red = 0
                var green = 0
                var blue = 0
                for (dy in 0..1) {
                    for (dx in 0..1) {
                        val rgb = pixels[(row + dy) * width + column + dx]
                        val r = rgb shr 16 and 255
                        val g = rgb shr 8 and 255
                        val b = rgb and 255
                        red += r
                        green += g
                        blue += b
                        val luma = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                        yBytes.put(yOffset + (row + dy) * yPlane.rowStride + (column + dx) * yPlane.pixelStride, luma.toByte())
                    }
                }
                val u = ((-38 * red - 74 * green + 112 * blue + 512) shr 10) + 128
                val v = ((112 * red - 94 * green - 18 * blue + 512) shr 10) + 128
                uBytes.put(uOffset + row / 2 * uPlane.rowStride + column / 2 * uPlane.pixelStride, u.toByte())
                vBytes.put(vOffset + row / 2 * vPlane.rowStride + column / 2 * vPlane.pixelStride, v.toByte())
            }
        }
    }
}
