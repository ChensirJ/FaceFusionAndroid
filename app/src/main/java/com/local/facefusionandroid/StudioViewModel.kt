package com.local.facefusionandroid

import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.local.facefusionandroid.engine.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class StudioUiState(
    val workspaceScope: PresetScope = PresetScope.PHOTO,
    val config: ProcessConfig = ProcessConfig(),
    val presets: List<ScenarioPreset> = emptyList(),
    val selectedPhotoPresetId: String = "builtin.photo.standard",
    val selectedVideoPresetId: String = "builtin.video.standard",
    val modelsReady: Boolean = false,
    val isInitializingModels: Boolean = false,
    val modelsPathHint: String = "",
    val sourceFaces: List<Bitmap> = emptyList(),
    val validSourceCount: Int = 0,
    val sourceDiagnostic: String? = null,
    val targetReferenceFace: Bitmap? = null,
    val targetReferenceValid: Boolean = false,
    val targetPhoto: Bitmap? = null,
    val resultPhoto: Bitmap? = null,
    val showOriginalPhoto: Boolean = false,
    val isProcessingPhoto: Boolean = false,
    val targetVideoUri: Uri? = null,
    val videoDurationSec: Float = 0f,
    val videoProgress: Float? = null,
    val videoStatus: String? = null,
    val resultVideoUri: Uri? = null,
    val isSavingVideo: Boolean = false,
    val isPreparingSource: Boolean = false,
    val nsfwAlert: String? = null,
    val statusMessage: String = "请选择一张或多张参考人脸照片"
) {
    val sourceFace: Bitmap? get() = sourceFaces.firstOrNull()
    val sourceFaceValid: Boolean get() = validSourceCount > 0
    val activePresets: List<ScenarioPreset> get() = presets.filter { it.scope == workspaceScope }
    val selectedPresetId: String
        get() = if (workspaceScope == PresetScope.PHOTO) selectedPhotoPresetId else selectedVideoPresetId
    val selectedPreset: ScenarioPreset?
        get() = activePresets.firstOrNull { it.id == selectedPresetId } ?: activePresets.firstOrNull()
}

class StudioViewModel(application: Application) : AndroidViewModel(application) {
    private val engine = QnnSwapEngine(application)
    private val presetManager = PresetManager(application)
    private var videoResult: File? = null
    private var videoJob: Job? = null
    private val _uiState = MutableStateFlow(
        StudioUiState(presets = PresetManager.builtInPresets() + presetManager.loadUserPresets())
    )
    val uiState: StateFlow<StudioUiState> = _uiState

    init {
        initializeModels()
    }

    private fun initializeModels() {
        val hasDeOldify = File(engine.modelsDir, "deoldify_artistic.onnx").exists()
        if (engine.hasAllRequiredModels() && hasDeOldify) {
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

    // MARK: - Unified Config & Scenario Presets

    fun updateConfig(mutate: (ProcessConfig) -> ProcessConfig) {
        _uiState.update { it.copy(config = mutate(it.config)) }
    }

    fun setBackend(b: ComputeBackend) = updateConfig { it.copy(backend = b) }
    fun setProtectVideoGlasses(enabled: Boolean) = updateConfig { it.copy(protectVideoGlasses = enabled) }
    fun toggleCompareOriginal(v: Boolean) = _uiState.update { it.copy(showOriginalPhoto = v) }
    fun dismissNsfwAlert() = _uiState.update { it.copy(nsfwAlert = null) }

    fun setWorkspaceScope(scope: PresetScope) {
        if (_uiState.value.workspaceScope == scope) return
        val targetId = if (scope == PresetScope.PHOTO) _uiState.value.selectedPhotoPresetId else _uiState.value.selectedVideoPresetId
        val preset = _uiState.value.presets.firstOrNull { it.scope == scope && it.id == targetId }
            ?: _uiState.value.presets.firstOrNull { it.scope == scope }
        _uiState.update { st ->
            st.copy(
                workspaceScope = scope,
                config = preset?.config?.copy(backend = st.config.backend) ?: st.config
            )
        }
    }

    fun applyPreset(preset: ScenarioPreset) {
        _uiState.update { st ->
            st.copy(
                selectedPhotoPresetId = if (preset.scope == PresetScope.PHOTO) preset.id else st.selectedPhotoPresetId,
                selectedVideoPresetId = if (preset.scope == PresetScope.VIDEO) preset.id else st.selectedVideoPresetId,
                config = preset.config.copy(backend = st.config.backend),
                statusMessage = "已应用${preset.scope.label}预设：${preset.name}"
            )
        }
    }

    fun saveNewPreset(name: String, note: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val scope = _uiState.value.workspaceScope
        val preset = ScenarioPreset(
            id = "user.${UUID.randomUUID()}",
            name = trimmed,
            note = note.trim().ifEmpty { "自定义${scope.label}场景预设" },
            scope = scope,
            isBuiltIn = false,
            config = _uiState.value.config
        )
        val updated = _uiState.value.presets + preset
        presetManager.saveUserPresets(updated)
        _uiState.update { st ->
            st.copy(
                presets = updated,
                selectedPhotoPresetId = if (scope == PresetScope.PHOTO) preset.id else st.selectedPhotoPresetId,
                selectedVideoPresetId = if (scope == PresetScope.VIDEO) preset.id else st.selectedVideoPresetId,
                statusMessage = "已保存${scope.label}预设：$trimmed"
            )
        }
    }

    fun updateSelectedPreset() {
        val currentId = _uiState.value.selectedPresetId
        val list = _uiState.value.presets.toMutableList()
        val idx = list.indexOfFirst { it.id == currentId && !it.isBuiltIn }
        if (idx < 0) return
        list[idx] = list[idx].copy(config = _uiState.value.config)
        presetManager.saveUserPresets(list)
        _uiState.update {
            it.copy(presets = list, statusMessage = "已覆盖更新预设：${list[idx].name}")
        }
    }

    fun deleteSelectedPreset() {
        val scope = _uiState.value.workspaceScope
        val currentId = _uiState.value.selectedPresetId
        val list = _uiState.value.presets.toMutableList()
        val idx = list.indexOfFirst { it.id == currentId && !it.isBuiltIn }
        if (idx < 0) return
        val removedName = list.removeAt(idx).name
        presetManager.saveUserPresets(list)
        val fallback = list.firstOrNull { it.scope == scope }?.id
            ?: if (scope == PresetScope.PHOTO) "builtin.photo.standard" else "builtin.video.standard"
        _uiState.update { st ->
            st.copy(
                presets = list,
                selectedPhotoPresetId = if (scope == PresetScope.PHOTO) fallback else st.selectedPhotoPresetId,
                selectedVideoPresetId = if (scope == PresetScope.VIDEO) fallback else st.selectedVideoPresetId,
                statusMessage = "已删除预设：$removedName"
            )
        }
    }

    fun resetAllSettings() {
        val scope = _uiState.value.workspaceScope
        val stdId = if (scope == PresetScope.PHOTO) "builtin.photo.standard" else "builtin.video.standard"
        val std = _uiState.value.presets.firstOrNull { it.id == stdId }
        if (std != null) {
            applyPreset(std)
        } else {
            updateConfig { ProcessConfig(backend = it.backend) }
        }
        _uiState.update { it.copy(statusMessage = "已重置${scope.label}参数为默认值") }
    }

    fun exportSelectedPresetToUri(uri: Uri) {
        val preset = _uiState.value.selectedPreset?.copy(config = _uiState.value.config) ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val json = PresetManager.presetToJson(preset).toString(2)
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                }
                _uiState.update { it.copy(statusMessage = "已导出预设：${preset.name}") }
            }.onFailure { e ->
                _uiState.update { it.copy(statusMessage = "导出预设失败：${e.message}") }
            }
        }
    }

    fun importPresetFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val text = getApplication<Application>().contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(Charsets.UTF_8)
                } ?: error("无法读取预设文件")
                val scope = _uiState.value.workspaceScope
                val imported = PresetManager.presetFromJson(JSONObject(text), forceNewId = true, fallbackScope = scope)
                val updated = _uiState.value.presets + imported
                presetManager.saveUserPresets(updated)
                _uiState.update { st ->
                    st.copy(
                        presets = updated,
                        workspaceScope = imported.scope,
                        selectedPhotoPresetId = if (imported.scope == PresetScope.PHOTO) imported.id else st.selectedPhotoPresetId,
                        selectedVideoPresetId = if (imported.scope == PresetScope.VIDEO) imported.id else st.selectedVideoPresetId,
                        config = imported.config.copy(backend = st.config.backend),
                        statusMessage = "已导入并应用${imported.scope.label}预设：${imported.name}"
                    )
                }
            }.onFailure { e ->
                _uiState.update { it.copy(statusMessage = "导入预设失败：${e.message}") }
            }
        }
    }

    // MARK: - Multi-Source Reference Faces

    fun addSourceFaces(uris: List<Uri>) {
        if (uris.isEmpty() || _uiState.value.videoProgress != null || _uiState.value.isPreparingSource) return
        _uiState.update { it.copy(isPreparingSource = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val backend = _uiState.value.config.backend
                engine.setBackend(backend)
                val added = ArrayList<Bitmap>()
                var blocked = 0
                for (uri in uris) {
                    val bmp = runCatching { decodeRotatedBitmap(uri, maxDim = 1600) }.getOrNull() ?: continue
                    if (runCatching { engine.isNsfw(bmp) }.getOrDefault(false)) {
                        bmp.recycle()
                        blocked++
                        continue
                    }
                    added.add(bmp)
                }
                if (blocked > 0 && added.isEmpty()) {
                    _uiState.update { it.copy(nsfwAlert = "检测到参考照片包含不适内容（NSFW），已自动拦截。") }
                    return@launch
                }
                if (added.isEmpty()) {
                    _uiState.update { it.copy(sourceDiagnostic = "无法读取参考照片，请选本地原图") }
                    return@launch
                }
                val combined = _uiState.value.sourceFaces + added
                _uiState.update { it.copy(sourceFaces = combined, statusMessage = "正在提取 ${combined.size} 张参考人脸融合特征...") }
                val valid = engine.setSourceBitmaps(combined)
                val msg = if (valid > 0) "✓ 已融合 $valid 张参考人脸特征" else "未检测到清晰人脸，请换清晰正面照"
                _uiState.update {
                    it.copy(
                        validSourceCount = valid,
                        sourceDiagnostic = if (valid > 0) null else msg,
                        statusMessage = msg
                    )
                }
            } catch (e: Exception) {
                FaceDiagnostics.failure("reference inference", e)
                _uiState.update { it.copy(sourceDiagnostic = "参考人脸处理失败", statusMessage = "参考人脸处理失败：${e.message}") }
            } finally {
                _uiState.update { it.copy(isPreparingSource = false) }
            }
        }
    }

    fun removeSourceFace(index: Int) {
        val current = _uiState.value.sourceFaces
        if (index !in current.indices) return
        val next = current.toMutableList()
        next.removeAt(index)
        _uiState.update { it.copy(sourceFaces = next) }
        viewModelScope.launch(Dispatchers.IO) {
            val valid = if (next.isEmpty()) {
                engine.clearSource(); 0
            } else {
                engine.setSourceBitmaps(next)
            }
            _uiState.update {
                it.copy(
                    validSourceCount = valid,
                    statusMessage = if (valid > 0) "✓ 已融合 $valid 张参考人脸特征" else "已清空参考人脸"
                )
            }
        }
    }

    fun clearSourceFaces() {
        engine.clearSource()
        _uiState.update {
            it.copy(sourceFaces = emptyList(), validSourceCount = 0, sourceDiagnostic = null, statusMessage = "已清空参考人脸")
        }
    }

    // MARK: - Target Reference Face (for FaceSelectorMode.REFERENCE)

    fun setTargetReferenceFace(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = runCatching { decodeRotatedBitmap(uri, maxDim = 1200) }.getOrNull() ?: return@launch
            val ok = engine.setTargetReferenceBitmap(bmp)
            _uiState.update {
                it.copy(
                    targetReferenceFace = bmp,
                    targetReferenceValid = ok,
                    statusMessage = if (ok) "✓ 已锁定目标人物参考人脸" else "目标参考照中未检测到清晰人脸"
                )
            }
        }
    }

    fun clearTargetReferenceFace() {
        engine.clearTargetReference()
        _uiState.update { it.copy(targetReferenceFace = null, targetReferenceValid = false) }
    }

    // MARK: - Photo Studio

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

    // MARK: - Video Studio

    fun selectVideo(uri: Uri) {
        if (_uiState.value.videoProgress != null || _uiState.value.isSavingVideo) return
        videoResult?.delete()
        videoResult = null
        _uiState.update {
            it.copy(targetVideoUri = uri, resultVideoUri = null, videoStatus = null)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val durSec = runCatching {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(getApplication(), uri)
                    (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000f
                } finally {
                    mmr.release()
                }
            }.getOrDefault(0f)
            _uiState.update { st ->
                val cfg = st.config
                val nextCfg = if (durSec > 0.1f && (cfg.trimEndSec <= 0f || cfg.trimEndSec > durSec)) {
                    cfg.copy(trimStartSec = cfg.trimStartSec.coerceAtMost((durSec - 0.1f).coerceAtLeast(0f)), trimEndSec = durSec)
                } else cfg
                st.copy(videoDurationSec = durSec, config = nextCfg)
            }
        }
    }

    fun processVideo() {
        val uri = _uiState.value.targetVideoUri ?: return
        val state = _uiState.value
        val canRun = (state.config.swapEnabled && state.sourceFaceValid) || state.config.colorizerEnabled
        if (!state.modelsReady || !canRun || state.isPreparingSource ||
            state.isProcessingPhoto || state.videoProgress != null || state.isSavingVideo) return

        val context = getApplication<Application>()
        val config = state.config
        _uiState.update { it.copy(videoProgress = 0f, videoStatus = "正在准备视频…") }
        videoJob = viewModelScope.launch {
            var temporaryFile: File? = null
            try {
                val t0 = System.currentTimeMillis()
                val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val file = File.createTempFile("morphoface-video-", ".mp4", context.cacheDir)
                    temporaryFile = file
                    VideoSwapExporter(context, engine).export(uri, file, config, { ensureActive() }) { progress ->
                        _uiState.update { it.copy(videoProgress = progress, videoStatus = "正在处理视频…") }
                    }
                    file
                }
                val sec = (System.currentTimeMillis() - t0) / 1000.0
                videoResult?.delete()
                videoResult = result
                temporaryFile = null
                _uiState.update {
                    it.copy(
                        resultVideoUri = Uri.fromFile(result),
                        videoStatus = String.format("处理完成 · 耗时 %.1f 秒（%s）", sec, engine.getLastBackendNote())
                    )
                }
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
        val cfg = _uiState.value.config
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resolver = getApplication<Application>().contentResolver
                val isJpeg = cfg.photoExportFormat == PhotoExportFormat.JPEG
                val ext = if (isJpeg) "jpg" else "png"
                val mime = if (isJpeg) "image/jpeg" else "image/png"
                val name = "MorphoFace_${System.currentTimeMillis()}.$ext"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MorphoFace")
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建相册文件")
                resolver.openOutputStream(uri)?.use { out ->
                    if (isJpeg) {
                        bmp.compress(Bitmap.CompressFormat.JPEG, cfg.photoExportQuality.coerceIn(50, 100), out)
                    } else {
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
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

        val m = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            }
        }
        if (m.isIdentity) return raw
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
