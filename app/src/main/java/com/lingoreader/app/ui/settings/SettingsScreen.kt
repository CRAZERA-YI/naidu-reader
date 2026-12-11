package com.lingoreader.app.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lingoreader.app.AppContainer
import com.lingoreader.app.data.model.AppLanguage
import com.lingoreader.app.data.model.AppSettings
import com.lingoreader.app.data.model.OnlineEngine
import com.lingoreader.app.data.model.PageTurnMode
import com.lingoreader.app.data.model.ReaderTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    container: AppContainer
) {
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepo.settingsFlow.collectAsState()
    val dictPacks by container.dictPackManager.packs.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    var dictWordCount by remember { mutableIntStateOf(container.offlineDictionary.getWordCount()) }
    var packLangToImport by remember { mutableStateOf<AppLanguage?>(null) }
    var showLocalPackLangPicker by remember { mutableStateOf(false) }

    val importPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val targetLang = packLangToImport
        if (uri == null || targetLang == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = container.dictPackManager.importPackFromUri(targetLang, uri)
            res.onSuccess { cnt ->
                snackbarHostState.showSnackbar("已导入${targetLang.label}离线词包（共 $cnt 词条）")
            }.onFailure { err ->
                snackbarHostState.showSnackbar("导入词包失败：${err.message}")
            }
        }
    }

    // Local editable AI form state synced when settings load
    var aiEnabled by remember(settings.aiEnabled) { mutableStateOf(settings.aiEnabled) }
    var aiBaseUrl by remember(settings.aiBaseUrl) { mutableStateOf(settings.aiBaseUrl) }
    var aiApiKey by remember(settings.aiApiKey) { mutableStateOf(settings.aiApiKey) }
    var aiModel by remember(settings.aiModel) { mutableStateOf(settings.aiModel) }
    var showApiKey by remember { mutableStateOf(false) }
    var isTestingAi by remember { mutableStateOf(false) }
    var aiTestResult by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        container.offlineDictionary.ensureReady()
        dictWordCount = container.offlineDictionary.getWordCount()
        container.dictPackManager.scanInstalledPacks()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "设置",
                        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 22.sp)
                    )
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
            // 1. Multilingual Target Language & On-Demand Offline Dictionary Packs
            item {
                val currentTarget = AppLanguage.fromCode(settings.targetLanguage.ifBlank { "zh" })
                SectionCard(title = "多语种互译与按需离线语言包") {
                    Text(
                        text = "默认译入目标语种（查词与划句翻译目标）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AppLanguage.TARGET_LANGUAGES.forEach { lang ->
                            FilterChip(
                                selected = currentTarget == lang,
                                onClick = {
                                    scope.launch {
                                        container.settingsRepo.updateTargetLanguage(lang.code)
                                        snackbarHostState.showSnackbar("全局译入语种已切换为：${lang.label}")
                                    }
                                },
                                label = { Text("${lang.label} (${lang.badge})") }
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    // Built-in English <-> Chinese ECDICT status
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = if (dictWordCount > 0) "英语 ⇄ 中文 核心离线词库（内置）" else "正在初始化内置离线词库...",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = if (dictWordCount > 0) {
                                    "已内置 $dictWordCount 词条 + 33,867 词形还原，免下载断网毫秒查词"
                                } else {
                                    "包含四六级、考研、雅思、托福、GRE 与牛津核心词汇"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "按需下载多语种离线词包（保持安装包仅 ~6.8MB，用哪门语言下哪门）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(8.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppLanguage.DOWNLOADABLE_PACKS.forEach { lang ->
                            val info = dictPacks[lang.code]
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(5.dp),
                                                    color = MaterialTheme.colorScheme.primaryContainer
                                                ) {
                                                    Text(
                                                        text = lang.badge,
                                                        style = MaterialTheme.typography.labelMedium.copy(
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.Bold
                                                        ),
                                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                                    )
                                                }
                                                Text(
                                                    text = "${lang.label} · ${lang.nativeName}",
                                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                                                )
                                            }
                                            Spacer(Modifier.height(2.dp))
                                            val subtitle = when {
                                                info?.isInstalled == true ->
                                                    "已就绪 · ${info.wordCount} 词条 (${formatPackSize(info.sizeBytes)}) · 支持断网毫秒查词"
                                                info?.isDownloading == true ->
                                                    "正在高速下载 ${(info.progress * 100).toInt()}%..."
                                                !info?.error.isNullOrBlank() ->
                                                    info?.error.orEmpty()
                                                else -> lang.packDesc
                                            }
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (!info?.error.isNullOrBlank()) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                            )
                                        }

                                        Spacer(Modifier.width(8.dp))

                                        when {
                                            info?.isDownloading == true -> {
                                                TextButton(
                                                    onClick = { container.dictPackManager.cancelDownload(lang.code) },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(15.dp))
                                                    Spacer(Modifier.width(2.dp))
                                                    Text("取消", fontSize = 12.sp)
                                                }
                                            }
                                            info?.isInstalled == true -> {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(
                                                        Icons.Rounded.CheckCircle,
                                                        contentDescription = "已安装",
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(19.dp)
                                                    )
                                                    IconButton(
                                                        onClick = {
                                                            scope.launch {
                                                                container.dictPackManager.deletePack(lang)
                                                                snackbarHostState.showSnackbar("已卸载${lang.label}离线词包")
                                                            }
                                                        },
                                                        modifier = Modifier.size(32.dp)
                                                    ) {
                                                        Icon(
                                                            Icons.Rounded.DeleteOutline,
                                                            contentDescription = "卸载词包",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                            }
                                            else -> {
                                                OutlinedButton(
                                                    onClick = { container.dictPackManager.downloadPack(lang) },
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

                                    if (info?.isDownloading == true) {
                                        Spacer(Modifier.height(6.dp))
                                        LinearProgressIndicator(
                                            progress = { info.progress.coerceIn(0.02f, 1f) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { showLocalPackLangPicker = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("从本地导入自定义词典包 (.zdb / .db)")
                    }
                }
            }

            // 2. Online Phrase/Sentence Translation Engine
            item {
                SectionCard(title = "在线划词 / 划句翻译引擎") {
                    OnlineEngine.entries.forEach { engine ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch { container.settingsRepo.updateOnlineEngine(engine) }
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.onlineEngine == engine,
                                onClick = {
                                    scope.launch { container.settingsRepo.updateOnlineEngine(engine) }
                                }
                            )
                            Spacer(Modifier.width(6.dp))
                            Column {
                                Text(engine.label, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    engine.desc,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // 3. Optional Custom AI Translation (OpenAI-compatible)
            item {
                SectionCard(title = "自定义 AI 语境翻译（选配）") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("划句优先使用 AI 翻译", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "支持 DeepSeek、通义千问、OpenAI 等兼容接口，结合语境讲解",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Switch(
                            checked = aiEnabled,
                            onCheckedChange = { checked ->
                                aiEnabled = checked
                                scope.launch {
                                    container.settingsRepo.updateAiConfig(checked, aiBaseUrl, aiApiKey, aiModel)
                                }
                            }
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Text("快捷预设：", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = aiBaseUrl.contains("deepseek", true),
                            onClick = {
                                aiBaseUrl = "https://api.deepseek.com/v1"
                                aiModel = "deepseek-chat"
                            },
                            label = { Text("DeepSeek", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = aiBaseUrl.contains("dashscope", true),
                            onClick = {
                                aiBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1"
                                aiModel = "qwen-turbo"
                            },
                            label = { Text("通义千问", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = aiBaseUrl.contains("openai.com", true),
                            onClick = {
                                aiBaseUrl = "https://api.openai.com/v1"
                                aiModel = "gpt-4o-mini"
                            },
                            label = { Text("OpenAI", fontSize = 12.sp) }
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = aiBaseUrl,
                        onValueChange = { aiBaseUrl = it },
                        label = { Text("API Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = aiApiKey,
                        onValueChange = { aiApiKey = it },
                        label = { Text("API Key") },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = "显示或隐藏 Key"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = aiModel,
                        onValueChange = { aiModel = it },
                        label = { Text("模型名称 (Model)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    container.settingsRepo.updateAiConfig(aiEnabled, aiBaseUrl, aiApiKey, aiModel)
                                    snackbarHostState.showSnackbar("AI 翻译配置已保存")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("保存配置")
                        }
                        OutlinedButton(
                            enabled = !isTestingAi && aiApiKey.isNotBlank(),
                            onClick = {
                                scope.launch {
                                    isTestingAi = true
                                    aiTestResult = null
                                    container.settingsRepo.updateAiConfig(aiEnabled, aiBaseUrl, aiApiKey, aiModel)
                                    val tempSettings = settings.copy(
                                        aiEnabled = true,
                                        aiBaseUrl = aiBaseUrl,
                                        aiApiKey = aiApiKey,
                                        aiModel = aiModel
                                    )
                                    val res = container.translationService.requestAiExplanation(
                                        "serendipity",
                                        "Finding that rare bookshop was pure serendipity.",
                                        tempSettings
                                    )
                                    isTestingAi = false
                                    aiTestResult = res.fold(
                                        onSuccess = { "连接成功：\n$it" },
                                        onFailure = { "连接失败：${it.message}" }
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isTestingAi) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("测试连接")
                            }
                        }
                    }
                    if (!aiTestResult.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                        ) {
                            Text(
                                text = aiTestResult!!,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }

            // 4. Pronunciation Settings (Multilingual Real Human Voice + TTS fallback)
            item {
                SectionCard(title = "多语种原声发音与朗读") {
                    SettingSwitchRow(
                        title = "优先使用原声语音（推荐）",
                        subtitle = "自动获取英(美/英)、日、韩、德、西、法、葡、俄等纯正音频并缓存到本地，断网自动回退系统多语 TTS",
                        checked = settings.preferHumanVoice,
                        onCheckedChange = { scope.launch { container.settingsRepo.updatePreferHumanVoice(it) } }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = settings.ttsAccent == "US",
                            onClick = {
                                scope.launch { container.settingsRepo.updateTtsSettings("US", settings.ttsSpeed) }
                            },
                            label = { Text("默认美音 (US)") }
                        )
                        FilterChip(
                            selected = settings.ttsAccent == "UK",
                            onClick = {
                                scope.launch { container.settingsRepo.updateTtsSettings("UK", settings.ttsSpeed) }
                            },
                            label = { Text("默认英音 (UK)") }
                        )
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(
                            onClick = {
                                container.ttsManager.speak(
                                    text = "serendipity",
                                    accent = settings.ttsAccent,
                                    speed = settings.ttsSpeed,
                                    preferHumanVoice = settings.preferHumanVoice
                                )
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("试听", fontSize = 13.sp)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    var speedDraft by remember(settings.ttsSpeed) { mutableFloatStateOf(settings.ttsSpeed) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("语速", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(44.dp))
                        Slider(
                            value = speedDraft,
                            onValueChange = { speedDraft = it },
                            onValueChangeFinished = {
                                scope.launch { container.settingsRepo.updateTtsSettings(settings.ttsAccent, speedDraft) }
                            },
                            valueRange = 0.75f..1.35f,
                            modifier = Modifier.weight(1f)
                        )
                        Text("%.2fx".format(speedDraft), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(44.dp))
                    }
                }
            }

            // 5. Reading behavior defaults (Theme, Font Size, Page Turn Mode, Volume Key, Auto Turn, Double Tap)
            item {
                SectionCard(title = "阅读排版与翻页偏好") {
                    Text("默认阅读主题", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ReaderTheme.entries.forEach { theme ->
                            FilterChip(
                                selected = settings.readerTheme == theme,
                                onClick = { scope.launch { container.settingsRepo.updateReaderTheme(theme) } },
                                label = { Text(theme.label) }
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    var fontDraft by remember(settings.fontSizeSp) { mutableFloatStateOf(settings.fontSizeSp.toFloat()) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("字号", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(44.dp))
                        Slider(
                            value = fontDraft,
                            onValueChange = { fontDraft = it },
                            onValueChangeFinished = {
                                scope.launch { container.settingsRepo.updateFontSize(fontDraft.toInt()) }
                            },
                            valueRange = 14f..30f,
                            modifier = Modifier.weight(1f)
                        )
                        Text("${fontDraft.toInt()}px", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(44.dp))
                    }

                    Spacer(Modifier.height(8.dp))
                    Text("翻页动画模式", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PageTurnMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.pageTurnMode == mode,
                                onClick = { scope.launch { container.settingsRepo.updatePageTurnMode(mode) } },
                                label = { Text(mode.label) }
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    var autoTurnDraft by remember(settings.autoTurnIntervalSec) { mutableFloatStateOf(settings.autoTurnIntervalSec.toFloat()) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("自动翻页", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(64.dp))
                        Slider(
                            value = autoTurnDraft,
                            onValueChange = { autoTurnDraft = it },
                            onValueChangeFinished = {
                                scope.launch { container.settingsRepo.updateAutoTurnIntervalSec(autoTurnDraft.toInt()) }
                            },
                            valueRange = 2f..60f,
                            modifier = Modifier.weight(1f)
                        )
                        Text("${autoTurnDraft.toInt()}秒", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(42.dp))
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingSwitchRow(
                        title = "音量键翻页",
                        subtitle = "阅读时按音量下键下一页，音量上键上一页",
                        checked = settings.volumeKeyPaging,
                        onCheckedChange = { scope.launch { container.settingsRepo.updateVolumeKeyPaging(it) } }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingSwitchRow(
                        title = "双击单词弹出翻译小窗",
                        subtitle = "支持英/日/韩/德/西/法/葡/意/俄/中 10 语种智能分词查词，单击两侧流畅翻页",
                        checked = settings.tapToTranslate,
                        onCheckedChange = { scope.launch { container.settingsRepo.updateTapToTranslate(it) } }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingSwitchRow(
                        title = "正文中高亮已收藏生词",
                        subtitle = "再次遇到生词本中的单词时显示下划虚线提示",
                        checked = settings.highlightVocab,
                        onCheckedChange = { scope.launch { container.settingsRepo.updateHighlightVocab(it) } }
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    SettingSwitchRow(
                        title = "查词时自动朗读原声发音",
                        subtitle = "每次双击任意语种单词立即播放对应语种纯正读音",
                        checked = settings.autoPronounceOnTap,
                        onCheckedChange = { scope.launch { container.settingsRepo.updateAutoPronounce(it) } }
                    )
                }
            }

            // 6. About & Tips
            item {
                SectionCard(title = "使用技巧") {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            Icons.AutoMirrored.Rounded.MenuBook,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "• 十语种原版阅读与互译：支持英语、日语、韩语、德语、西班牙语、法语、葡萄牙语、意大利语、俄语及中文，导入书籍自动识别语种，也可在阅读顶栏随时切换「源语种 → 目标语种」。\n" +
                                "• 按需下载离线语言包：基础安装包保持约 6.8MB 超轻量，按需下载任意语种离线词包后，无网也能毫秒查词与词形还原。\n" +
                                "• 小说式左右翻页：支持覆盖、仿真、平移、淡入淡出、无动画 5 种模式；支持音量键翻页与定时自动翻页。\n" +
                                "• 双击智能分词查词：内置 Intl.Segmenter 无空格日/汉分词与欧韩词尾还原，双击任意单词即刻弹出详尽释义与原声发音。\n" +
                                "• 多语种单词本复习：内置十语种自由互译台、按语种筛选、SM-2 遗忘曲线记忆卡片与 5 种复习测验。",
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showLocalPackLangPicker) {
        AlertDialog(
            onDismissRequest = { showLocalPackLangPicker = false },
            title = { Text("选择要导入词包的语种") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "选择对应语种后，从手机存储中选取 .zdb (GZIP SQLite) 或 .db (SQLite) 词典文件：",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AppLanguage.DOWNLOADABLE_PACKS.forEach { lang ->
                            FilterChip(
                                selected = packLangToImport == lang,
                                onClick = {
                                    packLangToImport = lang
                                    showLocalPackLangPicker = false
                                    importPackLauncher.launch(arrayOf("*/*"))
                                },
                                label = { Text("${lang.label} (${lang.badge})") }
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showLocalPackLangPicker = false }) {
                    Text("取消")
                }
            }
        )
    }
}

private fun formatPackSize(bytes: Long): String {
    if (bytes <= 0L) return "0 KB"
    return if (bytes < 1024L * 1024L) {
        "${bytes / 1024L} KB"
    } else {
        "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }
}

@Composable
private fun SectionCard(
    title: String,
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
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
