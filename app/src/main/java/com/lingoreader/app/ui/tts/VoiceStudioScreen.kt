package com.lingoreader.app.ui.tts

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.lingoreader.app.AppContainer
import com.lingoreader.app.tts.ModelImportOutcome
import com.lingoreader.app.tts.VoiceAudioUtils
import com.lingoreader.app.tts.VoiceStudioManager
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.round

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceStudioScreen(
    container: AppContainer
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by container.settingsRepo.settingsFlow.collectAsState()
    val voices by container.voiceStudio.voices.collectAsState()
    val installedModels by container.voiceStudio.installedModels.collectAsState()
    val downloadStates by container.voiceStudio.downloadStates.collectAsState()

    val isRecording by container.micRecorder.isRecording.collectAsState()
    val recordElapsedSec by container.micRecorder.elapsedSec.collectAsState()
    val waveformBars by container.micRecorder.waveformBars.collectAsState()

    // 0 = 音色库, 1 = 声音克隆, 2 = 模型与接口
    var selectedSection by rememberSaveable { mutableIntStateOf(0) }

    // Voice cloning inputs
    var customVoiceName by remember { mutableStateOf("") }
    var selectedPromptLang by remember { mutableStateOf("zh") }
    var promptText by remember {
        mutableStateOf(VoiceStudioManager.REFERENCE_PROMPTS.first().second)
    }
    var isProcessingClone by remember { mutableStateOf(false) }
    var isImportingModel by remember { mutableStateOf(false) }
    var pthConversionFileName by remember { mutableStateOf<String?>(null) }

    // Remote zero-shot clone config sheet
    var showRemoteSheet by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (container.micRecorder.isRecording.value) {
                container.micRecorder.cancel()
            }
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val ok = container.micRecorder.startRecording()
            if (!ok) {
                scope.launch { snackbarHostState.showSnackbar("无法启动麦克风，请检查录音权限") }
            }
        } else {
            scope.launch { snackbarHostState.showSnackbar("需要麦克风权限才能录制自定义音色") }
        }
    }

    val importAudioForCloneLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isProcessingClone = true
            val displayName = resolveDisplayName(context, uri)
            runCatching {
                val decoded = VoiceAudioUtils.decodeAudioUri(context, uri)
                val finalName = customVoiceName.trim().ifBlank {
                    displayName.substringBeforeLast('.').take(18).ifBlank { "导入音频音色" }
                }
                container.voiceStudio.createClonedVoiceFromAudio(
                    name = finalName,
                    promptText = promptText,
                    language = selectedPromptLang,
                    audio = decoded
                ).getOrThrow()
            }.onSuccess { created ->
                customVoiceName = ""
                selectedSection = 0
                container.audiobookPlayer.onVoiceOrModelChanged()
                snackbarHostState.showSnackbar("已生成专属音色「${created.name}」并设为当前音色")
            }.onFailure { err ->
                snackbarHostState.showSnackbar("提取音色失败：${err.message}")
            }
            isProcessingClone = false
        }
    }

    val importModelFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isImportingModel = true
            val fileName = resolveDisplayName(context, uri)
            val outcome = container.voiceStudio.importModelOrVoiceFromUri(uri, fileName)
            isImportingModel = false
            when (outcome) {
                is ModelImportOutcome.SuccessModel -> {
                    container.audiobookPlayer.onVoiceOrModelChanged()
                    snackbarHostState.showSnackbar("已激活离线模型：${outcome.model.name}")
                }
                is ModelImportOutcome.SuccessVoice -> {
                    selectedSection = 0
                    container.audiobookPlayer.onVoiceOrModelChanged()
                    snackbarHostState.showSnackbar("已导入音色：${outcome.voice.name}")
                }
                is ModelImportOutcome.CompanionAttached -> {
                    snackbarHostState.showSnackbar(outcome.message)
                }
                is ModelImportOutcome.PthNeedsConversion -> {
                    pthConversionFileName = outcome.fileName
                }
                is ModelImportOutcome.Failure -> {
                    snackbarHostState.showSnackbar(outcome.reason)
                }
            }
        }
    }

    fun shareFile(file: File, mime: String, chooserTitle: String) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, chooserTitle))
        }.onFailure {
            scope.launch { snackbarHostState.showSnackbar("分享文件失败：${it.message}") }
        }
    }

    val activeVoice = remember(voices, settings.activeVoiceId) {
        voices.firstOrNull { it.id == settings.activeVoiceId } ?: voices.first()
    }
    val activeModel = remember(installedModels, settings.activeOnnxModelId) {
        if (settings.activeOnnxModelId == VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID) {
            null
        } else if (settings.activeOnnxModelId.isBlank()) {
            installedModels.firstOrNull { it.isBundled } ?: installedModels.firstOrNull()
        } else {
            installedModels.firstOrNull { it.id == settings.activeOnnxModelId }
                ?: installedModels.firstOrNull { it.isBundled }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding()
                    .height(46.dp)
                    .padding(start = 16.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "音色工坊",
                    style = MaterialTheme.typography.headlineMedium
                )
                Spacer(Modifier.weight(1f))

                Surface(
                    onClick = {
                        if (!isImportingModel) importModelFileLauncher.launch(arrayOf("*/*"))
                    },
                    shape = RoundedCornerShape(7.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isImportingModel) {
                            CircularProgressIndicator(modifier = Modifier.size(11.dp), strokeWidth = 1.5.dp)
                        } else {
                            Icon(
                                Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "导入文件",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Compact Active Voice & Speed Bar
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(11.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = activeVoice.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val engineLabel = when {
                                    settings.remoteCloneEnabled -> "远端零样本克隆接口"
                                    activeModel?.isBundled == true -> "内置极速双音色 (小雅/超文) · 22kHz"
                                    activeModel != null -> "离线引擎 · ${activeModel.name.take(18)}"
                                    settings.activeOnnxModelId == VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID -> "系统零延迟语音引擎"
                                    else -> "正在初始化内置中文三音色引擎..."
                                }
                                Text(
                                    text = engineLabel,
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Surface(
                                onClick = {
                                    val sample = activeVoice.promptText.ifBlank {
                                        "春风拂过山岗，书页在阳光下轻轻翻动，欢迎使用奶读听书。"
                                    }
                                    val lang = if (activeVoice.language.isNotBlank() && activeVoice.language != "auto") {
                                        activeVoice.language
                                    } else {
                                        selectedPromptLang
                                    }
                                    container.audiobookPlayer.previewVoiceSample(sample, lang)
                                },
                                shape = RoundedCornerShape(7.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(Modifier.width(2.dp))
                                    Text(
                                        text = "试听",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }

                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

                        var speedDraft by remember(settings.audiobookSpeed) {
                            mutableFloatStateOf(settings.audiobookSpeed)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "朗读语速",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(6.dp))
                            Slider(
                                value = speedDraft,
                                onValueChange = { speedDraft = it },
                                onValueChangeFinished = {
                                    val rounded = (round(speedDraft * 20f) / 20f).coerceIn(0.5f, 2.5f)
                                    container.audiobookPlayer.setSpeed(rounded)
                                },
                                valueRange = 0.5f..2.5f,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(22.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                onClick = { container.audiobookPlayer.setSpeed(1.0f) },
                                shape = RoundedCornerShape(5.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text(
                                    text = "${"%.2f".format(speedDraft)}x",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 2. Clean 3-Segment Section Switcher (eliminating long cluttered page scroll)
            item {
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(2.5.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        val tabs = listOf(
                            "音色列表 (${voices.size})",
                            "声音克隆",
                            "模型与接口"
                        )
                        tabs.forEachIndexed { idx, label ->
                            val selected = selectedSection == idx
                            Surface(
                                onClick = { selectedSection = idx },
                                shape = RoundedCornerShape(7.dp),
                                color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                                shadowElevation = if (selected) 0.5.dp else 0.dp,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(vertical = 6.dp)
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3A. Section 0: Clean Hairline Voice List
            if (selectedSection == 0) {
                item {
                    CompactCardGroup(header = "选择听书音色") {
                        voices.forEachIndexed { index, voice ->
                            val isSelected = activeVoice.id == voice.id
                            var showShareMenu by remember { mutableStateOf(false) }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch {
                                            container.settingsRepo.updateActiveVoiceId(voice.id)
                                            container.audiobookPlayer.onVoiceOrModelChanged()
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier.size(18.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Text(
                                            text = voice.name,
                                            fontSize = 13.sp,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (!voice.isBuiltIn) {
                                            Text(
                                                text = "克隆",
                                                fontSize = 9.5.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.09f))
                                                    .padding(horizontal = 4.5.dp, vertical = 0.5.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = voice.subtitle,
                                        fontSize = 10.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            container.settingsRepo.updateActiveVoiceId(voice.id)
                                            val txt = voice.promptText.ifBlank {
                                                "春风拂过山岗，书页在阳光下轻轻翻动。"
                                            }
                                            container.audiobookPlayer.previewVoiceSample(txt, voice.language)
                                        }
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = "试听",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }

                                if (!voice.isBuiltIn) {
                                    Box {
                                        IconButton(
                                            onClick = { showShareMenu = true },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.Share,
                                                contentDescription = "导出",
                                                modifier = Modifier.size(14.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = showShareMenu,
                                            onDismissRequest = { showShareMenu = false }
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("导出完整音色包 (.nvp)", fontSize = 12.sp) },
                                                onClick = {
                                                    showShareMenu = false
                                                    scope.launch {
                                                        val f = container.voiceStudio.exportVoiceFileForShare(voice, rawBinOnly = false)
                                                        shareFile(f, "application/octet-stream", "导出克隆音色包 (.nvp)")
                                                    }
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("导出声纹向量 (.bin)", fontSize = 12.sp) },
                                                onClick = {
                                                    showShareMenu = false
                                                    scope.launch {
                                                        val f = container.voiceStudio.exportVoiceFileForShare(voice, rawBinOnly = true)
                                                        shareFile(f, "application/octet-stream", "导出 256 维声纹向量 (.bin)")
                                                    }
                                                }
                                            )
                                        }
                                    }

                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                container.voiceStudio.deleteCustomVoice(voice.id)
                                                snackbarHostState.showSnackbar("已删除音色「${voice.name}」")
                                            }
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "删除",
                                            modifier = Modifier.size(15.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            if (index < voices.lastIndex) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(start = 38.dp)
                                )
                            }
                        }

                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedSection = 1 }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "录制或导入音频创建新克隆音色",
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(start = 35.dp)
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedSection = 2 }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.CloudQueue,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "下载多语全量包 / 英语轻量包解锁更多音色",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }

            // 3B. Section 1: Clean Minimalist Voice Cloning Form
            if (selectedSection == 1) {
                item {
                    CompactCardGroup(header = "声音克隆（录制 6~15 秒或导入干声音频）") {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // Compact single-line Name Box
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "音色名称",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(60.dp)
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                                        .padding(horizontal = 10.dp, vertical = 7.dp)
                                ) {
                                    if (customVoiceName.isEmpty()) {
                                        Text(
                                            text = "选填，如：我的声音 / 温柔男声",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                        )
                                    }
                                    BasicTextField(
                                        value = customVoiceName,
                                        onValueChange = { customVoiceName = it },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                                            color = MaterialTheme.colorScheme.onSurface
                                        ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            // Language Switch Row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "参考文本",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    listOf("zh" to "中文", "en" to "EN", "ja" to "日语", "ko" to "韩语").forEach { (code, lbl) ->
                                        val active = selectedPromptLang == code
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(5.dp))
                                                .background(
                                                    if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                                    else MaterialTheme.colorScheme.surfaceVariant
                                                )
                                                .clickable {
                                                    selectedPromptLang = code
                                                    VoiceStudioManager.REFERENCE_PROMPTS.firstOrNull { it.first == code }?.let {
                                                        promptText = it.second
                                                    }
                                                }
                                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                        ) {
                                            Text(
                                                text = lbl,
                                                fontSize = 10.5.sp,
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }

                            // Compact Clean Reference Script Box
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(0.6.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                                    .padding(10.dp)
                            ) {
                                BasicTextField(
                                    value = promptText,
                                    onValueChange = { promptText = it },
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                        lineHeight = 18.sp
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            // Live Recording Waveform (only while recording)
                            AnimatedVisibility(visible = isRecording) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                                        .padding(10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "录音采样中 ${"%.1f".format(recordElapsedSec)}s（建议 6~15 秒）",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(30.dp),
                                        horizontalArrangement = Arrangement.spacedBy(2.5.dp, Alignment.CenterHorizontally),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        waveformBars.forEach { amp ->
                                            Box(
                                                modifier = Modifier
                                                    .width(3.5.dp)
                                                    .fillMaxHeight(amp.coerceIn(0.12f, 1f))
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.primary)
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { container.micRecorder.cancel() },
                                            shape = RoundedCornerShape(8.dp),
                                            contentPadding = PaddingValues(vertical = 6.dp),
                                            modifier = Modifier.weight(1f).height(34.dp)
                                        ) {
                                            Text("取消", fontSize = 12.sp)
                                        }
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    isProcessingClone = true
                                                    val captured = container.micRecorder.stopAndCollect()
                                                    if (captured == null) {
                                                        snackbarHostState.showSnackbar("录音不足 1 秒，请重录")
                                                    } else {
                                                        val res = container.voiceStudio.createClonedVoiceFromAudio(
                                                            name = customVoiceName.ifBlank { "麦克风克隆音色" },
                                                            promptText = promptText,
                                                            language = selectedPromptLang,
                                                            audio = captured
                                                        )
                                                        res.onSuccess { created ->
                                                            customVoiceName = ""
                                                            selectedSection = 0
                                                            container.audiobookPlayer.onVoiceOrModelChanged()
                                                            snackbarHostState.showSnackbar("已生成专属音色「${created.name}」")
                                                        }.onFailure { err ->
                                                            snackbarHostState.showSnackbar(err.message ?: "生成音色失败")
                                                        }
                                                    }
                                                    isProcessingClone = false
                                                }
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            contentPadding = PaddingValues(vertical = 6.dp),
                                            modifier = Modifier.weight(1.4f).height(34.dp)
                                        ) {
                                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("完成并生成", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }

                            if (!isRecording) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        enabled = !isProcessingClone,
                                        onClick = {
                                            val hasPerm = ContextCompat.checkSelfPermission(
                                                context,
                                                Manifest.permission.RECORD_AUDIO
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (hasPerm) {
                                                if (!container.micRecorder.startRecording()) {
                                                    scope.launch { snackbarHostState.showSnackbar("麦克风启动失败") }
                                                }
                                            } else {
                                                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                            }
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                    ) {
                                        if (isProcessingClone) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(13.dp),
                                                strokeWidth = 1.6.dp,
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text("提取中...", fontSize = 12.sp)
                                        } else {
                                            Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("麦克风录制", fontSize = 12.sp)
                                        }
                                    }

                                    OutlinedButton(
                                        enabled = !isProcessingClone,
                                        onClick = { importAudioForCloneLauncher.launch(arrayOf("audio/*", "*/*")) },
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                    ) {
                                        Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("导入音频提取", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3C. Section 2: Clean Hairline Models & Remote Interface Tab
            if (selectedSection == 2) {
                // Group 1: Active Engine Selection & File Import
                item {
                    CompactCardGroup(header = "当前本地推理引擎") {
                        installedModels.forEachIndexed { idx, m ->
                            val active = activeModel?.id == m.id &&
                                settings.activeOnnxModelId != VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID
                            if (idx > 0) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(start = 38.dp)
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch {
                                            container.settingsRepo.updateActiveOnnxModelId(m.id)
                                            container.audiobookPlayer.onVoiceOrModelChanged()
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                                    if (active) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Text(
                                            text = m.name,
                                            fontSize = 13.sp,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                        )
                                        if (m.isBundled) {
                                            Text(
                                                text = "内置",
                                                fontSize = 9.5.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.09f))
                                                    .padding(horizontal = 4.5.dp, vertical = 0.5.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${m.archLabel} · ${"%.1f".format(m.sizeBytes / (1024.0 * 1024.0))} MB",
                                        fontSize = 10.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (!m.isBundled) {
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                container.voiceStudio.deleteInstalledModel(m.id)
                                                snackbarHostState.showSnackbar("已卸载模型 ${m.name}")
                                            }
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "卸载",
                                            modifier = Modifier.size(15.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        if (installedModels.isNotEmpty()) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.padding(start = 38.dp)
                            )
                        }

                        // Optional fallback row for Android System TTS
                        val sysSelected = settings.activeOnnxModelId == VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        container.settingsRepo.updateActiveOnnxModelId(VoiceStudioManager.SYSTEM_LIGHT_ENGINE_ID)
                                        container.audiobookPlayer.onVoiceOrModelChanged()
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                                if (sysSelected) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "系统零延迟语音引擎（支持 MultiTTS / 手机自带语音）",
                                    fontSize = 12.5.sp,
                                    fontWeight = if (sysSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (sysSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "0 秒加载零等待，老机型与高倍速听书首选",
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (!isImportingModel) importModelFileLauncher.launch(arrayOf("*/*"))
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "导入本地模型 (.onnx / .bin / .zip / .pth)",
                                fontSize = 12.5.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(start = 35.dp)
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        val py = container.voiceStudio.exportPythonMakerScript()
                                        shareFile(py, "text/x-python", "导出 naidu_tts_maker.py 转换脚本")
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Code,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "导出电脑端模型转换脚本 (.py)",
                                fontSize = 12.5.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }

                // Group 2: Official Offline Models Download (Clean compact rows, no nested boxes)
                item {
                    CompactCardGroup(header = "开源离线语音模型下载") {
                        VoiceStudioManager.OFFICIAL_MODEL_CATALOG.forEachIndexed { idx, cat ->
                            val isInstalled = installedModels.any { it.id == cat.id }
                            val dl = downloadStates[cat.id]

                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Text(
                                                text = cat.title,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        val sub = when {
                                            dl?.isDownloading == true -> dl.statusText
                                            !dl?.error.isNullOrBlank() -> "失败：${dl?.error}"
                                            else -> "${cat.badge} · ${cat.sizeLabel}"
                                        }
                                        Text(
                                            text = sub,
                                            fontSize = 10.5.sp,
                                            color = if (!dl?.error.isNullOrBlank()) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    when {
                                        dl?.isDownloading == true -> {
                                            TextButton(
                                                onClick = { container.voiceStudio.cancelModelDownload(cat.id) },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                modifier = Modifier.height(26.dp)
                                            ) {
                                                Text("取消", fontSize = 11.sp)
                                            }
                                        }
                                        isInstalled -> {
                                            Icon(
                                                Icons.Rounded.CheckCircle,
                                                contentDescription = "已安装",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        else -> {
                                            Surface(
                                                onClick = { container.voiceStudio.downloadOfficialModel(cat) },
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.surface,
                                                border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outline)
                                            ) {
                                                Text(
                                                    text = "下载",
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.5.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                if (dl?.isDownloading == true) {
                                    Spacer(Modifier.height(5.dp))
                                    LinearProgressIndicator(
                                        progress = { dl.progress.coerceIn(0.02f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(2.5.dp)
                                    )
                                }
                            }

                            if (idx < VoiceStudioManager.OFFICIAL_MODEL_CATALOG.lastIndex) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(start = 12.dp)
                                )
                            }
                        }
                    }
                }

                // Group 3: Single-line Remote / LAN .pth Server Entry (config tucked into bottom sheet)
                item {
                    CompactCardGroup(header = "局域网与云端联动（选配）") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showRemoteSheet = true }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.CloudQueue,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "远端零样本克隆 (GPT-SoVITS / CosyVoice2)",
                                    fontSize = 12.5.sp
                                )
                                Text(
                                    text = "直连电脑端 .pth 服务或云端语音克隆 API",
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = if (settings.remoteCloneEnabled) "已启用" else "未启用",
                                fontSize = 11.5.sp,
                                color = if (settings.remoteCloneEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // ---- Remote / LAN .pth Server Configuration Bottom Sheet ----
    if (showRemoteSheet) {
        var remEnabled by remember(settings.remoteCloneEnabled) { mutableStateOf(settings.remoteCloneEnabled) }
        var remUrl by remember(settings.remoteCloneApiUrl) { mutableStateOf(settings.remoteCloneApiUrl) }
        var remKey by remember(settings.remoteCloneApiKey) { mutableStateOf(settings.remoteCloneApiKey) }
        var remModel by remember(settings.remoteCloneModel) { mutableStateOf(settings.remoteCloneModel) }
        var showRemKey by remember { mutableStateOf(false) }

        ModalBottomSheet(
            onDismissRequest = { showRemoteSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("远端 / 局域网零样本克隆", style = MaterialTheme.typography.titleLarge)
                    Switch(
                        checked = remEnabled,
                        onCheckedChange = { checked ->
                            remEnabled = checked
                            scope.launch {
                                container.settingsRepo.updateRemoteCloneConfig(checked, remUrl, remKey, remModel)
                                container.audiobookPlayer.onVoiceOrModelChanged()
                            }
                        },
                        modifier = Modifier.scale(0.78f)
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = remUrl.contains("siliconflow", true),
                        onClick = {
                            remUrl = "https://api.siliconflow.cn/v1"
                            remModel = "FunAudioLLM/CosyVoice2-0.5B"
                        },
                        label = { Text("硅基流动 CosyVoice2", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = remUrl.contains(":9880"),
                        onClick = {
                            remUrl = "http://192.168.1.100:9880"
                            remModel = "gpt-sovits"
                        },
                        label = { Text("局域网 GPT-SoVITS (.pth)", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = remUrl.contains("openai.com", true),
                        onClick = {
                            remUrl = "https://api.openai.com/v1"
                            remModel = "tts-1"
                        },
                        label = { Text("OpenAI TTS", fontSize = 11.sp) }
                    )
                }

                OutlinedTextField(
                    value = remUrl,
                    onValueChange = { remUrl = it },
                    label = { Text("服务地址 (Base URL)", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = remKey,
                    onValueChange = { remKey = it },
                    label = { Text("API Key（局域网可留空）", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(9.dp),
                    visualTransformation = if (showRemKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showRemKey = !showRemKey }, modifier = Modifier.size(30.dp)) {
                            Icon(
                                if (showRemKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = remModel,
                    onValueChange = { remModel = it },
                    label = { Text("模型名称", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        showRemoteSheet = false
                        scope.launch {
                            container.settingsRepo.updateRemoteCloneConfig(remEnabled, remUrl, remKey, remModel)
                            container.audiobookPlayer.onVoiceOrModelChanged()
                            snackbarHostState.showSnackbar("远端克隆接口已保存")
                        }
                    },
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.fillMaxWidth().height(38.dp)
                ) {
                    Text("保存配置", fontSize = 12.5.sp)
                }
            }
        }
    }

    // ---- Friendly .pth Conversion Dialog ----
    pthConversionFileName?.let { pthName ->
        AlertDialog(
            onDismissRequest = { pthConversionFileName = null },
            title = { Text("检测到 PyTorch 权重 ($pthName)", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    text = "`.pth / .ckpt` 为电脑端训练权重，您可通过以下任一方式使用：\n\n" +
                        "1. 离线转换：导出转换脚本在电脑上打包为 `.onnx` 离线包后导入；\n" +
                        "2. 局域网直连：电脑运行 GPT-SoVITS 后在「模型与接口 → 远端零样本克隆」填入局域网地址即可。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pthConversionFileName = null
                        scope.launch {
                            val py = container.voiceStudio.exportPythonMakerScript()
                            shareFile(py, "text/x-python", "导出 naidu_tts_maker.py")
                        }
                    }
                ) { Text("导出转换脚本") }
            },
            dismissButton = {
                TextButton(onClick = { pthConversionFileName = null }) { Text("关闭") }
            }
        )
    }
}

@Composable
private fun CompactCardGroup(
    header: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = header,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 5.dp)
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(11.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(content = content)
        }
    }
}

private fun resolveDisplayName(context: Context, uri: Uri): String {
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val name = c.getString(0)
                if (!name.isNullOrBlank()) return name
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "imported_file"
}
