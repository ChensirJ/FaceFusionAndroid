package com.local.facefusionandroid

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.facefusionandroid.engine.*
import java.util.Locale

/**
 * Compact one-line horizontal preset strip for the main screen:
 * Beginners just tap a chip (e.g. 默认均衡 / 自然特写 / 防眼镜遮挡) and go!
 */
@Composable
fun PresetQuickBar(
    state: StudioUiState,
    onApplyPreset: (ScenarioPreset) -> Unit,
    onOpenSettings: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState())
        ) {
            state.activePresets.forEach { preset ->
                val selected = preset.id == state.selectedPresetId
                FilterChip(
                    selected = selected,
                    onClick = { onApplyPreset(preset) },
                    label = {
                        Text(
                            (if (!preset.isBuiltIn) "★ " else "") + preset.name,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.primaryContainer,
                        selectedLabelColor = colors.onPrimaryContainer
                    )
                )
            }
        }
        FilledTonalIconButton(
            onClick = onOpenSettings,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(Icons.Default.Tune, contentDescription = "高级参数与预设", modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * Clean tabbed ModalBottomSheet for all FaceFusion controls + custom preset management.
 * Zero nested accordions — 4 flat tabs: 效果 / 遮罩 / 人脸 / 导出.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AdvancedSettingsSheet(
    state: StudioUiState,
    onDismiss: () -> Unit,
    onUpdateConfig: ((ProcessConfig) -> ProcessConfig) -> Unit,
    onSaveNewPreset: (name: String, note: String) -> Unit,
    onUpdatePreset: () -> Unit,
    onDeletePreset: () -> Unit,
    onExportPreset: () -> Unit,
    onImportPreset: () -> Unit,
    onResetDefaults: () -> Unit,
    onPickTargetReference: () -> Unit,
    onClearTargetReference: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = MaterialTheme.colorScheme
    val cfg = state.config
    val selected = state.selectedPreset
    val isCustom = selected != null && !selected.isBuiltIn

    var activeTab by remember { mutableIntStateOf(0) }
    var moreMenuExpanded by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newNote by remember { mutableStateOf("") }

    val isVideo = state.workspaceScope == PresetScope.VIDEO
    val scopeLabel = state.workspaceScope.label

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("保存为新「$scopeLabel」预设", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("预设名称") },
                        placeholder = { Text(if (isVideo) "例如：多转场 Vlog / 暗光采访" else "例如：胶片人像 / 复古上色") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newNote,
                        onValueChange = { newNote = it },
                        label = { Text("备注（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = newName.trim().isNotEmpty(),
                    onClick = {
                        onSaveNewPreset(newName, newNote)
                        showSaveDialog = false
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) { Text("取消") }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.82f)
                .padding(horizontal = 18.dp)
        ) {
            // Header row: Title + Save Preset + More menu + Done
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.weight(1f)) {
                    Text("${scopeLabel}参数与预设", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "当前：${selected?.name ?: "自定义"}",
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = {
                        newName = ""
                        newNote = ""
                        showSaveDialog = true
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("存预设", fontSize = 12.sp)
                }
                Box {
                    IconButton(onClick = { moreMenuExpanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "更多操作")
                    }
                    DropdownMenu(expanded = moreMenuExpanded, onDismissRequest = { moreMenuExpanded = false }) {
                        if (isCustom) {
                            DropdownMenuItem(
                                text = { Text("覆盖保存「${selected?.name}」") },
                                onClick = { moreMenuExpanded = false; onUpdatePreset() }
                            )
                            DropdownMenuItem(
                                text = { Text("删除当前预设", color = colors.error) },
                                onClick = { moreMenuExpanded = false; onDeletePreset() }
                            )
                            HorizontalDivider()
                        }
                        DropdownMenuItem(
                            text = { Text("导入预设 (JSON)…") },
                            onClick = { moreMenuExpanded = false; onImportPreset() }
                        )
                        DropdownMenuItem(
                            text = { Text("导出当前预设 (JSON)…") },
                            onClick = { moreMenuExpanded = false; onExportPreset() }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("恢复默认参数") },
                            onClick = { moreMenuExpanded = false; onResetDefaults() }
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 4 clean flat tabs
            val tabs = listOf("效果", "遮罩", "人脸", "导出")
            TabRow(selectedTabIndex = activeTab) {
                tabs.forEachIndexed { idx, title ->
                    Tab(
                        selected = activeTab == idx,
                        onClick = { activeTab = idx },
                        text = { Text(title, fontWeight = if (activeTab == idx) FontWeight.Bold else FontWeight.Normal) }
                    )
                }
            }

            // Tab content
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (activeTab) {
                    0 -> {
                        // Tab 1: 效果 (Swapper)
                        SwitchRow("老照片智能上色 (DeOldify)", cfg.colorizerEnabled) { v ->
                            onUpdateConfig { it.copy(colorizerEnabled = v) }
                        }
                        if (cfg.colorizerEnabled) {
                            SliderRow("上色饱和融合度", "${(cfg.colorizerBlend * 100).toInt()}%", cfg.colorizerBlend, 0.1f..1.0f) { v ->
                                onUpdateConfig { it.copy(colorizerBlend = v) }
                            }
                        }
                        HorizontalDivider()
                        SwitchRow("启用人脸替换", cfg.swapEnabled) { v -> onUpdateConfig { it.copy(swapEnabled = v) } }
                        Text("清晰度模式 (Pixel Boost)", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SwapPixelBoost.entries.forEach { boost ->
                                FilterChip(
                                    selected = cfg.swapPixelBoost == boost,
                                    onClick = { onUpdateConfig { it.copy(swapPixelBoost = boost) } },
                                    label = { Text(boost.label, fontSize = 12.sp) }
                                )
                            }
                        }
                        SliderRow("换脸融合强度", "${(cfg.swapBlend * 100).toInt()}%", cfg.swapBlend, 0.05f..1.0f) { v ->
                            onUpdateConfig { it.copy(swapBlend = v) }
                        }
                        SwitchRow("肤色与光影自动匹配 (Reinhard)", cfg.colorTransferEnabled) { v ->
                            onUpdateConfig { it.copy(colorTransferEnabled = v) }
                        }
                        if (cfg.colorTransferEnabled) {
                            SliderRow("肤色迁移强度", "${(cfg.colorTransferStrength * 100).toInt()}%", cfg.colorTransferStrength, 0.1f..1.0f) { v ->
                                onUpdateConfig { it.copy(colorTransferStrength = v) }
                            }
                        }
                        if (isVideo) {
                            SliderRow("视频防抖平滑", "${(cfg.temporalSmoothing * 100).toInt()}%", cfg.temporalSmoothing, 0f..0.85f) { v ->
                                onUpdateConfig { it.copy(temporalSmoothing = v) }
                            }
                        }
                    }

                    1 -> {
                        // Tab 2: 遮罩 (Masker)
                        Text("遮罩形状（可组合）", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FaceMaskType.entries.forEach { m ->
                                val on = cfg.maskTypes.contains(m)
                                FilterChip(
                                    selected = on,
                                    onClick = {
                                        onUpdateConfig { c ->
                                            val next = c.maskTypes.toMutableSet()
                                            if (on) {
                                                if (next.size > 1) next.remove(m)
                                            } else next.add(m)
                                            c.copy(maskTypes = next)
                                        }
                                    },
                                    label = { Text(m.label, fontSize = 12.sp) }
                                )
                            }
                        }
                        SwitchRow("眼镜区域保护遮罩", cfg.protectVideoGlasses) { v ->
                            onUpdateConfig { it.copy(protectVideoGlasses = v) }
                        }
                        SliderRow("边缘羽化柔和度", "${(cfg.maskBlur * 100).toInt()}%", cfg.maskBlur, 0.02f..0.80f) { v ->
                            onUpdateConfig { it.copy(maskBlur = v) }
                        }
                        SliderRow("椭圆覆盖范围", String.format(Locale.ROOT, "%.2f×", cfg.maskScale), cfg.maskScale, 0.75f..1.25f) { v ->
                            onUpdateConfig { it.copy(maskScale = v) }
                        }
                        HorizontalDivider()
                        Text("四边边距裁剪（避开刘海 / 衣领 / 遮挡物）", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        SliderRow("上边距 (刘海)", "${cfg.maskPaddingTop}%", cfg.maskPaddingTop.toFloat(), 0f..45f) { v ->
                            onUpdateConfig { it.copy(maskPaddingTop = v.toInt()) }
                        }
                        SliderRow("下边距 (衣领/胡须)", "${cfg.maskPaddingBottom}%", cfg.maskPaddingBottom.toFloat(), 0f..45f) { v ->
                            onUpdateConfig { it.copy(maskPaddingBottom = v.toInt()) }
                        }
                        SliderRow("左边距", "${cfg.maskPaddingLeft}%", cfg.maskPaddingLeft.toFloat(), 0f..45f) { v ->
                            onUpdateConfig { it.copy(maskPaddingLeft = v.toInt()) }
                        }
                        SliderRow("右边距", "${cfg.maskPaddingRight}%", cfg.maskPaddingRight.toFloat(), 0f..45f) { v ->
                            onUpdateConfig { it.copy(maskPaddingRight = v.toInt()) }
                        }
                    }

                    2 -> {
                        // Tab 3: 人脸 (Detector & Selector)
                        Text("目标人脸筛选模式", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FaceSelectorMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = cfg.faceSelectorMode == mode,
                                    onClick = { onUpdateConfig { it.copy(faceSelectorMode = mode) } },
                                    label = { Text(mode.label, fontSize = 12.sp) }
                                )
                            }
                        }

                        if (cfg.faceSelectorMode == FaceSelectorMode.ONE) {
                            Text("排序规则", fontSize = 12.sp, color = colors.onSurfaceVariant)
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            ) {
                                FaceSelectorOrder.entries.forEach { order ->
                                    FilterChip(
                                        selected = cfg.faceSelectorOrder == order,
                                        onClick = { onUpdateConfig { it.copy(faceSelectorOrder = order) } },
                                        label = { Text(order.label, fontSize = 11.sp) }
                                    )
                                }
                            }
                            SliderRow("选择第几张脸", "第 ${cfg.faceSelectorIndex + 1} 张", cfg.faceSelectorIndex.toFloat(), 0f..7f) { v ->
                                onUpdateConfig { it.copy(faceSelectorIndex = v.toInt().coerceIn(0, 7)) }
                            }
                        }

                        if (cfg.faceSelectorMode == FaceSelectorMode.REFERENCE) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                state.targetReferenceFace?.let { bmp ->
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))
                                    )
                                }
                                OutlinedButton(onClick = onPickTargetReference, modifier = Modifier.weight(1f)) {
                                    Text(if (state.targetReferenceFace == null) "选择要替换的目标人物照" else "更换目标人物照", fontSize = 12.sp)
                                }
                                if (state.targetReferenceFace != null) {
                                    TextButton(onClick = onClearTargetReference) { Text("清除", fontSize = 12.sp) }
                                }
                            }
                            SliderRow(
                                "匹配严格度（距离阈值）",
                                String.format(Locale.ROOT, "%.2f", cfg.referenceFaceDistance),
                                cfg.referenceFaceDistance,
                                0.15f..1.40f
                            ) { v -> onUpdateConfig { it.copy(referenceFaceDistance = v) } }
                        }

                        HorizontalDivider()
                        SliderRow(
                            "人脸检测置信度阈值",
                            String.format(Locale.ROOT, "%.2f", cfg.faceDetectorScore),
                            cfg.faceDetectorScore,
                            0.15f..0.95f
                        ) { v -> onUpdateConfig { it.copy(faceDetectorScore = v) } }
                        SliderRow(
                            "过滤远景小人脸",
                            "${(cfg.minFaceSizeRatio * 100).toInt()}%",
                            cfg.minFaceSizeRatio,
                            0f..0.25f
                        ) { v -> onUpdateConfig { it.copy(minFaceSizeRatio = v) } }
                    }

                    3 -> {
                        // Tab 4: 导出 (context-aware: Photo export OR Video export/trim)
                        if (isVideo) {
                            Text("视频导出分辨率上限", fontSize = 12.sp, color = colors.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutputResolutionLimit.entries.forEach { limit ->
                                    FilterChip(
                                        selected = cfg.outputResolutionLimit == limit,
                                        onClick = { onUpdateConfig { it.copy(outputResolutionLimit = limit) } },
                                        label = { Text(limit.label, fontSize = 12.sp) }
                                    )
                                }
                            }
                            SliderRow("视频导出画质 (码率)", "${cfg.videoQuality}%", cfg.videoQuality.toFloat(), 10f..100f) { v ->
                                onUpdateConfig { it.copy(videoQuality = v.toInt().coerceIn(10, 100)) }
                            }
                            SwitchRow("保留视频原音轨 (AAC)", cfg.keepAudio) { v ->
                                onUpdateConfig { it.copy(keepAudio = v) }
                            }
                            SwitchRow("只处理视频指定片段 (Trim)", cfg.trimEnabled) { v ->
                                onUpdateConfig { it.copy(trimEnabled = v) }
                            }
                            if (cfg.trimEnabled) {
                                val maxDur = state.videoDurationSec.coerceAtLeast(10f)
                                SliderRow(
                                    "开始时间",
                                    String.format(Locale.ROOT, "%.1f 秒", cfg.trimStartSec),
                                    cfg.trimStartSec.coerceIn(0f, maxDur),
                                    0f..(maxDur - 0.5f).coerceAtLeast(0.5f)
                                ) { v ->
                                    onUpdateConfig { c ->
                                        val nextEnd = if (c.trimEndSec > 0f && c.trimEndSec <= v + 0.1f) {
                                            (v + 1f).coerceAtMost(maxDur)
                                        } else c.trimEndSec
                                        c.copy(trimStartSec = v, trimEndSec = nextEnd)
                                    }
                                }
                                SliderRow(
                                    "结束时间（0 = 到结尾）",
                                    if (cfg.trimEndSec <= 0.05f) "结尾" else String.format(Locale.ROOT, "%.1f 秒", cfg.trimEndSec),
                                    cfg.trimEndSec.coerceIn(0f, maxDur),
                                    0f..maxDur
                                ) { v -> onUpdateConfig { it.copy(trimEndSec = v) } }
                            }
                        } else {
                            Text("图片保存格式", fontSize = 12.sp, color = colors.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PhotoExportFormat.entries.forEach { fmt ->
                                    FilterChip(
                                        selected = cfg.photoExportFormat == fmt,
                                        onClick = { onUpdateConfig { it.copy(photoExportFormat = fmt) } },
                                        label = { Text(fmt.label, fontSize = 12.sp) }
                                    )
                                }
                            }
                            if (cfg.photoExportFormat == PhotoExportFormat.JPEG) {
                                SliderRow("JPEG 质量", "${cfg.photoExportQuality}%", cfg.photoExportQuality.toFloat(), 50f..100f) { v ->
                                    onUpdateConfig { it.copy(photoExportQuality = v.toInt().coerceIn(50, 100)) }
                                }
                            }
                        }

                        HorizontalDivider()
                        SwitchRow("人脸调试叠加 (Debugger)", cfg.debuggerEnabled) { v ->
                            onUpdateConfig { it.copy(debuggerEnabled = v) }
                        }
                        if (cfg.debuggerEnabled) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FaceDebuggerItem.entries.forEach { item ->
                                    val on = cfg.debuggerItems.contains(item)
                                    FilterChip(
                                        selected = on,
                                        onClick = {
                                            onUpdateConfig { c ->
                                                val next = c.debuggerItems.toMutableSet()
                                                if (on) {
                                                    if (next.size > 1) next.remove(item)
                                                } else next.add(item)
                                                c.copy(debuggerItems = next)
                                            }
                                        },
                                        label = { Text(item.label, fontSize = 12.sp) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
            ) { Text("完成") }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(valueText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onValueChange, valueRange = range)
    }
}
