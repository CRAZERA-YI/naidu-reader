package com.lingoreader.app.ui.bookshelf

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lingoreader.app.AppContainer
import com.lingoreader.app.data.model.AppLanguage
import com.lingoreader.app.data.model.Book
import com.lingoreader.app.data.model.BookFormat
import com.lingoreader.app.data.model.BookShelf
import com.lingoreader.app.data.model.BookSortMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Collator
import java.util.Locale
import kotlin.math.abs

private const val SHELF_ALL = "__ALL__"
private const val SHELF_UNGROUPED = "__UNGROUPED__"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun BookshelfScreen(
    container: AppContainer,
    onOpenBook: (String) -> Unit
) {
    val books by container.bookRepo.books.collectAsState()
    val shelves by container.bookRepo.shelves.collectAsState()
    val vocabWords by container.vocabRepo.words.collectAsState()
    val settings by container.settingsRepo.settingsFlow.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val shelfMap = remember(shelves) { shelves.associateBy { it.id } }

    val bookVocabCounts = remember(vocabWords) {
        val counts = HashMap<String, Int>()
        for (w in vocabWords) {
            val bookIds = buildSet {
                if (w.bookId.isNotBlank()) add(w.bookId)
                w.allContexts.forEach { if (it.bookId.isNotBlank()) add(it.bookId) }
            }
            for (bId in bookIds) {
                counts[bId] = (counts[bId] ?: 0) + 1
            }
        }
        counts
    }

    var activeShelfFilter by rememberSaveable { mutableStateOf(SHELF_ALL) }
    // Reset filter to ALL if active sub-shelf was deleted
    if (activeShelfFilter != SHELF_ALL && activeShelfFilter != SHELF_UNGROUPED && shelfMap[activeShelfFilter] == null) {
        activeShelfFilter = SHELF_ALL
    }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var selectedFormat by rememberSaveable { mutableStateOf<BookFormat?>(null) }
    var showSortMenu by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }

    // Sub-bookshelf & Book action states
    var showCreateShelfDialog by remember { mutableStateOf(false) }
    var pendingMoveIdsAfterCreate by remember { mutableStateOf<List<String>>(emptyList()) }
    var shelfToRename by remember { mutableStateOf<BookShelf?>(null) }
    var shelfToDelete by remember { mutableStateOf<BookShelf?>(null) }
    var showManageShelvesSheet by remember { mutableStateOf(false) }

    var actionTargetBook by remember { mutableStateOf<Book?>(null) }
    var booksToDeleteConfirm by remember { mutableStateOf<List<Book>>(emptyList()) }

    // Batch multi-select state
    var batchMode by remember { mutableStateOf(false) }
    val selectedBookIds = remember { mutableStateListOf<String>() }
    var showBatchMoveSheet by remember { mutableStateOf(false) }

    fun exitBatchMode() {
        batchMode = false
        selectedBookIds.clear()
    }

    BackHandler(enabled = batchMode) {
        exitBatchMode()
    }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val targetShelf = if (activeShelfFilter != SHELF_ALL && activeShelfFilter != SHELF_UNGROUPED) {
            activeShelfFilter
        } else {
            ""
        }
        scope.launch {
            isImporting = true
            val res = container.bookRepo.importFromUri(uri, targetShelfId = targetShelf)
            isImporting = false
            res.onSuccess { imported ->
                val shelfSuffix = shelfMap[targetShelf]?.let { "（已归入「${it.name}」）" }.orEmpty()
                snackbarHostState.showSnackbar("已导入《${imported.title}》$shelfSuffix")
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "导入失败，请确认文件为 TXT / MD / EPUB")
            }
        }
    }

    val sortedAndFilteredBooks = remember(
        books,
        shelves,
        activeShelfFilter,
        searchQuery,
        selectedFormat,
        settings.bookSortMode
    ) {
        val validShelfIds = shelves.map { it.id }.toHashSet()
        val filtered = books.filter { book ->
            val effectiveShelf = if (book.shelfId in validShelfIds) book.shelfId else ""
            val shelfOk = when (activeShelfFilter) {
                SHELF_ALL -> true
                SHELF_UNGROUPED -> effectiveShelf.isEmpty()
                else -> effectiveShelf == activeShelfFilter
            }
            val fmtOk = selectedFormat == null || book.format == selectedFormat
            val queryOk = searchQuery.isBlank() ||
                book.title.contains(searchQuery, ignoreCase = true) ||
                book.author.contains(searchQuery, ignoreCase = true)
            shelfOk && fmtOk && queryOk
        }

        val collator = Collator.getInstance(Locale.CHINA)
        when (settings.bookSortMode) {
            BookSortMode.RECENT_READ -> filtered.sortedWith(
                compareByDescending<Book> { it.lastReadAt > 0L }
                    .thenByDescending { if (it.lastReadAt > 0L) it.lastReadAt else it.addedAt }
            )
            BookSortMode.RECENT_ADDED -> filtered.sortedByDescending { it.addedAt }
            BookSortMode.TITLE_ASC -> filtered.sortedWith { a, b -> collator.compare(a.title, b.title) }
            BookSortMode.PROGRESS_DESC -> filtered.sortedWith(
                compareByDescending<Book> { it.overallProgress }
                    .thenByDescending { it.lastReadAt }
            )
            BookSortMode.PROGRESS_UNREAD -> filtered.sortedWith(
                compareBy<Book> { it.overallProgress }
                    .thenByDescending { it.addedAt }
            )
            BookSortMode.AUTHOR_ASC -> filtered.sortedWith { a, b ->
                val aa = a.author.ifBlank { "~~~~" }
                val bb = b.author.ifBlank { "~~~~" }
                val c = collator.compare(aa, bb)
                if (c != 0) c else collator.compare(a.title, b.title)
            }
            BookSortMode.SIZE_DESC -> filtered.sortedByDescending { it.fileSize }
            BookSortMode.FORMAT_GROUP -> filtered.sortedWith(
                compareBy<Book> { it.format.ordinal }
                    .thenComparator { a, b -> collator.compare(a.title, b.title) }
            )
        }
    }

    val recentBook = remember(books) {
        books.filter { it.lastReadAt > 0L }.maxByOrNull { it.lastReadAt }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding()
            ) {
                if (batchMode) {
                    // Compact Batch Edit Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = ::exitBatchMode, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.Close, contentDescription = "退出多选", modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "已选 ${selectedBookIds.size} 本",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        TextButton(
                            onClick = {
                                val visibleIds = sortedAndFilteredBooks.map { it.id }
                                if (selectedBookIds.size == visibleIds.size && visibleIds.isNotEmpty()) {
                                    selectedBookIds.clear()
                                } else {
                                    selectedBookIds.clear()
                                    selectedBookIds.addAll(visibleIds)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Rounded.SelectAll, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (selectedBookIds.size == sortedAndFilteredBooks.size && sortedAndFilteredBooks.isNotEmpty()) "取消全选" else "全选",
                                fontSize = 12.sp
                            )
                        }
                    }
                } else {
                    // Compact Main Bookshelf Top Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .padding(start = 16.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "奶读",
                            style = MaterialTheme.typography.headlineMedium
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "${books.size} 本",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(Modifier.weight(1f))

                        // 1. Compact Learning / Pure Mode Pill
                        Surface(
                            onClick = {
                                val next = !settings.vocabModuleEnabled
                                scope.launch {
                                    container.settingsRepo.updateVocabModuleEnabled(next)
                                    snackbarHostState.showSnackbar(
                                        if (next) "已开启学习模式（显示单词本）" else "已切换纯读模式（隐藏单词本）"
                                    )
                                }
                            },
                            shape = RoundedCornerShape(7.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (settings.vocabModuleEnabled) {
                                        Icons.Rounded.School
                                    } else {
                                        Icons.AutoMirrored.Rounded.MenuBook
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                    tint = if (settings.vocabModuleEnabled) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = if (settings.vocabModuleEnabled) "学习" else "纯读",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        Spacer(Modifier.width(2.dp))

                        // 2. Search Icon
                        IconButton(
                            onClick = {
                                showSearch = !showSearch
                                if (!showSearch) searchQuery = ""
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = if (showSearch) Icons.Rounded.Close else Icons.Rounded.Search,
                                contentDescription = "搜索",
                                modifier = Modifier.size(17.dp),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        // 3. Sort, Format Filter & View Mode Menu
                        Box {
                            IconButton(
                                onClick = { showSortMenu = true },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Sort,
                                    contentDescription = "排序与视图",
                                    modifier = Modifier.size(17.dp),
                                    tint = if (selectedFormat != null) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                            }
                            DropdownMenu(
                                expanded = showSortMenu,
                                onDismissRequest = { showSortMenu = false }
                            ) {
                                // Grid vs List View Toggle
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (settings.bookshelfGridMode) "切换为紧凑列表视图" else "切换为三列宫格视图",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (settings.bookshelfGridMode) {
                                                Icons.AutoMirrored.Rounded.FormatListBulleted
                                            } else {
                                                Icons.Rounded.GridView
                                            },
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    onClick = {
                                        showSortMenu = false
                                        scope.launch {
                                            container.settingsRepo.updateBookshelfGridMode(!settings.bookshelfGridMode)
                                        }
                                    }
                                )
                                HorizontalDivider(thickness = 0.5.dp)

                                // Sort options header
                                Text(
                                    text = "排序方式",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                )
                                BookSortMode.entries.forEach { mode ->
                                    val active = settings.bookSortMode == mode
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = mode.label,
                                                fontSize = 12.5.sp,
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                            )
                                        },
                                        trailingIcon = {
                                            if (active) {
                                                Icon(
                                                    Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                        },
                                        onClick = {
                                            showSortMenu = false
                                            scope.launch { container.settingsRepo.updateBookSortMode(mode) }
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)
                                    )
                                }

                                HorizontalDivider(thickness = 0.5.dp)
                                Text(
                                    text = "按格式筛选",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                )
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    MiniPillTag(
                                        text = "全部",
                                        selected = selectedFormat == null,
                                        onClick = {
                                            selectedFormat = null
                                            showSortMenu = false
                                        }
                                    )
                                    BookFormat.entries.forEach { fmt ->
                                        MiniPillTag(
                                            text = fmt.label,
                                            selected = selectedFormat == fmt,
                                            onClick = {
                                                selectedFormat = if (selectedFormat == fmt) null else fmt
                                                showSortMenu = false
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        // 4. Batch Multi-Select Button
                        IconButton(
                            onClick = { batchMode = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Checklist,
                                contentDescription = "批量管理",
                                modifier = Modifier.size(17.dp),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Spacer(Modifier.width(2.dp))

                        // 5. Compact Import Button
                        Surface(
                            onClick = {
                                if (!isImporting) openDocLauncher.launch(arrayOf("*/*"))
                            },
                            shape = RoundedCornerShape(7.dp),
                            color = MaterialTheme.colorScheme.onSurface
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isImporting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(11.dp),
                                        strokeWidth = 1.5.dp,
                                        color = MaterialTheme.colorScheme.surface
                                    )
                                } else {
                                    Icon(
                                        Icons.Rounded.Add,
                                        contentDescription = "导入书籍",
                                        modifier = Modifier.size(13.dp),
                                        tint = MaterialTheme.colorScheme.surface
                                    )
                                }
                                Spacer(Modifier.width(2.dp))
                                Text(
                                    text = "导入",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.surface
                                )
                            }
                        }
                    }
                }

                // Compact Search Input Bar
                AnimatedVisibility(visible = showSearch && !batchMode) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(9.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Search,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(6.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "搜索书名或作者...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (searchQuery.isNotEmpty()) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "清空",
                                    modifier = Modifier
                                        .size(15.dp)
                                        .clickable { searchQuery = "" },
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // Sub-Bookshelves Tab Bar (自定义子书架分组栏)
                val validIds = remember(shelves) { shelves.map { it.id }.toHashSet() }
                val ungroupedCount = remember(books, validIds) {
                    books.count { it.shelfId !in validIds }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ShelfTabPill(
                        label = "全部",
                        count = books.size,
                        selected = activeShelfFilter == SHELF_ALL,
                        onClick = { activeShelfFilter = SHELF_ALL }
                    )

                    shelves.forEach { shelf ->
                        val cnt = books.count { it.shelfId == shelf.id }
                        ShelfTabPill(
                            label = shelf.name,
                            count = cnt,
                            selected = activeShelfFilter == shelf.id,
                            onClick = { activeShelfFilter = shelf.id },
                            onLongClick = { showManageShelvesSheet = true }
                        )
                    }

                    if (shelves.isNotEmpty() && ungroupedCount > 0) {
                        ShelfTabPill(
                            label = "未分组",
                            count = ungroupedCount,
                            selected = activeShelfFilter == SHELF_UNGROUPED,
                            onClick = { activeShelfFilter = SHELF_UNGROUPED }
                        )
                    }

                    if (selectedFormat != null) {
                        Surface(
                            onClick = { selectedFormat = null },
                            shape = RoundedCornerShape(7.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${selectedFormat!!.label} ✕",
                                    fontSize = 10.5.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }

                    // Create / Manage Custom Sub-Bookshelf Action Pill
                    Surface(
                        onClick = {
                            if (shelves.isEmpty()) {
                                pendingMoveIdsAfterCreate = emptyList()
                                showCreateShelfDialog = true
                            } else {
                                showManageShelvesSheet = true
                            }
                        },
                        shape = RoundedCornerShape(7.dp),
                        color = Color.Transparent,
                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (shelves.isEmpty()) Icons.Rounded.Add else Icons.Rounded.FolderOpen,
                                contentDescription = "子书架管理",
                                modifier = Modifier.size(12.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = if (shelves.isEmpty()) "新建子书架" else "管理分组",
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (batchMode) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp
                ) {
                    Column {
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                enabled = selectedBookIds.isNotEmpty(),
                                onClick = { showBatchMoveSheet = true }
                            ) {
                                Icon(Icons.Rounded.DriveFileMove, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("移入子书架", fontSize = 12.sp)
                            }

                            TextButton(
                                enabled = selectedBookIds.isNotEmpty(),
                                onClick = {
                                    pendingMoveIdsAfterCreate = selectedBookIds.toList()
                                    showCreateShelfDialog = true
                                }
                            ) {
                                Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("新建并移入", fontSize = 12.sp)
                            }

                            TextButton(
                                enabled = selectedBookIds.isNotEmpty(),
                                onClick = {
                                    val targets = books.filter { it.id in selectedBookIds }
                                    if (targets.isNotEmpty()) {
                                        booksToDeleteConfirm = targets
                                    }
                                }
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = if (selectedBookIds.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = "删除",
                                    fontSize = 12.sp,
                                    color = if (selectedBookIds.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        val showRecentStrip = recentBook != null && !batchMode && searchQuery.isBlank() && activeShelfFilter == SHELF_ALL

        if (sortedAndFilteredBooks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                EmptyBookshelfState(
                    isFiltered = searchQuery.isNotBlank() || selectedFormat != null || activeShelfFilter != SHELF_ALL,
                    activeShelfName = shelfMap[activeShelfFilter]?.name,
                    onImportClick = { openDocLauncher.launch(arrayOf("*/*")) }
                )
            }
        } else if (settings.bookshelfGridMode) {
            // 3-Books-Per-Row Modern Minimalist Grid
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (showRecentStrip && recentBook != null) {
                    item(span = { GridItemSpan(3) }, key = "recent_strip") {
                        SlimContinueReadingBar(
                            book = recentBook,
                            onClick = { onOpenBook(recentBook.id) }
                        )
                    }
                }

                items(sortedAndFilteredBooks, key = { it.id }) { book ->
                    val isSelected = book.id in selectedBookIds
                    val shelfName = if (activeShelfFilter == SHELF_ALL) shelfMap[book.shelfId]?.name else null
                    val vocabCnt = if (settings.vocabModuleEnabled) (bookVocabCounts[book.id] ?: 0) else 0
                    BookGridCell(
                        book = book,
                        shelfName = shelfName,
                        vocabCount = vocabCnt,
                        batchMode = batchMode,
                        isSelected = isSelected,
                        onClick = {
                            if (batchMode) {
                                if (isSelected) selectedBookIds.remove(book.id) else selectedBookIds.add(book.id)
                            } else {
                                onOpenBook(book.id)
                            }
                        },
                        onLongClick = {
                            if (!batchMode) {
                                actionTargetBook = book
                            }
                        }
                    )
                }

                if (!batchMode && searchQuery.isBlank()) {
                    item(key = "add_book_slot") {
                        ImportBookGridSlot(
                            onClick = {
                                if (!isImporting) openDocLauncher.launch(arrayOf("*/*"))
                            }
                        )
                    }
                }
            }
        } else {
            // Optional Compact List View
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showRecentStrip && recentBook != null) {
                    item(key = "recent_strip") {
                        SlimContinueReadingBar(
                            book = recentBook,
                            onClick = { onOpenBook(recentBook.id) }
                        )
                    }
                }

                items(sortedAndFilteredBooks, key = { it.id }) { book ->
                    val isSelected = book.id in selectedBookIds
                    val shelfName = if (activeShelfFilter == SHELF_ALL) shelfMap[book.shelfId]?.name else null
                    val vocabCnt = if (settings.vocabModuleEnabled) (bookVocabCounts[book.id] ?: 0) else 0
                    CompactBookListRow(
                        book = book,
                        shelfName = shelfName,
                        vocabCount = vocabCnt,
                        showLanguageBadge = settings.vocabModuleEnabled,
                        batchMode = batchMode,
                        isSelected = isSelected,
                        onClick = {
                            if (batchMode) {
                                if (isSelected) selectedBookIds.remove(book.id) else selectedBookIds.add(book.id)
                            } else {
                                onOpenBook(book.id)
                            }
                        },
                        onMoreClick = { actionTargetBook = book }
                    )
                }
            }
        }
    }

    // ---- Single Book Action & Move-to-Shelf Bottom Sheet ----
    actionTargetBook?.let { book ->
        ModalBottomSheet(
            onDismissRequest = { actionTargetBook = null },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BookCoverThumb(
                        book = book,
                        modifier = Modifier.size(width = 40.dp, height = 54.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val meta = buildList {
                            if (book.author.isNotBlank()) add(book.author)
                            add(book.format.label)
                            add("${book.totalChapters} 章")
                            add(formatFileSize(book.fileSize))
                        }.joinToString(" · ")
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    text = "所属子书架",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    val curShelfId = if (shelfMap.containsKey(book.shelfId)) book.shelfId else ""
                    MiniPillTag(
                        text = "未分组",
                        selected = curShelfId.isEmpty(),
                        onClick = {
                            actionTargetBook = null
                            scope.launch {
                                container.bookRepo.moveBooksToShelf(listOf(book.id), "")
                                snackbarHostState.showSnackbar("已移出子书架")
                            }
                        }
                    )
                    shelves.forEach { shelf ->
                        MiniPillTag(
                            text = shelf.name,
                            selected = curShelfId == shelf.id,
                            onClick = {
                                actionTargetBook = null
                                scope.launch {
                                    container.bookRepo.moveBooksToShelf(listOf(book.id), shelf.id)
                                    snackbarHostState.showSnackbar("已移入「${shelf.name}」")
                                }
                            }
                        )
                    }
                    MiniPillTag(
                        text = "+ 新建子书架",
                        selected = false,
                        onClick = {
                            val bookId = book.id
                            actionTargetBook = null
                            pendingMoveIdsAfterCreate = listOf(bookId)
                            showCreateShelfDialog = true
                        }
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        onClick = {
                            val id = book.id
                            actionTargetBook = null
                            batchMode = true
                            selectedBookIds.clear()
                            selectedBookIds.add(id)
                        },
                        shape = RoundedCornerShape(9.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 9.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Checklist, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("批量选择", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    Surface(
                        onClick = {
                            val target = book
                            actionTargetBook = null
                            booksToDeleteConfirm = listOf(target)
                        },
                        shape = RoundedCornerShape(9.dp),
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.09f),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 9.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "移除书籍",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
    }

    // ---- Batch Move to Sub-Bookshelf Sheet ----
    if (showBatchMoveSheet) {
        ModalBottomSheet(
            onDismissRequest = { showBatchMoveSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("将 ${selectedBookIds.size} 本书移至子书架", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))

                Surface(
                    onClick = {
                        val ids = selectedBookIds.toList()
                        showBatchMoveSheet = false
                        exitBatchMode()
                        scope.launch {
                            container.bookRepo.moveBooksToShelf(ids, "")
                            snackbarHostState.showSnackbar("已将 ${ids.size} 本书设为未分组")
                        }
                    },
                    shape = RoundedCornerShape(9.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "未分组（移出当前子书架）",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }

                shelves.forEach { shelf ->
                    Surface(
                        onClick = {
                            val ids = selectedBookIds.toList()
                            showBatchMoveSheet = false
                            exitBatchMode()
                            scope.launch {
                                container.bookRepo.moveBooksToShelf(ids, shelf.id)
                                snackbarHostState.showSnackbar("已将 ${ids.size} 本书移入「${shelf.name}」")
                            }
                        },
                        shape = RoundedCornerShape(9.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(shelf.name, style = MaterialTheme.typography.bodyLarge)
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                TextButton(
                    onClick = {
                        pendingMoveIdsAfterCreate = selectedBookIds.toList()
                        showBatchMoveSheet = false
                        showCreateShelfDialog = true
                    }
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("新建子书架并移入")
                }
            }
        }
    }

    // ---- Custom Sub-Bookshelves Manager Sheet ----
    if (showManageShelvesSheet) {
        ModalBottomSheet(
            onDismissRequest = { showManageShelvesSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("自定义子书架管理", style = MaterialTheme.typography.titleMedium)
                    TextButton(
                        onClick = {
                            pendingMoveIdsAfterCreate = emptyList()
                            showCreateShelfDialog = true
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("新建分组", fontSize = 12.sp)
                    }
                }

                if (shelves.isEmpty()) {
                    Text(
                        text = "暂未创建子书架，点击右上角「新建分组」按题材或语种归类书籍。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(11.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            shelves.forEachIndexed { idx, shelf ->
                                val cnt = books.count { it.shelfId == shelf.id }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = shelf.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "$cnt 本",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    IconButton(
                                        onClick = { shelfToRename = shelf },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Edit,
                                            contentDescription = "重命名",
                                            modifier = Modifier.size(15.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = { shelfToDelete = shelf },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "删除子书架",
                                            modifier = Modifier.size(15.dp),
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                                if (idx < shelves.lastIndex) {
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
    }

    // ---- Create Sub-Bookshelf Dialog ----
    if (showCreateShelfDialog) {
        var nameInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {
                showCreateShelfDialog = false
                pendingMoveIdsAfterCreate = emptyList()
            },
            title = { Text("新建子书架", style = MaterialTheme.typography.titleLarge) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    placeholder = { Text("如：网文小说 / 英语原著 / 技术文档", fontSize = 12.5.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = nameInput.trim().isNotEmpty(),
                    onClick = {
                        val clean = nameInput.trim()
                        val idsToMove = pendingMoveIdsAfterCreate
                        showCreateShelfDialog = false
                        pendingMoveIdsAfterCreate = emptyList()
                        if (batchMode && idsToMove.isNotEmpty()) exitBatchMode()
                        scope.launch {
                            val created = container.bookRepo.createShelf(clean)
                            if (idsToMove.isNotEmpty()) {
                                container.bookRepo.moveBooksToShelf(idsToMove, created.id)
                                snackbarHostState.showSnackbar("已创建「${created.name}」并移入 ${idsToMove.size} 本书")
                            } else {
                                activeShelfFilter = created.id
                                snackbarHostState.showSnackbar("已创建子书架「${created.name}」")
                            }
                        }
                    }
                ) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showCreateShelfDialog = false
                    pendingMoveIdsAfterCreate = emptyList()
                }) { Text("取消") }
            }
        )
    }

    // ---- Rename Sub-Bookshelf Dialog ----
    shelfToRename?.let { target ->
        var nameInput by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { shelfToRename = null },
            title = { Text("重命名子书架", style = MaterialTheme.typography.titleLarge) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = nameInput.trim().isNotEmpty(),
                    onClick = {
                        val clean = nameInput.trim()
                        shelfToRename = null
                        scope.launch {
                            container.bookRepo.renameShelf(target.id, clean)
                            snackbarHostState.showSnackbar("已重命名为「$clean」")
                        }
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { shelfToRename = null }) { Text("取消") }
            }
        )
    }

    // ---- Delete Sub-Bookshelf Dialog (Books are preserved!) ----
    shelfToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { shelfToDelete = null },
            title = { Text("删除子书架", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    text = "确定删除分组「${target.name}」吗？分组内的书籍不会被删除，将自动回到「全部」。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = target.id
                        val name = target.name
                        shelfToDelete = null
                        if (activeShelfFilter == id) activeShelfFilter = SHELF_ALL
                        scope.launch {
                            container.bookRepo.deleteShelf(id)
                            snackbarHostState.showSnackbar("已删除子书架「$name」")
                        }
                    }
                ) { Text("删除分组", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { shelfToDelete = null }) { Text("取消") }
            }
        )
    }

    // ---- Delete Books Confirmation Dialog ----
    if (booksToDeleteConfirm.isNotEmpty()) {
        val targets = booksToDeleteConfirm
        AlertDialog(
            onDismissRequest = { booksToDeleteConfirm = emptyList() },
            title = { Text("移除书籍", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    text = if (targets.size == 1) {
                        "确定从书架移除《${targets.first().title}》吗？已收录的单词本数据不会被删除。"
                    } else {
                        "确定从书架批量移除已选的 ${targets.size} 本书籍吗？已收录的单词本数据不会被删除。"
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        booksToDeleteConfirm = emptyList()
                        if (batchMode) exitBatchMode()
                        scope.launch {
                            container.bookRepo.batchDeleteBooks(targets)
                            snackbarHostState.showSnackbar("已移除 ${targets.size} 本书籍")
                        }
                    }
                ) {
                    Text("移除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { booksToDeleteConfirm = emptyList() }) {
                    Text("取消")
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfTabPill(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    val bg = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.11f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val textColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .border(0.6.dp, borderColor, RoundedCornerShape(7.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 8.5.dp, vertical = 4.dp)
    ) {
        Text(
            text = "$label $count",
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor
        )
    }
}

@Composable
private fun MiniPillTag(
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(7.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant,
        border = if (selected) BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.5.dp)
        )
    }
}

@Composable
private fun SlimContinueReadingBar(
    book: Book,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = "继续阅读",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = book.title,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "${(book.overallProgress * 100).toInt()}%",
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookGridCell(
    book: Book,
    shelfName: String?,
    vocabCount: Int,
    batchMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(RoundedCornerShape(7.dp))
                .border(
                    width = if (isSelected) 1.6.dp else 0.6.dp,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(7.dp)
                )
        ) {
            BookCoverThumb(
                book = book,
                modifier = Modifier.fillMaxSize()
            )

            // Format micro-tag or Selection indicator in top-right corner
            if (batchMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.35f)
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.85f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(3.5.dp))
                        .background(Color.Black.copy(alpha = 0.42f))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = book.format.label,
                        fontSize = 8.sp,
                        lineHeight = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.92f)
                    )
                }
            }

            // Thin reading progress bar flush at the bottom of the cover
            if (book.overallProgress > 0.005f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(2.2.dp)
                        .background(Color.Black.copy(alpha = 0.22f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(book.overallProgress.coerceIn(0.03f, 1f))
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }

        Spacer(Modifier.height(5.dp))

        Text(
            text = book.title,
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(Modifier.height(1.5.dp))

        val progressTxt = if (book.lastReadAt == 0L && book.overallProgress < 0.01f) {
            "未读"
        } else {
            "已读 ${(book.overallProgress * 100).toInt()}%"
        }
        val subMeta = buildString {
            if (!shelfName.isNullOrBlank()) {
                append(shelfName)
                append(" · ")
            }
            append(progressTxt)
            if (vocabCount > 0) {
                append(" · ")
                append("${vocabCount}词")
            }
        }
        Text(
            text = subMeta,
            fontSize = 9.5.sp,
            lineHeight = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ImportBookGridSlot(onClick: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(RoundedCornerShape(7.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(
                    width = 0.7.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(7.dp)
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "导入书籍",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "导入书籍",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                )
            }
        }
    }
}

@Composable
private fun CompactBookListRow(
    book: Book,
    shelfName: String?,
    vocabCount: Int,
    showLanguageBadge: Boolean,
    batchMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        border = BorderStroke(
            width = if (isSelected) 1.3.dp else 0.6.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BookCoverThumb(
                book = book,
                modifier = Modifier.size(width = 38.dp, height = 52.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                val metaParts = buildList {
                    if (!shelfName.isNullOrBlank()) add(shelfName)
                    add(book.format.label)
                    if (showLanguageBadge) add(AppLanguage.fromCode(book.language).badge)
                    if (book.author.isNotBlank()) add(book.author)
                    add("已读 ${(book.overallProgress * 100).toInt()}%")
                    if (vocabCount > 0) add("生词 $vocabCount")
                }.joinToString(" · ")
                Text(
                    text = metaParts,
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(5.dp))
                LinearProgressIndicator(
                    progress = { book.overallProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
            Spacer(Modifier.width(4.dp))
            if (batchMode) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                IconButton(onClick = onMoreClick, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

private val CoverBitmapCache = object : LruCache<String, ImageBitmap>(48) {}

private val MinimalCoverPalettes = listOf(
    listOf(Color(0xFFF8FAFC), Color(0xFFEFF3F8), Color(0xFF1E293B)),
    listOf(Color(0xFFFAF8F5), Color(0xFFF2ECE4), Color(0xFF292524)),
    listOf(Color(0xFFF4F7F6), Color(0xFFE8EFEC), Color(0xFF1E2D28)),
    listOf(Color(0xFFF6F6FA), Color(0xFFECECF4), Color(0xFF232336)),
    listOf(Color(0xFF1E293B), Color(0xFF0F172A), Color(0xFFF1F5F9))
)

@Composable
private fun BookCoverThumb(
    book: Book,
    modifier: Modifier = Modifier
) {
    val coverBitmap by produceState<ImageBitmap?>(
        initialValue = book.coverPath?.let { CoverBitmapCache.get(it) },
        key1 = book.coverPath
    ) {
        val path = book.coverPath
        if (path.isNullOrBlank()) {
            value = null
            return@produceState
        }
        CoverBitmapCache.get(path)?.let {
            value = it
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching {
                val f = File(path)
                if (!f.exists()) return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 260 || bounds.outHeight / sample > 360) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeFile(path, opts)?.asImageBitmap()?.also { bmp ->
                    CoverBitmapCache.put(path, bmp)
                }
            }.getOrNull()
        }
    }

    val palette = remember(book.id) {
        MinimalCoverPalettes[abs(book.id.hashCode()) % MinimalCoverPalettes.size]
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(Brush.verticalGradient(listOf(palette[0], palette[1])))
    ) {
        val bmp = coverBitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = book.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Clean Editorial Paper-Book Cover (Subtle spine crease + refined typography, no loud color blocks)
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(4.dp)
                    .background(palette[2].copy(alpha = 0.08f))
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 10.dp, end = 8.dp, top = 16.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = book.title,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    color = palette[2],
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
                if (book.author.isNotBlank()) {
                    Text(
                        text = book.author,
                        fontSize = 8.5.sp,
                        lineHeight = 11.sp,
                        color = palette[2].copy(alpha = 0.62f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyBookshelfState(
    isFiltered: Boolean,
    activeShelfName: String?,
    onImportClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
            contentDescription = null,
            modifier = Modifier.size(36.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = when {
                !activeShelfName.isNullOrBlank() -> "「$activeShelfName」暂无书籍"
                isFiltered -> "没有找到匹配的书籍"
                else -> "书架还是空的"
            },
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = when {
                !activeShelfName.isNullOrBlank() -> "长按任意书籍即可移入该子书架，或点击下方直接导入书籍至此分组"
                isFiltered -> "可尝试切换子书架、清空搜索词或重置格式筛选"
                else -> "支持 TXT · Markdown · EPUB 本地导入"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onImportClick,
            shape = RoundedCornerShape(9.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(4.dp))
            Text("导入书籍", fontSize = 12.sp)
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "${bytes}B"
        bytes < 1024 * 1024 -> "${bytes / 1024}KB"
        else -> "%.1fMB".format(bytes / (1024.0 * 1024.0))
    }
}
