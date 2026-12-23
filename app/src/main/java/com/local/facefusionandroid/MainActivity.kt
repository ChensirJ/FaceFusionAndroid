package com.local.facefusionandroid

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.FrameLayout
import android.widget.VideoView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import java.util.Locale
import com.local.facefusionandroid.engine.ComputeBackend
import com.local.facefusionandroid.engine.FaceSelectorMode
import com.local.facefusionandroid.engine.PresetScope

private val LightColors = lightColorScheme(
    primary = Color(0xFF3656B7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE4EBFF),
    onPrimaryContainer = Color(0xFF203E97),
    background = Color(0xFFF5F7FC),
    surface = Color(0xFFF5F7FC),
    surfaceContainerLow = Color.White,
    surfaceContainerHigh = Color(0xFFE9EEF8),
    onSurface = Color(0xFF192338),
    onSurfaceVariant = Color(0xFF505C72),
    outlineVariant = Color(0xFFD9E0EE)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB5C6FF),
    onPrimary = Color(0xFF173277),
    primaryContainer = Color(0xFF263967),
    onPrimaryContainer = Color(0xFFDCE5FF),
    background = Color(0xFF10141D),
    surface = Color(0xFF10141D),
    surfaceContainerLow = Color(0xFF181E2A),
    surfaceContainerHigh = Color(0xFF222C40),
    onSurface = Color(0xFFE8EDF8),
    onSurfaceVariant = Color(0xFFB4BFD5),
    outlineVariant = Color(0xFF343F54)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val darkTheme = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (darkTheme) DarkColors else LightColors) {
                MorphoFaceApp()
            }
        }
    }
}

private fun requiredMediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO
    )
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE
    )
    else -> arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE
    )
}

private fun hasMediaPermissions(context: Context): Boolean {
    val required = requiredMediaPermissions()
    val allGranted = required.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
    if (allGranted) return true
    // On Android 14+ (API 34+), user may grant selected photos/videos access
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        ) == PackageManager.PERMISSION_GRANTED
    ) {
        return true
    }
    return false
}

private fun openAppPermissionSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MorphoFaceApp(vm: StudioViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    val colors = MaterialTheme.colorScheme
    val panelShape = RoundedCornerShape(20.dp)
    val panelColors = CardDefaults.outlinedCardColors(containerColor = colors.surfaceContainerLow)
    val panelBorder = BorderStroke(1.dp, colors.outlineVariant)
    val darkTheme = isSystemInDarkTheme()
    val successColor = if (darkTheme) Color(0xFF4ADE80) else Color(0xFF166534)
    val warningColor = if (darkTheme) Color(0xFFFBBF24) else Color(0xFF854D0E)

    var hasPermissions by remember { mutableStateOf(hasMediaPermissions(context)) }
    var showPermissionDialog by remember { mutableStateOf(!hasPermissions) }
    var permissionDeniedOnce by remember { mutableStateOf(false) }

    val startupPermissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val granted = hasMediaPermissions(context)
        hasPermissions = granted
        if (granted) {
            showPermissionDialog = false
            Toast.makeText(context, "权限已开启，现在可以选择照片与视频啦", Toast.LENGTH_SHORT).show()
        } else {
            permissionDeniedOnce = true
            showPermissionDialog = true
        }
    }

    // Refresh permission state automatically when user returns from System Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = hasMediaPermissions(context)
                hasPermissions = granted
                if (granted) {
                    showPermissionDialog = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val requestOrOpenSettings: () -> Unit = {
        val perms = requiredMediaPermissions()
        val permanentlyDenied = permissionDeniedOnce && activity != null && perms.none {
            ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
        }
        if (permanentlyDenied) {
            openAppPermissionSettings(context)
        } else {
            startupPermissionsLauncher.launch(perms)
        }
    }

    val sourcePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 8)
    ) { uris -> if (uris.isNotEmpty()) vm.addSourceFaces(uris) }

    val targetRefPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> uri?.let { vm.setTargetReferenceFace(it) } }

    val presetExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> uri?.let { vm.exportSelectedPresetToUri(it) } }

    val presetImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.importPresetFromUri(it) } }

    val targetPhotoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> uri?.let { vm.loadTargetPhoto(it) } }

    val videoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> uri?.let(vm::selectVideo) }

    val videoSavePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.saveVideoToGallery() else vm.reportVideoSavePermissionDenied()
    }
    val saveVideo = {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && ContextCompat.checkSelfPermission(
                context, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            videoSavePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            vm.saveVideoToGallery()
        }
    }

    val modelImportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) vm.importModelFiles(uris) }

    var backendMenuExpanded by remember { mutableStateOf(false) }
    var showAdvancedSettings by remember { mutableStateOf(false) }

    if (showAdvancedSettings) {
        AdvancedSettingsSheet(
            state = state,
            onDismiss = { showAdvancedSettings = false },
            onUpdateConfig = vm::updateConfig,
            onSaveNewPreset = vm::saveNewPreset,
            onUpdatePreset = vm::updateSelectedPreset,
            onDeletePreset = vm::deleteSelectedPreset,
            onExportPreset = {
                val base = state.selectedPreset?.name?.ifBlank { "preset" } ?: "preset"
                presetExportLauncher.launch("$base.json")
            },
            onImportPreset = { presetImportLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
            onResetDefaults = vm::resetAllSettings,
            onPickTargetReference = {
                targetRefPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onClearTargetReference = vm::clearTargetReferenceFace
        )
    }

    if (showPermissionDialog && !hasPermissions && state.nsfwAlert == null) {
        val perms = requiredMediaPermissions()
        val needSystemSettings = permissionDeniedOnce && activity != null && perms.none {
            ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
        }
        AlertDialog(
            onDismissRequest = { showPermissionDialog = false },
            icon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = colors.primary) },
            title = { Text("需要开启相册与存储权限", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (needSystemSettings) {
                            "系统已拦截权限弹窗，请点击下方按钮前往系统设置中开启「照片和视频 / 存储」权限，返回后将自动生效。"
                        } else {
                            "幻颜需要读取相册中的照片和视频来选择参考人脸与目标素材，并在处理完成后将成品保存到你的相册。"
                        },
                        fontSize = 13.sp
                    )
                    Text(
                        "🔒 100% 本地离线推理，绝不会将你的任何照片或视频上传到云端。",
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = requestOrOpenSettings) {
                    Text(if (needSystemSettings) "前往系统设置开启" else "一键开启权限")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPermissionDialog = false }) {
                    Text("稍后再说")
                }
            }
        )
    }

    if (state.nsfwAlert != null) {
        AlertDialog(
            onDismissRequest = { vm.dismissNsfwAlert() },
            icon = { Icon(Icons.Default.Shield, contentDescription = null, tint = colors.error) },
            title = { Text("安全内容拦截", fontWeight = FontWeight.Bold) },
            text = { Text(state.nsfwAlert ?: "") },
            confirmButton = {
                TextButton(onClick = { vm.dismissNsfwAlert() }) {
                    Text("知道了")
                }
            }
        )
    }

    var diagnosticTapCount by remember { mutableIntStateOf(0) }
    var lastDiagnosticTap by remember { mutableLongStateOf(0L) }
    var diagnosticText by remember { mutableStateOf<String?>(null) }
    diagnosticText?.let { report ->
        AlertDialog(
            onDismissRequest = { diagnosticText = null },
            title = { Text("本机诊断") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text("仅记录机型、处理阶段和错误类型，不含照片或文件路径。")
                    Text(report, modifier = Modifier.padding(top = 12.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("幻颜诊断", report))
                    diagnosticText = null
                }) { Text("复制日志") }
            },
            dismissButton = { TextButton(onClick = { diagnosticText = null }) { Text("关闭") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("幻颜", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable {
                            val now = android.os.SystemClock.elapsedRealtime()
                            diagnosticTapCount = if (now - lastDiagnosticTap > 1200L) 1 else diagnosticTapCount + 1
                            lastDiagnosticTap = now
                            if (diagnosticTapCount >= 7) {
                                diagnosticTapCount = 0
                                val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
                                diagnosticText = FaceDiagnostics.snapshot(version ?: "unknown")
                            }
                        })
                },
                actions = {
                    Box {
                        AssistChip(
                            onClick = { backendMenuExpanded = true },
                            label = { Text(state.config.backend.shortTag, fontWeight = FontWeight.Bold) },
                            leadingIcon = { Icon(Icons.Default.Memory, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) }
                        )
                        DropdownMenu(expanded = backendMenuExpanded, onDismissRequest = { backendMenuExpanded = false }) {
                            ComputeBackend.entries.forEach { b ->
                                DropdownMenuItem(
                                    text = { Text(b.label) },
                                    onClick = {
                                        vm.setBackend(b)
                                        backendMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                    IconButton(onClick = { vm.refreshModels() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新模型")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (!hasPermissions) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = colors.primaryContainer.copy(alpha = 0.7f),
                        contentColor = colors.onPrimaryContainer
                    )
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(20.dp))
                        Column(Modifier.weight(1f)) {
                            Text("尚未开启相册与视频权限", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("开启后可正常读取和保存照片/视频（全程离线）", fontSize = 11.sp)
                        }
                        FilledTonalButton(
                            onClick = requestOrOpenSettings,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("去开启", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (state.isInitializingModels) {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("首次启动正在初始化离线模型，请稍候几秒...", fontSize = 13.sp)
                    }
                }
            } else if (!state.modelsReady) {
                Card(colors = CardDefaults.cardColors(
                    containerColor = colors.errorContainer,
                    contentColor = colors.onErrorContainer
                )) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("尚未检测到本地模型文件", fontWeight = FontWeight.Bold)
                        Text(
                            "需要 3 个模型：yunet_2023_mar.onnx、arcface_w600k_r50.onnx、hyperswap_1a_256.onnx",
                            fontSize = 12.sp
                        )
                        FilledTonalButton(onClick = { modelImportPicker.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Default.FileUpload, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("从手机文件导入模型")
                        }
                    }
                }
            }

            // Clean Photo / Video mode switch at the top
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = state.workspaceScope == PresetScope.PHOTO,
                    onClick = { vm.setWorkspaceScope(PresetScope.PHOTO) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                    icon = { Icon(Icons.Default.Photo, contentDescription = null, modifier = Modifier.size(16.dp)) }
                ) { Text("图片换脸") }
                SegmentedButton(
                    selected = state.workspaceScope == PresetScope.VIDEO,
                    onClick = { vm.setWorkspaceScope(PresetScope.VIDEO) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                    icon = { Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(16.dp)) }
                ) { Text("视频换脸") }
            }

            // Step 1: Compact Reference Face Card (supports 1 or multiple faces)
            OutlinedCard(shape = panelShape, colors = panelColors, border = panelBorder) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.primaryContainer)
                                .clickable {
                                    sourcePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (state.sourceFace != null) {
                                Image(
                                    bitmap = state.sourceFace!!.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(Icons.Default.Face, null, tint = colors.onPrimaryContainer, modifier = Modifier.size(22.dp))
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("① 参考人脸", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                when {
                                    state.isPreparingSource -> "正在提取特征…"
                                    state.sourceDiagnostic != null -> state.sourceDiagnostic!!
                                    state.sourceFaces.isEmpty() -> "选 1 张清晰正脸（可加多张融合）"
                                    state.sourceFaceValid -> "✓ 已就绪（${state.validSourceCount} 张融合）"
                                    else -> "未检测到清晰人脸"
                                },
                                fontSize = 12.sp,
                                color = when {
                                    state.sourceFaces.isEmpty() -> colors.onSurfaceVariant
                                    state.sourceFaceValid -> successColor
                                    else -> warningColor
                                }
                            )
                        }
                        if (state.sourceFaces.isNotEmpty()) {
                            TextButton(
                                enabled = state.videoProgress == null && !state.isPreparingSource,
                                onClick = vm::clearSourceFaces,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) { Text("清空", fontSize = 12.sp) }
                        }
                        FilledTonalButton(
                            enabled = state.videoProgress == null && !state.isPreparingSource,
                            onClick = {
                                sourcePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(if (state.sourceFaces.isEmpty()) "选择" else "+ 添加", fontSize = 12.sp)
                        }
                    }

                    if (state.sourceFaces.size > 1) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            state.sourceFaces.forEachIndexed { idx, bmp ->
                                Box(modifier = Modifier.size(44.dp)) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp))
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = Color.Black.copy(alpha = 0.65f),
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .size(16.dp)
                                            .clickable { vm.removeSourceFace(idx) }
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "移除", tint = Color.White, modifier = Modifier.padding(2.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Step 2: One-line Preset Chips + Settings button
            PresetQuickBar(
                state = state,
                onApplyPreset = vm::applyPreset,
                onOpenSettings = { showAdvancedSettings = true }
            )

            // Step 3: Active Workspace (Photo OR Video — never both stacked!)
            if (state.workspaceScope == PresetScope.PHOTO) {
                OutlinedCard(shape = panelShape, colors = panelColors, border = panelBorder) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("② 目标照片", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                        val displayBmp = if (state.showOriginalPhoto) state.targetPhoto else (state.resultPhoto ?: state.targetPhoto)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (displayBmp == null) 220.dp else 340.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (displayBmp == null) colors.surfaceContainerHigh else Color.Black)
                                .clickable {
                                    targetPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (displayBmp != null) {
                                Image(
                                    bitmap = displayBmp.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Surface(shape = RoundedCornerShape(14.dp), color = colors.primaryContainer) {
                                        Icon(
                                            Icons.Default.AddPhotoAlternate,
                                            contentDescription = null,
                                            tint = colors.onPrimaryContainer,
                                            modifier = Modifier.padding(12.dp).size(26.dp)
                                        )
                                    }
                                    Text("点击选择目标照片", color = colors.onSurface, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            if (state.isProcessingPhoto) {
                                CircularProgressIndicator()
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            if (state.targetPhoto != null) {
                                OutlinedButton(
                                    onClick = {
                                        targetPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("换图") }
                            }

                            val canRunPhoto = (state.config.swapEnabled && state.sourceFaceValid) || state.config.colorizerEnabled
                            val photoActionLabel = when {
                                state.isProcessingPhoto -> "正在处理…"
                                !state.config.swapEnabled && state.config.colorizerEnabled -> "开始上色"
                                state.config.swapEnabled && state.config.colorizerEnabled -> "换脸 + 上色"
                                else -> "开始换脸"
                            }
                            Button(
                                onClick = { vm.processPhoto() },
                                enabled = state.targetPhoto != null && canRunPhoto && !state.isProcessingPhoto && state.videoProgress == null,
                                modifier = Modifier.weight(1.5f)
                            ) { Text(photoActionLabel) }
                        }

                        if (state.resultPhoto != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(
                                    selected = state.showOriginalPhoto,
                                    onClick = { vm.toggleCompareOriginal(!state.showOriginalPhoto) },
                                    label = { Text(if (state.showOriginalPhoto) "当前：原图" else "对比原图") }
                                )
                                Spacer(Modifier.weight(1f))
                                FilledTonalButton(onClick = {
                                    vm.saveResultPhotoToGallery()
                                    Toast.makeText(context, "已保存到相册", Toast.LENGTH_SHORT).show()
                                }) {
                                    Icon(Icons.Default.SaveAlt, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("保存到相册")
                                }
                            }
                        }

                        if (state.statusMessage.isNotBlank()) {
                            Text(state.statusMessage, fontSize = 12.sp, color = colors.onSurfaceVariant)
                        }
                    }
                }
            } else {
                OutlinedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = panelShape,
                    colors = panelColors,
                    border = panelBorder
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        VideoWorkspace(
                            state = state,
                            onChoose = {
                                videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                            },
                            onProcess = vm::processVideo,
                            onCancel = vm::cancelVideo,
                            onOpenSettings = { showAdvancedSettings = true },
                            onSave = saveVideo
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VideoWorkspace(
    state: StudioUiState,
    onChoose: () -> Unit,
    onProcess: () -> Unit,
    onCancel: () -> Unit,
    onOpenSettings: () -> Unit,
    onSave: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val original = state.targetVideoUri
    val result = state.resultVideoUri
    val progress = state.videoProgress
    var showResult by remember(original, result) { mutableStateOf(result != null) }

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("② 目标视频", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        TextButton(onClick = onOpenSettings, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
            Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(4.dp))
            Text("裁剪 / 参数", fontSize = 12.sp)
        }
    }
    if (original == null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(190.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceContainerHigh)
                .clickable(onClick = onChoose),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(shape = RoundedCornerShape(14.dp), color = colors.primaryContainer) {
                    Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.padding(12.dp).size(26.dp))
                }
                Text("点击选择目标视频", color = colors.onSurface, style = MaterialTheme.typography.labelLarge)
            }
        }
    } else if (progress != null) {
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("正在处理视频 · ${(progress * 100).toInt()}%", Modifier.weight(1f),
                color = colors.onSurfaceVariant)
            TextButton(onClick = onCancel) { Text("取消") }
        }
    } else {
        if (result != null) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(selected = !showResult, onClick = { showResult = false },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("原片") }
                SegmentedButton(selected = showResult, onClick = { showResult = true },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("换脸结果") }
            }
        }
        val showingResult = showResult && result != null
        val preview = if (showingResult) result ?: original else original
        key(preview) { InlineVideoPreview(preview) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onChoose, enabled = !state.isSavingVideo, modifier = Modifier.weight(1f)) {
                Text("换视频")
            }
            val canRunVideo = (state.config.swapEnabled && state.sourceFaceValid) || state.config.colorizerEnabled
            val videoActionLabel = when {
                state.isSavingVideo -> "正在保存…"
                showingResult -> "保存到相册"
                !state.config.swapEnabled && state.config.colorizerEnabled -> "开始上色"
                state.config.swapEnabled && state.config.colorizerEnabled -> "换脸 + 上色"
                else -> "开始换脸"
            }
            Button(
                onClick = if (showingResult) onSave else onProcess,
                enabled = !state.isSavingVideo && (showingResult || (
                    state.modelsReady && canRunVideo && !state.isPreparingSource && !state.isProcessingPhoto
                )),
                modifier = Modifier.weight(1.5f)
            ) {
                Text(videoActionLabel)
            }
        }
    }
    if (progress == null) {
        state.videoStatus?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
    }
}

@Composable
private fun InlineVideoPreview(uri: Uri) {
    var player by remember { mutableStateOf<VideoView?>(null) }
    var duration by remember { mutableIntStateOf(0) }
    var position by remember { mutableIntStateOf(0) }
    var scrubPosition by remember { mutableFloatStateOf(-1f) }
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(player, playing) {
        val view = player ?: return@LaunchedEffect
        while (playing) {
            position = view.currentPosition.coerceAtLeast(0)
            playing = view.isPlaying
            delay(150)
        }
    }

    if (failed) {
        Text("无法播放此视频。", color = MaterialTheme.colorScheme.error,
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
        return
    }

    AndroidView(
        modifier = Modifier.fillMaxWidth().height(224.dp).background(Color.Black),
        factory = { context ->
            FrameLayout(context).apply {
                val view = VideoView(context)
                addView(view, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    android.view.Gravity.CENTER
                ))
                view.setOnPreparedListener {
                    duration = view.duration.coerceAtLeast(0)
                    view.seekTo(1)
                }
                view.setOnCompletionListener {
                    playing = false
                    position = duration
                }
                view.setOnErrorListener { _, _, _ ->
                    failed = true
                    true
                }
                player = view
                view.setVideoURI(uri)
            }
        },
        onReset = null,
        onRelease = { view -> (view.getChildAt(0) as VideoView).stopPlayback() }
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            enabled = duration > 0,
            onClick = {
                player?.let { view ->
                    if (playing) {
                        view.pause()
                        position = view.currentPosition
                    } else {
                        if (position >= duration) {
                            view.seekTo(0)
                            position = 0
                        }
                        view.start()
                    }
                    playing = !playing
                }
            }
        ) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (playing) "暂停" else "播放")
        }
        Slider(
            value = (if (scrubPosition >= 0f) scrubPosition else position.toFloat()).coerceIn(0f, duration.toFloat()),
            onValueChange = { scrubPosition = it },
            onValueChangeFinished = {
                if (scrubPosition >= 0f) {
                    position = scrubPosition.toInt()
                    player?.seekTo(position)
                    scrubPosition = -1f
                }
            },
            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            enabled = duration > 0,
            modifier = Modifier.weight(1f)
        )
        Text(videoTime(if (scrubPosition >= 0f) scrubPosition.toInt() else position) + " / " + videoTime(duration),
            modifier = Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
    }
}

private fun videoTime(milliseconds: Int): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
