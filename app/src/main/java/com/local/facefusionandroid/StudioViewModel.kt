package com.local.facefusionandroid

import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.local.facefusionandroid.engine.ComputeBackend
import com.local.facefusionandroid.engine.FaceSelector
import com.local.facefusionandroid.engine.ProcessConfig
import com.local.facefusionandroid.engine.QnnSwapEngine
import com.local.facefusionandroid.engine.VideoSwapExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

data class StudioUiState(
    val config: ProcessConfig = ProcessConfig(),
    val modelsReady: Boolean = false,
    val isInitializingModels: Boolean = false,
    val modelsPathHint: String = "",
    val sourceFace: Bitmap? = null,
    val sourceFaceValid: Boolean = false,
    val targetPhoto: Bitmap? = null,
    val resultPhoto: Bitmap? = null,
    val showOriginalPhoto: Boolean = false,
    val isProcessingPhoto: Boolean = false,
    val targetVideoUri: Uri? = null,
    val videoProgress: Float? = null,
    val videoStatus: String? = null,
    val resultVideoUri: Uri? = null,
    val isSavingVideo: Boolean = false,
    val isPreparingSource: Boolean = false,
    val nsfwAlert: String? = null,
    val statusMessage: String = "请选择一张参考人脸照片与目标照片"
)

class StudioViewModel(application: Application) : AndroidViewModel(application) {
    private val engine = QnnSwapEngine(application)
    private var videoResult: File? = null
    private var videoJob: Job? = null
    private val _uiState = MutableStateFlow(StudioUiState())
    val uiState: StateFlow<StudioUiState> = _uiState

    init {
        initializeModels()
    }

    private fun initializeModels() {
        if (engine.hasAllRequiredModels()) {
            refreshModels()
            return
        }
        _uiState.update { it.copy(isInitializingModels = true) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { engine.ensureBundledModelsExtracted() }
            val ready = engine.hasAllRequiredModels()
            _uiState.update {
                it.copy(
                    modelsReady = ready,
                    isInitializingModels = false,
                    modelsPathHint = engine.modelsDir.absolutePath
                )
            }
        }
    }

    fun refreshModels() {
        val ready = engine.hasAllRequiredModels()
        _uiState.update {
            it.copy(
                modelsReady = ready,
                modelsPathHint = engine.modelsDir.absolutePath,
                statusMessage = if (ready) {
                    "幻颜引擎就绪 · HyperSwap 1A 256"
                } else {
                    "未检测到本地模型，请点击下方「导入模型」或通过电脑推送"
                }
            )
        }
    }

    fun importModelFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _uiState.update { it.copy(statusMessage = "正在导入 ${uris.size} 个模型文件...") }
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = getApplication<Application>().contentResolver
            var imported = 0
            for (uri in uris) {
                val fileName = queryFileName(uri) ?: continue
                if (!fileName.endsWith(".onnx", ignoreCase = true)) continue
                val dest = File(engine.modelsDir, fileName)
                resolver.openInputStream(uri)?.use { inp ->
                    FileOutputStream(dest).use { out -> inp.copyTo(out) }
                }
                imported++
            }
            refreshModels()
            _uiState.update {
                it.copy(statusMessage = if (imported > 0) "成功导入 $imported 个模型文件" else "未选择有效的 .onnx 模型文件")
            }
        }
    }

    private fun queryFileName(uri: Uri): String? {
        val resolver = getApplication<Application>().contentResolver
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment
    }

    fun setBackend(b: ComputeBackend) = _uiState.update { it.copy(config = it.config.copy(backend = b)) }
    fun setFaceSelector(s: FaceSelector) = _uiState.update { it.copy(config = it.config.copy(faceSelector = s)) }
    fun setProtectVideoGlasses(enabled: Boolean) = _uiState.update {
        it.copy(config = it.config.copy(protectVideoGlasses = enabled))
    }

    fun toggleCompareOriginal(v: Boolean) = _uiState.update { it.copy(showOriginalPhoto = v) }
    fun dismissNsfwAlert() = _uiState.update { it.copy(nsfwAlert = null) }

    fun setSourceFace(uri: Uri) {
        if (_uiState.value.videoProgress != null || _uiState.value.isPreparingSource) return
        _uiState.update { it.copy(isPreparingSource = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                prepareSourceFace(uri)
            } finally {
                _uiState.update { it.copy(isPreparingSource = false) }
            }
        }
    }

    private fun prepareSourceFace(uri: Uri) {
        val bmp = decodeRotatedBitmap(uri, maxDim = 1600) ?: return
        if (runCatching { engine.isNsfw(bmp) }.getOrDefault(false)) {
            bmp.recycle()
            _uiState.update { it.copy(nsfwAlert = "检测到参考照片包含不适内容（NSFW），已自动拦截。") }
            return
        }
        _uiState.update { it.copy(sourceFace = bmp, sourceFaceValid = false, statusMessage = "正在提取参考人脸特征...") }
        try {
            val ok = engine.setSourceBitmap(bmp)
            _uiState.update {
                it.copy(
                    sourceFaceValid = ok,
                    statusMessage = if (ok) "参考人脸特征已就绪" else "未在照片中检测到清晰人脸，请换一张正面照"
                )
            }
        } catch (e: Throwable) {
            _uiState.update { it.copy(statusMessage = "特征提取失败：${e.message}") }
        }
    }

    fun clearSourceFace() {
        engine.clearSource()
        _uiState.update { it.copy(sourceFace = null, sourceFaceValid = false, statusMessage = "已清空参考人脸") }
    }

    fun loadTargetPhoto(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = decodeRotatedBitmap(uri, maxDim = 2400) ?: return@launch
            if (runCatching { engine.isNsfw(bmp) }.getOrDefault(false)) {
                bmp.recycle()
                _uiState.update {
                    it.copy(
                        targetPhoto = null,
                        resultPhoto = null,
                        nsfwAlert = "检测到目标照片包含不适内容（NSFW），已自动拦截。"
                    )
                }
                return@launch
            }
            _uiState.update {
                it.copy(
                    targetPhoto = bmp,
                    resultPhoto = null,
                    showOriginalPhoto = false,
                    statusMessage = "已载入目标照片 (${bmp.width}×${bmp.height})"
                )
            }
        }
    }

    fun processPhoto() {
        val target = _uiState.value.targetPhoto ?: return
        val cfg = _uiState.value.config
        if (_uiState.value.isProcessingPhoto || _uiState.value.videoProgress != null) return

        _uiState.update { it.copy(isProcessingPhoto = true, statusMessage = "正在推理（${cfg.backend.shortTag}）...") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val t0 = System.currentTimeMillis()
                val (outBmp, faceCount) = engine.processBitmap(target, cfg)
                val ms = System.currentTimeMillis() - t0
                _uiState.update {
                    it.copy(
                        resultPhoto = outBmp,
                        showOriginalPhoto = false,
                        isProcessingPhoto = false,
                        statusMessage = "完成！检测到 $faceCount 张人脸 · 耗时 ${ms} ms（${engine.getLastBackendNote()}）"
                    )
                }
            } catch (e: Throwable) {
                _uiState.update { it.copy(isProcessingPhoto = false, statusMessage = "处理失败：${e.message}") }
            }
        }
    }

    fun selectVideo(uri: Uri) {
        if (_uiState.value.videoProgress != null || _uiState.value.isSavingVideo) return
        videoResult?.delete()
        videoResult = null
        _uiState.update {
            it.copy(targetVideoUri = uri, resultVideoUri = null, videoStatus = null)
        }
    }

    fun processVideo() {
        val uri = _uiState.value.targetVideoUri ?: return
        val state = _uiState.value
        if (!state.modelsReady || !state.sourceFaceValid || state.isPreparingSource ||
            state.isProcessingPhoto || state.videoProgress != null || state.isSavingVideo) return

        val context = getApplication<Application>()
        val config = state.config.copy(faceSelector = FaceSelector.LARGEST)
        _uiState.update { it.copy(videoProgress = 0f, videoStatus = "正在准备视频…") }
        videoJob = viewModelScope.launch {
            var temporaryFile: File? = null
            try {
                val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val file = File.createTempFile("morphoface-video-", ".mp4", context.cacheDir)
                    temporaryFile = file
                    VideoSwapExporter(context, engine).export(uri, file, config, { ensureActive() }) { progress ->
                        _uiState.update { it.copy(videoProgress = progress, videoStatus = "正在处理视频…") }
                    }
                    file
                }
                videoResult?.delete()
                videoResult = result
                temporaryFile = null
                _uiState.update { it.copy(resultVideoUri = Uri.fromFile(result), videoStatus = null) }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(videoStatus = "已取消视频处理") }
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(videoStatus = "视频处理失败：${e.message ?: "未知错误"}") }
            } finally {
                temporaryFile?.delete()
                _uiState.update { it.copy(videoProgress = null) }
            }
        }
    }

    fun cancelVideo() {
        videoJob?.cancel()
    }

    fun saveVideoToGallery() {
        val result = videoResult ?: return
        if (_uiState.value.isSavingVideo || _uiState.value.videoProgress != null) return
        _uiState.update { it.copy(isSavingVideo = true, videoStatus = "正在保存到相册…") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val name = "MorphoFace_${System.currentTimeMillis()}.mp4"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    saveVideoWithMediaStore(result, name)
                } else {
                    saveLegacyVideo(result, name)
                }
                _uiState.update { it.copy(videoStatus = "已保存到相册") }
            } catch (e: Exception) {
                _uiState.update { it.copy(videoStatus = "保存失败：${e.message ?: "未知错误"}") }
            } finally {
                _uiState.update { it.copy(isSavingVideo = false) }
            }
        }
    }

    fun reportVideoSavePermissionDenied() {
        _uiState.update { it.copy(videoStatus = "请允许存储权限后再保存到相册") }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun saveVideoWithMediaStore(result: File, name: String) {
        val resolver = getApplication<Application>().contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/MorphoFace")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val destination = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("无法在相册创建视频")
        try {
            val output = resolver.openOutputStream(destination) ?: error("无法打开相册视频")
            output.use { out -> result.inputStream().use { it.copyTo(out) } }
            val published = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            check(resolver.update(destination, published, null, null) > 0) { "无法发布相册视频" }
        } catch (error: Exception) {
            runCatching { resolver.delete(destination, null, null) }
            throw error
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyVideo(result: File, name: String) {
        val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MorphoFace")
        check(directory.isDirectory || directory.mkdirs()) { "无法创建相册目录" }
        val pending = File.createTempFile(".morphoface-", ".tmp", directory)
        val destination = File(directory, name)
        try {
            result.copyTo(pending, overwrite = true)
            check(pending.renameTo(destination)) { "无法保存相册视频" }
        } finally {
            pending.delete()
        }
        MediaScannerConnection.scanFile(getApplication<Application>(), arrayOf(destination.absolutePath),
            arrayOf("video/mp4"), null)
    }

    fun saveResultPhotoToGallery() {
        val bmp = _uiState.value.resultPhoto ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resolver = getApplication<Application>().contentResolver
                val name = "MorphoFace_${System.currentTimeMillis()}.png"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MorphoFace")
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建相册文件")
                resolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                _uiState.update { it.copy(statusMessage = "已保存到系统相册：Pictures/MorphoFace/$name") }
            } catch (e: Throwable) {
                _uiState.update { it.copy(statusMessage = "保存失败：${e.message}") }
            }
        }
    }

    private fun decodeRotatedBitmap(uri: Uri, maxDim: Int): Bitmap? {
        val resolver = getApplication<Application>().contentResolver
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) } ?: return null

        val orientation = resolver.openInputStream(uri)?.use {
            runCatching { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
                .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL

        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return raw
        val m = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    override fun onCleared() {
        super.onCleared()
        videoResult?.delete()
        val job = videoJob
        if (job?.isCompleted == false) job.invokeOnCompletion { engine.release() }
        else engine.release()
    }
}
