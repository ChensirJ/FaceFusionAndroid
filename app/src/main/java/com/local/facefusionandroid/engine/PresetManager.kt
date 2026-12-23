package com.local.facefusionandroid.engine

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class PresetScope(val label: String) {
    PHOTO("图片"),
    VIDEO("视频")
}

data class ScenarioPreset(
    val id: String,
    val name: String,
    val note: String,
    val scope: PresetScope,
    val isBuiltIn: Boolean,
    val config: ProcessConfig
)

class PresetManager(context: Context) {
    private val storageFile = File(context.filesDir, "presets.json")

    companion object {
        fun builtInPresets(): List<ScenarioPreset> = listOf(
            // ==================== 图片场景预设 (PHOTO) ====================
            ScenarioPreset(
                id = "builtin.photo.standard",
                name = "默认均衡",
                note = "通用单人图片换脸，速度与画质均衡。",
                scope = PresetScope.PHOTO,
                isBuiltIn = true,
                config = ProcessConfig()
            ),
            ScenarioPreset(
                id = "builtin.photo.portrait",
                name = "自然特写精修",
                note = "肤色光影自动匹配 + 柔和羽化，适合正面肖像特写。",
                scope = PresetScope.PHOTO,
                isBuiltIn = true,
                config = ProcessConfig(
                    swapBlend = 0.96f,
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.65f,
                    maskBlur = 0.36f
                )
            ),
            ScenarioPreset(
                id = "builtin.photo.colorize",
                name = "老照片上色",
                note = "关闭换脸，直接对黑白/泛黄老照片进行 AI 智能上色（无需选参考人脸）。",
                scope = PresetScope.PHOTO,
                isBuiltIn = true,
                config = ProcessConfig(
                    swapEnabled = false,
                    colorizerEnabled = true,
                    colorizerBlend = 1.0f
                )
            ),
            ScenarioPreset(
                id = "builtin.photo.hd_boost",
                name = "高清 512 增强",
                note = "2× Pixel Boost 像素反洗牌增强，大特写细节更锐利。",
                scope = PresetScope.PHOTO,
                isBuiltIn = true,
                config = ProcessConfig(
                    swapPixelBoost = SwapPixelBoost.X512,
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.65f,
                    maskBlur = 0.32f
                )
            ),
            ScenarioPreset(
                id = "builtin.photo.glasses",
                name = "眼镜 / 刘海遮挡",
                note = "开启眼镜区域保护 + 上下边距裁剪，避开刘海与镜框。",
                scope = PresetScope.PHOTO,
                isBuiltIn = true,
                config = ProcessConfig(
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.60f,
                    maskTypes = setOf(FaceMaskType.OVAL, FaceMaskType.BOX),
                    maskBlur = 0.26f,
                    maskPaddingTop = 10,
                    maskPaddingBottom = 6,
                    protectVideoGlasses = true
                )
            ),
            ScenarioPreset(
                id = "builtin.photo.group",
                name = "多人合影",
                note = "替换合照中的全部人脸，自动过滤远景极小人脸。",
                scope = PresetScope.PHOTO,
                isBuiltIn = true,
                config = ProcessConfig(
                    faceSelectorMode = FaceSelectorMode.MANY,
                    faceDetectorScore = 0.35f,
                    minFaceSizeRatio = 0.04f,
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.55f,
                    maskBlur = 0.30f
                )
            ),
            ScenarioPreset(
                id = "builtin.photo.lowlight",
                name = "暗光人像",
                note = "强力 Reinhard 光影肤色迁移 (85%) + 柔和羽化。",
                scope = PresetScope.PHOTO,
                isBuiltIn = true,
                config = ProcessConfig(
                    swapBlend = 0.92f,
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.85f,
                    maskBlur = 0.42f
                )
            ),

            // ==================== 视频场景预设 (VIDEO) ====================
            ScenarioPreset(
                id = "builtin.video.standard",
                name = "默认均衡",
                note = "通用单人视频换脸，720p 速度与画质均衡。",
                scope = PresetScope.VIDEO,
                isBuiltIn = true,
                config = ProcessConfig()
            ),
            ScenarioPreset(
                id = "builtin.video.turns",
                name = "转场 / 频繁转头",
                note = "低置信度阈值保侧脸不断帧 + 低延迟跟手防抖 + 肤色光影匹配。",
                scope = PresetScope.VIDEO,
                isBuiltIn = true,
                config = ProcessConfig(
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.65f,
                    maskBlur = 0.34f,
                    maskScale = 0.96f,
                    faceDetectorScore = 0.28f,
                    temporalSmoothing = 0.15f
                )
            ),
            ScenarioPreset(
                id = "builtin.video.portrait",
                name = "高清口播特写",
                note = "1080p 高码率 + 肤色匹配 + 柔和羽化，适合固定机位口播。",
                scope = PresetScope.VIDEO,
                isBuiltIn = true,
                config = ProcessConfig(
                    swapBlend = 0.96f,
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.65f,
                    maskBlur = 0.36f,
                    temporalSmoothing = 0.40f,
                    outputResolutionLimit = OutputResolutionLimit.P1080,
                    videoQuality = 90
                )
            ),
            ScenarioPreset(
                id = "builtin.video.glasses",
                name = "眼镜 / 刘海防遮挡",
                note = "眼镜区域保护 + 上下边距裁剪，减少眼镜闪烁。",
                scope = PresetScope.VIDEO,
                isBuiltIn = true,
                config = ProcessConfig(
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.60f,
                    maskTypes = setOf(FaceMaskType.OVAL, FaceMaskType.BOX),
                    maskBlur = 0.26f,
                    maskPaddingTop = 10,
                    maskPaddingBottom = 6,
                    protectVideoGlasses = true
                )
            ),
            ScenarioPreset(
                id = "builtin.video.multiperson",
                name = "多人同框视频",
                note = "全部人脸模式，自动过滤远景路人并平衡肤色。",
                scope = PresetScope.VIDEO,
                isBuiltIn = true,
                config = ProcessConfig(
                    faceSelectorMode = FaceSelectorMode.MANY,
                    faceDetectorScore = 0.35f,
                    minFaceSizeRatio = 0.04f,
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.55f,
                    maskBlur = 0.30f
                )
            ),
            ScenarioPreset(
                id = "builtin.video.lowlight",
                name = "暗光 / 复杂光影",
                note = "强力光影迁移 (85%) + 柔和羽化 + 加强防抖。",
                scope = PresetScope.VIDEO,
                isBuiltIn = true,
                config = ProcessConfig(
                    swapBlend = 0.92f,
                    colorTransferEnabled = true,
                    colorTransferStrength = 0.85f,
                    maskBlur = 0.42f,
                    temporalSmoothing = 0.50f
                )
            ),
            ScenarioPreset(
                id = "builtin.video.fast",
                name = "长视频极速 480p",
                note = "限制 480p 与轻量化码率，快速预览或导出长视频。",
                scope = PresetScope.VIDEO,
                isBuiltIn = true,
                config = ProcessConfig(
                    swapPixelBoost = SwapPixelBoost.X256,
                    colorTransferEnabled = false,
                    outputResolutionLimit = OutputResolutionLimit.P480,
                    videoQuality = 70
                )
            ),
            ScenarioPreset(
                id = "builtin.video.colorize",
                name = "老视频上色",
                note = "关闭换脸，直接对黑白老视频逐帧 AI 上色（无需参考人脸）。",
                scope = PresetScope.VIDEO,
                isBuiltIn = true,
                config = ProcessConfig(
                    swapEnabled = false,
                    colorizerEnabled = true,
                    colorizerBlend = 1.0f,
                    outputResolutionLimit = OutputResolutionLimit.P720
                )
            )
        )

        fun configToJson(c: ProcessConfig): JSONObject = JSONObject().apply {
            put("backend", c.backend.name)
            put("swapEnabled", c.swapEnabled)
            put("swapPixelBoost", c.swapPixelBoost.name)
            put("swapBlend", c.swapBlend.toDouble())
            put("colorTransferEnabled", c.colorTransferEnabled)
            put("colorTransferStrength", c.colorTransferStrength.toDouble())
            put("colorizerEnabled", c.colorizerEnabled)
            put("colorizerBlend", c.colorizerBlend.toDouble())
            put("maskTypes", JSONArray(c.maskTypes.map { it.name }))
            put("maskBlur", c.maskBlur.toDouble())
            put("maskScale", c.maskScale.toDouble())
            put("maskPaddingTop", c.maskPaddingTop)
            put("maskPaddingRight", c.maskPaddingRight)
            put("maskPaddingBottom", c.maskPaddingBottom)
            put("maskPaddingLeft", c.maskPaddingLeft)
            put("protectVideoGlasses", c.protectVideoGlasses)
            put("faceSelectorMode", c.faceSelectorMode.name)
            put("faceSelectorOrder", c.faceSelectorOrder.name)
            put("faceSelectorIndex", c.faceSelectorIndex)
            put("referenceFaceDistance", c.referenceFaceDistance.toDouble())
            put("faceDetectorScore", c.faceDetectorScore.toDouble())
            put("minFaceSizeRatio", c.minFaceSizeRatio.toDouble())
            put("temporalSmoothing", c.temporalSmoothing.toDouble())
            put("debuggerEnabled", c.debuggerEnabled)
            put("debuggerItems", JSONArray(c.debuggerItems.map { it.name }))
            put("videoQuality", c.videoQuality)
            put("outputResolutionLimit", c.outputResolutionLimit.name)
            put("keepAudio", c.keepAudio)
            put("trimEnabled", c.trimEnabled)
            put("trimStartSec", c.trimStartSec.toDouble())
            put("trimEndSec", c.trimEndSec.toDouble())
            put("photoExportFormat", c.photoExportFormat.name)
            put("photoExportQuality", c.photoExportQuality)
        }

        fun configFromJson(obj: JSONObject): ProcessConfig {
            val d = ProcessConfig()
            fun <T : Enum<T>> enumOrDefault(key: String, values: Array<T>, fallback: T): T {
                val raw = obj.optString(key, "")
                return values.firstOrNull { it.name == raw } ?: fallback
            }
            val maskTypesArr = obj.optJSONArray("maskTypes")
            val parsedMasks = if (maskTypesArr != null && maskTypesArr.length() > 0) {
                buildSet {
                    for (i in 0 until maskTypesArr.length()) {
                        val name = maskTypesArr.optString(i)
                        FaceMaskType.entries.firstOrNull { it.name == name }?.let { add(it) }
                    }
                }.ifEmpty { d.maskTypes }
            } else d.maskTypes

            val dbgArr = obj.optJSONArray("debuggerItems")
            val parsedDbg = if (dbgArr != null && dbgArr.length() > 0) {
                buildSet {
                    for (i in 0 until dbgArr.length()) {
                        val name = dbgArr.optString(i)
                        FaceDebuggerItem.entries.firstOrNull { it.name == name }?.let { add(it) }
                    }
                }.ifEmpty { d.debuggerItems }
            } else d.debuggerItems

            return ProcessConfig(
                backend = enumOrDefault("backend", ComputeBackend.entries.toTypedArray(), d.backend),
                swapEnabled = obj.optBoolean("swapEnabled", d.swapEnabled),
                swapPixelBoost = enumOrDefault("swapPixelBoost", SwapPixelBoost.entries.toTypedArray(), d.swapPixelBoost),
                swapBlend = obj.optDouble("swapBlend", d.swapBlend.toDouble()).toFloat().coerceIn(0.05f, 1.0f),
                colorTransferEnabled = obj.optBoolean("colorTransferEnabled", d.colorTransferEnabled),
                colorTransferStrength = obj.optDouble("colorTransferStrength", d.colorTransferStrength.toDouble()).toFloat().coerceIn(0.1f, 1.0f),
                colorizerEnabled = obj.optBoolean("colorizerEnabled", d.colorizerEnabled),
                colorizerBlend = obj.optDouble("colorizerBlend", d.colorizerBlend.toDouble()).toFloat().coerceIn(0.1f, 1.0f),
                maskTypes = parsedMasks,
                maskBlur = obj.optDouble("maskBlur", d.maskBlur.toDouble()).toFloat().coerceIn(0.02f, 0.80f),
                maskScale = obj.optDouble("maskScale", d.maskScale.toDouble()).toFloat().coerceIn(0.75f, 1.25f),
                maskPaddingTop = obj.optInt("maskPaddingTop", d.maskPaddingTop).coerceIn(0, 45),
                maskPaddingRight = obj.optInt("maskPaddingRight", d.maskPaddingRight).coerceIn(0, 45),
                maskPaddingBottom = obj.optInt("maskPaddingBottom", d.maskPaddingBottom).coerceIn(0, 45),
                maskPaddingLeft = obj.optInt("maskPaddingLeft", d.maskPaddingLeft).coerceIn(0, 45),
                protectVideoGlasses = obj.optBoolean("protectVideoGlasses", d.protectVideoGlasses),
                faceSelectorMode = enumOrDefault("faceSelectorMode", FaceSelectorMode.entries.toTypedArray(), d.faceSelectorMode),
                faceSelectorOrder = enumOrDefault("faceSelectorOrder", FaceSelectorOrder.entries.toTypedArray(), d.faceSelectorOrder),
                faceSelectorIndex = obj.optInt("faceSelectorIndex", d.faceSelectorIndex).coerceIn(0, 7),
                referenceFaceDistance = obj.optDouble("referenceFaceDistance", d.referenceFaceDistance.toDouble()).toFloat().coerceIn(0.15f, 1.40f),
                faceDetectorScore = obj.optDouble("faceDetectorScore", d.faceDetectorScore.toDouble()).toFloat().coerceIn(0.15f, 0.95f),
                minFaceSizeRatio = obj.optDouble("minFaceSizeRatio", d.minFaceSizeRatio.toDouble()).toFloat().coerceIn(0.0f, 0.25f),
                temporalSmoothing = obj.optDouble("temporalSmoothing", d.temporalSmoothing.toDouble()).toFloat().coerceIn(0.0f, 0.85f),
                debuggerEnabled = obj.optBoolean("debuggerEnabled", d.debuggerEnabled),
                debuggerItems = parsedDbg,
                videoQuality = obj.optInt("videoQuality", d.videoQuality).coerceIn(10, 100),
                outputResolutionLimit = enumOrDefault("outputResolutionLimit", OutputResolutionLimit.entries.toTypedArray(), d.outputResolutionLimit),
                keepAudio = obj.optBoolean("keepAudio", d.keepAudio),
                trimEnabled = obj.optBoolean("trimEnabled", d.trimEnabled),
                trimStartSec = obj.optDouble("trimStartSec", d.trimStartSec.toDouble()).toFloat().coerceAtLeast(0f),
                trimEndSec = obj.optDouble("trimEndSec", d.trimEndSec.toDouble()).toFloat().coerceAtLeast(0f),
                photoExportFormat = enumOrDefault("photoExportFormat", PhotoExportFormat.entries.toTypedArray(), d.photoExportFormat),
                photoExportQuality = obj.optInt("photoExportQuality", d.photoExportQuality).coerceIn(50, 100)
            )
        }

        fun presetToJson(p: ScenarioPreset): JSONObject = JSONObject().apply {
            put("id", p.id)
            put("name", p.name)
            put("note", p.note)
            put("scope", p.scope.name)
            put("config", configToJson(p.config))
        }

        fun presetFromJson(obj: JSONObject, forceNewId: Boolean = false, fallbackScope: PresetScope = PresetScope.PHOTO): ScenarioPreset {
            val id = if (forceNewId) "user.${UUID.randomUUID()}" else obj.optString("id", "user.${UUID.randomUUID()}")
            val name = obj.optString("name", "导入的预设").ifBlank { "导入的预设" }
            val note = obj.optString("note", "自定义场景预设")
            val rawScope = obj.optString("scope", "")
            val scope = PresetScope.entries.firstOrNull { it.name == rawScope } ?: fallbackScope
            val cfgObj = obj.optJSONObject("config") ?: JSONObject()
            return ScenarioPreset(
                id = id,
                name = name,
                note = note,
                scope = scope,
                isBuiltIn = false,
                config = configFromJson(cfgObj)
            )
        }
    }

    fun loadUserPresets(): List<ScenarioPreset> {
        if (!storageFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(storageFile.readText(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(presetFromJson(obj, forceNewId = false))
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveUserPresets(presets: List<ScenarioPreset>) {
        val arr = JSONArray()
        presets.filter { !it.isBuiltIn }.forEach { arr.put(presetToJson(it)) }
        runCatching {
            storageFile.writeText(arr.toString(2), Charsets.UTF_8)
        }
    }
}
