package com.feiji.bulletnotes.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.feiji.bulletnotes.alarm.AlarmPermissionStatus
import com.feiji.bulletnotes.alarm.NoteAlarmScheduler
import com.feiji.bulletnotes.data.AppDatabase
import com.feiji.bulletnotes.data.BackupManager
import com.feiji.bulletnotes.data.BulletType
import com.feiji.bulletnotes.data.CheckInEngine
import com.feiji.bulletnotes.data.CheckInIndex
import com.feiji.bulletnotes.data.CheckInOrderPreferences
import com.feiji.bulletnotes.data.KeywordHintEngine
import com.feiji.bulletnotes.data.KeywordHintIndex
import com.feiji.bulletnotes.data.LanServerService
import com.feiji.bulletnotes.data.LanWebDavServer
import com.feiji.bulletnotes.data.LanWebServer
import com.feiji.bulletnotes.data.MarkdownParser
import com.feiji.bulletnotes.data.MediaTrashStore
import com.feiji.bulletnotes.data.MemoryCurveConfig
import com.feiji.bulletnotes.data.MemoryCurvePreferences
import com.feiji.bulletnotes.data.NoteEntity
import com.feiji.bulletnotes.data.NoteImageAttachment
import android.provider.DocumentsContract
import com.feiji.bulletnotes.data.NoteImageStore
import com.feiji.bulletnotes.data.NoteVideoStore
import com.feiji.bulletnotes.data.PdfExportProgress
import com.feiji.bulletnotes.data.PdfExportResult
import com.feiji.bulletnotes.data.PdfPagePreset
import com.feiji.bulletnotes.data.PhotoNotesExportSummary
import com.feiji.bulletnotes.data.PhotoNotesPdfExporter
import com.feiji.bulletnotes.data.ReviewFamiliarity
import com.feiji.bulletnotes.data.SpacedRepetitionEngine
import com.feiji.bulletnotes.data.TrashedMediaItem
import com.feiji.bulletnotes.data.VideoImportForegroundService
import com.feiji.bulletnotes.data.WebDavBackupManager
import com.feiji.bulletnotes.data.WifiAutoSyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class SearchNoteFilter {
    SQUARE,
    BULLET_DOT,
    STAR,
    MEDIA;

    fun next(): SearchNoteFilter = when (this) {
        SQUARE -> BULLET_DOT
        BULLET_DOT -> STAR
        STAR -> MEDIA
        MEDIA -> SQUARE
    }
}

class NoteViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val PREFS_NAME = "feiji_bullet_notes_prefs"
        private const val KEY_LAST_STAR_ROLLOVER_DATE = "star_rollover_date_v1"
        private const val KEY_BROWSE_MODE = "control_browse_mode_v1"
        private const val KEY_TAP_BOTTOM_SWITCH_DATE = "control_tap_bottom_switch_date_v1"
        private const val TRASH_RETENTION_MS = 72L * 60L * 60L * 1000L
    }

    private val db = AppDatabase.getInstance(application)
    private val noteDao = db.noteDao()
    private val contentWriteMutex = Mutex()

    val dateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.CHINA)
    val displayDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yy-MM-dd", Locale.CHINA)
    val sameYearDisplayDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd", Locale.CHINA)

    /** 顶栏日期格式化：当年省略年份（MM-dd），跨年自动补回年份（yy-MM-dd）。 */
    fun formatToolbarDate(date: LocalDate, referenceToday: LocalDate = _today.value): String {
        return if (date.year == referenceToday.year) {
            date.format(sameYearDisplayDateFormatter)
        } else {
            date.format(displayDateFormatter)
        }
    }

    // 今天日期
    private val _today = MutableStateFlow(LocalDate.now())
    val today: StateFlow<LocalDate> = _today.asStateFlow()

    // 当前选中的查看日期
    private val _selectedDate = MutableStateFlow(LocalDate.now())
    val selectedDate: StateFlow<LocalDate> = _selectedDate.asStateFlow()

    // 当前日期对应的格式化字符串
    val selectedDateString: StateFlow<String> = MutableStateFlow(
        LocalDate.now().format(dateFormatter)
    )

    // 当前是否停留在今天
    private val _isToday = MutableStateFlow(true)
    val isToday: StateFlow<Boolean> = _isToday.asStateFlow()

    // 当前处于编辑状态的笔记 ID（null 表示无单项进入多行编辑）
    private val _editingNoteId = MutableStateFlow<Long?>(null)
    val editingNoteId: StateFlow<Long?> = _editingNoteId.asStateFlow()

    // 用户自定义的五角星记忆曲线参数
    private val _memoryCurveConfig = MutableStateFlow(MemoryCurvePreferences.load(application))
    val memoryCurveConfig: StateFlow<MemoryCurveConfig> = _memoryCurveConfig.asStateFlow()

    fun updateMemoryCurveConfig(config: MemoryCurveConfig) {
        val saved = MemoryCurvePreferences.save(getApplication(), config)
        _memoryCurveConfig.value = saved
    }

    // 导入照片后是否自动删除相册原图（默认开启）
    private val _autoDeleteOriginalPhotos = MutableStateFlow(
        NoteImageStore.isAutoDeleteOriginalPhotosEnabled(application)
    )
    val autoDeleteOriginalPhotos: StateFlow<Boolean> = _autoDeleteOriginalPhotos.asStateFlow()

    fun setAutoDeleteOriginalPhotos(enabled: Boolean) {
        NoteImageStore.setAutoDeleteOriginalPhotosEnabled(getApplication(), enabled)
        _autoDeleteOriginalPhotos.value = enabled
    }

    // 导入视频后是否自动删除相册原视频（默认开启）
    private val _autoDeleteOriginalVideos = MutableStateFlow(
        NoteVideoStore.isAutoDeleteOriginalVideosEnabled(application)
    )
    val autoDeleteOriginalVideos: StateFlow<Boolean> = _autoDeleteOriginalVideos.asStateFlow()

    fun setAutoDeleteOriginalVideos(enabled: Boolean) {
        NoteVideoStore.setAutoDeleteOriginalVideosEnabled(getApplication(), enabled)
        _autoDeleteOriginalVideos.value = enabled
    }

    // 控制项：编辑/浏览模式（false = 编辑模式[默认]，true = 浏览模式：长按查词不进入编辑）
    private val _isBrowseMode = MutableStateFlow(
        application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BROWSE_MODE, false)
    )
    val isBrowseMode: StateFlow<Boolean> = _isBrowseMode.asStateFlow()

    fun setBrowseMode(browseMode: Boolean) {
        getApplication<Application>()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BROWSE_MODE, browseMode)
            .apply()
        _isBrowseMode.value = browseMode
    }

    // 控制项：是否允许点击笔记列表下方空白屏幕左右两侧切换日期（默认开启，开启时显示底部左右箭头）
    private val _tapBottomToSwitchDate = MutableStateFlow(
        application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_TAP_BOTTOM_SWITCH_DATE, true)
    )
    val tapBottomToSwitchDate: StateFlow<Boolean> = _tapBottomToSwitchDate.asStateFlow()

    fun setTapBottomToSwitchDate(enabled: Boolean) {
        getApplication<Application>()
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TAP_BOTTOM_SWITCH_DATE, enabled)
            .apply()
        _tapBottomToSwitchDate.value = enabled
    }

    data class PdfExportUiState(
        val summary: PhotoNotesExportSummary = PhotoNotesExportSummary(),
        val isLoadingSummary: Boolean = false,
        val isExporting: Boolean = false,
        val progress: PdfExportProgress? = null,
        val lastResult: PdfExportResult? = null,
        val errorMessage: String? = null
    )

    private val _pdfExportState = MutableStateFlow(PdfExportUiState())
    val pdfExportState: StateFlow<PdfExportUiState> = _pdfExportState.asStateFlow()
    private var pdfExportJob: Job? = null

    fun refreshPhotoNotesExportSummary() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            _pdfExportState.value = _pdfExportState.value.copy(isLoadingSummary = true)
            val allNotes = contentWriteMutex.withLock { noteDao.getAllNotesForBackup() }
            val summary = PhotoNotesPdfExporter.computeSummary(app, allNotes)
            _pdfExportState.value = _pdfExportState.value.copy(
                summary = summary,
                isLoadingSummary = false
            )
        }
    }

    fun exportPhotoNotesPdf(
        targetUri: Uri,
        preset: PdfPagePreset,
        sortAscending: Boolean
    ) {
        if (_pdfExportState.value.isExporting) {
            _userMessage.value = "正在导出 PDF，请稍候"
            return
        }
        pdfExportJob?.cancel()
        pdfExportJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            _pdfExportState.value = _pdfExportState.value.copy(
                isExporting = true,
                progress = null,
                errorMessage = null
            )
            try {
                val allNotes = contentWriteMutex.withLock { noteDao.getAllNotesForBackup() }
                val summary = PhotoNotesPdfExporter.computeSummary(app, allNotes)
                _pdfExportState.value = _pdfExportState.value.copy(
                    summary = summary,
                    progress = PdfExportProgress(0, summary.noteCount, 0)
                )
                val result = PhotoNotesPdfExporter.exportToUri(
                    context = app,
                    allNotes = allNotes,
                    targetUri = targetUri,
                    preset = preset,
                    sortAscending = sortAscending,
                    onProgress = { progress ->
                        _pdfExportState.value = _pdfExportState.value.copy(progress = progress)
                    }
                )
                _pdfExportState.value = _pdfExportState.value.copy(
                    isExporting = false,
                    progress = null,
                    lastResult = result,
                    errorMessage = null
                )
                _userMessage.value = "PDF 导出完成（共 ${result.pageCount} 页，${result.photoCount} 张照片）"
            } catch (e: CancellationException) {
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, targetUri) }
                _pdfExportState.value = _pdfExportState.value.copy(
                    isExporting = false,
                    progress = null
                )
                _userMessage.value = "已取消 PDF 导出"
            } catch (e: Exception) {
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, targetUri) }
                val err = e.message?.takeIf { it.isNotBlank() } ?: "PDF 导出失败，请重试"
                _pdfExportState.value = _pdfExportState.value.copy(
                    isExporting = false,
                    progress = null,
                    errorMessage = err
                )
                _userMessage.value = err
            }
        }
    }

    fun cancelPhotoNotesPdfExport() {
        pdfExportJob?.cancel()
        pdfExportJob = null
    }

    // 搜索结果：包含未删除且符合当前筛选图标与关键词条件的笔记，支持按日期由旧到新 / 由新到旧排序。
    private val _searchResults = MutableStateFlow<List<NoteEntity>>(emptyList())
    val searchResults: StateFlow<List<NoteEntity>> = _searchResults.asStateFlow()
    @Volatile private var isSearchSessionActive: Boolean = false
    @Volatile private var activeSearchKeywords: List<String> = emptyList()
    @Volatile private var activeSearchFilter: SearchNoteFilter = SearchNoteFilter.SQUARE
    @Volatile private var activeSearchSortAscending: Boolean = true

    private fun noteMatchesFilter(note: NoteEntity, filter: SearchNoteFilter): Boolean {
        if (note.isDeleted) return false
        return when (filter) {
            SearchNoteFilter.SQUARE ->
                note.bulletType == BulletType.SQUARE || note.bulletType == BulletType.CHECKED
            SearchNoteFilter.BULLET_DOT ->
                note.bulletType == BulletType.BULLET_DOT
            SearchNoteFilter.STAR ->
                note.bulletType == BulletType.STAR
            SearchNoteFilter.MEDIA ->
                NoteImageStore.parseAttachments(note.attachmentsJson).isNotEmpty() ||
                    note.content.contains(NoteImageStore.SCHEME)
        }
    }

    private fun noteMatchesSearch(
        note: NoteEntity,
        keywords: List<String>,
        filter: SearchNoteFilter
    ): Boolean {
        if (!noteMatchesFilter(note, filter)) return false
        if (keywords.isEmpty()) return true
        val strippedContent = MarkdownParser.stripMarkdownForSearch(note.content)
        val attachmentNames = NoteImageStore.parseAttachments(note.attachmentsJson)
            .joinToString(" ") { it.name }
        val searchable = if (attachmentNames.isBlank()) strippedContent else "$strippedContent $attachmentNames"
        return keywords.all { word -> searchable.contains(word, ignoreCase = true) }
    }

    private fun searchComparator(sortAscending: Boolean): Comparator<NoteEntity> =
        if (sortAscending) {
            compareBy<NoteEntity> { it.dateString }.thenBy { it.orderIndex }.thenBy { it.id }
        } else {
            compareByDescending<NoteEntity> { it.dateString }.thenBy { it.orderIndex }.thenBy { it.id }
        }

    private fun filterAndSortSearchNotes(
        allNotes: List<NoteEntity>,
        keywords: List<String>,
        filter: SearchNoteFilter,
        sortAscending: Boolean
    ): List<NoteEntity> {
        return allNotes
            .asSequence()
            .filter { noteMatchesSearch(it, keywords, filter) }
            .sortedWith(searchComparator(sortAscending))
            .toList()
    }

    private suspend fun refreshActiveSearchResultsLocked() {
        if (!isSearchSessionActive) return
        val keywords = activeSearchKeywords
        val filter = activeSearchFilter
        val sortAsc = activeSearchSortAscending
        val allNotes = noteDao.getAllNotesForBackup()
        if (isSearchSessionActive &&
            activeSearchKeywords == keywords &&
            activeSearchFilter == filter &&
            activeSearchSortAscending == sortAsc
        ) {
            _searchResults.value = filterAndSortSearchNotes(allNotes, keywords, filter, sortAsc)
        }
    }

    /** 退出搜索界面时清空会话状态。 */
    fun clearSearch() {
        isSearchSessionActive = false
        activeSearchKeywords = emptyList()
        _searchResults.value = emptyList()
    }

    /**
     * 按笔记类型、关键词与日期排序检索全部有效笔记：
     * - 关键词为空时，直接列出与当前类型图标对应的全部有效笔记；
     * - 空格分隔多个词，要求每个词都出现在正文或附件名称中；
     * - sortAscending = true 表示日期由旧到新（默认），false 表示由新到旧。
     */
    fun searchNotes(
        keyword: String,
        filter: SearchNoteFilter = SearchNoteFilter.SQUARE,
        sortAscending: Boolean = true
    ) {
        val queryWords = keyword.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        isSearchSessionActive = true
        activeSearchKeywords = queryWords
        activeSearchFilter = filter
        activeSearchSortAscending = sortAscending
        viewModelScope.launch(Dispatchers.IO) {
            val allNotes = noteDao.getAllNotesForBackup()
            if (isSearchSessionActive &&
                activeSearchKeywords == queryWords &&
                activeSearchFilter == filter &&
                activeSearchSortAscending == sortAscending
            ) {
                _searchResults.value = filterAndSortSearchNotes(allNotes, queryWords, filter, sortAscending)
            }
        }
    }

    // 当前日期的有效笔记列表（根据当前日期流式响应）
    val notes: StateFlow<List<NoteEntity>> = _selectedDate
        .flatMapLatest { date ->
            val dateStr = date.format(dateFormatter)
            noteDao.getNotesByDate(dateStr)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // 日历中需要标记的日期：只统计未删除笔记，并随数据库变化自动更新。
    val noteDates: StateFlow<Set<LocalDate>> = noteDao.getDatesWithActiveNotes()
        .map { dates -> dates.mapNotNull { value -> runCatching { LocalDate.parse(value) }.getOrNull() }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    // 回收站笔记列表（72 小时自动彻底清除）
    val trashNotes: StateFlow<List<NoteEntity>> = noteDao.getDeletedNotes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // 临时回收的照片与视频列表（72 小时自动彻底清除）
    val trashedMedia: StateFlow<List<TrashedMediaItem>> = MediaTrashStore.trashItems

    // 关键字即时提示索引：仅监听包含成对 # 的未删除笔记，变更与同步后自动刷新。
    val keywordHintIndex: StateFlow<KeywordHintIndex> = noteDao.getKeywordCandidateNotes()
        .map { candidates -> KeywordHintEngine.buildIndex(candidates) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), KeywordHintIndex.EMPTY)

    // 打卡统计索引：仅监听包含成对 & 的未删除笔记并结合自定义排序，变更、恢复与同步后自动刷新。
    val checkInIndex: StateFlow<CheckInIndex> = combine(
        noteDao.getCheckInCandidateNotes(),
        CheckInOrderPreferences.observeOrder(application)
    ) { candidates, customOrder ->
        CheckInEngine.buildIndex(candidates, customOrder)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CheckInIndex.EMPTY)

    /**
     * 保存用户拖拽整理的打卡项目顺序，并同步至本地备份、局域网与坚果云。
     */
    fun reorderCheckInItems(orderedNormalizedNames: List<String>) {
        val app = getApplication<Application>()
        CheckInOrderPreferences.saveLocalOrder(app, orderedNormalizedNames)
        syncLocalBackupAfterSettingsChange(app)
        notifyLocalDataChangedForSync()
    }

    /**
     * 删除某个打卡项目：移除所有笔记（含回收站）中该打卡项目名称两侧的 `&` 符号，
     * 保留项目文字及后面的数值与单位，并从自定义排序表中移除后同步备份。
     */
    fun deleteCheckInItem(normalizedName: String, displayName: String) {
        val normalized = normalizedName.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        val previousWrite = latestContentWriteJob
        latestContentWriteJob = viewModelScope.launch(Dispatchers.IO) {
            previousWrite?.join()
            val app = getApplication<Application>()
            var updatedCount = 0
            contentWriteMutex.withLock {
                val now = System.currentTimeMillis()
                val allNotes = noteDao.getAllNotesForBackup()
                val changedNotes = mutableListOf<NoteEntity>()
                for (note in allNotes) {
                    if (!note.content.contains('&')) continue
                    val strip = CheckInEngine.stripItemMarkers(note.content, normalized)
                    if (strip.removedPairCount > 0 && strip.newContent != note.content) {
                        changedNotes.add(
                            note.copy(
                                content = strip.newContent,
                                updatedAt = maxOf(now, note.updatedAt + 1L)
                            )
                        )
                    }
                }
                if (changedNotes.isNotEmpty()) {
                    noteDao.updateNotes(changedNotes)
                    updatedCount = changedNotes.size
                    if (_searchResults.value.isNotEmpty()) {
                        val changedById = changedNotes.associateBy { it.id }
                        _searchResults.value = _searchResults.value.map { changedById[it.id] ?: it }
                    }
                }
                CheckInOrderPreferences.removeItemFromOrder(app, normalized, now)
            }
            syncLocalBackupAfterSettingsChange(app)
            notifyLocalDataChangedForSync()
            if (updatedCount > 0) {
                _userMessage.value = "已移除「$displayName」的打卡标记（共 $updatedCount 条笔记）"
            }
        }
    }

    // 提示信息 / Toast 弹窗
    private val _userMessage = MutableStateFlow<String?>(null)
    val userMessage: StateFlow<String?> = _userMessage.asStateFlow()

    // 五角星知识卡片复习后的可撤销事件
    data class StarReviewUndoEvent(
        val eventId: Long,
        val previousNote: NoteEntity,
        val targetDateString: String,
        val intervalDays: Int
    )

    private val _starReviewUndoEvent = MutableStateFlow<StarReviewUndoEvent?>(null)
    val starReviewUndoEvent: StateFlow<StarReviewUndoEvent?> = _starReviewUndoEvent.asStateFlow()

    // 笔记移入回收站后的可撤销轻提示事件
    data class TrashUndoEvent(
        val eventId: Long,
        val noteId: Long
    )

    private val _trashUndoEvent = MutableStateFlow<TrashUndoEvent?>(null)
    val trashUndoEvent: StateFlow<TrashUndoEvent?> = _trashUndoEvent.asStateFlow()

    fun clearTrashUndoEvent(eventId: Long) {
        if (_trashUndoEvent.value?.eventId == eventId) {
            _trashUndoEvent.value = null
        }
    }

    // 文件夹首次授权、目录名展示与备份列表
    private val _needsBackupSetup = MutableStateFlow(false)
    val needsBackupSetup: StateFlow<Boolean> = _needsBackupSetup.asStateFlow()
    private val _backupFolderInvalidated = MutableStateFlow(false)
    val backupFolderInvalidated: StateFlow<Boolean> = _backupFolderInvalidated.asStateFlow()
    private val _backupFolderDisplayName = MutableStateFlow<String?>(null)
    val backupFolderDisplayName: StateFlow<String?> = _backupFolderDisplayName.asStateFlow()
    private val _backupFiles = MutableStateFlow<List<BackupManager.BackupFile>>(emptyList())
    val backupFiles: StateFlow<List<BackupManager.BackupFile>> = _backupFiles.asStateFlow()
    private val _todayBackupPrompt = MutableStateFlow<BackupManager.BackupFile?>(null)
    val todayBackupPrompt: StateFlow<BackupManager.BackupFile?> = _todayBackupPrompt.asStateFlow()
    @Volatile private var backupSetupDismissedInSession: Boolean = false

    // 闹钟权限缺失引导状态（同步/恢复出待响闹钟、启动或手动设闹钟时自动检测）
    data class AlarmPermissionPromptState(
        val status: AlarmPermissionStatus,
        val futureAlarmCount: Int,
        val sourceLabel: String
    )

    private val _alarmPermissionPrompt = MutableStateFlow<AlarmPermissionPromptState?>(null)
    val alarmPermissionPrompt: StateFlow<AlarmPermissionPromptState?> = _alarmPermissionPrompt.asStateFlow()
    @Volatile private var autoAlarmPromptDismissedInSession: Boolean = false

    private suspend fun rescheduleAlarmsAndCheckPermissions(
        app: Application,
        sourceLabel: String,
        forcePrompt: Boolean = false
    ) {
        val summary = NoteAlarmScheduler.rescheduleAllActiveAlarms(app)
        if (summary.futureAlarmCount <= 0) {
            if (!forcePrompt) {
                _alarmPermissionPrompt.value = null
            }
            return
        }
        val status = NoteAlarmScheduler.inspectAlarmPermissions(app)
        if (!status.hasAnyMissing) {
            _alarmPermissionPrompt.value = null
            return
        }
        val batteryOnlyMissing = !status.hasMissingCorePermission && !status.isIgnoringBatteryOptimizations
        val shouldShow = when {
            forcePrompt -> true
            autoAlarmPromptDismissedInSession -> false
            batteryOnlyMissing && NoteAlarmScheduler.isBatteryOnlyHintDismissed(app) -> false
            else -> true
        }
        if (shouldShow) {
            _alarmPermissionPrompt.value = AlarmPermissionPromptState(
                status = status,
                futureAlarmCount = summary.futureAlarmCount,
                sourceLabel = sourceLabel
            )
        }
    }

    /**
     * 从系统设置页或权限弹窗返回前台时，实时刷新闹钟权限状态；
     * 若刚补齐权限则自动重新注册全部待响闹钟，全部就绪时自动关闭提示窗。
     */
    fun refreshAlarmPermissionsAndReschedule() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val previousPrompt = _alarmPermissionPrompt.value
            val summary = NoteAlarmScheduler.rescheduleAllActiveAlarms(app)
            val status = NoteAlarmScheduler.inspectAlarmPermissions(app)
            if (status.isIgnoringBatteryOptimizations) {
                NoteAlarmScheduler.setBatteryOnlyHintDismissed(app, false)
            }
            if (previousPrompt != null) {
                if (summary.futureAlarmCount <= 0 || !status.hasAnyMissing) {
                    _alarmPermissionPrompt.value = null
                    if (!status.hasAnyMissing && summary.futureAlarmCount > 0) {
                        _userMessage.value = "闹钟权限已就绪，息屏响铃已生效"
                    }
                } else {
                    _alarmPermissionPrompt.value = previousPrompt.copy(
                        status = status,
                        futureAlarmCount = summary.futureAlarmCount
                    )
                }
            }
        }
    }

    fun dismissAlarmPermissionPrompt() {
        val current = _alarmPermissionPrompt.value
        autoAlarmPromptDismissedInSession = true
        if (current != null &&
            !current.status.hasMissingCorePermission &&
            !current.status.isIgnoringBatteryOptimizations
        ) {
            NoteAlarmScheduler.setBatteryOnlyHintDismissed(getApplication(), true)
        }
        _alarmPermissionPrompt.value = null
    }
    // 图片选择与导入状态由 ViewModel 托管，确保跨 Activity 重建与列表项重组不丢图
    data class ImageImportEvent(
        val eventId: Long,
        val noteId: Long,
        val updatedAttachments: List<NoteImageAttachment>
    )

    data class PendingOriginalPhotoDeleteEvent(
        val eventId: Long,
        val mediaStoreUris: List<Uri>,
        val fallbackDocumentUris: List<Uri>,
        val totalImportedCount: Int,
        val isVideo: Boolean = false
    )

    data class VideoImportState(
        val noteId: Long,
        val progress: Int
    )

    @Volatile private var pendingImagePickNoteId: Long? = null
    @Volatile private var pendingVideoPickNoteId: Long? = null
    @Volatile private var activeVideoImportHandle: NoteVideoStore.VideoImportHandle? = null
    private var videoImportJob: Job? = null
    private val _importingImageNoteId = MutableStateFlow<Long?>(null)
    val importingImageNoteId: StateFlow<Long?> = _importingImageNoteId.asStateFlow()
    private val _importingVideoState = MutableStateFlow<VideoImportState?>(null)
    val importingVideoState: StateFlow<VideoImportState?> = _importingVideoState.asStateFlow()
    private val _imageImportCompleted = MutableStateFlow<ImageImportEvent?>(null)
    val imageImportCompleted: StateFlow<ImageImportEvent?> = _imageImportCompleted.asStateFlow()
    private val _pendingOriginalPhotoDelete = MutableStateFlow<PendingOriginalPhotoDeleteEvent?>(null)
    val pendingOriginalPhotoDelete: StateFlow<PendingOriginalPhotoDeleteEvent?> = _pendingOriginalPhotoDelete.asStateFlow()

    fun clearPendingOriginalPhotoDelete(eventId: Long) {
        if (_pendingOriginalPhotoDelete.value?.eventId == eventId) {
            _pendingOriginalPhotoDelete.value = null
        }
    }

    private val backupMutex = Mutex()
    private val webDavMutex = Mutex()
    private var lastSnapshot: String? = null
    private var backupLoop: Job? = null
    private var webDavLoop: Job? = null
    private var webDavForegroundSyncLoop: Job? = null
    private var debouncedWebDavSyncJob: Job? = null
    private var starRolloverJob: Job? = null
    @Volatile private var initialForegroundWebDavSyncSignal: CompletableDeferred<Unit>? = null
    // 保留最近一次正文写入任务，并串成队列，确保退出编辑时能等待全部输入落库。
    @Volatile private var latestContentWriteJob: Job? = null
    @Volatile private var isAppInForeground: Boolean = false
    @Volatile private var lastWebDavSyncAttemptMs: Long = 0L

    data class PendingEncryptedRestore(
        val file: BackupManager.BackupFile,
        val fromTodayPrompt: Boolean,
        val wrongPassword: Boolean = false
    )

    private val _pendingEncryptedRestore = MutableStateFlow<PendingEncryptedRestore?>(null)
    val pendingEncryptedRestore: StateFlow<PendingEncryptedRestore?> = _pendingEncryptedRestore.asStateFlow()

    // WebDAV 配置与 21:00 后未完成备份的感叹号提示状态
    private val _webDavConfig = MutableStateFlow(WebDavBackupManager.getConfig(application))
    val webDavConfig: StateFlow<WebDavBackupManager.WebDavConfig> = _webDavConfig.asStateFlow()

    private val _showWebDavAlert = MutableStateFlow(WebDavBackupManager.shouldShowAlert(application))
    val showWebDavAlert: StateFlow<Boolean> = _showWebDavAlert.asStateFlow()

    // 局域网电脑/设备直连服务状态
    val lanServerState: StateFlow<LanWebServer.LanServerState> = LanWebServer.state

    // 局域网网络磁盘（WebDAV）服务状态
    val lanDiskState: StateFlow<LanWebDavServer.LanDiskState> = LanWebDavServer.state

    fun startLanServer() {
        val app = getApplication<Application>()
        LanServerService.startService(app)
    }

    fun stopLanServer() {
        val app = getApplication<Application>()
        LanServerService.stopService(app)
    }

    fun refreshLanPin() {
        val app = getApplication<Application>()
        LanServerService.refreshPin(app)
    }

    fun startLanDisk() {
        val app = getApplication<Application>()
        LanServerService.startDiskService(app)
        // 启动网络磁盘时后台补齐一次图片与视频镜像，确保授权文件夹内媒体最新可见
        viewModelScope.launch(Dispatchers.IO) {
            if (BackupManager.hasBackupFolder(app)) {
                val allNotes = noteDao.getAllNotesForBackup()
                BackupManager.syncImagesToBackupFolder(app, allNotes)
                BackupManager.syncVideosToBackupFolder(app, allNotes)
            }
        }
    }

    fun stopLanDisk() {
        val app = getApplication<Application>()
        LanServerService.stopDiskService(app)
    }

    fun refreshLanDiskPin() {
        val app = getApplication<Application>()
        LanServerService.refreshDiskPin(app)
    }

    /**
     * 前后台状态变化回调：
     * - 前台：启动坚果云准实时同步（立即同步 + 每 90 秒轻量轮询）与同 Wi-Fi 自动同步（若已启用）；
     * - 后台：立即停止所有轮询与局域网监听释放资源；若有尚未发出的防抖改动，立即补发一次单次上传。
     */
    fun onAppForegroundChanged(isForeground: Boolean) {
        isAppInForeground = isForeground
        updateWifiAutoSyncLifecycle()
        if (isForeground) {
            refreshTodayOnForegroundIfNeeded()
            purgeExpiredTrash()
            refreshAlarmPermissionsAndReschedule()
            viewModelScope.launch(Dispatchers.IO) {
                val app = getApplication<Application>()
                if (BackupManager.hasBackupFolder(app)) {
                    val folderName = BackupManager.getBackupFolderDisplayName(app)
                    _backupFolderDisplayName.value = folderName
                    if (folderName != null) {
                        _backupFolderInvalidated.value = false
                        cleanOldBackupsSafely(app)
                        startBackupLoop()
                    } else {
                        _backupFolderInvalidated.value = true
                        if (!backupSetupDismissedInSession) {
                            _needsBackupSetup.value = true
                        }
                    }
                } else {
                    _backupFolderDisplayName.value = null
                }
            }
            startForegroundWebDavSyncLoop()
            scheduleStarRolloverAfterInitialSync()
        } else {
            webDavForegroundSyncLoop?.cancel()
            webDavForegroundSyncLoop = null
            initialForegroundWebDavSyncSignal?.complete(Unit)
            val pendingPush = debouncedWebDavSyncJob
            if (pendingPush?.isActive == true) {
                pendingPush.cancel()
                debouncedWebDavSyncJob = null
                val app = getApplication<Application>()
                viewModelScope.launch(Dispatchers.IO) {
                    performWebDavSyncAndBackup(app, runDailyBackup = false, force = true)
                }
            }
        }
    }

    private fun updateWifiAutoSyncLifecycle() {
        val app = getApplication<Application>()
        val config = WebDavBackupManager.getConfig(app)
        if (isAppInForeground && config.wifiAutoSyncEnabled && config.encryptionPassword.isNotEmpty()) {
            WifiAutoSyncManager.start(
                context = app,
                noteDao = noteDao,
                withDbLock = { block -> contentWriteMutex.withLock { block() } },
                isEditingProvider = { _editingNoteId.value != null },
                onSyncApplied = { notesChanged, settingsChanged, imagesChanged, videosChanged ->
                    handleRemoteSyncApplied(
                        notesChanged = notesChanged,
                        settingsChanged = settingsChanged,
                        fromWifi = true,
                        imagesChanged = imagesChanged,
                        videosChanged = videosChanged
                    )
                }
            )
        } else {
            WifiAutoSyncManager.stop()
        }
    }

    private fun startForegroundWebDavSyncLoop() {
        webDavForegroundSyncLoop?.cancel()
        initialForegroundWebDavSyncSignal?.complete(Unit)
        val app = getApplication<Application>()
        val cfg = WebDavBackupManager.getConfig(app)
        if (!isAppInForeground || !cfg.enabled || !cfg.isConfigured()) {
            initialForegroundWebDavSyncSignal = null
            return
        }

        val firstSyncSignal = CompletableDeferred<Unit>()
        initialForegroundWebDavSyncSignal = firstSyncSignal
        webDavForegroundSyncLoop = viewModelScope.launch(Dispatchers.IO) {
            try {
                // 回到前台立即先拉取最新同步再执行每日备份，避免未同步旧数据覆盖昨日快照。
                performWebDavSyncAndBackup(app, runDailyBackup = true, force = false)
            } finally {
                firstSyncSignal.complete(Unit)
            }
            while (isActive && isAppInForeground) {
                delay(90_000L)
                if (!isAppInForeground) break
                performWebDavSyncAndBackup(app, runDailyBackup = false, force = false)
            }
        }
    }

    private fun notifyLocalDataChangedForSync(webDavDelayMs: Long = 8_000L) {
        WifiAutoSyncManager.notifyLocalDataChanged()
        scheduleDebouncedWebDavSync(webDavDelayMs)
    }

    /** 本地笔记或设置变更后防抖静默推送到坚果云，避免连续输入触发高频请求。 */
    private fun scheduleDebouncedWebDavSync(delayMs: Long = 8_000L) {
        val app = getApplication<Application>()
        val cfg = WebDavBackupManager.getConfig(app)
        if (!cfg.enabled || !cfg.isConfigured()) return
        debouncedWebDavSyncJob?.cancel()
        debouncedWebDavSyncJob = viewModelScope.launch(Dispatchers.IO) {
            delay(delayMs.coerceAtLeast(300L))
            performWebDavSyncAndBackup(app, runDailyBackup = false, force = true)
        }
    }

    private suspend fun performWebDavSyncAndBackup(
        app: Application,
        runDailyBackup: Boolean,
        force: Boolean
    ) {
        webDavMutex.withLock {
            val config = WebDavBackupManager.getConfig(app)
            if (config.enabled && config.isConfigured()) {
                val now = System.currentTimeMillis()
                val shouldRunSync = force || (now - lastWebDavSyncAttemptMs >= 3_000L)
                if (shouldRunSync) {
                    lastWebDavSyncAttemptMs = now
                    val syncRes = WebDavBackupManager.syncWithServer(
                        context = app,
                        noteDao = noteDao,
                        withDbLock = { block -> contentWriteMutex.withLock { block() } },
                        isEditingProvider = { _editingNoteId.value != null }
                    )
                    if (syncRes.pulledChanges > 0 || syncRes.settingsChanged) {
                        handleRemoteSyncApplied(
                            notesChanged = syncRes.pulledChanges > 0,
                            settingsChanged = syncRes.settingsChanged,
                            fromWifi = false
                        )
                    }
                }
                if (runDailyBackup) {
                    WebDavBackupManager.backupYesterdayIfNeeded(app, noteDao)
                }
            }
            _showWebDavAlert.value = WebDavBackupManager.shouldShowAlert(app)
        }
    }

    private fun handleRemoteSyncApplied(
        notesChanged: Boolean,
        settingsChanged: Boolean,
        fromWifi: Boolean,
        imagesChanged: Boolean = false,
        videosChanged: Boolean = false
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            if (settingsChanged) {
                val updated = WebDavBackupManager.getConfig(app)
                _webDavConfig.value = updated
                _showWebDavAlert.value = WebDavBackupManager.shouldShowAlert(app)
                updateWifiAutoSyncLifecycle()
                if (updated.enabled && isAppInForeground) {
                    startForegroundWebDavSyncLoop()
                }
            }
            if (notesChanged) {
                rescheduleAlarmsAndCheckPermissions(
                    app = app,
                    sourceLabel = if (fromWifi) "局域网同步的闹钟" else "云端同步的闹钟",
                    forcePrompt = false
                )
            }
            if (notesChanged && isSearchSessionActive) {
                refreshActiveSearchResultsLocked()
            }
            if (notesChanged || settingsChanged) {
                if (!fromWifi) {
                    // 云端拉回更新后刷新局域网摘要，便于同 Wi-Fi 下的离线副机及时拿到最新状态
                    WifiAutoSyncManager.notifyLocalDataChanged()
                } else {
                    // 局域网同步完成后防抖同步到坚果云，保持云端与局域网两端一致
                    scheduleDebouncedWebDavSync()
                }
                if (_todayBackupPrompt.value == null) {
                    backupIfChanged(app)
                }
            } else if (_todayBackupPrompt.value == null) {
                if (imagesChanged) {
                    syncImagesToBackupFolderAsync(app)
                }
                if (videosChanged) {
                    syncVideosToBackupFolderAsync(app)
                }
            }
            if (fromWifi) {
                when {
                    notesChanged || settingsChanged || imagesChanged -> {
                        _userMessage.value = "已与局域网设备完成同步"
                    }
                    videosChanged -> {
                        _userMessage.value = "视频已与局域网设备同步完成"
                    }
                }
            }
        }
    }

    fun saveWebDavSettings(
        serverUrl: String,
        username: String,
        password: String,
        encryptionPassword: String = "",
        wifiAutoSyncEnabled: Boolean = _webDavConfig.value.wifiAutoSyncEnabled
    ) {
        val app = getApplication<Application>()
        val previousConfig = _webDavConfig.value
        val updatedConfig = WebDavBackupManager.saveSettings(
            context = app,
            serverUrl = serverUrl,
            username = username,
            password = password,
            encryptionPassword = encryptionPassword,
            wifiAutoSyncEnabled = wifiAutoSyncEnabled
        )
        _webDavConfig.value = updatedConfig
        _showWebDavAlert.value = WebDavBackupManager.shouldShowAlert(app)
        updateWifiAutoSyncLifecycle()
        if (updatedConfig != previousConfig) {
            syncLocalBackupAfterSettingsChange(app)
            WifiAutoSyncManager.notifyLocalDataChanged()
        }
        if (updatedConfig.enabled) {
            if (isAppInForeground) {
                startForegroundWebDavSyncLoop()
            } else {
                triggerSilentWebDavBackup()
            }
        } else {
            webDavForegroundSyncLoop?.cancel()
            webDavForegroundSyncLoop = null
            debouncedWebDavSyncJob?.cancel()
            debouncedWebDavSyncJob = null
        }
    }

    private fun syncLocalBackupAfterSettingsChange(app: Application) {
        if (!BackupManager.hasBackupFolder(app)) return
        viewModelScope.launch(Dispatchers.IO) {
            contentWriteMutex.withLock {
                backupMutex.withLock {
                    if (_todayBackupPrompt.value == null) {
                        val current = BackupManager.snapshotJson(app, noteDao.getAllNotesForBackup())
                        if (BackupManager.exportBackup(app, noteDao)) {
                            lastSnapshot = current
                        }
                    }
                }
            }
        }
    }

    private fun refreshWebDavStateAfterRestore(app: Application) {
        val updated = WebDavBackupManager.getConfig(app)
        _webDavConfig.value = updated
        _showWebDavAlert.value = WebDavBackupManager.shouldShowAlert(app)
        updateWifiAutoSyncLifecycle()
        WifiAutoSyncManager.notifyLocalDataChanged()
        if (updated.enabled) {
            if (isAppInForeground) {
                startForegroundWebDavSyncLoop()
            } else {
                triggerSilentWebDavBackup()
            }
        }
    }

    /** 静默尝试执行 WebDAV 同步与今日（昨天数据）防覆盖备份，全程无任何提示打扰。 */
    fun triggerSilentWebDavBackup() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            performWebDavSyncAndBackup(app, runDailyBackup = true, force = false)
        }
    }

    private fun startWebDavLoop() {
        if (webDavLoop?.isActive == true) return
        webDavLoop = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            var minutesElapsed = 0
            while (isActive) {
                delay(60_000L)
                minutesElapsed++
                if (!isAppInForeground) {
                    _showWebDavAlert.value = WebDavBackupManager.shouldShowAlert(app)
                    continue
                }
                val config = WebDavBackupManager.getConfig(app)
                val completed = WebDavBackupManager.isTodayBackupCompleted(app)
                // 仅在前台且今日每日备份尚未成功时静默重试；21:00 后每 5 分钟重试，此前每 15 分钟重试。
                val retryIntervalMinutes = if (WebDavBackupManager.shouldShowAlert(app)) 5 else 15
                if (config.enabled && !completed && minutesElapsed % retryIntervalMinutes == 0) {
                    performWebDavSyncAndBackup(app, runDailyBackup = true, force = false)
                } else {
                    _showWebDavAlert.value = WebDavBackupManager.shouldShowAlert(app)
                }
            }
        }
    }

    fun dismissBackupSetup() {
        backupSetupDismissedInSession = true
        _needsBackupSetup.value = false
    }

    fun onBackupFolderSelected(uri: Uri, flags: Int, isManualSwitch: Boolean = false) {
        _needsBackupSetup.value = false
        backupSetupDismissedInSession = false
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            try {
                BackupManager.setBackupFolder(app, uri, flags)
                val folderName = BackupManager.getBackupFolderDisplayName(app)
                _backupFolderDisplayName.value = folderName
                _backupFolderInvalidated.value = false
                contentWriteMutex.withLock {
                    backupMutex.withLock {
                        runCatching { BackupManager.cleanOldBackupsOncePerDay(app) }
                        val allNotes = noteDao.getAllNotesForBackup()
                        val hasLocalNotes = allNotes.any { !it.isDeleted }
                        // 仅在本地尚无笔记（如首次安装/重装）且所选目录已有当天备份时，才询问是否覆盖恢复，
                        // 避免已有数据时更换备份文件夹误触发覆盖弹窗。
                        if (!hasLocalNotes) {
                            val todayBackup = BackupManager.findTodayBackup(app)
                            if (todayBackup != null) {
                                _todayBackupPrompt.value = todayBackup
                                _backupFiles.value = runCatching { BackupManager.listBackups(app) }.getOrDefault(emptyList())
                                _userMessage.value = "发现当天备份，请选择是否恢复"
                                return@withLock
                            }
                        }
                        val success = BackupManager.exportBackup(app, noteDao)
                        if (success) lastSnapshot = BackupManager.snapshotJson(app, allNotes)
                        runCatching { BackupManager.syncImagesToBackupFolder(app, allNotes) }
                        runCatching { BackupManager.syncVideosToBackupFolder(app, allNotes) }
                        _backupFiles.value = runCatching { BackupManager.listBackups(app) }.getOrDefault(emptyList())
                        val label = folderName ?: "所选文件夹"
                        _userMessage.value = when {
                            success && isManualSwitch -> "备份文件夹已更换为「$label」，最新备份与媒体已同步"
                            success && hasLocalNotes -> "备份文件夹已更新为「$label」，最新备份与媒体已同步"
                            success -> "备份文件夹已设置，今日备份已保存"
                            else -> "文件夹已设置，但备份写入失败"
                        }
                    }
                }
                if (_todayBackupPrompt.value == null) startBackupLoop()
            } catch (e: Exception) {
                _userMessage.value = "备份文件夹授权失败：${e.localizedMessage ?: "未知错误"}"
                if (!BackupManager.isBackupFolderAccessible(app)) {
                    _backupFolderDisplayName.value = null
                    _needsBackupSetup.value = true
                }
            }
        }
    }

    /** 用户确认恢复首次选择文件夹时发现的当天备份；若为加密文件则优先尝试已保存加密密码，否则弹出密码框。 */
    fun restoreTodayBackupFromPrompt() {
        val backup = _todayBackupPrompt.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var shouldStartLoop = false
            backupMutex.withLock {
                val app = getApplication<Application>()
                val savedPassword = WebDavBackupManager.getConfig(app).encryptionPassword.takeIf { it.isNotEmpty() }
                when (val result = BackupManager.restoreBackup(app, noteDao, backup.uri, savedPassword)) {
                    is BackupManager.RestoreResult.Success -> {
                        autoAlarmPromptDismissedInSession = false
                        rescheduleAlarmsAndCheckPermissions(
                            app = app,
                            sourceLabel = "恢复备份中的闹钟",
                            forcePrompt = false
                        )
                        refreshWebDavStateAfterRestore(app)
                        _userMessage.value = result.message
                        lastSnapshot = BackupManager.snapshotJson(app, noteDao.getAllNotesForBackup())
                        _todayBackupPrompt.value = null
                        shouldStartLoop = true
                    }

                    is BackupManager.RestoreResult.PasswordRequired -> {
                        _todayBackupPrompt.value = null
                        _pendingEncryptedRestore.value = PendingEncryptedRestore(
                            file = backup,
                            fromTodayPrompt = true,
                            wrongPassword = false
                        )
                    }

                    is BackupManager.RestoreResult.Failure -> {
                        _userMessage.value = result.message
                    }
                }
            }
            if (shouldStartLoop) startBackupLoop()
        }
    }

    /** 用户选择暂不恢复：保留当前数据库，并以当前内容作为自动备份比较基线。 */
    fun skipTodayBackupRestore() {
        if (_todayBackupPrompt.value == null) return
        _todayBackupPrompt.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            backupMutex.withLock {
                lastSnapshot = BackupManager.snapshotJson(app, noteDao.getAllNotesForBackup())
            }
            startBackupLoop()
        }
    }

    fun loadBackupFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val folderName = BackupManager.getBackupFolderDisplayName(app)
            _backupFolderDisplayName.value = folderName
            if (folderName == null) {
                _backupFiles.value = emptyList()
                val hadConfigured = BackupManager.hasBackupFolder(app)
                _backupFolderInvalidated.value = hadConfigured
                _userMessage.value = if (hadConfigured) {
                    "原备份文件夹已失效或被重命名，请点击更换文件夹"
                } else {
                    "尚未设置备份文件夹，请先选择文件夹"
                }
                return@launch
            }
            _backupFolderInvalidated.value = false
            cleanOldBackupsSafely(app)
            try {
                _backupFiles.value = BackupManager.listBackups(app)
                if (_backupFiles.value.isEmpty()) _userMessage.value = "备份文件夹中没有可恢复的备份"
            } catch (e: Exception) {
                _backupFiles.value = emptyList()
                _userMessage.value = "读取备份列表失败：${e.localizedMessage ?: "未知错误"}"
            }
        }
    }

    fun restoreSelectedBackup(file: BackupManager.BackupFile) {
        viewModelScope.launch(Dispatchers.IO) {
            backupMutex.withLock {
                val app = getApplication<Application>()
                val savedPassword = WebDavBackupManager.getConfig(app).encryptionPassword.takeIf { it.isNotEmpty() }
                when (val result = BackupManager.restoreBackup(app, noteDao, file.uri, savedPassword)) {
                    is BackupManager.RestoreResult.Success -> {
                        autoAlarmPromptDismissedInSession = false
                        rescheduleAlarmsAndCheckPermissions(
                            app = app,
                            sourceLabel = "恢复备份中的闹钟",
                            forcePrompt = false
                        )
                        refreshWebDavStateAfterRestore(app)
                        _userMessage.value = result.message
                        lastSnapshot = BackupManager.snapshotJson(app, noteDao.getAllNotesForBackup())
                    }

                    is BackupManager.RestoreResult.PasswordRequired -> {
                        _pendingEncryptedRestore.value = PendingEncryptedRestore(
                            file = file,
                            fromTodayPrompt = false,
                            wrongPassword = false
                        )
                    }

                    is BackupManager.RestoreResult.Failure -> {
                        _userMessage.value = result.message
                    }
                }
            }
        }
    }

    /** 用户在解密弹窗中输入密码后执行解密恢复。 */
    fun confirmEncryptedRestore(password: String) {
        val pending = _pendingEncryptedRestore.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var shouldStartLoop = false
            backupMutex.withLock {
                val app = getApplication<Application>()
                when (val result = BackupManager.restoreBackup(app, noteDao, pending.file.uri, password)) {
                    is BackupManager.RestoreResult.Success -> {
                        _pendingEncryptedRestore.value = null
                        autoAlarmPromptDismissedInSession = false
                        rescheduleAlarmsAndCheckPermissions(
                            app = app,
                            sourceLabel = "恢复备份中的闹钟",
                            forcePrompt = false
                        )
                        refreshWebDavStateAfterRestore(app)
                        _userMessage.value = result.message
                        lastSnapshot = BackupManager.snapshotJson(app, noteDao.getAllNotesForBackup())
                        shouldStartLoop = pending.fromTodayPrompt
                    }

                    is BackupManager.RestoreResult.PasswordRequired -> {
                        _pendingEncryptedRestore.value = pending.copy(wrongPassword = true)
                    }

                    is BackupManager.RestoreResult.Failure -> {
                        _pendingEncryptedRestore.value = null
                        _userMessage.value = result.message
                        if (pending.fromTodayPrompt) {
                            _todayBackupPrompt.value = pending.file
                        }
                    }
                }
            }
            if (shouldStartLoop) startBackupLoop()
        }
    }

    fun cancelEncryptedRestore() {
        val pending = _pendingEncryptedRestore.value ?: return
        _pendingEncryptedRestore.value = null
        if (pending.fromTodayPrompt) {
            _todayBackupPrompt.value = pending.file
        }
    }

    private suspend fun cleanOldBackupsSafely(app: Application) {
        if (!BackupManager.hasBackupFolder(app)) return
        backupMutex.withLock {
            try {
                BackupManager.cleanOldBackupsOncePerDay(app)
            } catch (_: Exception) {
                // 静默容错；未标记今日完成时会在下次回到前台或写入备份时自动重试
            }
        }
    }

    /**
     * 在正文写入锁和备份锁都已持有时调用。
     * 只有完整数据快照发生变化才写备份；写入失败时不更新比较基线，留待下次重试。
     * 同时同步更新飞记外部文件夹「图片/」子目录中的压缩图镜像与重命名。
     */
    private suspend fun backupIfChangedLocked(app: Application) {
        if (!BackupManager.hasBackupFolder(app)) return
        normalizeAllAttachmentNamesLocked()
        val allNotes = noteDao.getAllNotesForBackup()
        val current = BackupManager.snapshotJson(app, allNotes)
        if (current != lastSnapshot) {
            if (BackupManager.exportBackup(app, noteDao)) {
                lastSnapshot = current
                try {
                    BackupManager.cleanOldBackupsOncePerDay(app)
                } catch (_: Exception) {
                    // 清理失败不影响本次备份结果，留待下次重试
                }
            } else {
                if (!BackupManager.isBackupFolderAccessible(app)) {
                    _backupFolderDisplayName.value = null
                    _backupFolderInvalidated.value = true
                    if (!backupSetupDismissedInSession) {
                        _needsBackupSetup.value = true
                    }
                    _userMessage.value = "备份文件夹已失效或被重命名，请重新选择"
                } else {
                    _userMessage.value = "自动备份失败，请检查备份文件夹权限"
                }
            }
        }
        runCatching { BackupManager.syncImagesToBackupFolder(app, allNotes) }
        runCatching { BackupManager.syncVideosToBackupFolder(app, allNotes) }
    }

    /** 立即检查并备份；同时等待正在进行的正文写入，避免导出旧内容。 */
    private suspend fun backupIfChanged(app: Application) {
        contentWriteMutex.withLock {
            backupMutex.withLock {
                backupIfChangedLocked(app)
            }
        }
    }

    /** 异步将当前压缩图片镜像同步到授权飞记文件夹「图片/」（不阻塞正文输入）。 */
    private fun syncImagesToBackupFolderAsync(app: Application) {
        if (!BackupManager.hasBackupFolder(app)) return
        viewModelScope.launch(Dispatchers.IO) {
            val snapshot = contentWriteMutex.withLock {
                noteDao.getAllNotesForBackup()
            }
            backupMutex.withLock {
                runCatching { BackupManager.syncImagesToBackupFolder(app, snapshot) }
            }
        }
    }

    /** 异步将当前压缩视频镜像同步到授权备份目录「视频/」（不阻塞正文输入）。 */
    private fun syncVideosToBackupFolderAsync(app: Application) {
        if (!BackupManager.hasBackupFolder(app)) return
        viewModelScope.launch(Dispatchers.IO) {
            val snapshot = contentWriteMutex.withLock {
                noteDao.getAllNotesForBackup()
            }
            backupMutex.withLock {
                runCatching { BackupManager.syncVideosToBackupFolder(app, snapshot) }
            }
        }
    }

    private fun startBackupLoop() {
        if (backupLoop?.isActive == true) return
        backupLoop = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            if (!BackupManager.hasBackupFolder(app)) return@launch
            backupMutex.withLock {
                try { BackupManager.cleanOldBackupsOncePerDay(app) } catch (e: Exception) {
                    _userMessage.value = "清理旧备份失败：${e.localizedMessage ?: "未知错误"}"
                }
            }
            // 启动时记录当前数据作为比较基线并一次性补齐历史存量图片/视频到外部目录；退出编辑时立即备份，另每 5 分钟兜底检查。
            contentWriteMutex.withLock {
                backupMutex.withLock {
                    normalizeAllAttachmentNamesLocked()
                    val allNotes = noteDao.getAllNotesForBackup()
                    lastSnapshot = BackupManager.snapshotJson(app, allNotes)
                    runCatching { BackupManager.syncImagesToBackupFolder(app, allNotes) }
                    runCatching { BackupManager.syncVideosToBackupFolder(app, allNotes) }
                }
            }
            while (isActive) {
                delay(5 * 60_000L)
                if (!isAppInForeground) continue
                cleanOldBackupsSafely(app)
                backupIfChanged(app)
            }
        }
    }

    init {
        val cfg = WebDavBackupManager.getConfig(application)
        if (!cfg.enabled || !cfg.isConfigured()) {
            rolloverOverdueStarNotesIfFirstOpenToday()
        }
        purgeExpiredTrash()
        viewModelScope.launch(Dispatchers.IO) {
            rescheduleAlarmsAndCheckPermissions(
                app = application,
                sourceLabel = "待响闹钟",
                forcePrompt = false
            )
            delay(4_000L)
            runOrphanImageCleanup()
        }
        if (BackupManager.hasBackupFolder(application)) {
            viewModelScope.launch(Dispatchers.IO) {
                val folderName = BackupManager.getBackupFolderDisplayName(application)
                _backupFolderDisplayName.value = folderName
                if (folderName != null) {
                    _backupFolderInvalidated.value = false
                    startBackupLoop()
                } else {
                    _backupFolderInvalidated.value = true
                    _needsBackupSetup.value = true
                    _userMessage.value = "原备份文件夹已失效或被重命名，请重新选择"
                }
            }
        } else {
            _needsBackupSetup.value = true
        }
        startWebDavLoop()
    }

    private suspend fun runOrphanImageCleanup() {
        val app = getApplication<Application>()
        MediaTrashStore.purgeExpired(app)
        val allNotes = noteDao.getAllNotesForBackup()
        NoteImageStore.cleanupOrphanImagesForNotes(app, allNotes)
        NoteVideoStore.cleanupOrphanVideosForNotes(app, allNotes)
    }

    /** 跨日从后台回到前台时刷新“今天”日期状态；若原本停留在今天则同步前进到新的一天。 */
    private fun refreshTodayOnForegroundIfNeeded() {
        val now = LocalDate.now()
        if (_today.value != now) {
            val wasViewingToday = _isToday.value
            _today.value = now
            if (wasViewingToday) {
                _selectedDate.value = now
                _isToday.value = true
            } else {
                _isToday.value = (_selectedDate.value == now)
            }
        }
    }

    /**
     * 先同步、后顺延：若已开启云端同步，最多短暂等待首轮前台同步（2.5 秒）后再执行当日逾期五角星顺延，
     * 避免本地在拉取到他端复习结果前就提前顺延闪现旧卡片。
     */
    private fun scheduleStarRolloverAfterInitialSync() {
        val app = getApplication<Application>()
        val todayStr = LocalDate.now().format(dateFormatter)
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_LAST_STAR_ROLLOVER_DATE, null) == todayStr) return

        val syncSignal = initialForegroundWebDavSyncSignal
        if (syncSignal == null || syncSignal.isCompleted) {
            rolloverOverdueStarNotesIfFirstOpenToday()
            return
        }

        starRolloverJob?.cancel()
        starRolloverJob = viewModelScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(2_500L) {
                syncSignal.await()
            }
            rolloverOverdueStarNotesIfFirstOpenToday()
        }
    }

    /**
     * 每天首次打开软件时检查：将早于今天的五角星笔记自动调整到今天，
     * 并按原日期越早越靠前排在今天列表最前方，保留今天已有笔记的相对顺序。
     * 注意：自动顺延与顺带挪动 orderIndex 属于各端确定性本地整理，绝不刷新 updatedAt，
     * 避免在跨设备同步合并时用本地未复习状态反向覆盖他端更早完成的复习进度。
     */
    private fun rolloverOverdueStarNotesIfFirstOpenToday() {
        val app = getApplication<Application>()
        val today = LocalDate.now()
        val todayStr = today.format(dateFormatter)
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_LAST_STAR_ROLLOVER_DATE, null) == todayStr) return

        viewModelScope.launch(Dispatchers.IO) {
            var movedAny = false
            contentWriteMutex.withLock {
                if (prefs.getString(KEY_LAST_STAR_ROLLOVER_DATE, null) == todayStr) return@withLock

                val overdueStars = noteDao.getOverdueNotesByType(BulletType.STAR, todayStr)
                    .filter { note ->
                        runCatching { LocalDate.parse(note.dateString).isBefore(today) }.getOrDefault(false)
                    }

                if (overdueStars.isNotEmpty()) {
                    val todayNotes = noteDao.getActiveNotesByDateOnce(todayStr)
                    val now = System.currentTimeMillis()
                    val updates = ArrayList<NoteEntity>(overdueStars.size + todayNotes.size)
                    val alarmUpdatedNotes = ArrayList<NoteEntity>()

                    overdueStars.forEachIndexed { index, note ->
                        val shiftedAlarm = NoteAlarmScheduler.retargetAlarmToDate(
                            note.alarmTimeMillis,
                            today
                        )?.takeIf { it > now }
                        val movedNote = note.copy(
                            dateString = todayStr,
                            orderIndex = index,
                            alarmTimeMillis = shiftedAlarm
                        )
                        updates.add(movedNote)
                        if (note.alarmTimeMillis != null || shiftedAlarm != null) {
                            alarmUpdatedNotes.add(movedNote)
                        }
                    }

                    val baseIndex = overdueStars.size
                    todayNotes.forEachIndexed { offset, note ->
                        val shiftedOrder = baseIndex + offset
                        if (note.orderIndex != shiftedOrder) {
                            updates.add(
                                note.copy(
                                    orderIndex = shiftedOrder
                                )
                            )
                        }
                    }

                    if (updates.isNotEmpty()) {
                        noteDao.updateNotes(updates)
                        alarmUpdatedNotes.forEach { movedNote ->
                            NoteAlarmScheduler.syncNoteAlarm(app, movedNote)
                        }
                        movedAny = true
                    }
                }

                prefs.edit().putString(KEY_LAST_STAR_ROLLOVER_DATE, todayStr).commit()
            }

            if (movedAny) {
                contentWriteMutex.withLock {
                    normalizeAllAttachmentNamesLocked()
                }
                if (isSearchSessionActive) {
                    refreshActiveSearchResultsLocked()
                }
                notifyLocalDataChangedForSync()
            }
        }
    }

    fun showMessage(message: String) {
        _userMessage.value = message
    }

    fun clearUserMessage() {
        _userMessage.value = null
    }

    /**
     * 选择日期：更新当前日期，同步更新今天/回到今天状态
     */
    fun selectDate(newDate: LocalDate) {
        val now = LocalDate.now()
        _today.value = now
        _selectedDate.value = newDate
        _isToday.value = (newDate == now)
        setEditingNoteId(null)
    }

    /**
     * 回到今天：日期恢复为今天，标识恢复为“今天”
     */
    fun returnToToday() {
        val now = LocalDate.now()
        _today.value = now
        _selectedDate.value = now
        _isToday.value = true
        setEditingNoteId(null)
    }

    /**
     * 跳转到最早一条以五角星做标识符的有效笔记所在日期
     */
    fun jumpToEarliestStarNoteDate() {
        viewModelScope.launch(Dispatchers.IO) {
            val earliestDate = noteDao.getAllActiveNotes()
                .asSequence()
                .filter { it.bulletType == BulletType.STAR }
                .mapNotNull { runCatching { LocalDate.parse(it.dateString) }.getOrNull() }
                .minOrNull()
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                if (earliestDate != null) {
                    selectDate(earliestDate)
                } else {
                    _userMessage.value = "暂无带五角星标记的笔记"
                }
            }
        }
    }

    /**
     * 设置编辑中的笔记 ID
     */
    fun setEditingNoteId(id: Long?) {
        val previousId = _editingNoteId.value
        if (previousId == id) return
        _editingNoteId.value = id
        if (previousId != null) {
            // 退出编辑时先等待最后一次正文写入，清理空笔记，最后立即备份。
            val pendingContentWrite = latestContentWriteJob
            viewModelScope.launch(Dispatchers.IO) {
                pendingContentWrite?.join()
                val app = getApplication<Application>()
                contentWriteMutex.withLock {
                    val previous = noteDao.getNoteById(previousId)
                    if (previous != null && !previous.isDeleted) {
                        val currentAttachments = NoteImageStore.parseAttachments(previous.attachmentsJson)
                        if (previous.content.isBlank() && currentAttachments.isEmpty()) {
                            // 仅在正文与图片附件均为空时才写入同步墓碑并彻底删除，保护纯图笔记。
                            noteDao.deletePermanentlyWithTombstone(previousId)
                            NoteAlarmScheduler.cancelAlarm(app, previousId)
                            _searchResults.value = _searchResults.value.filterNot { it.id == previousId }
                        }
                    }
                    // 统一整理全局图片/视频连续编号（覆盖新增/删减/重排/增删改@标签等所有场景）
                    normalizeAllAttachmentNamesLocked()
                    refreshActiveSearchResultsLocked()
                    // 保持正文写入锁直到备份导出完成，避免备份到编辑过程中的半成品。
                    backupMutex.withLock {
                        backupIfChangedLocked(app)
                    }
                }
                notifyLocalDataChangedForSync()
            }
        }
    }

    /**
     * 结束关键字提示卡片内某条关联笔记的原地编辑：
     * 等待正文串行写入完成、清理空内容、按全局连续规则刷新图片/视频命名并触发备份与同步。
     */
    fun finishInlineNoteEdit(noteId: Long) {
        val pendingContentWrite = latestContentWriteJob
        viewModelScope.launch(Dispatchers.IO) {
            pendingContentWrite?.join()
            val app = getApplication<Application>()
            contentWriteMutex.withLock {
                val edited = noteDao.getNoteById(noteId)
                if (edited != null && !edited.isDeleted) {
                    val currentAttachments = NoteImageStore.parseAttachments(edited.attachmentsJson)
                    if (edited.content.isBlank() && currentAttachments.isEmpty()) {
                        noteDao.deletePermanentlyWithTombstone(noteId)
                        NoteAlarmScheduler.cancelAlarm(app, noteId)
                        _searchResults.value = _searchResults.value.filterNot { it.id == noteId }
                    }
                }
                normalizeAllAttachmentNamesLocked()
                refreshActiveSearchResultsLocked()
                backupMutex.withLock {
                    backupIfChangedLocked(app)
                }
            }
            notifyLocalDataChangedForSync()
        }
    }

    /**
     * 全局整理所有笔记的图片与视频附件显示名称：
     * 1. 图片与视频分目录独立编号，相同前缀均严格从 1 开始连续编号（无跳号、无重号）；
     * 2. 同一笔记内多张图片的编号顺序与笔记中的排列顺序严格一致；
     * 3. 仅当某条笔记的 attachmentsJson 确实发生变化时才写库，避免无意义的同步时间戳抖动。
     */
    private suspend fun normalizeAllAttachmentNamesLocked(now: Long = System.currentTimeMillis()): Boolean {
        val allNotes = noteDao.getAllNotesForBackup()
        val changed = NoteImageStore.normalizeAllAttachmentNames(allNotes, now)
        if (changed.isEmpty()) return false
        noteDao.updateNotes(changed)
        if (_searchResults.value.isNotEmpty()) {
            val changedById = changed.associateBy { it.id }
            _searchResults.value = _searchResults.value.map { changedById[it.id] ?: it }
        }
        return true
    }

    /**
     * 点击标识符：依次在 方框 (SQUARE) -> 实心圆点 (BULLET_DOT) -> 五角星 (STAR) -> 方框 之间循环切换
     */
    fun cycleBulletType(note: NoteEntity) {
        if (_isBrowseMode.value) return
        viewModelScope.launch(Dispatchers.IO) {
            val nextType = when (note.bulletType) {
                BulletType.SQUARE, BulletType.CHECKED -> BulletType.BULLET_DOT
                BulletType.BULLET_DOT -> BulletType.STAR
                BulletType.STAR -> BulletType.SQUARE
            }
            val updated = note.copy(bulletType = nextType, updatedAt = System.currentTimeMillis())
            noteDao.updateNote(updated)
            _searchResults.value = _searchResults.value.map { if (it.id == updated.id) updated else it }
            notifyLocalDataChangedForSync()
        }
    }

    /**
     * 长按标识符修改笔记日期：
     * 若所选日期与当前展示日期不同，该笔记将自动从当前列表视图中移除（因为仅显示匹配当前日期的笔记）
     */
    fun changeNoteDate(note: NoteEntity, newDate: LocalDate) {
        viewModelScope.launch(Dispatchers.IO) {
            val pendingContentWrite = latestContentWriteJob
            pendingContentWrite?.join()
            val app = getApplication<Application>()
            var movedNote: NoteEntity? = null
            var hadActiveAlarm = false
            contentWriteMutex.withLock {
                val latest = noteDao.getNoteById(note.id) ?: note
                if (latest.isDeleted) return@withLock
                val now = System.currentTimeMillis()
                val newDateStr = newDate.format(dateFormatter)
                if (latest.dateString == newDateStr) return@withLock
                val shiftedAlarm = NoteAlarmScheduler.retargetAlarmToDate(
                    latest.alarmTimeMillis,
                    newDate
                )?.takeIf { it > now }
                hadActiveAlarm = shiftedAlarm != null
                val updated = latest.copy(
                    dateString = newDateStr,
                    alarmTimeMillis = shiftedAlarm,
                    updatedAt = now
                )
                noteDao.updateNote(updated)
                NoteAlarmScheduler.syncNoteAlarm(app, updated)
                val renamedMedia = normalizeAllAttachmentNamesLocked(now)
                val latestAfterNormalize = noteDao.getNoteById(updated.id) ?: updated
                _searchResults.value = _searchResults.value
                    .map { if (it.id == latestAfterNormalize.id) latestAfterNormalize else it }
                    .sortedWith(searchComparator(activeSearchSortAscending))
                if (renamedMedia) {
                    backupMutex.withLock {
                        backupIfChangedLocked(app)
                    }
                }
                movedNote = latestAfterNormalize
            }
            if (movedNote != null) {
                if (newDate != _selectedDate.value) {
                    val newDateStr = newDate.format(dateFormatter)
                    _userMessage.value = if (hadActiveAlarm) {
                        "笔记与闹钟已移动至 $newDateStr"
                    } else {
                        "笔记已移动至 $newDateStr"
                    }
                }
                notifyLocalDataChangedForSync()
            }
        }
    }

    /**
     * 为指定笔记设置或清除精确闹钟。
     * alarmTimeMillis 为 null 时清除闹钟。
     */
    fun setNoteAlarm(noteId: Long, alarmTimeMillis: Long?) {
        val pendingContentWrite = latestContentWriteJob
        viewModelScope.launch(Dispatchers.IO) {
            pendingContentWrite?.join()
            val app = getApplication<Application>()
            var changed = false
            contentWriteMutex.withLock {
                val latest = noteDao.getNoteById(noteId) ?: return@withLock
                if (latest.isDeleted) return@withLock
                val now = System.currentTimeMillis()
                noteDao.updateNoteAlarm(noteId, alarmTimeMillis, now)
                _searchResults.value = _searchResults.value.map {
                    if (it.id == noteId) it.copy(alarmTimeMillis = alarmTimeMillis, updatedAt = now) else it
                }
                if (alarmTimeMillis != null) {
                    val scheduled = NoteAlarmScheduler.scheduleAlarm(
                        context = app,
                        noteId = noteId,
                        triggerAtMillis = alarmTimeMillis,
                        noteContent = latest.content,
                        noteDateString = latest.dateString
                    )
                    _userMessage.value = if (scheduled) {
                        "已设置闹钟：${NoteAlarmScheduler.formatReadableAlarmTime(alarmTimeMillis)}"
                    } else {
                        "闹钟时间已保存，请开启精确闹钟权限以确保准时响铃"
                    }
                    val status = NoteAlarmScheduler.inspectAlarmPermissions(app)
                    val batteryOnlyMissing = !status.hasMissingCorePermission && !status.isIgnoringBatteryOptimizations
                    if (status.hasMissingCorePermission ||
                        (batteryOnlyMissing && !NoteAlarmScheduler.isBatteryOnlyHintDismissed(app))
                    ) {
                        val futureCount = runCatching {
                            noteDao.getActiveNotesWithFutureAlarm(System.currentTimeMillis()).size
                        }.getOrDefault(1).coerceAtLeast(1)
                        _alarmPermissionPrompt.value = AlarmPermissionPromptState(
                            status = status,
                            futureAlarmCount = futureCount,
                            sourceLabel = "本机设置的闹钟"
                        )
                    }
                } else {
                    NoteAlarmScheduler.cancelAlarm(app, noteId)
                    _userMessage.value = "已清除闹钟"
                }
                backupMutex.withLock {
                    backupIfChangedLocked(app)
                }
                changed = true
            }
            if (changed) {
                notifyLocalDataChangedForSync()
            }
        }
    }

    /**
     * 长按五角星知识卡片后按熟悉度排期：
     * 根据历史复习记录按记忆曲线推演下次复习日期，原子更新日期与复习状态，并发送可撤销提示事件。
     */
    fun reviewStarNote(note: NoteEntity, familiarity: ReviewFamiliarity) {
        viewModelScope.launch(Dispatchers.IO) {
            val pendingContentWrite = latestContentWriteJob
            pendingContentWrite?.join()
            val app = getApplication<Application>()
            var undoEvent: StarReviewUndoEvent? = null
            contentWriteMutex.withLock {
                val latest = noteDao.getNoteById(note.id) ?: note
                if (latest.isDeleted) return@withLock
                val today = LocalDate.now()
                val schedule = SpacedRepetitionEngine.computeNextReview(
                    note = latest,
                    familiarity = familiarity,
                    today = today,
                    config = _memoryCurveConfig.value
                )
                val targetDateStr = schedule.nextDate.format(dateFormatter)
                val targetOrderIndex = if (targetDateStr != latest.dateString) {
                    val targetDayNotes = noteDao.getNotesByDate(targetDateStr).first()
                    (targetDayNotes.maxOfOrNull { it.orderIndex } ?: -1) + 1
                } else {
                    latest.orderIndex
                }
                val now = System.currentTimeMillis()
                val shiftedAlarm = NoteAlarmScheduler.retargetAlarmToDate(
                    latest.alarmTimeMillis,
                    schedule.nextDate
                )?.takeIf { it > now }
                val updated = latest.copy(
                    dateString = targetDateStr,
                    orderIndex = targetOrderIndex,
                    alarmTimeMillis = shiftedAlarm,
                    reviewCount = schedule.nextReviewCount,
                    reviewIntervalDays = schedule.nextIntervalDays,
                    easeFactor = schedule.nextEaseFactor,
                    lastReviewedAt = now,
                    updatedAt = now
                )
                noteDao.updateNote(updated)
                NoteAlarmScheduler.syncNoteAlarm(app, updated)
                normalizeAllAttachmentNamesLocked(now)
                val latestAfterNormalize = noteDao.getNoteById(updated.id) ?: updated
                _searchResults.value = _searchResults.value
                    .map { if (it.id == latestAfterNormalize.id) latestAfterNormalize else it }
                    .sortedWith(searchComparator(activeSearchSortAscending))
                backupMutex.withLock {
                    backupIfChangedLocked(app)
                }
                undoEvent = StarReviewUndoEvent(
                    eventId = now,
                    previousNote = latest,
                    targetDateString = targetDateStr,
                    intervalDays = schedule.nextIntervalDays
                )
            }
            undoEvent?.let { event ->
                _starReviewUndoEvent.value = event
                notifyLocalDataChangedForSync(webDavDelayMs = 2_500L)
            }
        }
    }

    /**
     * 撤销刚刚执行的五角星知识卡片复习排期，恢复原日期、排序及历史记忆曲线字段。
     */
    fun undoStarReview(previousNote: NoteEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            contentWriteMutex.withLock {
                val current = noteDao.getNoteById(previousNote.id) ?: return@withLock
                if (current.isDeleted) return@withLock
                val now = System.currentTimeMillis()
                val restoredAlarm = previousNote.alarmTimeMillis?.takeIf { it > now }
                val restored = current.copy(
                    dateString = previousNote.dateString,
                    orderIndex = previousNote.orderIndex,
                    alarmTimeMillis = restoredAlarm,
                    reviewCount = previousNote.reviewCount,
                    reviewIntervalDays = previousNote.reviewIntervalDays,
                    easeFactor = previousNote.easeFactor,
                    lastReviewedAt = previousNote.lastReviewedAt,
                    updatedAt = now
                )
                noteDao.updateNote(restored)
                NoteAlarmScheduler.syncNoteAlarm(app, restored)
                normalizeAllAttachmentNamesLocked(now)
                val latestAfterNormalize = noteDao.getNoteById(restored.id) ?: restored
                _searchResults.value = _searchResults.value
                    .map { if (it.id == latestAfterNormalize.id) latestAfterNormalize else it }
                    .sortedWith(searchComparator(activeSearchSortAscending))
                backupMutex.withLock {
                    backupIfChangedLocked(app)
                }
            }
            _starReviewUndoEvent.value = null
            notifyLocalDataChangedForSync(webDavDelayMs = 2_500L)
        }
    }

    fun clearStarReviewUndoEvent(eventId: Long) {
        if (_starReviewUndoEvent.value?.eventId == eventId) {
            _starReviewUndoEvent.value = null
        }
    }

    /**
     * 更新笔记内容
     */
    fun updateNoteContent(id: Long, newContent: String) {
        // 串行写入，避免快速输入时旧内容覆盖新内容；只更新正文，不覆盖排序等字段。
        // 将每次输入写入串成任务队列；退出编辑时等待队列末尾即可确认正文已全部落库。
        val previousWrite = latestContentWriteJob
        latestContentWriteJob = viewModelScope.launch(Dispatchers.IO) {
            previousWrite?.join()
            contentWriteMutex.withLock {
                val now = System.currentTimeMillis()
                noteDao.updateNoteContent(id, newContent, now)
                _searchResults.value = _searchResults.value.map {
                    if (it.id == id) it.copy(content = newContent, updatedAt = now) else it
                }.filter { note ->
                    if (note.id == _editingNoteId.value) {
                        true
                    } else {
                        val hasAtt = NoteImageStore.parseAttachments(note.attachmentsJson).isNotEmpty()
                        if (note.content.isBlank() && !hasAtt) {
                            false
                        } else {
                            noteMatchesSearch(note, activeSearchKeywords, activeSearchFilter)
                        }
                    }
                }
            }
        }
    }

    /**
     * 对比某条笔记附件增删差异：
     * - 编辑态「撤销」恢复的附件若仍在私有 .trash/，立刻零拷贝搬回原位；
     * - 被移除且不再被其他任何笔记（含回收站）引用的照片/视频，立刻零拷贝移入 72 小时临时回收区。
     */
    private suspend fun syncAttachmentDiffWithMediaTrashLocked(
        app: Application,
        noteId: Long,
        newAttachments: List<NoteImageAttachment>
    ) {
        val oldNote = noteDao.getNoteById(noteId) ?: return
        val oldAttachments = NoteImageStore.parseAttachments(oldNote.attachmentsJson)
        if (oldAttachments.isEmpty() && newAttachments.isEmpty()) return

        val oldFiles = oldAttachments.map { it.file }.toSet()
        val newFiles = newAttachments.map { it.file }.toSet()

        // 1) 编辑态撤销：将重新加入的附件从 .trash/ 瞬时搬回活跃目录
        val reAdded = newAttachments.filter { it.file !in oldFiles }
        if (reAdded.isNotEmpty()) {
            val (restoredImages, restoredVideos) = MediaTrashStore.restoreAttachmentsFromTrashIfPresent(app, reAdded)
            if (restoredImages) NoteImageStore.notifyImagesUpdated()
            if (restoredVideos) NoteVideoStore.notifyVideosUpdated()
        }

        // 2) 编辑态删除：将彻底脱离引用的照片/视频移入 72 小时临时回收区（零拷贝）
        val removed = oldAttachments.filter { it.file !in newFiles }
        if (removed.isNotEmpty()) {
            val otherNotes = noteDao.getAllNotesForBackup().filter { it.id != noteId }
            val otherReferencedImages = NoteImageStore.extractAllReferencedFilenamesFromNotes(otherNotes)
            val otherReferencedVideos = NoteImageStore.extractAllReferencedVideoFilenamesFromNotes(otherNotes)
            val now = System.currentTimeMillis()
            for (att in removed) {
                val stillReferencedElsewhere = if (att.isVideo) {
                    att.file in otherReferencedVideos
                } else {
                    att.file in otherReferencedImages
                }
                if (!stillReferencedElsewhere) {
                    MediaTrashStore.moveAttachmentToTrash(app, att, oldNote, now)
                }
            }
        }
    }

    /** 更新笔记图片/视频附件列表（插入、删除、拖拽排序） */
    fun updateNoteAttachments(id: Long, attachments: List<NoteImageAttachment>) {
        val encoded = NoteImageStore.encodeAttachments(attachments)
        val previousWrite = latestContentWriteJob
        latestContentWriteJob = viewModelScope.launch(Dispatchers.IO) {
            previousWrite?.join()
            val app = getApplication<Application>()
            contentWriteMutex.withLock {
                syncAttachmentDiffWithMediaTrashLocked(app, id, attachments)
                val now = System.currentTimeMillis()
                noteDao.updateNoteAttachments(id, encoded, now)
                _searchResults.value = _searchResults.value.map {
                    if (it.id == id) it.copy(attachmentsJson = encoded, updatedAt = now) else it
                }
            }
        }
    }

    /** 原子同时更新正文与图片/视频附件（供撤销/恢复操作使用） */
    fun updateNoteContentAndAttachments(
        id: Long,
        newContent: String,
        attachments: List<NoteImageAttachment>
    ) {
        val encoded = NoteImageStore.encodeAttachments(attachments)
        val previousWrite = latestContentWriteJob
        latestContentWriteJob = viewModelScope.launch(Dispatchers.IO) {
            previousWrite?.join()
            val app = getApplication<Application>()
            contentWriteMutex.withLock {
                syncAttachmentDiffWithMediaTrashLocked(app, id, attachments)
                val now = System.currentTimeMillis()
                noteDao.updateNoteContentAndAttachments(id, newContent, encoded, now)
                _searchResults.value = _searchResults.value.map {
                    if (it.id == id) {
                        it.copy(content = newContent, attachmentsJson = encoded, updatedAt = now)
                    } else {
                        it
                    }
                }
            }
        }
    }

    /** 记录即将选图插入的目标笔记 ID（托管在 ViewModel 中，跨 Activity 重建不丢失）。 */
    fun prepareImagePickForNote(noteId: Long) {
        pendingImagePickNoteId = noteId
    }

    fun clearPendingImagePick() {
        pendingImagePickNoteId = null
    }

    fun clearImageImportCompleted(eventId: Long) {
        if (_imageImportCompleted.value?.eventId == eventId) {
            _imageImportCompleted.value = null
        }
    }

    /**
     * 接收系统图片选择器返回的 Uri 列表：
     * - 在 viewModelScope 中执行压缩导入并直接串行落库（不依赖单行 UI 协程生命周期）；
     * - 纳入 latestContentWriteJob 队列，确保退出编辑时必然等待图片落库，不会误删纯图新笔记；
     * - 落库后发出 ImageImportEvent 通知编辑框同步缩略图与撤销历史。
     */
    fun handlePickedImages(uris: List<Uri>) {
        val targetNoteId = pendingImagePickNoteId ?: _editingNoteId.value
        pendingImagePickNoteId = null
        if (uris.isEmpty()) return
        if (targetNoteId == null) {
            _userMessage.value = "未找到目标笔记，请进入编辑后再插入图片"
            return
        }

        val previousWrite = latestContentWriteJob
        latestContentWriteJob = viewModelScope.launch(Dispatchers.IO) {
            _importingImageNoteId.value = targetNoteId
            try {
                val app = getApplication<Application>()
                val importedResults = ArrayList<NoteImageStore.ImportedImageResult>(uris.size)
                var failedCount = 0
                for (uri in uris) {
                    val result = NoteImageStore.importImageWithSource(app, uri).getOrNull()
                    if (result != null) {
                        importedResults.add(result)
                    } else {
                        failedCount++
                    }
                }

                previousWrite?.join()

                var appendedCount = 0
                var shouldNotifySync = false
                if (importedResults.isNotEmpty()) {
                    contentWriteMutex.withLock {
                        val latest = noteDao.getNoteById(targetNoteId)
                        if (latest != null && !latest.isDeleted) {
                            val currentAttachments = NoteImageStore.parseAttachments(latest.attachmentsJson)
                            if (currentAttachments.any { it.isVideo }) {
                                for (item in importedResults) {
                                    runCatching { NoteImageStore.resolveSafeImageFile(app, item.filename)?.delete() }
                                }
                                _userMessage.value = "已有视频的笔记不能再添加图片，请先删除视频"
                                return@withLock
                            }
                            val existingNames = linkedSetOf<String>()
                            for (n in noteDao.getAllNotesForBackup()) {
                                for (att in NoteImageStore.parseAttachments(n.attachmentsJson)) {
                                    if (!att.isVideo) existingNames.add(att.name)
                                }
                            }
                            for (att in currentAttachments) {
                                if (!att.isVideo) existingNames.add(att.name)
                            }

                            val added = ArrayList<NoteImageAttachment>(importedResults.size)
                            for (item in importedResults) {
                                val file = item.filename
                                val displayName = NoteImageStore.nextDefaultAttachmentName(
                                    dateString = latest.dateString,
                                    existingNames = existingNames,
                                    extension = file.substringAfterLast('.', "jpg"),
                                    content = latest.content
                                )
                                existingNames.add(displayName)
                                added.add(NoteImageAttachment(file = file, name = displayName))
                            }

                            val updated = currentAttachments + added
                            val encoded = NoteImageStore.encodeAttachments(updated)
                            val now = System.currentTimeMillis()
                            noteDao.updateNoteAttachments(targetNoteId, encoded, now)
                            _searchResults.value = _searchResults.value.map {
                                if (it.id == targetNoteId) it.copy(attachmentsJson = encoded, updatedAt = now) else it
                            }
                            appendedCount = added.size
                            _imageImportCompleted.value = ImageImportEvent(
                                eventId = now,
                                noteId = targetNoteId,
                                updatedAttachments = updated
                            )

                            // 若用户在压缩期间已经退出编辑态，立即补做全局连续编号整理与备份/同步
                            if (_editingNoteId.value != targetNoteId) {
                                normalizeAllAttachmentNamesLocked(now)
                                backupMutex.withLock {
                                    backupIfChangedLocked(app)
                                }
                                shouldNotifySync = true
                            }
                        }
                    }
                }

                if (shouldNotifySync) {
                    notifyLocalDataChangedForSync()
                } else if (appendedCount > 0 && _todayBackupPrompt.value == null) {
                    // 仍在编辑态时也立即异步镜像压缩图到外部「图片/」目录，不阻塞继续打字
                    syncImagesToBackupFolderAsync(app)
                }

                // 仅在压缩文件落盘且数据库提交成功后，再触发原图自动删除
                if (appendedCount > 0 && _autoDeleteOriginalPhotos.value) {
                    val mediaStoreUris = importedResults.mapNotNull { it.mediaStoreUri }.distinct()
                    val fallbackDocUris = importedResults
                        .filter { it.mediaStoreUri == null }
                        .mapNotNull { it.fallbackDocumentUri }
                        .distinct()
                    if (mediaStoreUris.isNotEmpty() || fallbackDocUris.isNotEmpty()) {
                        _pendingOriginalPhotoDelete.value = PendingOriginalPhotoDeleteEvent(
                            eventId = System.currentTimeMillis(),
                            mediaStoreUris = mediaStoreUris,
                            fallbackDocumentUris = fallbackDocUris,
                            totalImportedCount = appendedCount
                        )
                    } else if (failedCount == 0) {
                        _userMessage.value = "图片已导入（云端或只读来源无法自动删除原图）"
                    }
                }

                if (failedCount > 0) {
                    _userMessage.value = if (appendedCount == 0) {
                        "图片导入失败，请重试"
                    } else {
                        "有 $failedCount 张图片导入失败"
                    }
                }
            } finally {
                if (_importingImageNoteId.value == targetNoteId) {
                    _importingImageNoteId.value = null
                }
            }
        }
    }

    /** 准备从系统选择器选择单个视频并绑定目标笔记 ID。 */
    fun prepareVideoPickForNote(noteId: Long) {
        pendingVideoPickNoteId = noteId
    }

    fun clearPendingVideoPick() {
        pendingVideoPickNoteId = null
    }

    /** 取消当前正在进行中的视频读取/压缩任务。 */
    fun cancelVideoImport() {
        activeVideoImportHandle?.cancel()
        activeVideoImportHandle = null
        videoImportJob?.cancel()
        videoImportJob = null
        _importingVideoState.value = null
        _userMessage.value = "已取消视频导入"
    }

    /**
     * 处理系统视频选择器返回的单条视频 URI：
     * - 独立后台协程执行，绝不阻塞正文继续输入与落库；
     * - 严格执行“图文互斥”与“单条笔记最多 1 个视频”规则；
     * - 按微信朋友圈标准压缩（最长 10 分钟、压缩后 <= 150MB）并提取封面；
     * - 写入成功后异步镜像到外部「视频/」子目录（带 .nomedia）。
     */
    fun handlePickedVideo(uri: Uri) {
        val targetNoteId = pendingVideoPickNoteId ?: _editingNoteId.value
        pendingVideoPickNoteId = null
        if (targetNoteId == null) {
            _userMessage.value = "未找到目标笔记，请进入编辑后再添加视频"
            return
        }
        importVideoIntoNote(
            targetNoteId = targetNoteId,
            uri = uri,
            allowAutoDeleteOriginal = true,
            deleteEmptyNoteOnFailure = false,
            successToast = null
        )
    }

    private fun importVideoIntoNote(
        targetNoteId: Long,
        uri: Uri,
        allowAutoDeleteOriginal: Boolean,
        deleteEmptyNoteOnFailure: Boolean,
        successToast: String?
    ) {
        if (_importingVideoState.value != null) {
            _userMessage.value = "正在压缩另一段视频，请稍候"
            return
        }

        val handle = NoteVideoStore.VideoImportHandle()
        activeVideoImportHandle = handle
        videoImportJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            var fgServiceStarted = false
            var currentProgress = 1
            var fgTimerJob: Job? = null

            fun ensureForegroundServiceStarted() {
                if (!fgServiceStarted && !handle.cancelled) {
                    fgServiceStarted = true
                    VideoImportForegroundService.start(app, currentProgress)
                }
            }

            try {
                // 前置互斥检查，避免白等转码
                val preCheckNote = noteDao.getNoteById(targetNoteId)
                if (preCheckNote == null || preCheckNote.isDeleted) {
                    _userMessage.value = "目标笔记已删除"
                    return@launch
                }
                val existingAtts = NoteImageStore.parseAttachments(preCheckNote.attachmentsJson)
                if (existingAtts.any { !it.isVideo }) {
                    _userMessage.value = "已有图片的笔记不能添加视频，请先删除图片"
                    return@launch
                }
                if (existingAtts.any { it.isVideo }) {
                    _userMessage.value = "每条笔记最多只能附加一个视频"
                    return@launch
                }

                VideoImportForegroundService.setActiveCancelCallback { cancelVideoImport() }
                // 超过 3 秒仍未完成时兜底拉起前台服务，极短小视频不闪烁通知
                fgTimerJob = launch {
                    delay(3_000L)
                    ensureForegroundServiceStarted()
                }

                _importingVideoState.value = VideoImportState(noteId = targetNoteId, progress = 1)
                val result = NoteVideoStore.importAndCompressVideo(
                    context = app,
                    uri = uri,
                    handle = handle,
                    onLongTranscodeDetected = {
                        // 探测到 >= 20 秒且需转码的长视频，趁应用尚在前台立即启动前台服务防后台查杀
                        ensureForegroundServiceStarted()
                    },
                    onProgress = { pct ->
                        if (!handle.cancelled) {
                            currentProgress = pct
                            _importingVideoState.value = VideoImportState(
                                noteId = targetNoteId,
                                progress = pct
                            )
                            if (fgServiceStarted) {
                                VideoImportForegroundService.updateProgress(app, pct)
                            }
                        }
                    }
                )

                val imported = result.getOrElse { err ->
                    if (err is CancellationException || handle.cancelled) {
                        return@launch
                    }
                    _userMessage.value = err.message?.takeIf { it.isNotBlank() } ?: "视频压缩导入失败，请重试"
                    return@launch
                }

                if (handle.cancelled) {
                    NoteVideoStore.deleteVideoAndCoverQuietly(app, imported.file, imported.cover)
                    return@launch
                }

                // 等待正在进行的正文写入后再加锁落库，防止覆盖正文状态
                latestContentWriteJob?.join()

                var attached = false
                var shouldNotifySync = false
                contentWriteMutex.withLock {
                    val latest = noteDao.getNoteById(targetNoteId)
                    if (latest == null || latest.isDeleted) {
                        NoteVideoStore.deleteVideoAndCoverQuietly(app, imported.file, imported.cover)
                        return@withLock
                    }
                    val currentAttachments = NoteImageStore.parseAttachments(latest.attachmentsJson)
                    if (currentAttachments.isNotEmpty()) {
                        NoteVideoStore.deleteVideoAndCoverQuietly(app, imported.file, imported.cover)
                        _userMessage.value = if (currentAttachments.any { it.isVideo }) {
                            "每条笔记最多只能附加一个视频"
                        } else {
                            "已有图片的笔记不能添加视频"
                        }
                        return@withLock
                    }

                    val existingNames = linkedSetOf<String>()
                    for (n in noteDao.getAllNotesForBackup()) {
                        for (att in NoteImageStore.parseAttachments(n.attachmentsJson)) {
                            if (att.isVideo) existingNames.add(att.name)
                        }
                    }
                    val displayName = NoteImageStore.nextDefaultAttachmentName(
                        dateString = latest.dateString,
                        existingNames = existingNames,
                        extension = "mp4",
                        content = latest.content
                    )
                    val videoAttachment = NoteImageAttachment(
                        file = imported.file,
                        name = displayName,
                        type = NoteImageStore.ATTACHMENT_TYPE_VIDEO,
                        cover = imported.cover,
                        durationMs = imported.durationMs,
                        width = imported.width,
                        height = imported.height
                    )
                    val updated = listOf(videoAttachment)
                    val encoded = NoteImageStore.encodeAttachments(updated)
                    val now = System.currentTimeMillis()
                    noteDao.updateNoteAttachments(targetNoteId, encoded, now)
                    _searchResults.value = _searchResults.value.map {
                        if (it.id == targetNoteId) it.copy(attachmentsJson = encoded, updatedAt = now) else it
                    }
                    attached = true
                    _imageImportCompleted.value = ImageImportEvent(
                        eventId = now,
                        noteId = targetNoteId,
                        updatedAttachments = updated
                    )

                    if (_editingNoteId.value != targetNoteId) {
                        normalizeAllAttachmentNamesLocked(now)
                        backupMutex.withLock {
                            backupIfChangedLocked(app)
                        }
                        shouldNotifySync = true
                    }
                }

                if (shouldNotifySync) {
                    notifyLocalDataChangedForSync()
                } else if (attached && _todayBackupPrompt.value == null) {
                    syncVideosToBackupFolderAsync(app)
                }

                if (attached && !successToast.isNullOrBlank()) {
                    _userMessage.value = successToast
                }

                // 仅在压缩视频落盘、封面生成且数据库提交成功后，再触发原视频自动删除（系统分享导入绝不删除来源文件）
                if (attached && allowAutoDeleteOriginal && _autoDeleteOriginalVideos.value) {
                    val mediaStoreUris = listOfNotNull(imported.mediaStoreUri)
                    val fallbackDocUris = if (mediaStoreUris.isEmpty()) {
                        listOfNotNull(imported.fallbackDocumentUri)
                    } else {
                        emptyList()
                    }
                    if (mediaStoreUris.isNotEmpty() || fallbackDocUris.isNotEmpty()) {
                        _pendingOriginalPhotoDelete.value = PendingOriginalPhotoDeleteEvent(
                            eventId = System.currentTimeMillis(),
                            mediaStoreUris = mediaStoreUris,
                            fallbackDocumentUris = fallbackDocUris,
                            totalImportedCount = 1,
                            isVideo = true
                        )
                    } else {
                        _userMessage.value = "视频已导入（云端或只读来源无法自动删除原视频）"
                    }
                }
            } finally {
                if (deleteEmptyNoteOnFailure) {
                    val checkNote = runCatching { noteDao.getNoteById(targetNoteId) }.getOrNull()
                    if (checkNote != null &&
                        !checkNote.isDeleted &&
                        checkNote.content.isBlank() &&
                        NoteImageStore.parseAttachments(checkNote.attachmentsJson).isEmpty()
                    ) {
                        runCatching { noteDao.deletePermanently(targetNoteId) }
                    }
                }
                fgTimerJob?.cancel()
                VideoImportForegroundService.setActiveCancelCallback(null)
                VideoImportForegroundService.stop(app)
                if (activeVideoImportHandle === handle) {
                    activeVideoImportHandle = null
                }
                if (_importingVideoState.value?.noteId == targetNoteId) {
                    _importingVideoState.value = null
                }
            }
        }
    }

    /**
     * 接收系统「分享到飞记」的内容（纯文本、单张/多张图片或单个视频），
     * 自动在「今日」末尾生成一条新笔记并触发备份与同步，绝不删除原文件。
     */
    fun importSharedContent(
        text: String?,
        imageUris: List<Uri>,
        videoUri: Uri?
    ) {
        val cleanedText = text?.trim().orEmpty()
        if (cleanedText.isEmpty() && imageUris.isEmpty() && videoUri == null) return

        val today = LocalDate.now()
        selectDate(today)
        setEditingNoteId(null)

        if (videoUri != null) {
            if (_importingVideoState.value != null) {
                _userMessage.value = "正在压缩另一段视频，请稍候"
                return
            }
            val previousWrite = latestContentWriteJob
            latestContentWriteJob = viewModelScope.launch(Dispatchers.IO) {
                previousWrite?.join()
                val todayStr = LocalDate.now().format(dateFormatter)
                val now = System.currentTimeMillis()
                val newNoteId = contentWriteMutex.withLock {
                    val todayNotes = noteDao.getActiveNotesByDateOnce(todayStr)
                    val newOrder = (todayNotes.maxOfOrNull { it.orderIndex } ?: 0) + 1
                    noteDao.insertNote(
                        NoteEntity(
                            content = cleanedText,
                            dateString = todayStr,
                            bulletType = BulletType.SQUARE,
                            orderIndex = newOrder,
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                }
                _userMessage.value = "正在导入分享的视频…"
                importVideoIntoNote(
                    targetNoteId = newNoteId,
                    uri = videoUri,
                    allowAutoDeleteOriginal = false,
                    deleteEmptyNoteOnFailure = cleanedText.isEmpty(),
                    successToast = "已保存视频到今日飞记"
                )
            }
            return
        }

        val previousWrite = latestContentWriteJob
        latestContentWriteJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val importedResults = ArrayList<NoteImageStore.ImportedImageResult>(imageUris.size)
            var failedCount = 0
            for (uri in imageUris) {
                val result = NoteImageStore.importImageWithSource(app, uri).getOrNull()
                if (result != null) {
                    importedResults.add(result)
                } else {
                    failedCount++
                }
            }

            if (cleanedText.isEmpty() && importedResults.isEmpty()) {
                _userMessage.value = "未能读取分享的内容"
                return@launch
            }

            previousWrite?.join()

            contentWriteMutex.withLock {
                val todayStr = LocalDate.now().format(dateFormatter)
                val now = System.currentTimeMillis()
                val todayNotes = noteDao.getActiveNotesByDateOnce(todayStr)
                val newOrder = (todayNotes.maxOfOrNull { it.orderIndex } ?: 0) + 1

                val encodedAttachments = if (importedResults.isNotEmpty()) {
                    val existingNames = linkedSetOf<String>()
                    for (n in noteDao.getAllNotesForBackup()) {
                        for (att in NoteImageStore.parseAttachments(n.attachmentsJson)) {
                            if (!att.isVideo) existingNames.add(att.name)
                        }
                    }
                    val attachments = importedResults.map { item ->
                        val displayName = NoteImageStore.nextDefaultAttachmentName(
                            dateString = todayStr,
                            existingNames = existingNames,
                            extension = item.filename.substringAfterLast('.', "jpg"),
                            content = cleanedText
                        )
                        existingNames.add(displayName)
                        NoteImageAttachment(file = item.filename, name = displayName)
                    }
                    NoteImageStore.encodeAttachments(attachments)
                } else {
                    ""
                }

                noteDao.insertNote(
                    NoteEntity(
                        content = cleanedText,
                        dateString = todayStr,
                        bulletType = BulletType.SQUARE,
                        orderIndex = newOrder,
                        createdAt = now,
                        updatedAt = now,
                        attachmentsJson = encodedAttachments
                    )
                )
                normalizeAllAttachmentNamesLocked(now)
                backupMutex.withLock {
                    backupIfChangedLocked(app)
                }
            }

            notifyLocalDataChangedForSync()
            if (importedResults.isNotEmpty() && _todayBackupPrompt.value == null) {
                syncImagesToBackupFolderAsync(app)
            }

            _userMessage.value = when {
                importedResults.isNotEmpty() && failedCount > 0 ->
                    "已保存 ${importedResults.size} 张图片到今日飞记（$failedCount 张失败）"
                importedResults.isNotEmpty() && cleanedText.isNotEmpty() ->
                    "已保存图文到今日飞记"
                importedResults.isNotEmpty() ->
                    "已保存 ${importedResults.size} 张图片到今日飞记"
                else ->
                    "已保存到今日飞记"
            }
        }
    }

    /**
     * 在某条笔记后按回车，新增下一条笔记，附加当前选中的日期属性
     */
    fun insertNoteAfter(referenceNote: NoteEntity?, initialContent: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            val currentDateStr = referenceNote?.dateString
                ?: _selectedDate.value.format(dateFormatter)
            val currentList = if (referenceNote != null && referenceNote.dateString != _selectedDate.value.format(dateFormatter)) {
                noteDao.getNotesByDate(currentDateStr).first()
            } else {
                notes.value
            }

            val newOrder = if (referenceNote != null) {
                referenceNote.orderIndex + 1
            } else {
                (currentList.maxOfOrNull { it.orderIndex } ?: 0) + 1
            }

            // 更新后续项的 orderIndex
            val now = System.currentTimeMillis()
            val updatedList = currentList.mapNotNull { item ->
                if (item.orderIndex >= newOrder) {
                    item.copy(orderIndex = item.orderIndex + 1, updatedAt = now)
                } else {
                    null
                }
            }
            if (updatedList.isNotEmpty()) {
                noteDao.updateNotes(updatedList)
            }

            val newNote = NoteEntity(
                content = initialContent,
                dateString = currentDateStr,
                bulletType = BulletType.SQUARE,
                orderIndex = newOrder,
                createdAt = now,
                updatedAt = now
            )
            val newId = noteDao.insertNote(newNote)
            notifyLocalDataChangedForSync()
            kotlinx.coroutines.withContext(Dispatchers.Main) { setEditingNoteId(newId) }
        }
    }

    /**
     * 拖拽重排序
     */
    fun reorderNotes(fromIndex: Int, toIndex: Int) {
        val currentList = notes.value.toMutableList()
        if (fromIndex !in currentList.indices || toIndex !in currentList.indices || fromIndex == toIndex) return

        val movedItem = currentList.removeAt(fromIndex)
        currentList.add(toIndex, movedItem)

        // 重新分配连续 orderIndex（仅对排序发生变化的笔记更新时间戳，便于多设备同步排序）
        val now = System.currentTimeMillis()
        val updatedList = currentList.mapIndexedNotNull { index, note ->
            if (note.orderIndex != index) {
                note.copy(orderIndex = index, updatedAt = now)
            } else {
                null
            }
        }

        if (updatedList.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            contentWriteMutex.withLock {
                noteDao.updateNotes(updatedList)
                val renamed = normalizeAllAttachmentNamesLocked(now)
                if (renamed) {
                    backupMutex.withLock {
                        backupIfChangedLocked(app)
                    }
                }
            }
            notifyLocalDataChangedForSync()
        }
    }

    /**
     * 按笔记 ID 相对目标锚点重排序（用于今天折叠隐藏部分五角星笔记时，确保拖拽不打乱隐藏项顺序）。
     */
    fun reorderNoteRelativeTo(
        movedNoteId: Long,
        anchorNoteId: Long?,
        insertBeforeAnchor: Boolean
    ) {
        val currentList = notes.value.toMutableList()
        val fromIndex = currentList.indexOfFirst { it.id == movedNoteId }
        if (fromIndex < 0) return

        val movedItem = currentList.removeAt(fromIndex)
        val insertIndex = if (anchorNoteId != null) {
            val anchorIdx = currentList.indexOfFirst { it.id == anchorNoteId }
            if (anchorIdx >= 0) {
                if (insertBeforeAnchor) anchorIdx else anchorIdx + 1
            } else {
                fromIndex.coerceIn(0, currentList.size)
            }
        } else {
            if (insertBeforeAnchor) 0 else currentList.size
        }
        currentList.add(insertIndex.coerceIn(0, currentList.size), movedItem)

        val now = System.currentTimeMillis()
        val updatedList = currentList.mapIndexedNotNull { index, note ->
            if (note.orderIndex != index) {
                note.copy(orderIndex = index, updatedAt = now)
            } else {
                null
            }
        }

        if (updatedList.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            contentWriteMutex.withLock {
                noteDao.updateNotes(updatedList)
                val renamed = normalizeAllAttachmentNamesLocked(now)
                if (renamed) {
                    backupMutex.withLock {
                        backupIfChangedLocked(app)
                    }
                }
            }
            notifyLocalDataChangedForSync()
        }
    }

    /**
     * 自动清理进入回收站超过 72 小时的笔记（同步写入墓碑）与超过 72 小时的临时备份照片/视频。
     */
    fun purgeExpiredTrash() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            var purgedIds: List<Long> = emptyList()
            var mediaPurged = 0
            contentWriteMutex.withLock {
                val now = System.currentTimeMillis()
                mediaPurged = MediaTrashStore.purgeExpired(app, now)
                purgedIds = noteDao.deleteTrashOlderThanWithTombstones(
                    cutoff = now - TRASH_RETENTION_MS,
                    now = now
                )
                if (purgedIds.isNotEmpty() || mediaPurged > 0) {
                    purgedIds.forEach { NoteAlarmScheduler.cancelAlarm(app, it) }
                    normalizeAllAttachmentNamesLocked(now)
                    backupMutex.withLock {
                        backupIfChangedLocked(app)
                    }
                }
            }
            if (purgedIds.isNotEmpty()) {
                runOrphanImageCleanup()
                notifyLocalDataChangedForSync()
            }
        }
    }

    /**
     * 删除笔记放入回收站 (软删除)，并顺带自动清理进入回收站超过 72 小时的旧笔记。
     */
    fun moveToTrash(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            contentWriteMutex.withLock {
                val now = System.currentTimeMillis()
                noteDao.softDeleteNote(id, now)
                NoteAlarmScheduler.cancelAlarm(app, id)
                val purgedIds = noteDao.deleteTrashOlderThanWithTombstones(
                    cutoff = now - TRASH_RETENTION_MS,
                    now = now
                )
                purgedIds.forEach { NoteAlarmScheduler.cancelAlarm(app, it) }
                val renamed = normalizeAllAttachmentNamesLocked(now)
                if (renamed) {
                    backupMutex.withLock {
                        backupIfChangedLocked(app)
                    }
                }
            }
            _searchResults.value = _searchResults.value.filterNot { it.id == id }
            if (_editingNoteId.value == id) {
                _editingNoteId.value = null
            }
            _trashUndoEvent.value = TrashUndoEvent(
                eventId = System.nanoTime(),
                noteId = id
            )
            notifyLocalDataChangedForSync()
        }
    }

    /**
     * 从回收站恢复笔记
     */
    fun restoreFromTrash(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            contentWriteMutex.withLock {
                noteDao.restoreNote(id)
                val restored = noteDao.getNoteById(id)
                val alarmMillis = restored?.alarmTimeMillis
                if (restored != null && !restored.isDeleted && alarmMillis != null && alarmMillis > System.currentTimeMillis()) {
                    NoteAlarmScheduler.scheduleAlarm(
                        context = app,
                        noteId = restored.id,
                        triggerAtMillis = alarmMillis,
                        noteContent = restored.content,
                        noteDateString = restored.dateString
                    )
                }
                val renamed = normalizeAllAttachmentNamesLocked()
                if (renamed) {
                    backupMutex.withLock {
                        backupIfChangedLocked(app)
                    }
                }
                refreshActiveSearchResultsLocked()
            }
            notifyLocalDataChangedForSync()
        }
    }

    /**
     * 彻底删除单条笔记（写入同步墓碑，避免多设备同步时重新复活）
     */
    fun permanentlyDelete(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            contentWriteMutex.withLock {
                noteDao.deletePermanentlyWithTombstone(id)
                NoteAlarmScheduler.cancelAlarm(app, id)
                normalizeAllAttachmentNamesLocked()
                backupMutex.withLock {
                    backupIfChangedLocked(app)
                }
            }
            runOrphanImageCleanup()
            notifyLocalDataChangedForSync()
        }
    }

    /**
     * 一键清空回收站（为所有清空项写入同步墓碑，避免多设备同步时复活）。
     */
    fun emptyTrash() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            var deletedIds: List<Long> = emptyList()
            contentWriteMutex.withLock {
                deletedIds = noteDao.emptyTrashWithTombstones(System.currentTimeMillis())
                deletedIds.forEach { NoteAlarmScheduler.cancelAlarm(app, it) }
                if (deletedIds.isNotEmpty()) {
                    normalizeAllAttachmentNamesLocked()
                    backupMutex.withLock {
                        backupIfChangedLocked(app)
                    }
                }
            }
            if (deletedIds.isNotEmpty()) {
                runOrphanImageCleanup()
                _userMessage.value = "回收站笔记已清空"
                notifyLocalDataChangedForSync()
            }
        }
    }

    /**
     * 从 72 小时临时回收区一键还原单张照片或视频：
     * - 原笔记仍存在且未删除时，直接插回原笔记末尾；
     * - 原笔记已进回收站或已不存在时，在原日期（或当前日期）自动新建一条笔记还原，绝不丢失。
     */
    fun restoreTrashedMedia(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            var restoredAny = false
            contentWriteMutex.withLock {
                val restored = MediaTrashStore.restoreItemToActiveStorage(app, itemId)
                if (restored == null) {
                    _userMessage.value = "该文件已过期或不存在，无法还原"
                    return@withLock
                }
                val att = restored.toNoteAttachment()
                val now = System.currentTimeMillis()
                val sourceNote = restored.sourceNoteId?.let { noteDao.getNoteById(it) }

                if (sourceNote != null && !sourceNote.isDeleted) {
                    val existing = NoteImageStore.parseAttachments(sourceNote.attachmentsJson)
                    val updatedList = if (existing.any { it.file == att.file }) existing else existing + att
                    val encoded = NoteImageStore.encodeAttachments(updatedList)
                    noteDao.updateNoteAttachments(sourceNote.id, encoded, now)
                    _userMessage.value = if (restored.isVideo) "视频已还原至原笔记" else "照片已还原至原笔记"
                } else {
                    val targetDate = restored.sourceNoteDate
                        ?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
                        ?: _selectedDate.value.format(dateFormatter)
                    val existingForDate = noteDao.getActiveNotesByDateOnce(targetDate)
                    val nextOrder = (existingForDate.maxOfOrNull { it.orderIndex } ?: -1) + 1
                    val newNote = NoteEntity(
                        content = "",
                        dateString = targetDate,
                        bulletType = BulletType.SQUARE,
                        orderIndex = nextOrder,
                        attachmentsJson = NoteImageStore.encodeAttachments(listOf(att)),
                        createdAt = now,
                        updatedAt = now
                    )
                    noteDao.insertNote(newNote)
                    _userMessage.value = if (sourceNote?.isDeleted == true) {
                        "原笔记已在回收站，已新建笔记还原至 $targetDate"
                    } else {
                        "原笔记已不存在，已新建笔记还原至 $targetDate"
                    }
                }

                normalizeAllAttachmentNamesLocked(now)
                refreshActiveSearchResultsLocked()
                NoteImageStore.notifyImagesUpdated()
                if (restored.isVideo) {
                    NoteVideoStore.notifyVideosUpdated()
                }
                backupMutex.withLock {
                    backupIfChangedLocked(app)
                }
                restoredAny = true
            }
            if (restoredAny) {
                notifyLocalDataChangedForSync()
            }
        }
    }

    /** 立即彻底删除 72 小时临时回收区中的单张照片或视频（同步清理外部备份目录中的对应临时文件）。 */
    fun permanentlyDeleteTrashedMedia(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val deleted = MediaTrashStore.permanentlyDeleteItem(app, itemId) ?: return@launch
            if (BackupManager.hasBackupFolder(app)) {
                val snapshot = contentWriteMutex.withLock { noteDao.getAllNotesForBackup() }
                backupMutex.withLock {
                    if (deleted.isVideo) {
                        runCatching { BackupManager.syncVideosToBackupFolder(app, snapshot) }
                    } else {
                        runCatching { BackupManager.syncImagesToBackupFolder(app, snapshot) }
                    }
                }
            }
            _userMessage.value = if (deleted.isVideo) "已彻底删除该视频" else "已彻底删除该照片"
        }
    }

    /** 一键彻底清空 72 小时临时回收区中的全部照片与视频（同时清理外部备份目录的临时备份文件夹）。 */
    fun emptyTrashedMedia() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val removedCount = MediaTrashStore.emptyAll(app)
            if (BackupManager.hasBackupFolder(app)) {
                val snapshot = contentWriteMutex.withLock { noteDao.getAllNotesForBackup() }
                backupMutex.withLock {
                    runCatching { BackupManager.syncImagesToBackupFolder(app, snapshot) }
                    runCatching { BackupManager.syncVideosToBackupFolder(app, snapshot) }
                }
            }
            if (removedCount > 0) {
                _userMessage.value = "临时回收的照片与视频已清空"
            }
        }
    }

    override fun onCleared() {
        pdfExportJob?.cancel()
        activeVideoImportHandle?.cancel()
        videoImportJob?.cancel()
        webDavForegroundSyncLoop?.cancel()
        debouncedWebDavSyncJob?.cancel()
        starRolloverJob?.cancel()
        initialForegroundWebDavSyncSignal?.complete(Unit)
        WifiAutoSyncManager.stop()
        super.onCleared()
    }

}
