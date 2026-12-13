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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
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
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.lingoreader.app.tts.VoiceProfile
import com.lingoreader.app.tts.VoiceStudioManager
import kotlinx.coroutines.launch
import java.io.File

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

    // Voice cloning workshop inputs
    var customVoiceName by remember { mutableStateOf("") }
    var selectedPromptLang by remember { mutableStateOf("zh") }
    var promptText by remember {
        mutableStateOf(VoiceStudioManager.REFERENCE_PROMPTS.first().second)
    }
    var isProcessingClone by remember { mutableStateOf(false) }
    var isImportingModel by remember { mutableStateOf(false) }
    var pthConversionFileName by remember { mutableStateOf<String?>(null) }

    // Remote zero-shot clone server config
    var showRemoteConfig by remember { mutableStateOf(settings.remoteCloneEnabled) }
    var remEnabled by remember(settings.remoteCloneEnabled) { mutableStateOf(settings.remoteCloneEnabled) }
    var remUrl by remember(settings.remoteCloneApiUrl) { mutableStateOf(settings.remoteCloneApiUrl) }
    var remKey by remember(settings.remoteCloneApiKey) { mutableStateOf(settings.remoteCloneApiKey) }
    var remModel by remember(settings.remoteCloneModel) { mutableStateOf(settings.remoteCloneModel) }
    var showRemKey by remember { mutableStateOf(false) }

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
                scope.launch { snackbarHostState.showSnackbar("无法初始化麦克风，请检查录音权限") }
            }
        } else {
            scope.launch { snackbarHostState.showSnackbar("需要麦克风权限才能录制自定义克隆音色") }
        }
    }

    // Audio file picker for voice cloning (.wav / .mp3 / .m4a / .ogg / .flac)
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
                container.audiobookPlayer.onVoiceOrModelChanged()
                snackbarHostState.showSnackbar("已从音频生成专属音色「${created.name}」并设为当前听书音色")
            }.onFailure { err ->
                snackbarHostState.showSnackbar("提取音色失败：${err.message}")
            }
            isProcessingClone = false
        }
    }

    // Universal TTS Model / Voice Pack file picker (.onnx / .bin / .nvp / .zip / .tar.bz2 / .pth)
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
                    container.audiobookPlayer.onVoiceOrModelChanged()
                    snackbarHostState.showSnackbar("已导入专属音色：${outcome.voice.name}")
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
        installedModels.firstOrNull { it.id == settings.activeOnnxModelId }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "音色工坊",
                            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 22.sp)
                        )
                        Text(
                            text = "麦克风声音克隆 · 本地 ONNX 模型 · 小说 AI 朗读",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            scope.launch {
                                val py = container.voiceStudio.exportPythonMakerScript()
                                shareFile(py, "text/x-python", "导出奶读 TTS 模型与音色生成脚本 (naidu_tts_maker.py)")
                            }
                        }
                    ) {
                        Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("生成脚本", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Hero Active Voice & Global Audiobook Speed Console
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.24f))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Rounded.GraphicEq,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "当前听书音色：${activeVoice.name}",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val engineStatus = when {
                                        settings.remoteCloneEnabled -> "远端高拟真零样本克隆已启用"
                                        activeModel != null && activeModel.supportsZeroShotCloning && !activeVoice.isBuiltIn ->
                                            "离线零样本真克隆 (${activeModel.name.take(14)})"
                                        activeModel != null ->
                                            "本地 ONNX 引擎：${activeModel.name.take(18)}"
                                        else -> "内置多语原声 + 声纹韵律引擎（免下载即用）"
                                    }
                                    Text(
                                        text = engineStatus,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                    )
                                }
                            }

                            Button(
                                onClick = {
                                    val sample = activeVoice.promptText.ifBlank {
                                        "春风拂过山岗，书页在阳光下轻轻翻动，欢迎使用奶读 AI 听书。"
                                    }
                                    container.audiobookPlayer.previewVoiceSample(sample, selectedPromptLang)
                                },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("试听", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        var speedDraft by remember(settings.audiobookSpeed) {
                            mutableFloatStateOf(settings.audiobookSpeed)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "听书语速",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.width(56.dp)
                            )
                            Slider(
                                value = speedDraft,
                                onValueChange = { speedDraft = it },
                                onValueChangeFinished = {
                                    val rounded = (kotlin.math.round(speedDraft * 20f) / 20f).coerceIn(0.5f, 2.5f)
                                    container.audiobookPlayer.setSpeed(rounded)
                                },
                                valueRange = 0.5f..2.5f,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(28.dp)
                            )
                            Text(
                                text = "${"%.2f".format(speedDraft)}x",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.width(44.dp)
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f).forEach { preset ->
                                FilterChip(
                                    selected = kotlin.math.abs(settings.audiobookSpeed - preset) < 0.03f,
                                    onClick = { container.audiobookPlayer.setSpeed(preset) },
                                    label = { Text("${preset}x", fontSize = 11.sp) }
                                )
                            }
                        }
                    }
                }
            }

            // 2. Voice Cloning Studio (Microphone Recording & Audio Import -> .nvp / .bin)
            item {
                StudioSectionCard(
                    title = "🎙️ 声音克隆工坊（生成自定义 .nvp / .bin 音色文件）",
                    subtitle = "录制 6~15 秒人声或导入一段干声音频，自动裁剪静音并提取 256 维声纹特征文件，可直接用于小说朗读或导出分享"
                ) {
                    OutlinedTextField(
                        value = customVoiceName,
                        onValueChange = { customVoiceName = it },
                        label = { Text("自定义音色名称（选填，如：我的声音 / 温柔男声）") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("参考台词：", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        listOf("zh" to "中文示例", "en" to "English", "ja" to "日本語", "ko" to "한국어").forEach { (code, lbl) ->
                            FilterChip(
                                selected = selectedPromptLang == code,
                                onClick = {
                                    selectedPromptLang = code
                                    VoiceStudioManager.REFERENCE_PROMPTS.firstOrNull { it.first == code }?.let {
                                        promptText = it.second
                                    }
                                },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = promptText,
                        onValueChange = { promptText = it },
                        label = { Text("朗读参考文本（录音时照着读效果最佳）") },
                        minLines = 2,
                        maxLines = 4,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(12.dp))

                    // Live Microphone Waveform Box when recording!
                    AnimatedVisibility(visible = isRecording) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "正在高清采样 ${"%.1f".format(recordElapsedSec)} 秒（建议 6~15 秒）",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )

                                // 28-bar dynamic waveform visualizer
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp),
                                    horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    waveformBars.forEach { amp ->
                                        Box(
                                            modifier = Modifier
                                                .width(5.dp)
                                                .fillMaxHeight(amp.coerceIn(0.1f, 1f))
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { container.micRecorder.cancel() },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("取消重录")
                                    }
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                isProcessingClone = true
                                                val captured = container.micRecorder.stopAndCollect()
                                                if (captured == null) {
                                                    snackbarHostState.showSnackbar("录音时长不足 1 秒，请重新录制")
                                                } else {
                                                    val res = container.voiceStudio.createClonedVoiceFromAudio(
                                                        name = customVoiceName.ifBlank { "麦克风克隆音色" },
                                                        promptText = promptText,
                                                        language = selectedPromptLang,
                                                        audio = captured
                                                    )
                                                    res.onSuccess { created ->
                                                        customVoiceName = ""
                                                        container.audiobookPlayer.onVoiceOrModelChanged()
                                                        snackbarHostState.showSnackbar("已生成专属音色「${created.name}」(.nvp + .bin)")
                                                    }.onFailure { err ->
                                                        snackbarHostState.showSnackbar(err.message ?: "生成音色失败")
                                                    }
                                                }
                                                isProcessingClone = false
                                            }
                                        },
                                        modifier = Modifier.weight(1.5f)
                                    ) {
                                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text("完成并生成音色", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }

                    if (!isRecording) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                enabled = !isProcessingClone,
                                onClick = {
                                    val hasPerm = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (hasPerm) {
                                        val ok = container.micRecorder.startRecording()
                                        if (!ok) {
                                            scope.launch { snackbarHostState.showSnackbar("麦克风启动失败") }
                                        }
                                    } else {
                                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1.15f)
                                    .height(46.dp)
                            ) {
                                if (isProcessingClone) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(17.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("提取声纹中...")
                                } else {
                                    Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("麦克风录制克隆", fontWeight = FontWeight.SemiBold)
                                }
                            }

                            OutlinedButton(
                                enabled = !isProcessingClone,
                                onClick = { importAudioForCloneLauncher.launch(arrayOf("audio/*", "*/*")) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                            ) {
                                Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("导入音频克隆")
                            }
                        }
                    }
                }
            }

            // 3. My Voice Library (Built-in + Custom Cloned Voices with 1-tap Share .nvp / .bin)
            item {
                StudioSectionCard(
                    title = "🎧 我的音色库 (${voices.size})",
                    subtitle = "点选切换小说朗读音色；自定义克隆音色支持导出为 .nvp 完整音色包或 256 维 .bin 声纹向量"
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        voices.forEach { voice ->
                            val isSelected = activeVoice.id == voice.id
                            var showShareMenu by remember { mutableStateOf(false) }

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        scope.launch {
                                            container.settingsRepo.updateActiveVoiceId(voice.id)
                                            container.audiobookPlayer.onVoiceOrModelChanged()
                                        }
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
                                },
                                border = if (isSelected) {
                                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                } else null
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = {
                                            scope.launch {
                                                container.settingsRepo.updateActiveVoiceId(voice.id)
                                                container.audiobookPlayer.onVoiceOrModelChanged()
                                            }
                                        }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = voice.name,
                                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (!voice.isBuiltIn) {
                                                Surface(
                                                    shape = RoundedCornerShape(5.dp),
                                                    color = MaterialTheme.colorScheme.secondaryContainer
                                                ) {
                                                    Text(
                                                        text = "专属克隆",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = voice.subtitle,
                                            style = MaterialTheme.typography.labelMedium,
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
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.VolumeUp,
                                            contentDescription = "试听音色",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }

                                    if (!voice.isBuiltIn) {
                                        Box {
                                            IconButton(
                                                onClick = { showShareMenu = true },
                                                modifier = Modifier.size(34.dp)
                                            ) {
                                                Icon(
                                                    Icons.Rounded.Share,
                                                    contentDescription = "导出自定义 TTS 音色文件",
                                                    modifier = Modifier.size(18.dp),
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = showShareMenu,
                                                onDismissRequest = { showShareMenu = false }
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text("导出完整音色包 (.nvp)") },
                                                    onClick = {
                                                        showShareMenu = false
                                                        scope.launch {
                                                            val f = container.voiceStudio.exportVoiceFileForShare(voice, rawBinOnly = false)
                                                            shareFile(f, "application/octet-stream", "导出奶读克隆音色包 (.nvp)")
                                                        }
                                                    }
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("导出 256 维声纹向量 (.bin)") },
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
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.DeleteOutline,
                                                contentDescription = "删除",
                                                modifier = Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Local Offline ONNX / BIN / PTH Model Manager
            item {
                StudioSectionCard(
                    title = "📦 本地离线 TTS 模型引擎 (.onnx / .bin / .pth)",
                    subtitle = "支持导入自己的 .onnx、voices.bin、.zip/.tar.bz2 语音包或 .nvp 音色文件；也可按需一键下载开源离线克隆底模"
                ) {
                    Button(
                        enabled = !isImportingModel,
                        onClick = { importModelFileLauncher.launch(arrayOf("*/*")) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                    ) {
                        if (isImportingModel) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(17.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("正在解析并导入模型文件...")
                        } else {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "导入本地模型或音色 (.onnx / .bin / .zip / .pth)",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    if (installedModels.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "已安装的本地 ONNX 引擎",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(6.dp))

                        // Option to temporarily bypass local ONNX and use instant lightweight voice
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch {
                                        container.settingsRepo.updateActiveOnnxModelId("")
                                        container.audiobookPlayer.onVoiceOrModelChanged()
                                    }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.activeOnnxModelId.isBlank(),
                                onClick = {
                                    scope.launch {
                                        container.settingsRepo.updateActiveOnnxModelId("")
                                        container.audiobookPlayer.onVoiceOrModelChanged()
                                    }
                                }
                            )
                            Text("使用内置轻量多语原声引擎（低内存省电）", style = MaterialTheme.typography.bodyMedium)
                        }

                        installedModels.forEach { m ->
                            val active = settings.activeOnnxModelId == m.id
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        scope.launch {
                                            container.settingsRepo.updateActiveOnnxModelId(m.id)
                                            container.audiobookPlayer.onVoiceOrModelChanged()
                                        }
                                    },
                                shape = RoundedCornerShape(12.dp),
                                color = if (active) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = active,
                                        onClick = {
                                            scope.launch {
                                                container.settingsRepo.updateActiveOnnxModelId(m.id)
                                                container.audiobookPlayer.onVoiceOrModelChanged()
                                            }
                                        }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = m.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                        Text(
                                            text = "${m.archLabel} · ${"%.1f".format(m.sizeBytes / (1024.0 * 1024.0))} MB",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                container.voiceStudio.deleteInstalledModel(m.id)
                                                snackbarHostState.showSnackbar("已卸载模型 ${m.name}")
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "卸载模型")
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                    Text(
                        text = "官方开源离线模型一键下载（按需下载，随时可删）",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(8.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VoiceStudioManager.OFFICIAL_MODEL_CATALOG.forEach { cat ->
                            val isInstalled = installedModels.any { it.id == cat.id }
                            val dl = downloadStates[cat.id]
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(5.dp),
                                                    color = if (cat.supportsZeroShotCloning) {
                                                        MaterialTheme.colorScheme.secondaryContainer
                                                    } else {
                                                        MaterialTheme.colorScheme.primaryContainer
                                                    }
                                                ) {
                                                    Text(
                                                        text = cat.badge,
                                                        style = MaterialTheme.typography.labelSmall.copy(
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.Bold
                                                        ),
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                                    )
                                                }
                                                Text(
                                                    text = cat.sizeLabel,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Spacer(Modifier.height(3.dp))
                                            Text(
                                                text = cat.title,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                            Text(
                                                text = when {
                                                    dl?.isDownloading == true -> dl.statusText
                                                    !dl?.error.isNullOrBlank() -> "下载失败：${dl?.error}"
                                                    else -> cat.description
                                                },
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (!dl?.error.isNullOrBlank()) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                            )
                                        }

                                        Spacer(Modifier.width(8.dp))
                                        when {
                                            dl?.isDownloading == true -> {
                                                TextButton(onClick = { container.voiceStudio.cancelModelDownload(cat.id) }) {
                                                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(2.dp))
                                                    Text("取消", fontSize = 12.sp)
                                                }
                                            }
                                            isInstalled -> {
                                                Icon(
                                                    Icons.Rounded.CheckCircle,
                                                    contentDescription = "已安装",
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            else -> {
                                                OutlinedButton(
                                                    onClick = { container.voiceStudio.downloadOfficialModel(cat) },
                                                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 4.dp),
                                                    modifier = Modifier.height(32.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("下载", fontSize = 12.sp)
                                                }
                                            }
                                        }
                                    }

                                    if (dl?.isDownloading == true) {
                                        Spacer(Modifier.height(6.dp))
                                        LinearProgressIndicator(
                                            progress = { dl.progress.coerceIn(0.02f, 1f) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 5. Optional Remote / LAN Zero-Shot Cloning (CosyVoice2 / GPT-SoVITS .pth server)
            item {
                StudioSectionCard(
                    title = "☁️ 电脑端 .pth / 云端零样本克隆联动（选配）",
                    subtitle = "无需转换 .pth！直接连接局域网电脑运行的 GPT-SoVITS (:9880) 或硅基流动 CosyVoice2 接口，自动上传上方录制的参考声音做 95% 真人级克隆"
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("启用远端高拟真零样本克隆", style = MaterialTheme.typography.bodyLarge)
                        Switch(
                            checked = remEnabled,
                            onCheckedChange = { checked ->
                                remEnabled = checked
                                showRemoteConfig = true
                                scope.launch {
                                    container.settingsRepo.updateRemoteCloneConfig(checked, remUrl, remKey, remModel)
                                    container.audiobookPlayer.onVoiceOrModelChanged()
                                }
                            }
                        )
                    }

                    TextButton(
                        onClick = { showRemoteConfig = !showRemoteConfig },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text(if (showRemoteConfig) "收起接口参数 ▲" else "展开配置接口地址与密钥 ▼", fontSize = 12.sp)
                    }

                    AnimatedVisibility(visible = showRemoteConfig) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilterChip(
                                    selected = remUrl.contains("siliconflow", true),
                                    onClick = {
                                        remUrl = "https://api.siliconflow.cn/v1"
                                        remModel = "FunAudioLLM/CosyVoice2-0.5B"
                                    },
                                    label = { Text("硅基流动 CosyVoice2", fontSize = 12.sp) }
                                )
                                FilterChip(
                                    selected = remUrl.contains(":9880"),
                                    onClick = {
                                        remUrl = "http://192.168.1.100:9880"
                                        remModel = "gpt-sovits"
                                    },
                                    label = { Text("局域网 GPT-SoVITS (.pth)", fontSize = 12.sp) }
                                )
                                FilterChip(
                                    selected = remUrl.contains("openai.com", true),
                                    onClick = {
                                        remUrl = "https://api.openai.com/v1"
                                        remModel = "tts-1"
                                    },
                                    label = { Text("OpenAI TTS", fontSize = 12.sp) }
                                )
                            }

                            OutlinedTextField(
                                value = remUrl,
                                onValueChange = { remUrl = it },
                                label = { Text("TTS 服务地址 (Base URL)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = remKey,
                                onValueChange = { remKey = it },
                                label = { Text("API Key（局域网 GPT-SoVITS 可留空）") },
                                singleLine = true,
                                visualTransformation = if (showRemKey) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showRemKey = !showRemKey }) {
                                        Icon(
                                            if (showRemKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = null
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = remModel,
                                onValueChange = { remModel = it },
                                label = { Text("语音模型名称") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    scope.launch {
                                        container.settingsRepo.updateRemoteCloneConfig(remEnabled, remUrl, remKey, remModel)
                                        container.audiobookPlayer.onVoiceOrModelChanged()
                                        snackbarHostState.showSnackbar("远端语音克隆接口已保存")
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("保存远端克隆配置")
                            }
                        }
                    }
                }
            }
        }
    }

    // Friendly guide dialog when user picks a raw PyTorch .pth / .ckpt file
    pthConversionFileName?.let { pthName ->
        AlertDialog(
            onDismissRequest = { pthConversionFileName = null },
            title = { Text("检测到 PyTorch 权重 ($pthName)") },
            text = {
                Text(
                    "`.pth / .ckpt` 是电脑端 PyTorch 训练态张量字典，不含端侧计算图与词表，手机无法直接裸跑。您有两种方式立即使用它：\n\n" +
                        "1️⃣ 【手机纯离线运行】：点击下方「导出转换脚本 (naidu_tts_maker.py)」，在电脑上将其一键打包为 `.onnx + tokens.txt` 的 `.zip` 离线语音包再导入奶读。\n" +
                        "2️⃣ 【局域网直连免转换】：在电脑上用 GPT-SoVITS 打开该 `.pth`，并在本页底部填入电脑局域网地址 (`http://电脑IP:9880`) 即可无线畅听！"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pthConversionFileName = null
                        scope.launch {
                            val py = container.voiceStudio.exportPythonMakerScript()
                            shareFile(py, "text/x-python", "导出 naidu_tts_maker.py 转换脚本")
                        }
                    }
                ) {
                    Text("导出 Python 转换脚本")
                }
            },
            dismissButton = {
                TextButton(onClick = { pthConversionFileName = null }) {
                    Text("知道了")
                }
            }
        )
    }
}

@Composable
private fun StudioSectionCard(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            content()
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
