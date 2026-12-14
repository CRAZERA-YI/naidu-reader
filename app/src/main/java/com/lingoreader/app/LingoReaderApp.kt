package com.lingoreader.app

import android.app.Application
import android.content.Context
import android.webkit.WebSettings
import androidx.compose.runtime.Stable
import com.lingoreader.app.data.db.AppDatabaseHelper
import com.lingoreader.app.data.prefs.SettingsRepository
import com.lingoreader.app.data.repository.BookRepository
import com.lingoreader.app.data.repository.VocabRepository
import com.lingoreader.app.translation.DictPackManager
import com.lingoreader.app.translation.OfflineDictionary
import com.lingoreader.app.translation.TranslationService
import com.lingoreader.app.translation.TtsManager
import com.lingoreader.app.tts.MicVoiceRecorder
import com.lingoreader.app.tts.NovelAudiobookPlayer
import com.lingoreader.app.tts.SherpaOnnxEngine
import com.lingoreader.app.tts.VoiceStudioManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Stable
class AppContainer(private val appContext: Context) {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val dbHelper = AppDatabaseHelper(appContext)
    val settingsRepo = SettingsRepository(appContext, applicationScope)
    val bookRepo = BookRepository(appContext, dbHelper, settingsRepo)
    val offlineDictionary = OfflineDictionary(appContext)
    val dictPackManager = DictPackManager(appContext, offlineDictionary, applicationScope)
    val vocabRepo = VocabRepository(appContext, dbHelper, offlineDictionary)
    val translationService = TranslationService(offlineDictionary, dbHelper)
    val ttsManager = TtsManager(appContext)
    val sherpaEngine = SherpaOnnxEngine(appContext)
    val voiceStudio = VoiceStudioManager(appContext, settingsRepo, sherpaEngine, applicationScope)
    val micRecorder = MicVoiceRecorder(applicationScope)
    val audiobookPlayer = NovelAudiobookPlayer(appContext, settingsRepo, voiceStudio, sherpaEngine, applicationScope).apply {
        onBackgroundNextChapter = { bookId, nextChIdx ->
            val book = runCatching { bookRepo.getBookById(bookId) }.getOrNull()
            val parsed = book?.let { runCatching { bookRepo.loadParsedBook(it) }.getOrNull() }
            if (book != null && parsed != null && nextChIdx in parsed.chapters.indices) {
                val nextCh = parsed.chapters[nextChIdx]
                val bookLang = book.language.takeIf { it.isNotBlank() && it != "auto" }
                    ?: settingsRepo.settingsFlow.value.defaultSourceLang.ifBlank { "en" }
                runCatching { bookRepo.updateProgress(bookId, nextChIdx, 0f, parsed.chapters.size) }
                startOrLoadChapter(
                    bookId = bookId,
                    bookTitle = book.title,
                    bookLanguage = bookLang,
                    chapterIndex = nextCh.index,
                    chapterTitle = nextCh.title,
                    chapterHtml = nextCh.htmlContent,
                    startSentenceIndex = 0,
                    autoPlay = true,
                    expandPanel = false,
                    nextChapterHtml = parsed.chapters.getOrNull(nextChIdx + 1)?.htmlContent
                )
            } else {
                pause()
            }
        }
    }

    // Registered by ReaderScreen while active to intercept hardware Volume Up/Down for page turning
    @Volatile
    var volumeKeyPageHandler: ((isNext: Boolean) -> Boolean)? = null

    fun warmUp() {
        applicationScope.launch(Dispatchers.IO) {
            bookRepo.initialize()
            vocabRepo.refresh()
        }
        applicationScope.launch(Dispatchers.IO) {
            offlineDictionary.ensureReady()
            dictPackManager.scanInstalledPacks()
            voiceStudio.initialize()
        }
        // Pre-warm Android WebView engine in background after first UI frames settle
        applicationScope.launch(Dispatchers.IO) {
            delay(400)
            runCatching { WebSettings.getDefaultUserAgent(appContext) }
        }
    }
}

class LingoReaderApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.warmUp()
    }
}
