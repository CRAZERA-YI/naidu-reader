package com.lingoreader.app.ui.settings

import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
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
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lingoreader.app.AppContainer
import com.lingoreader.app.data.model.AppLanguage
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
    val context = LocalContext.current
    val appVersionName = remember(context) {
        runCatching {
            val pm = context.packageManager
            val pInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            pInfo.versionName?.takeIf { it.isNotBlank() } ?: "1.5.1"
        }.getOrDefault("1.5.1")
    }

    var dictWordCount by remember { mutableIntStateOf(container.offlineDictionary.getWordCount()) }

    var showPageTurnPicker by remember { mutableStateOf(false) }
    var showTargetLangSheet by remember { mutableStateOf(false) }
    var showDictPacksSheet by remember { mutableStateOf(false) }
    var showOnlineAiSheet by remember { mutableStateOf(false) }
    var showVoicePrefsSheet by remember { mutableStateOf(false) }
    var showGuideDialog by remember { mutableStateOf(false) }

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
                snackbarHostState.showSnackbar("已导入${targetLang.label}离线词包（$cnt 词条）")
            }.onFailure { err ->
                snackbarHostState.showSnackbar("导入词包失败：${err.message}")
            }
        }
    }

    LaunchedEffect(Unit) {
        container.offlineDictionary.ensureReady()
        dictWordCount = container.offlineDictionary.getWordCount()
        container.dictPackManager.scanInstalledPacks()
    }

    val currentTargetLang = AppLanguage.fromCode(settings.targetLanguage.ifBlank { "zh" })
    val installedPackCount = remember(dictPacks) { dictPacks.values.count { it.isInstalled } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding()
                    .height(46.dp)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "设置",
                    style = MaterialTheme.typography.headlineMedium
                )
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
            // 1. General Mode (1 crisp row, zero duplication)
            item {
                SlimSettingsGroup(header = "通用") {
                    SlimSwitchRow(
                        title = "启用单词本与查词学习",
                        subtitle = if (settings.vocabModuleEnabled) {
                            "开启中：显示单词本、双击查词与生词划线"
                        } else {
                            "已关闭：纯净通用阅读器（双击正文句子直接开始听书，原有生词保留）"
                        },
                        checked = settings.vocabModuleEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch { container.settingsRepo.updateVocabModuleEnabled(enabled) }
                        }
                    )
                }
            }

            // 2. Reading & Page Turning (Single-line minimalist rows)
            item {
                SlimSettingsGroup(header = "阅读与翻页") {
                    // Paper theme dots
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 13.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("阅读背景", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = settings.readerTheme.label,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            ReaderTheme.entries.forEach { theme ->
                                val selected = settings.readerTheme == theme
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color(AndroidColor.parseColor(theme.bgHex)))
                                        .border(
                                            width = if (selected) 1.6.dp else 0.7.dp,
                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                            shape = CircleShape
                                        )
                                        .clickable {
                                            scope.launch { container.settingsRepo.updateReaderTheme(theme) }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (selected) {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = theme.label,
                                            tint = Color(AndroidColor.parseColor(theme.textHex)),
                                            modifier = Modifier.size(11.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    SlimDivider()

                    SlimStepperRow(
                        title = "默认字号",
                        valueText = "${settings.fontSizeSp}",
                        onDecrement = {
                            scope.launch { container.settingsRepo.updateFontSize(settings.fontSizeSp - 1) }
                        },
                        onIncrement = {
                            scope.launch { container.settingsRepo.updateFontSize(settings.fontSizeSp + 1) }
                        }
                    )

                    SlimDivider()

                    SlimNavRow(
                        title = "翻页动画",
                        valueText = settings.pageTurnMode.label,
                        onClick = { showPageTurnPicker = true }
                    )

                    SlimDivider()

                    SlimStepperRow(
                        title = "自动翻页间隔",
                        valueText = "${settings.autoTurnIntervalSec}s",
                        onDecrement = {
                            val next = (settings.autoTurnIntervalSec - 2).coerceAtLeast(2)
                            scope.launch { container.settingsRepo.updateAutoTurnIntervalSec(next) }
                        },
                        onIncrement = {
                            val next = (settings.autoTurnIntervalSec + 2).coerceAtMost(60)
                            scope.launch { container.settingsRepo.updateAutoTurnIntervalSec(next) }
                        }
                    )

                    SlimDivider()

                    SlimSwitchRow(
                        title = "音量键翻页",
                        checked = settings.volumeKeyPaging,
                        onCheckedChange = { scope.launch { container.settingsRepo.updateVolumeKeyPaging(it) } }
                    )
                }
            }

            // 3. Dictionary & Lookup (Collapsed cleanly when in Pure Reader mode)
            item {
                AnimatedVisibility(visible = settings.vocabModuleEnabled) {
                    SlimSettingsGroup(header = "查词与词库") {
                        SlimSwitchRow(
                            title = "双击单词查词",
                            checked = settings.tapToTranslate,
                            onCheckedChange = { scope.launch { container.settingsRepo.updateTapToTranslate(it) } }
                        )

                        SlimDivider()

                        SlimSwitchRow(
                            title = "正文高亮生词下划线",
                            checked = settings.highlightVocab,
                            onCheckedChange = { scope.launch { container.settingsRepo.updateHighlightVocab(it) } }
                        )

                        SlimDivider()

                        SlimSwitchRow(
                            title = "查词自动发音",
                            checked = settings.autoPronounceOnTap,
                            onCheckedChange = { scope.launch { container.settingsRepo.updateAutoPronounce(it) } }
                        )

                        SlimDivider()

                        SlimNavRow(
                            title = "默认译入语种",
                            valueText = currentTargetLang.label,
                            onClick = { showTargetLangSheet = true }
                        )

                        SlimDivider()

                        SlimNavRow(
                            title = "离线词典与多语包",
                            valueText = if (installedPackCount > 0) "已装 $installedPackCount 个外语包" else "内置英汉",
                            onClick = { showDictPacksSheet = true }
                        )

                        SlimDivider()

                        SlimNavRow(
                            title = "在线翻译与 AI 接口",
                            valueText = if (settings.aiEnabled && settings.aiApiKey.isNotBlank()) {
                                settings.aiModel.take(12)
                            } else {
                                settings.onlineEngine.label.substringBefore(" ")
                            },
                            onClick = { showOnlineAiSheet = true }
                        )

                        SlimDivider()

                        SlimStepperRow(
                            title = "每日复习目标",
                            valueText = "${settings.dailyReviewGoal}词",
                            onDecrement = {
                                val next = (settings.dailyReviewGoal - 5).coerceAtLeast(5)
                                scope.launch { container.settingsRepo.updateDailyReviewGoal(next) }
                            },
                            onIncrement = {
                                val next = (settings.dailyReviewGoal + 5).coerceAtMost(100)
                                scope.launch { container.settingsRepo.updateDailyReviewGoal(next) }
                            }
                        )
                    }
                }
            }

            // 4. Pronunciation & About
            item {
                SlimSettingsGroup(header = "语音与关于") {
                    SlimNavRow(
                        title = "单词发音偏好",
                        valueText = "${if (settings.ttsAccent == "UK") "英音" else "美音"} · ${"%.2f".format(settings.ttsSpeed)}x",
                        onClick = { showVoicePrefsSheet = true }
                    )

                    SlimDivider()

                    SlimNavRow(
                        title = "操作说明与关于奶读",
                        valueText = "v$appVersionName",
                        onClick = { showGuideDialog = true }
                    )
                }
            }
        }
    }

    // ---- Secondary Sheets & Dialogs ----

    if (showPageTurnPicker) {
        ModalBottomSheet(
            onDismissRequest = { showPageTurnPicker = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 24.dp)
            ) {
                Text("翻页动画", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                PageTurnMode.entries.forEach { mode ->
                    val active = settings.pageTurnMode == mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                scope.launch { container.settingsRepo.updatePageTurnMode(mode) }
                                showPageTurnPicker = false
                            }
                            .padding(horizontal = 6.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = mode.label,
                            fontSize = 13.5.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                        if (active) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showTargetLangSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTargetLangSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("默认译入语种", style = MaterialTheme.typography.titleLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    AppLanguage.TARGET_LANGUAGES.forEach { lang ->
                        FilterChip(
                            selected = currentTargetLang == lang,
                            onClick = {
                                scope.launch {
                                    container.settingsRepo.updateTargetLanguage(lang.code)
                                    snackbarHostState.showSnackbar("默认译入语种已设为：${lang.label}")
                                }
                                showTargetLangSheet = false
                            },
                            label = { Text("${lang.label} (${lang.badge})", fontSize = 11.5.sp) }
                        )
                    }
                }
            }
        }
    }

    if (showDictPacksSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDictPacksSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("离线词典与多语包", style = MaterialTheme.typography.titleLarge)
                    TextButton(
                        onClick = { showLocalPackLangPicker = true },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("导入 .zdb", fontSize = 11.5.sp)
                    }
                }

                Text(
                    text = "已内置英语 ⇄ 中文核心词库（${if (dictWordCount > 0) "$dictWordCount" else "41,106"} 词条），其余语种按需下载：",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Surface(
                    shape = RoundedCornerShape(11.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        AppLanguage.DOWNLOADABLE_PACKS.forEachIndexed { idx, lang ->
                            val info = dictPacks[lang.code]
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${lang.label} · ${lang.nativeName}",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        val sub = when {
                                            info?.isInstalled == true ->
                                                "已安装 · ${info.wordCount} 词条 (${formatPackSize(info.sizeBytes)})"
                                            info?.isDownloading == true ->
                                                "下载中 ${(info.progress * 100).toInt()}%"
                                            !info?.error.isNullOrBlank() -> info?.error.orEmpty()
                                            else -> lang.packDesc
                                        }
                                        Text(
                                            text = sub,
                                            fontSize = 10.5.sp,
                                            color = if (!info?.error.isNullOrBlank()) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                    when {
                                        info?.isDownloading == true -> {
                                            TextButton(
                                                onClick = { container.dictPackManager.cancelDownload(lang.code) },
                                                contentPadding = PaddingValues(horizontal = 6.dp),
                                                modifier = Modifier.height(26.dp)
                                            ) { Text("取消", fontSize = 11.sp) }
                                        }
                                        info?.isInstalled == true -> {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    Icons.Rounded.CheckCircle,
                                                    contentDescription = "已安装",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                IconButton(
                                                    onClick = {
                                                        scope.launch {
                                                            container.dictPackManager.deletePack(lang)
                                                            snackbarHostState.showSnackbar("已卸载${lang.label}词包")
                                                        }
                                                    },
                                                    modifier = Modifier.size(26.dp)
                                                ) {
                                                    Icon(
                                                        Icons.Rounded.DeleteOutline,
                                                        contentDescription = "卸载",
                                                        modifier = Modifier.size(14.dp),
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                        else -> {
                                            Surface(
                                                onClick = { container.dictPackManager.downloadPack(lang) },
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.surface,
                                                border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outline)
                                            ) {
                                                Text(
                                                    text = "下载",
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.5.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                if (info?.isDownloading == true) {
                                    Spacer(Modifier.height(4.dp))
                                    LinearProgressIndicator(
                                        progress = { info.progress.coerceIn(0.02f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(2.dp)
                                    )
                                }
                            }
                            if (idx < AppLanguage.DOWNLOADABLE_PACKS.lastIndex) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(start = 12.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showOnlineAiSheet) {
        var aiEnabled by remember(settings.aiEnabled) { mutableStateOf(settings.aiEnabled) }
        var aiBaseUrl by remember(settings.aiBaseUrl) { mutableStateOf(settings.aiBaseUrl) }
        var aiApiKey by remember(settings.aiApiKey) { mutableStateOf(settings.aiApiKey) }
        var aiModel by remember(settings.aiModel) { mutableStateOf(settings.aiModel) }
        var showApiKey by remember { mutableStateOf(false) }
        var isTestingAi by remember { mutableStateOf(false) }
        var aiTestResult by remember { mutableStateOf<String?>(null) }

        ModalBottomSheet(
            onDismissRequest = { showOnlineAiSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 540.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("在线翻译与 AI 接口", style = MaterialTheme.typography.titleLarge)

                OnlineEngine.entries.forEach { engine ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { scope.launch { container.settingsRepo.updateOnlineEngine(engine) } }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = settings.onlineEngine == engine,
                            onClick = { scope.launch { container.settingsRepo.updateOnlineEngine(engine) } },
                            modifier = Modifier.scale(0.82f)
                        )
                        Column {
                            Text(engine.label, fontSize = 12.5.sp)
                            Text(engine.desc, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                HorizontalDivider(thickness = 0.5.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("自定义 AI 语境精讲（选配）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Switch(
                        checked = aiEnabled,
                        onCheckedChange = { checked ->
                            aiEnabled = checked
                            scope.launch { container.settingsRepo.updateAiConfig(checked, aiBaseUrl, aiApiKey, aiModel) }
                        },
                        modifier = Modifier.scale(0.76f)
                    )
                }

                AnimatedVisibility(visible = aiEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = aiBaseUrl.contains("deepseek", true),
                                onClick = { aiBaseUrl = "https://api.deepseek.com/v1"; aiModel = "deepseek-chat" },
                                label = { Text("DeepSeek", fontSize = 11.sp) }
                            )
                            FilterChip(
                                selected = aiBaseUrl.contains("dashscope", true),
                                onClick = { aiBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1"; aiModel = "qwen-turbo" },
                                label = { Text("通义千问", fontSize = 11.sp) }
                            )
                            FilterChip(
                                selected = aiBaseUrl.contains("openai.com", true),
                                onClick = { aiBaseUrl = "https://api.openai.com/v1"; aiModel = "gpt-4o-mini" },
                                label = { Text("OpenAI", fontSize = 11.sp) }
                            )
                        }

                        OutlinedTextField(
                            value = aiBaseUrl,
                            onValueChange = { aiBaseUrl = it },
                            label = { Text("Base URL", fontSize = 11.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = aiApiKey,
                            onValueChange = { aiApiKey = it },
                            label = { Text("API Key", fontSize = 11.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(9.dp),
                            visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showApiKey = !showApiKey }, modifier = Modifier.size(28.dp)) {
                                    Icon(
                                        if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = aiModel,
                            onValueChange = { aiModel = it },
                            label = { Text("Model", fontSize = 11.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        container.settingsRepo.updateAiConfig(aiEnabled, aiBaseUrl, aiApiKey, aiModel)
                                        snackbarHostState.showSnackbar("AI 接口配置已保存")
                                        showOnlineAiSheet = false
                                    }
                                },
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f).height(36.dp)
                            ) { Text("保存", fontSize = 12.sp) }

                            OutlinedButton(
                                enabled = !isTestingAi && aiApiKey.isNotBlank(),
                                onClick = {
                                    scope.launch {
                                        isTestingAi = true
                                        aiTestResult = null
                                        container.settingsRepo.updateAiConfig(aiEnabled, aiBaseUrl, aiApiKey, aiModel)
                                        val temp = settings.copy(aiEnabled = true, aiBaseUrl = aiBaseUrl, aiApiKey = aiApiKey, aiModel = aiModel)
                                        val res = container.translationService.requestAiExplanation(
                                            "serendipity",
                                            "Finding that rare bookshop was pure serendipity.",
                                            temp
                                        )
                                        isTestingAi = false
                                        aiTestResult = res.fold(
                                            onSuccess = { "连接成功：\n$it" },
                                            onFailure = { "连接失败：${it.message}" }
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f).height(36.dp)
                            ) {
                                if (isTestingAi) {
                                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.6.dp)
                                } else {
                                    Text("测试连接", fontSize = 12.sp)
                                }
                            }
                        }

                        if (!aiTestResult.isNullOrBlank()) {
                            Text(
                                text = aiTestResult!!,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(9.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showVoicePrefsSheet) {
        var speedDraft by remember(settings.ttsSpeed) { mutableFloatStateOf(settings.ttsSpeed) }
        ModalBottomSheet(
            onDismissRequest = { showVoicePrefsSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("单词发音偏好", style = MaterialTheme.typography.titleLarge)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("优先缓存真人原声", fontSize = 13.sp)
                        Text("断网时自动回退系统离线 TTS", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = settings.preferHumanVoice,
                        onCheckedChange = { scope.launch { container.settingsRepo.updatePreferHumanVoice(it) } },
                        modifier = Modifier.scale(0.76f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = settings.ttsAccent == "US",
                        onClick = { scope.launch { container.settingsRepo.updateTtsSettings("US", settings.ttsSpeed) } },
                        label = { Text("美音 (US)", fontSize = 11.5.sp) }
                    )
                    FilterChip(
                        selected = settings.ttsAccent == "UK",
                        onClick = { scope.launch { container.settingsRepo.updateTtsSettings("UK", settings.ttsSpeed) } },
                        label = { Text("英音 (UK)", fontSize = 11.5.sp) }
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
                        shape = RoundedCornerShape(7.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp)
                    ) { Text("试听", fontSize = 11.5.sp) }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("朗读语速", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    Slider(
                        value = speedDraft,
                        onValueChange = { speedDraft = it },
                        onValueChangeFinished = {
                            scope.launch { container.settingsRepo.updateTtsSettings(settings.ttsAccent, speedDraft) }
                        },
                        valueRange = 0.75f..1.35f,
                        modifier = Modifier.weight(1f).height(22.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("${"%.2f".format(speedDraft)}x", fontSize = 11.5.sp, modifier = Modifier.width(38.dp))
                }
            }
        }
    }

    if (showLocalPackLangPicker) {
        AlertDialog(
            onDismissRequest = { showLocalPackLangPicker = false },
            title = { Text("选择词包语种", style = MaterialTheme.typography.titleLarge) },
            text = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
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
                            label = { Text("${lang.label} (${lang.badge})", fontSize = 11.5.sp) }
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showLocalPackLangPicker = false }) { Text("取消") }
            }
        )
    }

    if (showGuideDialog) {
        AlertDialog(
            onDismissRequest = { showGuideDialog = false },
            title = { Text("奶读 NaiDu · v$appVersionName", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = "• 三列书架与快速目录：支持自定义创建子书架与 8 种排序；章节目录右侧支持滑轨快速拖拽及一键「定位当前」。\n" +
                            "• 双形态切换：书架顶栏「学习/纯读」或设置首项可一键隐藏/恢复单词本；纯净模式下双击正文任意句子直接开始 AI 听书。\n" +
                            "• 极速离线 AI 听书：默认内置小雅 / 超文双音色与双工全时预加载，支持跨页长句自动翻页、听书时自由回看前文不强跳（可一键「回到朗读处」）及退出阅读页后台跨章续播。\n" +
                            "• 十语种查词与音色工坊：按需下载多语离线词包与 SM-2 记忆复习；音色工坊支持麦克风 6~15 秒声音克隆、导入本地 .onnx 模型及远端克隆接口。",
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 19.sp)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showGuideDialog = false }) { Text("关闭") }
            }
        )
    }
}

@Composable
private fun SlimSettingsGroup(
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

@Composable
private fun SlimDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 13.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

@Composable
private fun SlimNavRow(
    title: String,
    valueText: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 10.5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = valueText,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(2.dp))
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.size(15.dp)
        )
    }
}

@Composable
private fun SlimStepperRow(
    title: String,
    valueText: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                onClick = onDecrement,
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(width = 25.dp, height = 23.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("−", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            Text(
                text = valueText,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(38.dp),
                maxLines = 1
            )
            Surface(
                onClick = onIncrement,
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(width = 25.dp, height = 23.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("+", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun SlimSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 13.dp, vertical = if (subtitle == null) 5.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.scale(0.74f)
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
