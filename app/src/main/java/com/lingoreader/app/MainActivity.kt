package com.lingoreader.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lingoreader.app.data.model.ReviewMode
import com.lingoreader.app.data.model.ReviewScope
import com.lingoreader.app.ui.bookshelf.BookshelfScreen
import com.lingoreader.app.ui.reader.GlobalAudiobookMiniBar
import com.lingoreader.app.ui.reader.ReaderScreen
import com.lingoreader.app.ui.settings.SettingsScreen
import com.lingoreader.app.ui.theme.LingoReaderTheme
import com.lingoreader.app.ui.tts.VoiceStudioScreen
import com.lingoreader.app.ui.vocab.AudioRadioScreen
import com.lingoreader.app.ui.vocab.ReviewScreen
import com.lingoreader.app.ui.vocab.VocabScreen
import com.lingoreader.app.ui.vocab.WordDetailScreen

class MainActivity : ComponentActivity() {

    private val pendingOpenUri = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            pendingOpenUri.value = intent.data
        }

        val container = (application as LingoReaderApp).container

        setContent {
            LingoReaderTheme {
                LingoReaderRoot(
                    container = container,
                    pendingUri = pendingOpenUri.value,
                    onUriHandled = { pendingOpenUri.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_VIEW && intent.data != null) {
            pendingOpenUri.value = intent.data
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val handler = (application as LingoReaderApp).container.volumeKeyPageHandler
        if (handler != null) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> if (handler(true)) return true
                KeyEvent.KEYCODE_VOLUME_UP -> if (handler(false)) return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        val handler = (application as LingoReaderApp).container.volumeKeyPageHandler
        if (handler != null && (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP)) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }
}

private data class BottomTab(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val MAIN_TABS = listOf(
    BottomTab("bookshelf", "书架", Icons.Rounded.AutoStories),
    BottomTab("vocab", "单词本", Icons.Rounded.Bookmark),
    BottomTab("voice_studio", "音色工坊", Icons.Rounded.GraphicEq),
    BottomTab("settings", "设置", Icons.Rounded.Settings)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LingoReaderRoot(
    container: AppContainer,
    pendingUri: Uri?,
    onUriHandled: () -> Unit
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val settings by container.settingsRepo.settingsFlow.collectAsState()
    val audiobookState by container.audiobookPlayer.state.collectAsState()
    val voices by container.voiceStudio.voices.collectAsState()

    val visibleTabs = remember(settings.vocabModuleEnabled) {
        if (settings.vocabModuleEnabled) {
            MAIN_TABS
        } else {
            MAIN_TABS.filterNot { it.route == "vocab" }
        }
    }

    LaunchedEffect(settings.vocabModuleEnabled, currentRoute) {
        if (!settings.vocabModuleEnabled && currentRoute == "vocab") {
            navController.navigate("bookshelf") {
                popUpTo(navController.graph.findStartDestination().id) { inclusive = false }
                launchSingleTop = true
            }
        }
    }

    LaunchedEffect(pendingUri) {
        val uri = pendingUri ?: return@LaunchedEffect
        onUriHandled()
        val imported = container.bookRepo.importFromUri(uri).getOrNull()
        if (imported != null) {
            navController.navigate("reader/${imported.id}?chapter=-1")
        }
    }

    val showBottomBar = currentRoute == "bookshelf" ||
        currentRoute == "vocab" ||
        currentRoute == "voice_studio" ||
        currentRoute == "settings"

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp
                ) {
                    Column(modifier = Modifier.navigationBarsPadding()) {
                        if (audiobookState.isActive) {
                            val activeVoice = remember(voices, settings.activeVoiceId) {
                                voices.firstOrNull { it.id == settings.activeVoiceId } ?: voices.first()
                            }
                            GlobalAudiobookMiniBar(
                                state = audiobookState,
                                activeVoice = activeVoice,
                                onOpenReader = {
                                    if (audiobookState.bookId.isNotBlank()) {
                                        navController.navigate("reader/${audiobookState.bookId}?chapter=${audiobookState.chapterIndex}") {
                                            launchSingleTop = true
                                        }
                                    }
                                },
                                onTogglePlay = { container.audiobookPlayer.togglePlayPause() },
                                onNextSentence = { container.audiobookPlayer.skipNextSentence() },
                                onExit = { container.audiobookPlayer.exitAudiobook() }
                            )
                        }
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            horizontalArrangement = Arrangement.SpaceAround,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            visibleTabs.forEach { tab ->
                                val selected = currentRoute == tab.route
                                val tint = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) {
                                            if (!selected) {
                                                navController.navigate(tab.route) {
                                                    popUpTo(navController.graph.findStartDestination().id) {
                                                        saveState = true
                                                    }
                                                    launchSingleTop = true
                                                    restoreState = true
                                                }
                                            }
                                        }
                                        .padding(vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    if (tab.route == "vocab") {
                                        VocabNavBadgeIcon(
                                            container = container,
                                            icon = tab.icon,
                                            label = tab.label,
                                            tint = tint
                                        )
                                    } else {
                                        Icon(
                                            imageVector = tab.icon,
                                            contentDescription = tab.label,
                                            tint = tint,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = tab.label,
                                        fontSize = 10.sp,
                                        lineHeight = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = tint
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = if (showBottomBar) {
                Modifier.padding(bottom = innerPadding.calculateBottomPadding())
            } else {
                Modifier
            }
        ) {
            NavHost(
                navController = navController,
                startDestination = "bookshelf",
                enterTransition = { fadeIn(animationSpec = tween(150)) },
                exitTransition = { fadeOut(animationSpec = tween(120)) },
                popEnterTransition = { fadeIn(animationSpec = tween(150)) },
                popExitTransition = { fadeOut(animationSpec = tween(120)) }
            ) {
                composable("bookshelf") {
                    BookshelfScreen(
                        container = container,
                        onOpenBook = { bookId ->
                            navController.navigate("reader/$bookId?chapter=-1")
                        }
                    )
                }
                composable("vocab") {
                    VocabScreen(
                        container = container,
                        onStartReview = { mode, reviewScope, bookId, limit ->
                            val encodedBook = Uri.encode(bookId)
                            navController.navigate("review?mode=${mode.id}&scope=${reviewScope.id}&bookId=$encodedBook&limit=$limit")
                        },
                        onOpenWordDetail = { wordId ->
                            navController.navigate("vocab_detail/$wordId")
                        },
                        onOpenAudioRadio = {
                            navController.navigate("audio_radio")
                        }
                    )
                }
                composable("voice_studio") {
                    VoiceStudioScreen(container = container)
                }
                composable("settings") {
                    SettingsScreen(container = container)
                }
                composable(
                    route = "reader/{bookId}?chapter={chapter}",
                    arguments = listOf(
                        navArgument("bookId") { type = NavType.StringType },
                        navArgument("chapter") { type = NavType.IntType; defaultValue = -1 }
                    )
                ) { entry ->
                    val bookId = entry.arguments?.getString("bookId").orEmpty()
                    val chapter = entry.arguments?.getInt("chapter") ?: -1
                    ReaderScreen(
                        bookId = bookId,
                        container = container,
                        onBack = { navController.popBackStack() },
                        initialChapterOverride = chapter,
                        onOpenWordDetail = { wordId ->
                            navController.navigate("vocab_detail/$wordId")
                        },
                        onOpenVoiceStudio = {
                            navController.navigate("voice_studio") {
                                launchSingleTop = true
                            }
                        }
                    )
                }
                composable(
                    route = "vocab_detail/{wordId}",
                    arguments = listOf(navArgument("wordId") { type = NavType.LongType })
                ) { entry ->
                    val wordId = entry.arguments?.getLong("wordId") ?: 0L
                    WordDetailScreen(
                        wordId = wordId,
                        container = container,
                        onBack = { navController.popBackStack() },
                        onJumpToBook = { bookId, chapterIndex ->
                            navController.navigate("reader/$bookId?chapter=$chapterIndex")
                        }
                    )
                }
                composable(
                    route = "review?mode={mode}&scope={scope}&bookId={bookId}&limit={limit}",
                    arguments = listOf(
                        navArgument("mode") { type = NavType.StringType; defaultValue = "flashcard" },
                        navArgument("scope") { type = NavType.StringType; defaultValue = "due" },
                        navArgument("bookId") { type = NavType.StringType; defaultValue = "" },
                        navArgument("limit") { type = NavType.IntType; defaultValue = 20 }
                    )
                ) { entry ->
                    val mode = ReviewMode.fromId(entry.arguments?.getString("mode"))
                    val reviewScope = ReviewScope.fromId(entry.arguments?.getString("scope"))
                    val bookId = Uri.decode(entry.arguments?.getString("bookId").orEmpty())
                    val limit = entry.arguments?.getInt("limit") ?: 20
                    ReviewScreen(
                        initialMode = mode,
                        reviewScope = reviewScope,
                        bookId = bookId,
                        limit = limit,
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }
                composable("audio_radio") {
                    AudioRadioScreen(
                        container = container,
                        onBack = { navController.popBackStack() }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VocabNavBadgeIcon(
    container: AppContainer,
    icon: ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color
) {
    val vocabList by container.vocabRepo.words.collectAsState()
    val dueCount by remember(vocabList) {
        derivedStateOf { vocabList.count { it.isDue() } }
    }
    if (dueCount > 0) {
        BadgedBox(
            badge = {
                Badge {
                    Text(
                        text = dueCount.coerceAtMost(99).toString(),
                        fontSize = 8.5.sp,
                        lineHeight = 10.sp
                    )
                }
            }
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp))
        }
    } else {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp))
    }
}
