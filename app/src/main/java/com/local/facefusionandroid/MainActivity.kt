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
import com.local.facefusionandroid.engine.FaceSelector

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
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> uri?.let { vm.setSourceFace(it) } }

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("幻颜", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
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

            OutlinedCard(shape = panelShape, colors = panelColors, border = panelBorder) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(12.dp))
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
                            Icon(Icons.Default.Face, null, tint = colors.onPrimaryContainer, modifier = Modifier.size(24.dp))
                        }
                    }

                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("参考人脸", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            when {
                                state.sourceFace == null -> "使用清晰的正脸照"
                                state.sourceFaceValid -> "✓ 人脸特征已就绪"
                                else -> "⚠ 未检测到清晰人脸"
                            },
                            fontSize = 12.sp,
                            color = when {
                                state.sourceFace == null -> MaterialTheme.colorScheme.onSurfaceVariant
                                state.sourceFaceValid -> successColor
                                else -> warningColor
                            }
                        )
                    }

                    TextButton(
                        enabled = state.videoProgress == null && !state.isPreparingSource,
                        onClick = {
                            sourcePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(if (state.sourceFace == null) "选择" else "更换", maxLines = 1, softWrap = false)
                    }
                }
            }

            OutlinedCard(shape = panelShape, colors = panelColors, border = panelBorder) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("目标照片", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

                    val displayBmp = if (state.showOriginalPhoto) state.targetPhoto else (state.resultPhoto ?: state.targetPhoto)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (displayBmp == null) 184.dp else 300.dp)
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
                                        modifier = Modifier.padding(12.dp).size(24.dp)
                                    )
                                }
                                Text("选择目标照片", color = colors.onSurface, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        if (state.isProcessingPhoto) {
                            CircularProgressIndicator()
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("替换范围", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FaceSelector.entries.forEach { selector ->
                                FilterChip(
                                    selected = state.config.faceSelector == selector,
                                    onClick = { vm.setFaceSelector(selector) },
                                    label = { Text(selector.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = colors.primaryContainer,
                                        selectedLabelColor = colors.onPrimaryContainer
                                    )
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (state.targetPhoto != null) {
                            OutlinedButton(
                                onClick = {
                                    targetPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("更换照片") }
                        }

                        Button(
                            onClick = { vm.processPhoto() },
                            enabled = state.targetPhoto != null && state.sourceFaceValid && !state.isProcessingPhoto && state.videoProgress == null,
                            modifier = Modifier.weight(1f)
                        ) { Text(if (state.isProcessingPhoto) "正在换脸…" else "开始换脸") }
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
                }
            }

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
                        onProtectGlasses = vm::setProtectVideoGlasses,
                        onSave = saveVideo
                    )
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
    onProtectGlasses: (Boolean) -> Unit,
    onSave: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val original = state.targetVideoUri
    val result = state.resultVideoUri
    val progress = state.videoProgress
    var showResult by remember(original, result) { mutableStateOf(result != null) }

    Text("视频换脸", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    if (original == null) {
        Text("选择单人视频，在手机上离线处理。", style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant)
        OutlinedButton(onClick = onChoose, modifier = Modifier.fillMaxWidth()) { Text("选择视频") }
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
        if (!showingResult) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("保护眼镜", modifier = Modifier.weight(1f))
                Switch(checked = state.config.protectVideoGlasses, onCheckedChange = onProtectGlasses)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onChoose, enabled = !state.isSavingVideo, modifier = Modifier.weight(1f)) {
                Text("更换视频")
            }
            Button(
                onClick = if (showingResult) onSave else onProcess,
                enabled = !state.isSavingVideo && (showingResult || (
                    state.modelsReady && state.sourceFaceValid && !state.isPreparingSource && !state.isProcessingPhoto
                )),
                modifier = Modifier.weight(1f)
            ) {
                Text(if (state.isSavingVideo) "正在保存…" else if (showingResult) "保存到相册" else "开始换脸")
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
