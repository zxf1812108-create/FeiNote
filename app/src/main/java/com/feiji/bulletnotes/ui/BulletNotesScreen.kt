package com.feiji.bulletnotes.ui

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.net.Uri
import com.feiji.bulletnotes.alarm.NoteAlarmScheduler
import com.feiji.bulletnotes.data.BulletType
import com.feiji.bulletnotes.data.CheckInComparisonStats
import com.feiji.bulletnotes.data.CheckInCursorState
import com.feiji.bulletnotes.data.CheckInEngine
import com.feiji.bulletnotes.data.CheckInIndex
import com.feiji.bulletnotes.data.CheckInItemSummary
import com.feiji.bulletnotes.data.CheckInPeriodStats
import com.feiji.bulletnotes.data.KeywordHintEngine
import com.feiji.bulletnotes.data.KeywordHintIndex
import com.feiji.bulletnotes.data.NoteEntity
import com.feiji.bulletnotes.data.NoteImageAttachment
import com.feiji.bulletnotes.data.NoteImageStore
import com.feiji.bulletnotes.data.WebDavBackupManager
import com.feiji.bulletnotes.ui.theme.AppFontScale
import com.feiji.bulletnotes.ui.theme.AppThemeMode
import com.feiji.bulletnotes.ui.theme.DarkOnlineGreen
import com.feiji.bulletnotes.ui.theme.LightOnlineGreen
import com.feiji.bulletnotes.ui.theme.LocalIsDarkTheme
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme
import com.feiji.bulletnotes.ui.theme.actionMutedColor
import com.feiji.bulletnotes.ui.theme.hintMutedColor
import com.feiji.bulletnotes.ui.theme.inlineMediaTagColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BulletNotesScreen(
    viewModel: NoteViewModel,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onSelectFontScale: (AppFontScale) -> Unit,
    onLookupWord: (String) -> Unit = {},
    weatherOpenEventId: Int = 0
) {
    val isEInkTheme = LocalIsEInkTheme.current
    val topIconAlpha = if (isEInkTheme) 0.88f else 0.35f
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    // 新建笔记期间的常驻焦点接力点，防止旧输入框失焦时键盘关闭。
    val enterFocusBridge = remember { FocusRequester() }
    val searchFocusRequester = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val today by viewModel.today.collectAsState()
    val selectedDate by viewModel.selectedDate.collectAsState()
    val isToday by viewModel.isToday.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val searchResults by viewModel.searchResults.collectAsState()
    val noteDates by viewModel.noteDates.collectAsState()
    var isSearchMode by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    var searchFieldValue by remember { mutableStateOf(TextFieldValue("")) }
    val searchSmartSelection = remember { SmartSelectionController() }
    // 搜索筛选图标：依次在方框、圆点、五角星、照片视频之间循环切换；默认方框 + 日期由旧到新。
    var searchFilter by remember { mutableStateOf(SearchNoteFilter.SQUARE) }
    var searchSortAscending by remember { mutableStateOf(true) }
    // 今天日期浏览模式下默认只显示最前面的 1 条五角星笔记，其余折叠并提供极淡展开入口。
    val maxCollapsedTodayStars = 1
    var showAllTodayStars by remember { mutableStateOf(false) }
    var sessionExemptStarIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val trashNotes by viewModel.trashNotes.collectAsState()
    val trashedMedia by viewModel.trashedMedia.collectAsState()
    val keywordHintIndex by viewModel.keywordHintIndex.collectAsState()
    val checkInIndex by viewModel.checkInIndex.collectAsState()
    val editingNoteId by viewModel.editingNoteId.collectAsState()
    val memoryCurveConfig by viewModel.memoryCurveConfig.collectAsState()
    val userMessage by viewModel.userMessage.collectAsState()

    var showSettingsDialog by remember { mutableStateOf(false) }
    var backupToRestore by remember {
        mutableStateOf<com.feiji.bulletnotes.data.BackupManager.BackupFile?>(null)
    }
    val backupFiles by viewModel.backupFiles.collectAsState()
    val backupFolderName by viewModel.backupFolderDisplayName.collectAsState()
    val webDavConfig by viewModel.webDavConfig.collectAsState()
    val showWebDavAlert by viewModel.showWebDavAlert.collectAsState()
    val lanServerState by viewModel.lanServerState.collectAsState()
    val lanDiskState by viewModel.lanDiskState.collectAsState()
    val pendingEncryptedRestore by viewModel.pendingEncryptedRestore.collectAsState()
    val changeBackupFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                viewModel.onBackupFolderSelected(
                    uri = uri,
                    flags = result.data?.flags ?: 0,
                    isManualSwitch = true
                )
            }
        }
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // 无论是否授予通知权限，都启动局域网直连服务（授予时通知栏会显示停止按钮）
        viewModel.startLanServer()
    }
    val diskNotificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        viewModel.startLanDisk()
    }
    val alarmNotificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshAlarmPermissionsAndReschedule()
    }
    val alarmPermissionPrompt by viewModel.alarmPermissionPrompt.collectAsState()
    var requestedAlarmNotifRuntimeOnce by remember { mutableStateOf(false) }
    val starReviewUndoEvent by viewModel.starReviewUndoEvent.collectAsState()
    val trashUndoEvent by viewModel.trashUndoEvent.collectAsState()
    val importingImageNoteId by viewModel.importingImageNoteId.collectAsState()
    val importingVideoState by viewModel.importingVideoState.collectAsState()
    val imageImportCompleted by viewModel.imageImportCompleted.collectAsState()
    val autoDeleteOriginalPhotos by viewModel.autoDeleteOriginalPhotos.collectAsState()
    val autoDeleteOriginalVideos by viewModel.autoDeleteOriginalVideos.collectAsState()
    val pdfExportState by viewModel.pdfExportState.collectAsState()
    val isBrowseMode by viewModel.isBrowseMode.collectAsState()
    val tapBottomToSwitchDate by viewModel.tapBottomToSwitchDate.collectAsState()
    val pendingOriginalPhotoDelete by viewModel.pendingOriginalPhotoDelete.collectAsState()
    var noteToChangeDate by remember { mutableStateOf<NoteEntity?>(null) }
    var noteToReview by remember { mutableStateOf<NoteEntity?>(null) }
    var noteForAlarm by remember { mutableStateOf<NoteEntity?>(null) }
    var previewImageFilename by remember { mutableStateOf<String?>(null) }
    var previewGallery by remember { mutableStateOf<Pair<List<NoteImageAttachment>, Int>?>(null) }
    var previewVideoAttachment by remember { mutableStateOf<NoteImageAttachment?>(null) }
    var hasPromptedMediaPermissions by remember { mutableStateOf(false) }
    var pendingImagePickAfterPermNoteId by remember { mutableStateOf<Long?>(null) }
    var hasPromptedVideoMediaPermissions by remember { mutableStateOf(false) }
    var pendingVideoPickAfterPermNoteId by remember { mutableStateOf<Long?>(null) }
    var activeDeleteEvent by remember {
        mutableStateOf<NoteViewModel.PendingOriginalPhotoDeleteEvent?>(null)
    }
    var pendingApi29Queue by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var pendingApi29CurrentUri by remember { mutableStateOf<Uri?>(null) }
    var pendingApi29DeletedCount by remember { mutableStateOf(0) }
    var pendingApi29FallbackDocs by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var pendingApi29IsVideo by remember { mutableStateOf(false) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.handlePickedImages(uris)
        } else {
            viewModel.clearPendingImagePick()
        }
    }
    val fallbackDocumentImagePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uris = extractUrisFromPickerIntent(result.data)
            if (uris.isNotEmpty()) {
                viewModel.handlePickedImages(uris)
            } else {
                viewModel.clearPendingImagePick()
                viewModel.showMessage("未获取到所选图片，请重试")
            }
        } else {
            viewModel.clearPendingImagePick()
        }
    }
    fun openSystemImagePickerForNote(noteId: Long) {
        viewModel.prepareImagePickForNote(noteId)
        val usePhotoPicker = runCatching {
            ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(context)
        }.getOrDefault(false)
        if (usePhotoPicker) {
            val launched = runCatching {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            }.isSuccess
            if (launched) return
        }
        val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            fallbackDocumentImagePickerLauncher.launch(openDocIntent)
        }.onFailure {
            val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                fallbackDocumentImagePickerLauncher.launch(getContentIntent)
            }.onFailure {
                viewModel.clearPendingImagePick()
                viewModel.showMessage("无法打开系统图片选择器")
            }
        }
    }
    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val targetId = pendingImagePickAfterPermNoteId
        pendingImagePickAfterPermNoteId = null
        if (targetId != null) {
            openSystemImagePickerForNote(targetId)
        }
    }
    fun launchImagePickerForNote(noteId: Long) {
        // 首次选图时按需申请读取相册与位置元数据权限（用于保留完整 GPS EXIF 与自动定位删除原图），
        // 每次会话最多引导一次，无论是否授权均直接打开图片选择器，绝不阻断选图。
        if (!hasPromptedMediaPermissions) {
            val desiredPermissions = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.ACCESS_MEDIA_LOCATION
                )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> listOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.ACCESS_MEDIA_LOCATION
                )
                else -> listOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            }
            val missing = desiredPermissions.filter { perm ->
                ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isNotEmpty()) {
                hasPromptedMediaPermissions = true
                pendingImagePickAfterPermNoteId = noteId
                mediaPermissionLauncher.launch(missing.toTypedArray())
                return
            }
        }
        openSystemImagePickerForNote(noteId)
    }

    lateinit var deleteOriginalPhotoLauncher: androidx.activity.compose.ManagedActivityResultLauncher<IntentSenderRequest, androidx.activity.result.ActivityResult>

    fun deletedOriginalsMessage(count: Int, isVideo: Boolean): String {
        return if (isVideo) "已删除原视频" else "已删除 $count 张原图"
    }

    fun processApi29DeleteQueue(
        queue: List<Uri>,
        deletedSoFar: Int,
        fallbackDocs: List<Uri>,
        isVideo: Boolean
    ) {
        coroutineScope.launch {
            var deleted = deletedSoFar
            var idx = 0
            while (idx < queue.size) {
                val targetUri = queue[idx]
                var recoverable: RecoverableSecurityException? = null
                val ok = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.delete(targetUri, null, null) > 0
                    } catch (se: SecurityException) {
                        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && se is RecoverableSecurityException) {
                            recoverable = se
                        }
                        false
                    } catch (_: Exception) {
                        false
                    }
                }
                if (recoverable != null) {
                    pendingApi29CurrentUri = targetUri
                    pendingApi29Queue = queue.drop(idx + 1)
                    pendingApi29DeletedCount = deleted
                    pendingApi29FallbackDocs = fallbackDocs
                    pendingApi29IsVideo = isVideo
                    runCatching {
                        deleteOriginalPhotoLauncher.launch(
                            IntentSenderRequest.Builder(recoverable!!.userAction.actionIntent.intentSender).build()
                        )
                    }.onFailure {
                        pendingApi29CurrentUri = null
                        pendingApi29Queue = emptyList()
                        pendingApi29FallbackDocs = emptyList()
                    }
                    return@launch
                }
                if (ok) deleted++
                idx++
            }
            if (fallbackDocs.isNotEmpty()) {
                deleted += NoteImageStore.deleteFallbackDocuments(context, fallbackDocs)
            }
            pendingApi29CurrentUri = null
            pendingApi29Queue = emptyList()
            pendingApi29FallbackDocs = emptyList()
            pendingApi29DeletedCount = 0
            if (deleted > 0) {
                viewModel.showMessage(deletedOriginalsMessage(deleted, isVideo))
            }
        }
    }

    deleteOriginalPhotoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val event = activeDeleteEvent
            activeDeleteEvent = null
            if (event != null) {
                if (result.resultCode == Activity.RESULT_OK) {
                    coroutineScope.launch {
                        val fallbackDeleted = if (event.fallbackDocumentUris.isNotEmpty()) {
                            NoteImageStore.deleteFallbackDocuments(context, event.fallbackDocumentUris)
                        } else {
                            0
                        }
                        val totalDeleted = event.mediaStoreUris.size + fallbackDeleted
                        if (totalDeleted > 0) {
                            viewModel.showMessage(deletedOriginalsMessage(totalDeleted, event.isVideo))
                        }
                    }
                } else {
                    viewModel.showMessage(if (event.isVideo) "已保留相册原视频" else "已保留相册原图")
                }
            }
        } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            val retryUri = pendingApi29CurrentUri
            val remaining = pendingApi29Queue
            val fallbackDocs = pendingApi29FallbackDocs
            val deletedSoFar = pendingApi29DeletedCount
            val isVideo = pendingApi29IsVideo
            pendingApi29CurrentUri = null
            if (retryUri != null) {
                coroutineScope.launch {
                    val retriedDeleted = if (result.resultCode == Activity.RESULT_OK) {
                        withContext(Dispatchers.IO) {
                            runCatching { context.contentResolver.delete(retryUri, null, null) > 0 }
                                .getOrDefault(false)
                        }
                    } else {
                        false
                    }
                    processApi29DeleteQueue(
                        queue = remaining,
                        deletedSoFar = deletedSoFar + if (retriedDeleted) 1 else 0,
                        fallbackDocs = fallbackDocs,
                        isVideo = isVideo
                    )
                }
            }
        }
    }

    LaunchedEffect(pendingOriginalPhotoDelete) {
        val event = pendingOriginalPhotoDelete ?: return@LaunchedEffect
        viewModel.clearPendingOriginalPhotoDelete(event.eventId)
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                if (event.mediaStoreUris.isNotEmpty()) {
                    activeDeleteEvent = event
                    val launched = runCatching {
                        val pi = MediaStore.createDeleteRequest(
                            context.contentResolver,
                            event.mediaStoreUris
                        )
                        deleteOriginalPhotoLauncher.launch(
                            IntentSenderRequest.Builder(pi.intentSender).build()
                        )
                    }.isSuccess
                    if (!launched) {
                        activeDeleteEvent = null
                        val fallbackDeleted = if (event.fallbackDocumentUris.isNotEmpty()) {
                            NoteImageStore.deleteFallbackDocuments(context, event.fallbackDocumentUris)
                        } else {
                            0
                        }
                        if (fallbackDeleted > 0) {
                            viewModel.showMessage(deletedOriginalsMessage(fallbackDeleted, event.isVideo))
                        } else {
                            viewModel.showMessage(
                                if (event.isVideo) "无法调起系统删除原视频弹窗" else "无法调起系统删除原图弹窗"
                            )
                        }
                    }
                } else if (event.fallbackDocumentUris.isNotEmpty()) {
                    val deleted = NoteImageStore.deleteFallbackDocuments(context, event.fallbackDocumentUris)
                    if (deleted > 0) {
                        viewModel.showMessage(deletedOriginalsMessage(deleted, event.isVideo))
                    }
                }
            }

            Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                processApi29DeleteQueue(
                    queue = event.mediaStoreUris,
                    deletedSoFar = 0,
                    fallbackDocs = event.fallbackDocumentUris,
                    isVideo = event.isVideo
                )
            }

            else -> {
                val deleted = NoteImageStore.deleteFallbackDocuments(
                    context,
                    event.mediaStoreUris + event.fallbackDocumentUris
                )
                if (deleted > 0) {
                    viewModel.showMessage(deletedOriginalsMessage(deleted, event.isVideo))
                }
            }
        }
    }
    val videoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.handlePickedVideo(uri)
        } else {
            viewModel.clearPendingVideoPick()
        }
    }
    val fallbackDocumentVideoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val picked = extractUrisFromPickerIntent(result.data).firstOrNull()
            if (picked != null) {
                viewModel.handlePickedVideo(picked)
            } else {
                viewModel.clearPendingVideoPick()
                viewModel.showMessage("未获取到所选视频，请重试")
            }
        } else {
            viewModel.clearPendingVideoPick()
        }
    }
    fun openSystemVideoPickerForNote(noteId: Long) {
        viewModel.prepareVideoPickForNote(noteId)
        val usePhotoPicker = runCatching {
            ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(context)
        }.getOrDefault(false)
        if (usePhotoPicker) {
            val launched = runCatching {
                videoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                )
            }.isSuccess
            if (launched) return
        }
        val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            fallbackDocumentVideoPickerLauncher.launch(openDocIntent)
        }.onFailure {
            val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "video/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                fallbackDocumentVideoPickerLauncher.launch(getContentIntent)
            }.onFailure {
                viewModel.clearPendingVideoPick()
                viewModel.showMessage("无法打开系统视频选择器")
            }
        }
    }
    val videoMediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val targetId = pendingVideoPickAfterPermNoteId
        pendingVideoPickAfterPermNoteId = null
        if (targetId != null) {
            openSystemVideoPickerForNote(targetId)
        }
    }
    fun launchVideoPickerForNote(noteId: Long) {
        // 首次选视频时按需申请读取视频与位置元数据权限（用于保留完整 GPS 与自动定位删除原视频），
        // 每次会话最多引导一次，无论是否授权均直接打开视频选择器，绝不阻断选片。
        if (!hasPromptedVideoMediaPermissions) {
            val desiredPermissions = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.ACCESS_MEDIA_LOCATION,
                    Manifest.permission.POST_NOTIFICATIONS
                )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> listOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.ACCESS_MEDIA_LOCATION
                )
                else -> listOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            }
            val missing = desiredPermissions.filter { perm ->
                ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isNotEmpty()) {
                hasPromptedVideoMediaPermissions = true
                pendingVideoPickAfterPermNoteId = noteId
                videoMediaPermissionLauncher.launch(missing.toTypedArray())
                return
            }
        }
        openSystemVideoPickerForNote(noteId)
    }
    var showDatePicker by remember { mutableStateOf(false) }
    // 多行笔记单击在单行收起与展开浏览态间切换，长按原地松手进入编辑模式。
    var expandedNoteId by remember { mutableStateOf<Long?>(null) }
    // 防止连续快速点击新增提示条时重复插入多条空白笔记。
    var isCreatingFromHint by remember { mutableStateOf(false) }

    val todayStarProjection = remember(
        isSearchMode,
        isToday,
        searchResults,
        notes,
        showAllTodayStars,
        sessionExemptStarIds,
        editingNoteId,
        expandedNoteId
    ) {
        if (isSearchMode) {
            TodayStarProjection(
                visibleNotes = searchResults,
                hiddenStarCount = 0,
                totalStarCount = 0,
                foldAnchorNoteId = null
            )
        } else if (!isToday) {
            TodayStarProjection(
                visibleNotes = notes,
                hiddenStarCount = 0,
                totalStarCount = 0,
                foldAnchorNoteId = null
            )
        } else {
            val totalStars = notes.count { it.bulletType == BulletType.STAR }
            if (showAllTodayStars) {
                TodayStarProjection(
                    visibleNotes = notes,
                    hiddenStarCount = 0,
                    totalStarCount = totalStars,
                    foldAnchorNoteId = notes.lastOrNull { it.bulletType == BulletType.STAR }?.id
                )
            } else {
                var shownQuotaStars = 0
                var hiddenStars = 0
                var lastQuotaStarId: Long? = null
                val filtered = ArrayList<NoteEntity>(notes.size)
                for (item in notes) {
                    if (item.bulletType != BulletType.STAR) {
                        filtered.add(item)
                    } else if (item.id in sessionExemptStarIds) {
                        filtered.add(item)
                    } else if (shownQuotaStars < maxCollapsedTodayStars) {
                        shownQuotaStars++
                        lastQuotaStarId = item.id
                        filtered.add(item)
                    } else if (item.id == editingNoteId || item.id == expandedNoteId) {
                        filtered.add(item)
                    } else {
                        hiddenStars++
                    }
                }
                TodayStarProjection(
                    visibleNotes = filtered,
                    hiddenStarCount = hiddenStars,
                    totalStarCount = totalStars,
                    foldAnchorNoteId = lastQuotaStarId ?: filtered.lastOrNull { it.bulletType == BulletType.STAR }?.id
                )
            }
        }
    }
    val visibleNotes = todayStarProjection.visibleNotes
    val hiddenTodayStarCount = todayStarProjection.hiddenStarCount
    val showTodayStarFoldToggle = !isSearchMode && isToday && (
        (!showAllTodayStars && hiddenTodayStarCount > 0) ||
            (showAllTodayStars && todayStarProjection.totalStarCount > maxCollapsedTodayStars)
        )

    LaunchedEffect(selectedDate, isSearchMode) {
        expandedNoteId = null
        isCreatingFromHint = false
        showAllTodayStars = false
        sessionExemptStarIds = emptySet()
        if (isSearchMode) {
            noteForAlarm = null
        }
    }

    LaunchedEffect(todayStarProjection.totalStarCount, isToday, isSearchMode) {
        if (showAllTodayStars && (!isToday || isSearchMode || todayStarProjection.totalStarCount <= maxCollapsedTodayStars)) {
            showAllTodayStars = false
        }
    }

    LaunchedEffect(editingNoteId, notes.size) {
        isCreatingFromHint = false
    }

    // 点击当前编辑项之外的区域时，统一退出编辑并收起展开浏览态，同时触发已有的空笔记清理逻辑。
    fun closeEditor() {
        if (editingNoteId != null) {
            viewModel.setEditingNoteId(null)
            focusManager.clearFocus()
        }
        expandedNoteId = null
    }

    val densityForNewNoteScroll = LocalDensity.current
    val hapticFeedback = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    var listViewportBounds by remember { mutableStateOf<Rect?>(null) }

    LaunchedEffect(selectedDate) {
        listState.scrollToItem(0)
    }

    val dateNavFooterHeight by remember(listState, densityForNewNoteScroll) {
        derivedStateOf {
            val minTotalPx = with(densityForNewNoteScroll) { (22.dp + 112.dp).toPx() }
            val spacingPx = with(densityForNewNoteScroll) { 4.dp.toPx() }
            val layoutInfo = listState.layoutInfo
            val viewportHeight = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
            val hintItem = layoutInfo.visibleItemsInfo.firstOrNull { it.key == "add_note_hint_bar" }
            val computedPx = if (
                viewportHeight > 0 &&
                listState.firstVisibleItemIndex == 0 &&
                hintItem != null
            ) {
                val hintContentBottomPx =
                    listState.firstVisibleItemScrollOffset + hintItem.offset + hintItem.size
                val rawRemainingPx = viewportHeight - hintContentBottomPx - spacingPx
                if (rawRemainingPx > minTotalPx) {
                    (rawRemainingPx - 1f).coerceAtLeast(minTotalPx)
                } else {
                    minTotalPx
                }
            } else {
                minTotalPx
            }
            with(densityForNewNoteScroll) { computedPx.toDp() }
        }
    }

    // 拖动期间只更新内存中的显示顺序；松手后再保存到数据库。
    val displayNotes = remember { mutableStateListOf<NoteEntity>() }
    var draggingNoteId by remember { mutableStateOf<Long?>(null) }
    var draggingOffset by remember { mutableStateOf(0f) }
    var dragAnchorTop by remember { mutableStateOf(0f) }
    var dragStartIndex by remember { mutableStateOf(-1) }

    // 松手后等待数据库排序结果同步，避免旧 notes 顺序短暂覆盖拖动后的显示顺序。
    var pendingReorderPreDragIds by remember { mutableStateOf<List<Long>?>(null) }

    // 仅回车新增笔记时触发精准滚动，不影响点击其他笔记。
    var pendingNewNoteScrollFromId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(visibleNotes, draggingNoteId, pendingReorderPreDragIds, isSearchMode) {
        if (draggingNoteId == null) {
            val preDragOrder = pendingReorderPreDragIds

            // reorderNoteRelativeTo 是异步写入数据库的；在 Flow 发出新顺序前，
            // 不要用拖动前的旧列表覆盖已经完成的本地拖动顺序。
            if (preDragOrder != null && visibleNotes.map { it.id } == preDragOrder) {
                return@LaunchedEffect
            }

            if (displayNotes.map { it.id } != visibleNotes.map { it.id }) {
                displayNotes.clear()
                displayNotes.addAll(visibleNotes)
            } else {
                visibleNotes.forEachIndexed { index, item ->
                    if (displayNotes[index] != item) {
                        displayNotes[index] = item
                    }
                }
            }

            if (preDragOrder != null) {
                pendingReorderPreDragIds = null
            }
        }
    }

    // 新笔记进入列表后，确保整行位于键盘上方。
    // 不等待键盘重新弹出（键盘已由常驻输入框保持开启）。
    LaunchedEffect(editingNoteId, displayNotes.size, pendingNewNoteScrollFromId) {
        val previousId = pendingNewNoteScrollFromId ?: return@LaunchedEffect
        val targetId = editingNoteId ?: return@LaunchedEffect

        if (targetId == previousId) return@LaunchedEffect

        val targetIndex = displayNotes.indexOfFirst { it.id == targetId }
        if (targetIndex < 0) return@LaunchedEffect

        // 等待新条目布局完成，再按实际遮挡量移动，避免跳到列表顶部。
        repeat(5) {
            androidx.compose.runtime.withFrameNanos { }

            val layout = listState.layoutInfo
            val target = layout.visibleItemsInfo.firstOrNull { it.key == targetId }
            val clearance = with(densityForNewNoteScroll) { 12.dp.toPx() }

            if (target != null) {
                val overlap =
                    target.offset + target.size + clearance - layout.viewportEndOffset

                if (overlap > 0f) {
                    listState.animateScrollBy(overlap)
                }

                pendingNewNoteScrollFromId = null
                return@LaunchedEffect
            }

            // 新行恰好落在屏幕外时，先只向下滚动约一行，再重新测量。
            val estimatedRow =
                layout.visibleItemsInfo.lastOrNull()?.size?.toFloat() ?: 56f

            listState.animateScrollBy(estimatedRow + clearance)
        }

        pendingNewNoteScrollFromId = null
    }

    // 切换搜索笔记类型或日期排序时立即刷新并回到列表顶部。
    LaunchedEffect(isSearchMode, searchFilter, searchSortAscending) {
        if (isSearchMode) {
            viewModel.searchNotes(searchText, searchFilter, searchSortAscending)
            listState.scrollToItem(0)
        }
    }

    // 搜索词变化后稍作等待再检索，避免每输入一个字符都立即读取全库；清空时立即列出当前类型全部笔记。
    LaunchedEffect(isSearchMode, searchText) {
        if (isSearchMode) {
            if (searchText.isNotEmpty()) {
                delay(160)
            }
            viewModel.searchNotes(searchText, searchFilter, searchSortAscending)
        }
    }

    // 显示提示 Toast
    LaunchedEffect(userMessage) {
        userMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearUserMessage()
        }
    }

    // 五角星知识卡片复习排期后的极简可撤销轻提示
    LaunchedEffect(starReviewUndoEvent?.eventId) {
        val event = starReviewUndoEvent ?: return@LaunchedEffect
        val parsedTarget = runCatching { LocalDate.parse(event.targetDateString) }.getOrNull()
        val displayTarget = parsedTarget?.format(viewModel.displayDateFormatter) ?: event.targetDateString
        snackbarHostState.currentSnackbarData?.dismiss()
        val result = snackbarHostState.showSnackbar(
            message = "已移至 $displayTarget 复习 (+${event.intervalDays}天)",
            actionLabel = "撤销",
            duration = SnackbarDuration.Short
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.undoStarReview(event.previousNote)
        }
        viewModel.clearStarReviewUndoEvent(event.eventId)
    }

    // 删除笔记移入回收站后的极简可撤销轻提示
    LaunchedEffect(trashUndoEvent?.eventId) {
        val event = trashUndoEvent ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val result = snackbarHostState.showSnackbar(
            message = "已移入回收站",
            actionLabel = "撤销",
            duration = SnackbarDuration.Short
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.restoreFromTrash(event.noteId)
        }
        viewModel.clearTrashUndoEvent(event.eventId)
    }

    // 分层拦截系统返回手势：编辑态 -> 退出编辑；展开态 -> 收起展开；搜索态 -> 退出搜索；非今日日期 -> 回到今天；今日空闲态交还系统退出。
    BackHandler(
        enabled = editingNoteId != null || expandedNoteId != null || isSearchMode || !isToday
    ) {
        when {
            editingNoteId != null -> {
                closeEditor()
            }
            expandedNoteId != null -> {
                expandedNoteId = null
            }
            isSearchMode -> {
                closeEditor()
                focusManager.clearFocus()
                keyboardController?.hide()
                isSearchMode = false
                searchText = ""
                searchFieldValue = TextFieldValue("")
                viewModel.clearSearch()
            }
            !isToday -> {
                pendingReorderPreDragIds = null
                viewModel.returnToToday()
            }
        }
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Surface(
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .fillMaxWidth()
                        .border(
                            width = if (isEInkTheme) 1.5.dp else 1.dp,
                            color = if (isEInkTheme) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
                            shape = RoundedCornerShape(12.dp)
                        ),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = if (isEInkTheme) 0.dp else 2.dp,
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = data.visuals.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        data.visuals.actionLabel?.let { actionLabel ->
                            TextButton(onClick = { data.performAction() }) {
                                Text(
                                    text = actionLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .clickable(enabled = editingNoteId != null || expandedNoteId != null) {
                        closeEditor()
                    }
                    .statusBarsPadding()
                    .padding(top = 4.dp, start = 16.dp, end = 16.dp, bottom = 4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isSearchMode) {
                        val indicatorColor = MaterialTheme.colorScheme.onSurface.copy(alpha = topIconAlpha)
                        val filterLabel = when (searchFilter) {
                            SearchNoteFilter.SQUARE -> "方框笔记"
                            SearchNoteFilter.BULLET_DOT -> "圆点笔记"
                            SearchNoteFilter.STAR -> "五角星笔记"
                            SearchNoteFilter.MEDIA -> "照片视频"
                        }
                        Surface(
                            modifier = Modifier
                                .width(44.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    closeEditor()
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    isSearchMode = false
                                    pendingReorderPreDragIds = null
                                    searchText = ""
                                    searchFieldValue = TextFieldValue("")
                                    viewModel.clearSearch()
                                },
                            color = Color.Transparent
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "返回",
                                    maxLines = 1,
                                    softWrap = false,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        // 笔记类型切换按钮：方框 -> 圆点 -> 五角星 -> 照片视频循环切换
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .semantics {
                                    contentDescription = "切换笔记类型，当前：$filterLabel"
                                }
                                .clickable {
                                    closeEditor()
                                    searchFilter = searchFilter.next()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            SearchFilterTypeIcon(
                                filter = searchFilter,
                                color = indicatorColor
                            )
                        }
                        if (searchFieldValue.text != searchText) {
                            searchFieldValue = TextFieldValue(searchText, TextRange(searchText.length))
                        }
                        BasicTextField(
                            value = searchFieldValue,
                            onValueChange = { incoming ->
                                val adjusted = searchSmartSelection.adjustIncomingValue(
                                    previous = searchFieldValue,
                                    incoming = incoming
                                )
                                searchFieldValue = adjusted
                                if (adjusted.text != searchText) {
                                    searchText = adjusted.text
                                }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                                lineHeight = MaterialTheme.typography.bodyLarge.lineHeight
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            onTextLayout = { layout ->
                                searchSmartSelection.layout = layout
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 6.dp)
                                .focusRequester(searchFocusRequester)
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outline,
                                    RoundedCornerShape(8.dp)
                                )
                                .padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                            decorationBox = { innerTextField ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .smartSelectionObserver(
                                                key = "search_bar",
                                                controller = searchSmartSelection,
                                                currentValue = searchFieldValue,
                                                onSelectionChange = { newSelection ->
                                                    searchFieldValue = searchFieldValue.copy(
                                                        selection = newSelection
                                                    )
                                                }
                                            )
                                    ) {
                                        if (searchText.isEmpty()) {
                                            Text(
                                                text = "搜索$filterLabel",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = hintMutedColor(),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        innerTextField()
                                    }
                                    if (searchText.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .clickable {
                                                    searchText = ""
                                                    searchFieldValue = TextFieldValue("")
                                                    viewModel.searchNotes("", searchFilter, searchSortAscending)
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "清空搜索",
                                                tint = actionMutedColor(),
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        // 排序按钮：点击在日期由旧到新 / 由新到旧之间切换
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .semantics {
                                    contentDescription = if (searchSortAscending) {
                                        "日期排序：由旧到新，点击切换为由新到旧"
                                    } else {
                                        "日期排序：由新到旧，点击切换为由旧到新"
                                    }
                                }
                                .clickable {
                                    closeEditor()
                                    searchSortAscending = !searchSortAscending
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            SearchSortOrderIcon(
                                ascending = searchSortAscending,
                                color = indicatorColor
                            )
                        }
                    } else {
                        // 固定宽度（44dp），确保“返回”与搜索图标切换时右侧日期标签位置完全不动。
                        Surface(
                            modifier = Modifier
                                .width(44.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    closeEditor()
                                    pendingReorderPreDragIds = null
                                    if (!isToday) {
                                        viewModel.returnToToday()
                                    } else {
                                        searchFilter = SearchNoteFilter.SQUARE
                                        searchSortAscending = true
                                        searchText = ""
                                        searchFieldValue = TextFieldValue("")
                                        isSearchMode = true
                                        viewModel.searchNotes("", SearchNoteFilter.SQUARE, true)
                                    }
                                },
                            color = Color.Transparent
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (!isToday) {
                                    Text(
                                        text = "返回",
                                        maxLines = 1,
                                        softWrap = false,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                } else {
                                    SearchGlassIcon(
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = topIconAlpha),
                                        strokeWidthDp = 1.65f,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .semantics { contentDescription = "搜索笔记" }
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    closeEditor()
                                    noteToChangeDate = null
                                    showDatePicker = true
                                },
                            color = Color.Transparent
                        ) {
                            Text(
                                text = viewModel.formatToolbarDate(selectedDate, today) +
                                    " " + "一二三四五六日"[selectedDate.dayOfWeek.value - 1],
                                modifier = Modifier.padding(vertical = 2.dp, horizontal = 4.dp),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        val trailingIconsWidth = 40.dp +
                            (if (showWebDavAlert) 28.dp else 0.dp)
                        ToolbarMorningWeatherSlot(
                            openEventId = weatherOpenEventId,
                            trailingIconsWidth = trailingIconsWidth,
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // 仅当开启 WebDAV 且 21:00 后仍未成功完成今日备份时，在设置图标旁显示感叹号提示。
                                if (showWebDavAlert) {
                                    val alertColor = MaterialTheme.colorScheme.onSurface
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                closeEditor()
                                                viewModel.triggerSilentWebDavBackup()
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Canvas(modifier = Modifier.size(18.dp)) {
                                            val cx = size.width / 2f
                                            drawLine(
                                                color = alertColor,
                                                start = Offset(cx, size.height * 0.16f),
                                                end = Offset(cx, size.height * 0.60f),
                                                strokeWidth = size.width * 0.14f,
                                                cap = StrokeCap.Round
                                            )
                                            drawCircle(
                                                color = alertColor,
                                                radius = size.width * 0.08f,
                                                center = Offset(cx, size.height * 0.80f)
                                            )
                                        }
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .semantics { contentDescription = "设置" }
                                        .clickable {
                                            closeEditor()
                                            showSettingsDialog = true
                                            viewModel.loadBackupFiles()
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    SettingsGearIcon(
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = topIconAlpha),
                                        strokeWidthDp = 1.65f,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }

                    // 搜索模式下保留 WebDAV 异常提醒入口
                    if (isSearchMode && showWebDavAlert) {
                        val alertColor = MaterialTheme.colorScheme.onSurface
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable {
                                    closeEditor()
                                    viewModel.triggerSilentWebDavBackup()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Canvas(modifier = Modifier.size(18.dp)) {
                                val cx = size.width / 2f
                                drawLine(
                                    color = alertColor,
                                    start = Offset(cx, size.height * 0.16f),
                                    end = Offset(cx, size.height * 0.60f),
                                    strokeWidth = size.width * 0.14f,
                                    cap = StrokeCap.Round
                                )
                                drawCircle(
                                    color = alertColor,
                                    radius = size.width * 0.08f,
                                    center = Offset(cx, size.height * 0.80f)
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .pointerInput(selectedDate, editingNoteId, isSearchMode) {
                    if (editingNoteId == null && !isSearchMode) {
                        var totalHorizontalDrag = 0f
                        val switchThreshold =
                            with(densityForNewNoteScroll) { 72.dp.toPx() }

                        detectHorizontalDragGestures(
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                totalHorizontalDrag += dragAmount
                            },
                            onDragEnd = {
                                when {
                                    totalHorizontalDrag >= switchThreshold -> {
                                        viewModel.selectDate(selectedDate.minusDays(1))
                                    }

                                    totalHorizontalDrag <= -switchThreshold -> {
                                        viewModel.selectDate(selectedDate.plusDays(1))
                                    }
                                }
                            },
                            onDragCancel = {
                                totalHorizontalDrag = 0f
                            }
                        )
                    }
                }
                .clickable(enabled = editingNoteId != null || expandedNoteId != null) {
                    closeEditor()
                }
        ) {

            // 始终留在组合树中的极小输入框：只在回车新增笔记时暂时接管焦点。
            BasicTextField(
                value = "",
                onValueChange = {},
                modifier = Modifier
                    .size(1.dp)
                    .alpha(0f)
                    .focusRequester(enterFocusBridge),
                keyboardOptions = KeyboardOptions.Default
            )

            if (isSearchMode && displayNotes.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (searchText.isBlank()) "暂无符合条件的笔记" else "未找到匹配的笔记",
                        style = MaterialTheme.typography.bodyMedium,
                        color = hintMutedColor()
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .imePadding()
                        .onGloballyPositioned { coordinates ->
                            listViewportBounds = coordinates.boundsInRoot()
                        },
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    displayNotes.forEachIndexed { index, note ->
                        item(key = note.id) {
                            if (isSearchMode && (index == 0 || displayNotes[index - 1].dateString != note.dateString)) {
                                val resultDate = runCatching { LocalDate.parse(note.dateString) }.getOrNull()
                                if (resultDate != null) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 6.dp, bottom = 2.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                closeEditor()
                                                focusManager.clearFocus()
                                                keyboardController?.hide()
                                                isSearchMode = false
                                                searchText = ""
                                                searchFieldValue = TextFieldValue("")
                                                viewModel.clearSearch()
                                                pendingReorderPreDragIds = null
                                                viewModel.selectDate(resultDate)
                                            }
                                            .padding(horizontal = 4.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = resultDate.format(viewModel.displayDateFormatter) +
                                                " " + "一二三四五六日"[resultDate.dayOfWeek.value - 1],
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            val isEditing = (editingNoteId == note.id)
                            val isExpanded = (expandedNoteId == note.id && !isEditing)

                            BulletNoteRow(
                                modifier = Modifier
                                    .then(
                                        if (draggingNoteId == note.id) {
                                            Modifier
                                        } else {
                                            Modifier.animateItem(
                                                fadeInSpec = null,
                                                fadeOutSpec = null,
                                                placementSpec = androidx.compose.animation.core.spring()
                                            )
                                        }
                                    )
                                    .zIndex(
                                        if (draggingNoteId == note.id) 1f else 0f
                                    )
                                    .graphicsLayer {
                                        if (draggingNoteId == note.id) {
                                            val currentTop = listState.layoutInfo.visibleItemsInfo
                                                .firstOrNull { it.key == note.id }
                                                ?.offset?.toFloat()
                                                ?: dragAnchorTop

                                            translationY =
                                                dragAnchorTop + draggingOffset - currentTop

                                            shadowElevation = if (isEInkTheme) 0f else 12.dp.toPx()
                                        }
                                    },
                                note = note,
                                isEditing = isEditing,
                                isExpanded = isExpanded,
                                listState = listState,
                                listViewportBounds = listViewportBounds,
                                keywordHintIndex = keywordHintIndex,
                                checkInIndex = checkInIndex,
                                onReorderCheckInItems = { orderedNames ->
                                    viewModel.reorderCheckInItems(orderedNames)
                                },
                                onDeleteCheckInItem = { normalizedName, displayName ->
                                    viewModel.deleteCheckInItem(normalizedName, displayName)
                                },
                                displayDateFormatter = viewModel.displayDateFormatter,
                                onBulletClick = {
                                    if (!isBrowseMode) {
                                        if (editingNoteId != note.id) {
                                            if (editingNoteId != null) {
                                                viewModel.setEditingNoteId(null)
                                                focusManager.clearFocus()
                                            }
                                            if (expandedNoteId != note.id) {
                                                expandedNoteId = null
                                            }
                                        }
                                        if (!isSearchMode && isToday && note.bulletType == BulletType.BULLET_DOT) {
                                            sessionExemptStarIds = sessionExemptStarIds + note.id
                                        }
                                        viewModel.cycleBulletType(note)
                                    }
                                },
                                onBulletLongClick = {
                                    closeEditor()
                                    if (note.bulletType == BulletType.STAR) {
                                        noteToReview = note
                                    } else {
                                        noteToChangeDate = note
                                        showDatePicker = true
                                    }
                                },
                                canDrag = !isSearchMode && !isBrowseMode,
                                isBrowseMode = isBrowseMode,
                                onLookupWord = onLookupWord,
                                onToggleExpand = { shouldExpand ->
                                    if (shouldExpand) {
                                        closeEditor()
                                        focusManager.clearFocus()
                                        expandedNoteId = note.id
                                    } else if (expandedNoteId == note.id) {
                                        expandedNoteId = null
                                    }
                                },
                                onSingleLineTap = {
                                    // 单行笔记在浏览态下单击无反应；仅当其他笔记处于编辑态时关闭其键盘。
                                    if (editingNoteId != null && editingNoteId != note.id) {
                                        closeEditor()
                                    }
                                },
                                onEnterEdit = {
                                    expandedNoteId = null
                                    viewModel.setEditingNoteId(note.id)
                                },
                                onCloseEdit = {
                                    closeEditor()
                                },
                                onDragStart = { downLocalY, wasExpanded ->
                                    if (!isSearchMode) {
                                        closeEditor()

                                        val info = listState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.key == note.id }

                                        if (info != null) {
                                            dragAnchorTop = info.offset.toFloat()
                                            val collapsedHalfHeightPx =
                                                with(densityForNewNoteScroll) { 20.dp.toPx() }
                                            draggingOffset = if (wasExpanded) {
                                                (downLocalY - collapsedHalfHeightPx).coerceAtLeast(0f)
                                            } else {
                                                0f
                                            }
                                            dragStartIndex =
                                                visibleNotes.indexOfFirst { it.id == note.id }
                                            draggingNoteId = note.id
                                        }
                                    }
                                },
                                onDragDelta = { delta, _ ->
                                    if (draggingNoteId == note.id) {
                                        draggingOffset += delta

                                        val current =
                                            displayNotes.indexOfFirst { it.id == note.id }

                                        val visible = listState.layoutInfo.visibleItemsInfo
                                        val dragged =
                                            visible.firstOrNull { it.key == note.id }

                                        if (current >= 0 && dragged != null) {
                                            val visualCenter =
                                                dragAnchorTop + draggingOffset + dragged.size / 2f

                                            val direction = when {
                                                delta > 0f -> 1
                                                delta < 0f -> -1
                                                else -> 0
                                            }

                                            val target = current + direction

                                            if (target in displayNotes.indices) {
                                                val neighborId = displayNotes[target].id
                                                val neighbor =
                                                    visible.firstOrNull { it.key == neighborId }

                                                if (neighbor != null) {
                                                    val neighborCenter =
                                                        neighbor.offset + neighbor.size / 2f

                                                    val crossed = if (direction > 0) {
                                                        visualCenter > neighborCenter
                                                    } else {
                                                        visualCenter < neighborCenter
                                                    }

                                                    if (crossed) {
                                                        val moved =
                                                            displayNotes.removeAt(current)
                                                        displayNotes.add(target, moved)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                },
                                onDragFinish = { _ ->
                                    if (draggingNoteId == note.id && !isSearchMode) {
                                        val endIndex =
                                            displayNotes.indexOfFirst { it.id == note.id }

                                        if (
                                            dragStartIndex >= 0 &&
                                            endIndex >= 0 &&
                                            dragStartIndex != endIndex
                                        ) {
                                            pendingReorderPreDragIds =
                                                visibleNotes.map { it.id }

                                            val anchorNoteId: Long?
                                            val insertBeforeAnchor: Boolean
                                            if (endIndex < dragStartIndex) {
                                                anchorNoteId = displayNotes.getOrNull(endIndex + 1)?.id
                                                insertBeforeAnchor = true
                                            } else {
                                                anchorNoteId = displayNotes.getOrNull(endIndex - 1)?.id
                                                insertBeforeAnchor = false
                                            }

                                            viewModel.reorderNoteRelativeTo(
                                                movedNoteId = note.id,
                                                anchorNoteId = anchorNoteId,
                                                insertBeforeAnchor = insertBeforeAnchor
                                            )
                                        }
                                    }

                                    draggingNoteId = null
                                    draggingOffset = 0f
                                    dragAnchorTop = 0f
                                    dragStartIndex = -1
                                },
                                onContentChange = { newText ->
                                    viewModel.updateNoteContent(note.id, newText)
                                },
                                onAttachmentsChange = { updatedAttachments ->
                                    viewModel.updateNoteAttachments(note.id, updatedAttachments)
                                },
                                onContentAndAttachmentsChange = { newText, updatedAttachments ->
                                    viewModel.updateNoteContentAndAttachments(note.id, newText, updatedAttachments)
                                },
                                isImportingImages = (importingImageNoteId == note.id),
                                videoCompressionProgress = importingVideoState?.takeIf { it.noteId == note.id }?.progress,
                                isAnyVideoImporting = (importingVideoState != null),
                                imageImportEvent = imageImportCompleted?.takeIf { it.noteId == note.id },
                                onImageImportEventConsumed = { eventId ->
                                    viewModel.clearImageImportCompleted(eventId)
                                },
                                onTaskToggle = { newText ->
                                    viewModel.updateNoteContent(note.id, newText)
                                    viewModel.finishInlineNoteEdit(note.id)
                                },
                                onEnterPressed = {
                                    pendingNewNoteScrollFromId = note.id
                                    enterFocusBridge.requestFocus()
                                    viewModel.insertNoteAfter(note, "")
                                },
                                onHintBulletClick = { hintNote ->
                                    if (!isBrowseMode) {
                                        viewModel.cycleBulletType(hintNote)
                                    }
                                },
                                onHintBulletLongClick = { hintNote ->
                                    if (hintNote.bulletType == BulletType.STAR) {
                                        noteToReview = hintNote
                                    } else {
                                        noteToChangeDate = hintNote
                                        showDatePicker = true
                                    }
                                },
                                onHintContentChange = { hintNoteId, newText ->
                                    viewModel.updateNoteContent(hintNoteId, newText)
                                },
                                onHintEditFinished = { hintNoteId ->
                                    viewModel.finishInlineNoteEdit(hintNoteId)
                                },
                                allowAlarm = !isSearchMode,
                                onAlarmClick = {
                                    if (!isSearchMode) {
                                        noteForAlarm = note
                                    }
                                },
                                onImageClick = { filename ->
                                    previewImageFilename = filename
                                },
                                onGalleryClick = { attachments, startIndex ->
                                    val target = attachments.getOrNull(startIndex)
                                    if (target != null && target.isVideo) {
                                        previewVideoAttachment = target
                                    } else {
                                        previewGallery = attachments to startIndex
                                    }
                                },
                                onRequestPickImages = {
                                    launchImagePickerForNote(note.id)
                                },
                                onRequestPickVideo = {
                                    launchVideoPickerForNote(note.id)
                                },
                                onCancelVideoImport = {
                                    viewModel.cancelVideoImport()
                                },
                                onMediaHintMessage = { msg ->
                                    viewModel.showMessage(msg)
                                },
                                onDeleteNote = {
                                    closeEditor()
                                    viewModel.moveToTrash(note.id)
                                }
                            )
                        }

                        if (showTodayStarFoldToggle && note.id == todayStarProjection.foldAnchorNoteId) {
                            item(key = "today_star_fold_toggle") {
                                TodayStarFoldToggleRow(
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = null,
                                        fadeOutSpec = null,
                                        placementSpec = androidx.compose.animation.core.spring()
                                    ),
                                    expanded = showAllTodayStars,
                                    hiddenCount = hiddenTodayStarCount,
                                    onClick = {
                                        closeEditor()
                                        showAllTodayStars = !showAllTodayStars
                                    }
                                )
                            }
                        }
                    }

                    // 日期浏览模式且所有笔记均未进入编辑状态时，在最后一条笔记下方（空日期时自动在顶部）显示新增笔记提示条与左右日期切换区。
                    if (!isSearchMode && editingNoteId == null) {
                        item(key = "add_note_hint_bar") {
                            AddNoteHintRow(
                                onClick = {
                                    if (!isCreatingFromHint) {
                                        isCreatingFromHint = true
                                        expandedNoteId = null
                                        viewModel.insertNoteAfter(null, "")
                                    }
                                }
                            )
                        }

                        item(key = "date_nav_footer") {
                            val canNavigateDate =
                                tapBottomToSwitchDate && expandedNoteId == null && draggingNoteId == null
                            DateNavFooter(
                                totalHeight = dateNavFooterHeight,
                                canNavigateDate = canNavigateDate,
                                hasExpandedOrEditing = expandedNoteId != null,
                                onPrevDay = {
                                    if (!isEInkTheme) {
                                        hapticFeedback.performHapticFeedback(
                                            HapticFeedbackType.TextHandleMove
                                        )
                                    }
                                    viewModel.selectDate(selectedDate.minusDays(1))
                                },
                                onNextDay = {
                                    if (!isEInkTheme) {
                                        hapticFeedback.performHapticFeedback(
                                            HapticFeedbackType.TextHandleMove
                                        )
                                    }
                                    viewModel.selectDate(selectedDate.plusDays(1))
                                },
                                onDismissActiveState = {
                                    closeEditor()
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // 日期选择弹窗
    if (showDatePicker) {
        DatePickerHelper(
            initialDate = noteToChangeDate?.dateString
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: selectedDate,
            noteDates = noteDates,
            isChangingNoteDate = (noteToChangeDate != null),
            onDatePicked = { pickedDate ->
                val note = noteToChangeDate

                if (note != null) {
                    viewModel.changeNoteDate(note, pickedDate)
                } else {
                    viewModel.selectDate(pickedDate)
                }

                noteToChangeDate = null
                showDatePicker = false
            },
            onDismiss = {
                noteToChangeDate = null
                showDatePicker = false
            }
        )
    }

    // 五角星知识卡片熟悉度选择弹窗
    noteToReview?.let { targetNote ->
        StarReviewDialog(
            note = targetNote,
            memoryCurveConfig = memoryCurveConfig,
            onSelectFamiliarity = { familiarity ->
                viewModel.reviewStarNote(targetNote, familiarity)
                noteToReview = null
            },
            onDismiss = {
                noteToReview = null
            }
        )
    }

    // 笔记闹钟设置弹窗（仅日期浏览界面下可用）
    if (!isSearchMode) {
        noteForAlarm?.let { targetNote ->
            NoteAlarmDialog(
                note = targetNote,
                onConfirm = { triggerMillis ->
                    viewModel.setNoteAlarm(targetNote.id, triggerMillis)
                    noteForAlarm = null
                },
                onClear = {
                    viewModel.setNoteAlarm(targetNote.id, null)
                    noteForAlarm = null
                },
                onDismiss = {
                    noteForAlarm = null
                }
            )
        }
    }

    alarmPermissionPrompt?.let { prompt ->
        AlarmPermissionPromptDialog(
            prompt = prompt,
            onRequestExactAlarm = {
                runCatching {
                    context.startActivity(NoteAlarmScheduler.buildExactAlarmSettingsIntent(context))
                }.onFailure {
                    runCatching {
                        context.startActivity(NoteAlarmScheduler.buildAppDetailsSettingsIntent(context))
                    }
                }
            },
            onRequestNotification = {
                val needRuntimeRequest = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !requestedAlarmNotifRuntimeOnce &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                if (needRuntimeRequest) {
                    requestedAlarmNotifRuntimeOnce = true
                    alarmNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    runCatching {
                        context.startActivity(NoteAlarmScheduler.buildNotificationSettingsIntent(context))
                    }.onFailure {
                        runCatching {
                            context.startActivity(NoteAlarmScheduler.buildAppDetailsSettingsIntent(context))
                        }
                    }
                }
            },
            onRequestFullScreenIntent = {
                runCatching {
                    context.startActivity(NoteAlarmScheduler.buildFullScreenIntentSettingsIntent(context))
                }.onFailure {
                    runCatching {
                        context.startActivity(NoteAlarmScheduler.buildNotificationSettingsIntent(context))
                    }
                }
            },
            onRequestBatteryUnrestricted = {
                runCatching {
                    context.startActivity(NoteAlarmScheduler.buildAppDetailsSettingsIntent(context))
                }
            },
            onDismiss = {
                viewModel.dismissAlarmPermissionPrompt()
            }
        )
    }

    // 长按回收站弹出统一「设置」弹窗（默认停在电脑直连，含深浅色主题切换、同步设置、备份恢复、记忆曲线）
    if (showSettingsDialog) {
        UnifiedSettingsDialog(
            lanServerState = lanServerState,
            lanDiskState = lanDiskState,
            webDavConfig = webDavConfig,
            backupFiles = backupFiles,
            backupFolderName = backupFolderName,
            memoryCurveConfig = memoryCurveConfig,
            autoDeleteOriginalPhotos = autoDeleteOriginalPhotos,
            onSetAutoDeleteOriginalPhotos = { viewModel.setAutoDeleteOriginalPhotos(it) },
            autoDeleteOriginalVideos = autoDeleteOriginalVideos,
            onSetAutoDeleteOriginalVideos = { viewModel.setAutoDeleteOriginalVideos(it) },
            pdfExportState = pdfExportState,
            onRefreshPhotoNotesExportSummary = { viewModel.refreshPhotoNotesExportSummary() },
            onExportPhotoNotesPdf = { uri, preset, sortAscending ->
                viewModel.exportPhotoNotesPdf(uri, preset, sortAscending)
            },
            onCancelPhotoNotesPdfExport = { viewModel.cancelPhotoNotesPdfExport() },
            isBrowseMode = isBrowseMode,
            onSetBrowseMode = { browse ->
                if (browse) closeEditor()
                viewModel.setBrowseMode(browse)
            },
            tapBottomToSwitchDate = tapBottomToSwitchDate,
            onSetTapBottomToSwitchDate = { viewModel.setTapBottomToSwitchDate(it) },
            onSelectThemeMode = onSelectThemeMode,
            onSelectFontScale = onSelectFontScale,
            onStartLanServer = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.startLanServer()
                }
            },
            onStopLanServer = {
                viewModel.stopLanServer()
            },
            onRefreshLanPin = {
                viewModel.refreshLanPin()
            },
            onStartLanDisk = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    diskNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.startLanDisk()
                }
            },
            onStopLanDisk = {
                viewModel.stopLanDisk()
            },
            onRefreshLanDiskPin = {
                viewModel.refreshLanDiskPin()
            },
            onSaveWebDavSettings = { serverUrl, username, password, encryptionPassword, wifiAutoSyncEnabled ->
                viewModel.saveWebDavSettings(
                    serverUrl = serverUrl,
                    username = username,
                    password = password,
                    encryptionPassword = encryptionPassword,
                    wifiAutoSyncEnabled = wifiAutoSyncEnabled
                )
            },
            onRefreshBackups = {
                viewModel.loadBackupFiles()
            },
            onChangeBackupFolder = {
                runCatching {
                    changeBackupFolderLauncher.launch(
                        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                            addFlags(
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                            )
                        }
                    )
                }.onFailure {
                    viewModel.showMessage("无法打开系统文件夹选择器")
                }
            },
            onSelectBackupToRestore = { file ->
                backupToRestore = file
                showSettingsDialog = false
            },
            onSaveMemoryCurveConfig = { updated ->
                viewModel.updateMemoryCurveConfig(updated)
            },
            trashNotes = trashNotes,
            trashedMedia = trashedMedia,
            onPurgeExpiredTrash = {
                viewModel.purgeExpiredTrash()
            },
            onRestoreNote = { id ->
                viewModel.restoreFromTrash(id)
            },
            onEmptyNoteTrash = {
                viewModel.emptyTrash()
            },
            onRestoreMedia = { itemId ->
                viewModel.restoreTrashedMedia(itemId)
            },
            onDeleteMediaPermanently = { itemId ->
                viewModel.permanentlyDeleteTrashedMedia(itemId)
            },
            onEmptyMediaTrash = {
                viewModel.emptyTrashedMedia()
            },
            onDismiss = {
                showSettingsDialog = false
            }
        )
    }

    backupToRestore?.let { file ->
        AlertDialog(
            onDismissRequest = {
                backupToRestore = null
            },
            title = {
                Text("确认恢复备份")
            },
            text = {
                Text(
                    "将使用「${file.name}」覆盖软件中现有的全部笔记数据。" +
                        "此操作无法撤销，是否继续？"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        backupToRestore = null
                        closeEditor()
                        viewModel.restoreSelectedBackup(file)
                    }
                ) {
                    Text("确认覆盖恢复", color = MaterialTheme.colorScheme.onSurface)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        backupToRestore = null
                    }
                ) {
                    Text("取消")
                }
            }
        )
    }

    // 恢复加密备份时自动弹出的解密密码输入框
    pendingEncryptedRestore?.let { pending ->
        var decryptPasswordInput by remember(pending.file.uri) { mutableStateOf("") }
        var decryptPasswordVisible by remember(pending.file.uri) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = {
                viewModel.cancelEncryptedRestore()
            },
            title = {
                Text("输入备份加密密码")
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "「${pending.file.name}」为加密备份，请输入密码以解密并恢复。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    SmartOutlinedTextField(
                        value = decryptPasswordInput,
                        onValueChange = {
                            decryptPasswordInput = it
                            if (it.isEmpty()) decryptPasswordVisible = false
                        },
                        label = { Text("加密密码") },
                        singleLine = true,
                        isError = pending.wrongPassword,
                        visualTransformation = if (decryptPasswordVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false
                        ),
                        trailingIcon = if (decryptPasswordInput.isNotEmpty()) {
                            {
                                TextButton(
                                    onClick = { decryptPasswordVisible = !decryptPasswordVisible },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        text = if (decryptPasswordVisible) "隐藏" else "显示",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (pending.wrongPassword) {
                        Text(
                            text = "密码错误，请重新输入",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = decryptPasswordInput.isNotEmpty(),
                    onClick = {
                        viewModel.confirmEncryptedRestore(decryptPasswordInput)
                    }
                ) {
                    Text("解密并恢复")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.cancelEncryptedRestore()
                    }
                ) {
                    Text("取消")
                }
            }
        )
    }

    previewGallery?.let { (attachments, startIndex) ->
        FullscreenImageGalleryDialog(
            attachments = attachments,
            initialIndex = startIndex,
            onDismiss = { previewGallery = null }
        )
    }

    previewVideoAttachment?.let { videoAtt ->
        FullscreenVideoPlayerDialog(
            attachment = videoAtt,
            onDismiss = { previewVideoAttachment = null }
        )
    }

    previewImageFilename?.let { filename ->
        FullscreenImagePreviewDialog(
            filename = filename,
            onDismiss = { previewImageFilename = null }
        )
    }
}

private sealed class PreLongPressOutcome {
    data class Tapped(val position: Offset) : PreLongPressOutcome()
    data object Cancelled : PreLongPressOutcome()
}

/**
 * 统一的浏览态笔记手势状态机（方案 A）：
 * - 单击：即时回调 onTap（零双击等待延迟）；若已被子组件（如任务复选框）或滚动手势消费则自动让出；
 * - 按住达到全局统一长按时长（380ms）后轻震动进入长按就绪态（onLongPressReadyChanged(true)）：
 *   - 继续移动手指超过 touchSlop（且 canDrag=true）→ 切换为拖动排序 / 拖到回收站；
 *   - 原地松手（未移动）→ 回调 onLongPressEdit(downLocalOffset)，在长按位置精准落光标进入编辑。
 */
@Composable
private fun Modifier.noteBrowseGestures(
    key: Any,
    canDrag: Boolean,
    onLongPressReadyChanged: (Boolean) -> Unit,
    onTap: (localOffset: Offset) -> Unit,
    onLongPressEdit: (localOffset: Offset) -> Unit,
    onDragStart: (downLocalOffset: Offset) -> Unit = {},
    onDragMove: (currentLocalOffset: Offset, fallbackDeltaY: Float) -> Unit = { _, _ -> },
    onDragEnd: (completedNormally: Boolean) -> Unit = {}
): Modifier {
    val haptic = LocalHapticFeedback.current
    val latestCanDrag by rememberUpdatedState(canDrag)
    val latestOnLongPressReadyChanged by rememberUpdatedState(onLongPressReadyChanged)
    val latestOnTap by rememberUpdatedState(onTap)
    val latestOnLongPressEdit by rememberUpdatedState(onLongPressEdit)
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnDragMove by rememberUpdatedState(onDragMove)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)

    return this.pointerInput(key) {
        val touchSlop = viewConfiguration.touchSlop
        val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            val downId = down.id
            val downPos = down.position

            var longPressTriggered = false
            var dragStarted = false

            try {
                val preLongPressResult = withTimeoutOrNull(longPressTimeoutMs) {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == downId }
                            ?: return@withTimeoutOrNull PreLongPressOutcome.Cancelled

                        if (event.changes.count { it.pressed } > 1) {
                            return@withTimeoutOrNull PreLongPressOutcome.Cancelled
                        }

                        if (!change.pressed) {
                            return@withTimeoutOrNull if (change.isConsumed) {
                                PreLongPressOutcome.Cancelled
                            } else {
                                change.consume()
                                PreLongPressOutcome.Tapped(change.position)
                            }
                        }

                        if (change.isConsumed || (change.position - downPos).getDistance() > touchSlop) {
                            return@withTimeoutOrNull PreLongPressOutcome.Cancelled
                        }
                    }
                }

                when (preLongPressResult) {
                    is PreLongPressOutcome.Tapped -> {
                        latestOnTap(preLongPressResult.position)
                        return@awaitEachGesture
                    }

                    PreLongPressOutcome.Cancelled -> {
                        return@awaitEachGesture
                    }

                    null -> {
                        longPressTriggered = true
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        latestOnLongPressReadyChanged(true)
                    }
                }

                var lastPos = downPos
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == downId }
                    if (change == null) {
                        if (dragStarted) {
                            latestOnDragEnd(false)
                            dragStarted = false
                        }
                        break
                    }

                    if (!change.pressed) {
                        change.consume()
                        if (dragStarted) {
                            latestOnDragEnd(true)
                            dragStarted = false
                        } else {
                            latestOnLongPressReadyChanged(false)
                            longPressTriggered = false
                            latestOnLongPressEdit(downPos)
                        }
                        break
                    }

                    change.consume()
                    val pos = change.position
                    val deltaY = pos.y - lastPos.y

                    if (!dragStarted) {
                        if (latestCanDrag && (pos - downPos).getDistance() > touchSlop) {
                            dragStarted = true
                            latestOnLongPressReadyChanged(false)
                            longPressTriggered = false
                            latestOnDragStart(downPos)
                            latestOnDragMove(pos, pos.y - downPos.y)
                        }
                    } else {
                        latestOnDragMove(pos, deltaY)
                    }
                    lastPos = pos
                }
            } finally {
                if (longPressTriggered) {
                    latestOnLongPressReadyChanged(false)
                }
                if (dragStarted) {
                    latestOnDragEnd(false)
                }
            }
        }
    }
}

/**
 * 单条子弹笔记组件
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BulletNoteRow(
    note: NoteEntity,
    isEditing: Boolean,
    isExpanded: Boolean,
    canDrag: Boolean,
    isBrowseMode: Boolean = false,
    onLookupWord: (String) -> Unit = {},
    listState: LazyListState,
    listViewportBounds: Rect?,
    keywordHintIndex: KeywordHintIndex,
    checkInIndex: CheckInIndex = CheckInIndex.EMPTY,
    onReorderCheckInItems: (List<String>) -> Unit = {},
    onDeleteCheckInItem: (normalizedName: String, displayName: String) -> Unit = { _, _ -> },
    displayDateFormatter: DateTimeFormatter,
    modifier: Modifier = Modifier,
    onBulletClick: () -> Unit,
    onBulletLongClick: () -> Unit,
    onToggleExpand: (Boolean) -> Unit,
    onSingleLineTap: () -> Unit,
    onEnterEdit: () -> Unit,
    onCloseEdit: () -> Unit,
    onContentChange: (String) -> Unit,
    onAttachmentsChange: (List<NoteImageAttachment>) -> Unit,
    onContentAndAttachmentsChange: (String, List<NoteImageAttachment>) -> Unit,
    isImportingImages: Boolean,
    videoCompressionProgress: Int?,
    isAnyVideoImporting: Boolean,
    imageImportEvent: NoteViewModel.ImageImportEvent?,
    onImageImportEventConsumed: (Long) -> Unit,
    onTaskToggle: (String) -> Unit,
    onEnterPressed: () -> Unit,
    onDragStart: (downLocalY: Float, wasExpanded: Boolean) -> Unit,
    onDragDelta: (Float, Offset) -> Unit,
    onDragFinish: (Offset?) -> Unit,
    onHintBulletClick: (NoteEntity) -> Unit,
    onHintBulletLongClick: (NoteEntity) -> Unit,
    onHintContentChange: (Long, String) -> Unit,
    onHintEditFinished: (Long) -> Unit,
    allowAlarm: Boolean = true,
    onAlarmClick: () -> Unit,
    onImageClick: (String) -> Unit,
    onGalleryClick: (List<NoteImageAttachment>, Int) -> Unit,
    onRequestPickImages: () -> Unit,
    onRequestPickVideo: () -> Unit,
    onCancelVideoImport: () -> Unit,
    onMediaHintMessage: (String) -> Unit,
    onDeleteNote: () -> Unit
) {
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    val bringIntoViewRequester = remember { BringIntoViewRequester() }

    val persistedAttachments = remember(note.attachmentsJson) {
        NoteImageStore.parseAttachments(note.attachmentsJson)
    }
    var editAttachments by remember(note.id, isEditing) {
        mutableStateOf(persistedAttachments)
    }

    var textLayout by remember {
        mutableStateOf<TextLayoutResult?>(null)
    }
    // 记录实际排版后的第一行高度，项目符号据此动态垂直居中，避免固定 dp 偏移。
    var firstLineHeightPx by remember(note.id) { mutableStateOf(0f) }
    // 记录单行预览时是否发生视觉截断（超宽折行），与显式换行、含图片附件共同判定为可展开笔记。
    var isFirstLineEllipsized by remember(note.id, note.content) { mutableStateOf(false) }
    val hasMoreParagraphs = remember(note.content) { hasNonBlankContentAfterFirstLine(note.content) }
    val hasLocalImage = remember(note.content) { NoteImageStore.containsLocalImage(note.content) }
    val hasAttachments = persistedAttachments.isNotEmpty()
    val isCollapsedMultiLine = !isExpanded && (hasMoreParagraphs || isFirstLineEllipsized || hasLocalImage || hasAttachments)
    var isLongPressReady by remember(note.id, isEditing) { mutableStateOf(false) }
    var textFieldCoordinates by remember {
        mutableStateOf<LayoutCoordinates?>(null)
    }

    var dragCoordinates by remember {
        mutableStateOf<LayoutCoordinates?>(null)
    }

    var lastDragRoot by remember {
        mutableStateOf<Offset?>(null)
    }

    val density = LocalDensity.current
    val isEInkTheme = LocalIsEInkTheme.current
    val bulletColor = actionMutedColor(eInkStrong = true)
    val imeInsets = WindowInsets.ime
    val firstLineHeightDp = with(density) { firstLineHeightPx.toDp() }
    val bulletVerticalOffset = if (firstLineHeightPx > 0f) {
        (firstLineHeightDp - 28.dp) / 2
    } else {
        0.dp
    }

    // 浏览态 Markdown 坐标命中器与长按落光标偏移量，确保长按原地松手进入编辑时把光标精准插在长按处。
    val markdownHitTester = remember(note.id, isExpanded, note.content, note.attachmentsJson) { MarkdownHitTester() }
    var pendingTapCursorOffset by remember(note.id) { mutableStateOf<Int?>(null) }
    val latestIsExpanded = rememberUpdatedState(isExpanded)
    val latestIsCollapsedMultiLine = rememberUpdatedState(isCollapsedMultiLine)
    val latestNoteContent = rememberUpdatedState(note.content)
    val latestPersistedAttachments = rememberUpdatedState(persistedAttachments)
    val latestHitTester = rememberUpdatedState(markdownHitTester)

    var editValue by remember(note.id, isEditing) {
        val initialCursor = if (isEditing) {
            (pendingTapCursorOffset ?: note.content.length).coerceIn(0, note.content.length)
        } else {
            note.content.length
        }
        mutableStateOf(
            TextFieldValue(
                note.content,
                selection = TextRange(initialCursor)
            )
        )
    }
    LaunchedEffect(isEditing) {
        if (!isEditing) {
            pendingTapCursorOffset = null
        }
    }
    val bodyLineHeight = MaterialTheme.typography.bodyLarge.lineHeight
    val noteFormatPalette = rememberNoteFormatPalette()
    val noteParagraphStyle = MaterialTheme.typography.bodyLarge.copy(
        color = MaterialTheme.colorScheme.onSurface,
        lineHeight = bodyLineHeight
    )
    val noteVisualTransformation = rememberNoteVisualTransformation(
        baseTextStyle = noteParagraphStyle,
        palette = noteFormatPalette
    )

    val editorHistory = remember(note.id, isEditing) {
        NoteEditorHistory(
            EditorHistorySnapshot(
                text = editValue.text,
                selection = editValue.selection,
                attachments = editAttachments
            )
        )
    }

    // 当 ViewModel 完成选图或视频落库后，同步到当前编辑态附件列表并记入撤销历史。
    LaunchedEffect(isEditing, imageImportEvent?.eventId) {
        val event = imageImportEvent ?: return@LaunchedEffect
        if (isEditing && event.noteId == note.id) {
            if (event.updatedAttachments != editAttachments) {
                editAttachments = event.updatedAttachments
                editorHistory.recordAttachmentChange(
                    text = editValue.text,
                    selection = editValue.selection,
                    attachments = event.updatedAttachments
                )
            }
            onImageImportEventConsumed(event.eventId)
            runCatching { focusRequester.requestFocus() }
        }
    }

    // 关键字即时提示卡片状态（仅绑定到当前笔记的本次编辑会话）
    var activeHintKeyword by remember(note.id, isEditing) { mutableStateOf<String?>(null) }
    var hintPageIndex by remember(note.id, isEditing) { mutableStateOf(0) }
    var expandedHintNoteId by remember(note.id, isEditing) { mutableStateOf<Long?>(null) }
    var editingHintNoteId by remember(note.id, isEditing) { mutableStateOf<Long?>(null) }
    var pinnedEditingHintNote by remember(note.id, isEditing) { mutableStateOf<NoteEntity?>(null) }
    val dismissedHintKeywords = remember(note.id, isEditing) { mutableStateListOf<String>() }
    var lastCheckedEditText by remember(note.id, isEditing) { mutableStateOf(note.content) }

    fun finishHintCardEditing(restoreMainFocus: Boolean = false) {
        val editingId = editingHintNoteId
        if (editingId != null) {
            editingHintNoteId = null
            pinnedEditingHintNote = null
            onHintEditFinished(editingId)
        }
        if (restoreMainFocus && isEditing) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    // 退出编辑或组件销毁时，确保卡片内未收尾的原地编辑也落库并触发备份/同步。
    DisposableEffect(note.id, isEditing) {
        onDispose {
            val editingId = editingHintNoteId
            if (editingId != null) {
                editingHintNoteId = null
                pinnedEditingHintNote = null
                onHintEditFinished(editingId)
            }
        }
    }

    // 输入防抖检测：聚焦本次新录入区间，仅识别 #关键字#。
    LaunchedEffect(isEditing, editValue.text, editValue.composition, keywordHintIndex) {
        if (!isEditing) return@LaunchedEffect
        val currentText = editValue.text
        if (currentText.length < lastCheckedEditText.length) {
            lastCheckedEditText = currentText
            return@LaunchedEffect
        }
        if (currentText == lastCheckedEditText) return@LaunchedEffect

        delay(180)
        val match = KeywordHintEngine.findMatchOnEdit(
            previousText = lastCheckedEditText,
            currentText = currentText,
            cursorPosition = editValue.selection.end,
            index = keywordHintIndex,
            excludeNoteId = note.id,
            dismissedKeywords = dismissedHintKeywords.toSet()
        )
        if (match != null) {
            if (activeHintKeyword != match.normalizedKeyword) {
                finishHintCardEditing(restoreMainFocus = false)
                activeHintKeyword = match.normalizedKeyword
                hintPageIndex = 0
                expandedHintNoteId = null
            }
            lastCheckedEditText = currentText
        } else if (editValue.composition == null) {
            // 中文拼音仍在组词时不推进基线，待词组上屏后再与组词前基线比对。
            lastCheckedEditText = currentText
        }
    }

    val liveHintEntry = activeHintKeyword?.let { keywordHintIndex.byNormalizedKeyword[it] }
    val liveHintNotes = remember(liveHintEntry, note.id) {
        liveHintEntry?.notes?.filter { it.id != note.id }.orEmpty()
    }
    LaunchedEffect(liveHintNotes, editingHintNoteId) {
        val editingId = editingHintNoteId
        if (editingId != null) {
            liveHintNotes.firstOrNull { it.id == editingId }?.let { updated ->
                pinnedEditingHintNote = updated
            }
        } else if (activeHintKeyword != null && liveHintNotes.isEmpty()) {
            activeHintKeyword = null
            expandedHintNoteId = null
            hintPageIndex = 0
        }
    }
    val displayedHintNotes = remember(liveHintNotes, editingHintNoteId, pinnedEditingHintNote) {
        val editingId = editingHintNoteId
        val pinned = pinnedEditingHintNote
        if (editingId != null && pinned != null && liveHintNotes.none { it.id == editingId }) {
            listOf(pinned) + liveHintNotes
        } else {
            liveHintNotes
        }
    }

    // 打卡候选列表与统计对比卡片状态（绑定到当前笔记的本次编辑会话）
    var checkInCandidateEnabled by remember(note.id, isEditing) { mutableStateOf(false) }
    var dismissedCandidateMarkerOffset by remember(note.id, isEditing) { mutableStateOf<Int?>(null) }
    var activeCheckInStats by remember(note.id, isEditing) {
        mutableStateOf<CheckInCursorState.AtClosedMarker?>(null)
    }
    var pendingCheckInInsert by remember(note.id, isEditing) {
        mutableStateOf<PendingCheckInInsert?>(null)
    }

    val currentCheckInCandidateState = remember(isEditing, checkInCandidateEnabled, editValue) {
        if (!isEditing || !checkInCandidateEnabled || !editValue.selection.collapsed) {
            null
        } else {
            val state = CheckInEngine.detectCursorState(editValue.text, editValue.selection.end)
            (state as? CheckInCursorState.SelectingCandidate)
                ?.takeIf { it.markerStartOffset != dismissedCandidateMarkerOffset }
        }
    }

    val visibleCheckInCandidates = remember(currentCheckInCandidateState, checkInIndex, editValue) {
        val candidateState = currentCheckInCandidateState ?: return@remember emptyList<CheckInItemSummary>()
        val comp = editValue.composition
        val effectiveQuery = if (comp != null && comp.start >= candidateState.markerStartOffset + 1) {
            editValue.text.substring(
                candidateState.markerStartOffset + 1,
                comp.start.coerceAtMost(editValue.text.length)
            )
        } else {
            candidateState.query
        }
        CheckInEngine.filterCandidates(checkInIndex, effectiveQuery)
    }

    val canManageCheckInItems = currentCheckInCandidateState != null &&
        currentCheckInCandidateState.query.isEmpty() &&
        visibleCheckInCandidates.isNotEmpty()
    var isCheckInManageMode by remember(note.id, isEditing) { mutableStateOf(false) }
    LaunchedEffect(canManageCheckInItems) {
        if (!canManageCheckInItems) {
            isCheckInManageMode = false
        }
    }

    val noteReferenceDate = remember(note.dateString) {
        runCatching { LocalDate.parse(note.dateString) }.getOrElse { LocalDate.now() }
    }

    val activeCheckInComparisonStats = remember(activeCheckInStats, checkInIndex, note.id, noteReferenceDate) {
        val closed = activeCheckInStats ?: return@remember null
        CheckInEngine.computeComparisonStats(
            index = checkInIndex,
            normalizedName = closed.normalizedName,
            fallbackDisplayName = closed.itemName,
            referenceDate = noteReferenceDate,
            excludeNoteId = note.id,
            excludeLineIndex = closed.lineIndex,
            excludeMarkerStartInLine = closed.markerStartInLine
        )
    }

    fun buildActiveCheckInInsert(): PendingCheckInInsert? {
        val active = activeCheckInStats ?: return null
        val comp = activeCheckInComparisonStats ?: return null
        val block = CheckInEngine.formatComparisonStatsBlock(comp)
        if (block.isBlank()) return null
        return PendingCheckInInsert(
            anchorOffset = active.markerEndOffset,
            block = block
        )
    }

    fun resolveAndApplyCheckInDismissal(
        baseValue: TextFieldValue,
        dismissActiveStats: Boolean
    ): TextFieldValue {
        var result = baseValue
        var queued = pendingCheckInInsert
        if (queued != null && result.composition == null) {
            pendingCheckInInsert = null
            result = insertCheckInStatsBelowLine(
                value = result,
                anchorOffset = queued.anchorOffset,
                statsBlock = queued.block
            )
            queued = null
        }
        if (dismissActiveStats && activeCheckInStats != null) {
            val newInsert = buildActiveCheckInInsert()
            activeCheckInStats = null
            if (newInsert != null) {
                if (result.composition == null) {
                    result = insertCheckInStatsBelowLine(
                        value = result,
                        anchorOffset = newInsert.anchorOffset,
                        statsBlock = newInsert.block
                    )
                } else {
                    if (queued != null) {
                        val beforeLen = result.text.length
                        val safeQueuedAnchor = queued.anchorOffset.coerceIn(0, result.text.length)
                        val queuedLineEnd = result.text.indexOf('\n', safeQueuedAnchor)
                            .let { if (it < 0) result.text.length else it }
                        result = insertCheckInStatsBelowLine(
                            value = result,
                            anchorOffset = queued.anchorOffset,
                            statsBlock = queued.block
                        )
                        val delta = result.text.length - beforeLen
                        val adjustedAnchor = if (newInsert.anchorOffset > queuedLineEnd) {
                            newInsert.anchorOffset + delta
                        } else {
                            newInsert.anchorOffset
                        }
                        pendingCheckInInsert = newInsert.copy(anchorOffset = adjustedAnchor)
                    } else {
                        pendingCheckInInsert = newInsert
                    }
                }
            }
        }
        return result
    }

    fun dismissActiveCheckInStatsWithInsert(targetValue: TextFieldValue) {
        val beforeText = targetValue.text
        val updated = resolveAndApplyCheckInDismissal(
            baseValue = targetValue,
            dismissActiveStats = true
        )
        editValue = updated
        if (updated.text != beforeText) {
            lastCheckedEditText = updated.text
            onContentChange(updated.text)
            if (updated.composition == null) {
                editorHistory.recordTextChange(
                    newText = updated.text,
                    newSelection = updated.selection,
                    currentAttachments = editAttachments
                )
            }
        } else if (updated.composition == null) {
            editorHistory.updateSelectionOnly(updated.selection)
        }
    }

    val latestEditValueForCheckIn by rememberUpdatedState(editValue)
    val latestActiveCheckInStats by rememberUpdatedState(activeCheckInStats)
    val latestActiveCheckInComparisonStats by rememberUpdatedState(activeCheckInComparisonStats)
    val latestPendingCheckInInsert by rememberUpdatedState(pendingCheckInInsert)
    val latestOnContentChangeForCheckIn by rememberUpdatedState(onContentChange)

    // 退出编辑或切换笔记时，若打卡统计弹窗仍显示或有待插入项，补插入到对应行下一行并保存。
    DisposableEffect(note.id, isEditing) {
        onDispose {
            if (!isEditing) return@onDispose
            val pending = latestPendingCheckInInsert
            val activeStats = latestActiveCheckInStats
            val activeCompStats = latestActiveCheckInComparisonStats
            val toInsert = when {
                pending != null -> pending
                activeStats != null && activeCompStats != null -> {
                    val block = CheckInEngine.formatComparisonStatsBlock(activeCompStats)
                    if (block.isNotBlank()) {
                        PendingCheckInInsert(
                            anchorOffset = activeStats.markerEndOffset,
                            block = block
                        )
                    } else {
                        null
                    }
                }
                else -> null
            }
            if (toInsert != null) {
                val flushed = insertCheckInStatsBelowLine(
                    value = latestEditValueForCheckIn.copy(composition = null),
                    anchorOffset = toInsert.anchorOffset,
                    statsBlock = toInsert.block
                )
                if (flushed.text != latestEditValueForCheckIn.text) {
                    latestOnContentChangeForCheckIn(flushed.text)
                }
            }
        }
    }

    val hasActiveCheckInCard = isEditing && (visibleCheckInCandidates.isNotEmpty() || activeCheckInStats != null)

    // 提示卡片或打卡卡片弹出/展开时，自动滚动到可视区域内，避免被键盘遮挡。
    LaunchedEffect(
        isEditing,
        activeHintKeyword,
        expandedHintNoteId,
        editingHintNoteId,
        hasActiveCheckInCard,
        activeCheckInStats,
        isCheckInManageMode
    ) {
        if (isEditing && (activeHintKeyword != null || hasActiveCheckInCard)) {
            withFrameNanos { }
            withFrameNanos { }
            bringIntoViewRequester.bringIntoView()
        }
    }

    // 编辑时请求焦点，并在键盘弹出后将整行移动到可视区域。
    LaunchedEffect(isEditing) {
        if (isEditing) {
            focusRequester.requestFocus()

            snapshotFlow {
                imeInsets.getBottom(density)
            }.first {
                it > 0
            }

            // 恢复原来的等待时间，避免液晶屏上出现明显迟滞。
            delay(100)
            bringIntoViewRequester.bringIntoView()
        }
    }

    // 直接根据光标和 LazyColumn 可视区域在屏幕根坐标中的位置计算滚动量。
    // 不再依赖 BasicTextField 内部的 BringIntoViewRequester 自动滚动。
    LaunchedEffect(
        isEditing,
        editValue.text,
        editValue.selection,
        textLayout,
        listViewportBounds
    ) {
        if (!isEditing || editingHintNoteId != null) return@LaunchedEffect

        snapshotFlow {
            imeInsets.getBottom(density)
        }.first {
            it > 0
        }

        // 恢复原来的光标滚动等待时间。
        delay(80)
        withFrameNanos { }
        withFrameNanos { }

        val layout = textLayout ?: return@LaunchedEffect
        val fieldCoordinates = textFieldCoordinates
            ?.takeIf { it.isAttached }
            ?: return@LaunchedEffect
        val viewport = listViewportBounds ?: return@LaunchedEffect

        val rawCursorPosition = editValue.selection.end.coerceIn(0, editValue.text.length)
        val transformedCursorPosition = noteVisualTransformation
            .format(editValue.text)
            .offsetMapping
            .originalToTransformed(rawCursorPosition)
            .coerceIn(0, layout.layoutInput.text.length)
        val cursor = layout.getCursorRect(transformedCursorPosition)

        // 将光标底部从输入框局部坐标转换为屏幕根坐标。
        val cursorRoot = fieldCoordinates.localToRoot(
            Offset(cursor.left, cursor.bottom)
        )

        val clearance = with(density) { 20.dp.toPx() }
        val visibleTop = viewport.top + clearance
        val visibleBottom = viewport.bottom - clearance

        // 正值表示列表需要向上滚动；负值表示需要向下滚动。
        val scrollAmount = when {
            cursorRoot.y > visibleBottom -> cursorRoot.y - visibleBottom
            cursorRoot.y < visibleTop -> cursorRoot.y - visibleTop
            else -> 0f
        }

        if (kotlin.math.abs(scrollAmount) > 1f) {
            listState.animateScrollBy(scrollAmount)
        }
    }

    // 编辑态行内删除的两段式原位确认：首次点击切换为「确认删除」，3 秒无操作或继续编辑正文时自动复原。
    var pendingDeleteConfirm by remember(note.id, isEditing) { mutableStateOf(false) }
    LaunchedEffect(pendingDeleteConfirm) {
        if (pendingDeleteConfirm) {
            delay(3000L)
            pendingDeleteConfirm = false
        }
    }
    LaunchedEffect(editValue) {
        if (pendingDeleteConfirm) {
            pendingDeleteConfirm = false
        }
    }

    val hasUncommittedComposing = editValue.composition != null &&
        editValue.text != editorHistory.current.text
    val canUndoEdit = editorHistory.canUndo || hasUncommittedComposing
    val canRedoEdit = editorHistory.canRedo && !hasUncommittedComposing

    fun applyHistorySnapshot(snapshot: EditorHistorySnapshot) {
        pendingDeleteConfirm = false
        checkInCandidateEnabled = false
        dismissedCandidateMarkerOffset = null
        activeCheckInStats = null
        pendingCheckInInsert = null
        val safeSelection = TextRange(
            snapshot.selection.start.coerceIn(0, snapshot.text.length),
            snapshot.selection.end.coerceIn(0, snapshot.text.length)
        )
        editValue = TextFieldValue(
            text = snapshot.text,
            selection = safeSelection,
            composition = null
        )
        editAttachments = snapshot.attachments
        lastCheckedEditText = snapshot.text
        onContentAndAttachmentsChange(snapshot.text, snapshot.attachments)
    }

    fun performUndoEdit() {
        val restored = if (hasUncommittedComposing) {
            editorHistory.current
        } else {
            editorHistory.undo()
        } ?: return
        applyHistorySnapshot(restored)
    }

    fun performRedoEdit() {
        val restored = editorHistory.redo() ?: return
        applyHistorySnapshot(restored)
    }

    Column(
        modifier = modifier
            .bringIntoViewRequester(bringIntoViewRequester)
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(
                when {
                    isEInkTheme -> Color.Transparent
                    isEditing -> MaterialTheme.colorScheme.surface
                    isLongPressReady -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                    else -> Color.Transparent
                }
            )
            .then(
                if (isEInkTheme && (isEditing || isLongPressReady)) {
                    Modifier.border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(6.dp)
                    )
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 6.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            // 多行笔记时，项目符号固定对齐第一行，不随整条笔记高度垂直居中。
            verticalAlignment = Alignment.Top
        ) {
            val bulletInteractionSource = remember(isBrowseMode) { MutableInteractionSource() }
            val latestIsBrowseMode = rememberUpdatedState(isBrowseMode)
            val latestOnBulletClick = rememberUpdatedState(onBulletClick)
            val latestOnBulletLongClick = rememberUpdatedState(onBulletLongClick)
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .offset(y = bulletVerticalOffset)
                    .clip(RoundedCornerShape(4.dp))
                    .then(
                        if (isBrowseMode) {
                            Modifier.combinedClickable(
                                interactionSource = bulletInteractionSource,
                                indication = null,
                                onClick = {},
                                onLongClick = { latestOnBulletLongClick.value() }
                            )
                        } else {
                            Modifier.combinedClickable(
                                onClick = {
                                    if (!latestIsBrowseMode.value) {
                                        latestOnBulletClick.value()
                                    }
                                },
                                onLongClick = { latestOnBulletLongClick.value() }
                            )
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                NoteBulletGlyph(bulletType = note.bulletType, color = bulletColor)
            }

            Spacer(modifier = Modifier.width(8.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (!isEditing) {
                            Modifier
                                .onGloballyPositioned {
                                    dragCoordinates = it
                                }
                                .noteBrowseGestures(
                                    key = note.id,
                                    canDrag = canDrag,
                                    onLongPressReadyChanged = { ready ->
                                        isLongPressReady = ready
                                    },
                                    onTap = { tapLocalOffset ->
                                        val expanded = latestIsExpanded.value
                                        if (expanded) {
                                            val clickedAttIdx = latestHitTester.value.findAttachmentIndexAt(
                                                dragCoordinates,
                                                tapLocalOffset
                                            )
                                            if (clickedAttIdx != null && latestPersistedAttachments.value.isNotEmpty()) {
                                                onGalleryClick(latestPersistedAttachments.value, clickedAttIdx)
                                            } else {
                                                val clickedImage = latestHitTester.value.findImageAt(
                                                    dragCoordinates,
                                                    tapLocalOffset
                                                )
                                                if (clickedImage != null) {
                                                    onImageClick(clickedImage)
                                                } else {
                                                    val taskIdx = latestHitTester.value.findTaskToggleIndexAt(
                                                        dragCoordinates,
                                                        tapLocalOffset
                                                    )
                                                    val toggled = taskIdx?.let {
                                                        NoteTextFormatting.applyTaskToggle(latestNoteContent.value, it)
                                                    }
                                                    if (toggled != null) {
                                                        onTaskToggle(toggled)
                                                    } else {
                                                        val url = latestHitTester.value.findLinkAt(
                                                            dragCoordinates,
                                                            tapLocalOffset
                                                        )
                                                        if (url != null) {
                                                            openSafeMarkdownUrl(context, url)
                                                        } else {
                                                            onToggleExpand(false)
                                                        }
                                                    }
                                                }
                                            }
                                        } else if (latestIsCollapsedMultiLine.value) {
                                            onToggleExpand(true)
                                        } else {
                                            val taskIdx = latestHitTester.value.findTaskToggleIndexAt(
                                                dragCoordinates,
                                                tapLocalOffset
                                            )
                                            val toggled = taskIdx?.let {
                                                NoteTextFormatting.applyTaskToggle(latestNoteContent.value, it)
                                            }
                                            if (toggled != null) {
                                                onTaskToggle(toggled)
                                            } else {
                                                val url = latestHitTester.value.findLinkAt(
                                                    dragCoordinates,
                                                    tapLocalOffset
                                                )
                                                if (url != null) {
                                                    openSafeMarkdownUrl(context, url)
                                                } else {
                                                    onSingleLineTap()
                                                }
                                            }
                                        }
                                    },
                                    onLongPressEdit = { pressLocalOffset ->
                                        if (isBrowseMode) {
                                            val lookupTarget = latestHitTester.value.findLookupWordAt(
                                                containerCoords = dragCoordinates,
                                                localInContainer = pressLocalOffset
                                            )
                                            if (!lookupTarget.isNullOrBlank()) {
                                                onLookupWord(lookupTarget)
                                            }
                                        } else {
                                            val rawOffset = latestHitTester.value.findRawOffsetAt(
                                                containerCoords = dragCoordinates,
                                                localInContainer = pressLocalOffset,
                                                fallbackLength = latestNoteContent.value.length
                                            )
                                            pendingTapCursorOffset = rawOffset
                                            onEnterEdit()
                                        }
                                    },
                                    onDragStart = { downLocalOffset ->
                                        lastDragRoot = dragCoordinates
                                            ?.takeIf { it.isAttached }
                                            ?.localToRoot(downLocalOffset)
                                        onDragStart(downLocalOffset.y, latestIsExpanded.value)
                                    },
                                    onDragMove = { currentLocalOffset, fallbackDeltaY ->
                                        val coords = dragCoordinates?.takeIf { it.isAttached }
                                        val root = coords?.localToRoot(currentLocalOffset)
                                        if (root != null) {
                                            val prevRoot = lastDragRoot
                                            val deltaY = if (prevRoot != null) {
                                                root.y - prevRoot.y
                                            } else {
                                                fallbackDeltaY
                                            }
                                            lastDragRoot = root
                                            onDragDelta(deltaY, root)
                                        } else if (fallbackDeltaY != 0f) {
                                            lastDragRoot?.let { prev ->
                                                val updated = Offset(prev.x, prev.y + fallbackDeltaY)
                                                lastDragRoot = updated
                                                onDragDelta(fallbackDeltaY, updated)
                                            }
                                        }
                                    },
                                    onDragEnd = { completedNormally ->
                                        onDragFinish(if (completedNormally) lastDragRoot else null)
                                        lastDragRoot = null
                                    }
                                )
                        } else {
                            Modifier
                        }
                    )
            ) {
                if (!isEditing) {
                    val paragraphStyle = noteParagraphStyle
                    if (isExpanded) {
                        // 展开浏览模式：与编辑态同源的单控件文本渲染 + 朋友圈风格图片附件宫格（不限高度）。
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (note.content.isNotBlank() || persistedAttachments.isEmpty()) {
                                MarkdownExpandedContent(
                                    noteId = note.id,
                                    content = note.content,
                                    baseTextStyle = paragraphStyle,
                                    onFirstLineHeightMeasured = { h -> firstLineHeightPx = h },
                                    hitTester = markdownHitTester,
                                    onToggleTask = onTaskToggle,
                                    visualTransformation = noteVisualTransformation,
                                    palette = noteFormatPalette
                                )
                            }
                            if (persistedAttachments.isNotEmpty()) {
                                if (note.content.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                }
                                BrowseAttachmentGrid(
                                    noteId = note.id,
                                    attachments = persistedAttachments,
                                    fallbackRawOffset = note.content.length,
                                    hitTester = markdownHitTester,
                                    isFirstVisualBlock = note.content.isBlank(),
                                    onFirstLineHeightMeasured = { h -> firstLineHeightPx = h }
                                )
                            }
                        }
                    } else {
                        // 收起浏览模式：单行行内 Markdown 渲染；含媒体附件时显示极简标记，点击整行展开。
                        val hasVideoAttachment = persistedAttachments.any { it.isVideo }
                        if (note.content.isBlank() && persistedAttachments.isNotEmpty()) {
                            val label = when {
                                hasVideoAttachment -> "[视频]"
                                persistedAttachments.size == 1 -> "[图片]"
                                else -> "[${persistedAttachments.size} 张图片]"
                            }
                            Text(
                                text = label,
                                style = paragraphStyle.copy(
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                                onTextLayout = { layout ->
                                    if (layout.lineCount > 0) {
                                        firstLineHeightPx = layout.getLineBottom(0) - layout.getLineTop(0)
                                    }
                                    isFirstLineEllipsized = false
                                }
                            )
                        } else if (persistedAttachments.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MarkdownCollapsedLine(
                                    noteId = note.id,
                                    content = note.content,
                                    textStyle = paragraphStyle,
                                    onFirstLineHeightMeasured = { h -> firstLineHeightPx = h },
                                    onEllipsizedChanged = { ellipsized -> isFirstLineEllipsized = ellipsized },
                                    hitTester = markdownHitTester,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (hasVideoAttachment) "[视]" else "[图]",
                                    fontSize = 12.sp,
                                    color = inlineMediaTagColor(),
                                    maxLines = 1
                                )
                            }
                        } else {
                            MarkdownCollapsedLine(
                                noteId = note.id,
                                content = note.content,
                                textStyle = paragraphStyle,
                                onFirstLineHeightMeasured = { h -> firstLineHeightPx = h },
                                onEllipsizedChanged = { ellipsized -> isFirstLineEllipsized = ellipsized },
                                hitTester = markdownHitTester
                            )
                        }
                    }
                } else {
                    val smartSelectionController = remember(note.id, isEditing) {
                        SmartSelectionController()
                    }
                    val formattedEdit = noteVisualTransformation.format(editValue.text)
                    smartSelectionController.offsetMapping = formattedEdit.offsetMapping
                    Column(modifier = Modifier.fillMaxWidth()) {
                        BasicTextField(
                            value = editValue,
                            onValueChange = { incoming ->
                                val previousText = editValue.text
                                val smartAdjusted = smartSelectionController.adjustIncomingValue(
                                    previous = editValue,
                                    incoming = incoming
                                )
                                val rawNewValue = NoteTextFormatting.applyListAutoContinuation(
                                    previous = editValue,
                                    incoming = smartAdjusted
                                )
                                val textChanged = rawNewValue.text != previousText

                                // 同步打卡候选列表与统计卡片显隐状态（弹窗消失时自动插入对齐统计块）
                                val cursorState = if (rawNewValue.selection.collapsed) {
                                    CheckInEngine.detectCursorState(rawNewValue.text, rawNewValue.selection.end)
                                } else {
                                    CheckInCursorState.None
                                }
                                val shouldDismissActiveStats: Boolean
                                val candidateNextActiveStats: CheckInCursorState.AtClosedMarker?
                                if (textChanged) {
                                    val textGrew = rawNewValue.text.length > previousText.length
                                    when (cursorState) {
                                        is CheckInCursorState.SelectingCandidate -> {
                                            shouldDismissActiveStats = activeCheckInStats != null
                                            candidateNextActiveStats = null
                                            if (dismissedCandidateMarkerOffset != cursorState.markerStartOffset) {
                                                checkInCandidateEnabled = true
                                            }
                                        }

                                        is CheckInCursorState.AtClosedMarker -> {
                                            checkInCandidateEnabled = false
                                            dismissedCandidateMarkerOffset = null
                                            val justTypedClosingMarker = textGrew &&
                                                rawNewValue.composition == null &&
                                                rawNewValue.selection.end > 0 &&
                                                rawNewValue.text[rawNewValue.selection.end - 1] == CheckInEngine.MARKER
                                            val nextStats = if (justTypedClosingMarker) cursorState else null
                                            val prevActive = activeCheckInStats
                                            shouldDismissActiveStats = prevActive != null && prevActive != nextStats
                                            candidateNextActiveStats = nextStats
                                        }

                                        CheckInCursorState.None -> {
                                            checkInCandidateEnabled = false
                                            dismissedCandidateMarkerOffset = null
                                            shouldDismissActiveStats = activeCheckInStats != null
                                            candidateNextActiveStats = null
                                        }
                                    }
                                } else {
                                    val currentStats = activeCheckInStats
                                    if (currentStats != null &&
                                        (!rawNewValue.selection.collapsed ||
                                            rawNewValue.selection.end != currentStats.markerEndOffset)
                                    ) {
                                        shouldDismissActiveStats = true
                                        candidateNextActiveStats = null
                                    } else {
                                        shouldDismissActiveStats = false
                                        candidateNextActiveStats = currentStats
                                    }
                                    if (checkInCandidateEnabled && cursorState !is CheckInCursorState.SelectingCandidate) {
                                        checkInCandidateEnabled = false
                                    }
                                }

                                val newValue = resolveAndApplyCheckInDismissal(
                                    baseValue = rawNewValue,
                                    dismissActiveStats = shouldDismissActiveStats
                                )
                                activeCheckInStats = if (candidateNextActiveStats != null && newValue.text != rawNewValue.text) {
                                    CheckInEngine.detectCursorState(newValue.text, newValue.selection.end)
                                        as? CheckInCursorState.AtClosedMarker
                                } else {
                                    candidateNextActiveStats
                                }
                                val effectiveTextChanged = newValue.text != previousText
                                editValue = newValue

                                // 仅正文真正变化时写数据库，保留 selection 和 IME composition。
                                if (effectiveTextChanged) {
                                    onContentChange(newValue.text)
                                }

                                // 跳过中文拼音等未上屏的组合过程，仅记录已确认上屏的文本变动。
                                if (newValue.composition == null) {
                                    if (newValue.text != editorHistory.current.text) {
                                        editorHistory.recordTextChange(
                                            newText = newValue.text,
                                            newSelection = newValue.selection,
                                            currentAttachments = editAttachments
                                        )
                                    } else {
                                        editorHistory.updateSelectionOnly(newValue.selection)
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .onFocusChanged { focusState ->
                                    if (focusState.isFocused && editingHintNoteId != null) {
                                        finishHintCardEditing(restoreMainFocus = false)
                                    }
                                }
                                .onGloballyPositioned { coordinates ->
                                    textFieldCoordinates = coordinates
                                },
                            // 与展开浏览模式共享完全相同的排版变换与块级装饰绘制。
                            textStyle = noteParagraphStyle,
                            visualTransformation = noteVisualTransformation,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            onTextLayout = { layout ->
                                textLayout = layout
                                smartSelectionController.layout = layout
                                if (layout.lineCount > 0) {
                                    firstLineHeightPx =
                                        layout.getLineBottom(0) - layout.getLineTop(0)
                                }
                            },
                            // 回车键直接输入换行符，不再结束当前笔记编辑。
                            keyboardOptions = KeyboardOptions.Default,
                            keyboardActions = KeyboardActions.Default,
                            decorationBox = { innerTextField ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .drawNoteDecorations(
                                            formatted = formattedEdit,
                                            textLayout = textLayout,
                                            palette = noteFormatPalette
                                        )
                                        .smartSelectionObserver(
                                            key = note.id,
                                            controller = smartSelectionController,
                                            currentValue = editValue,
                                            onSelectionChange = { newSelection ->
                                                val targetValue = editValue.copy(selection = newSelection)
                                                val currentStats = activeCheckInStats
                                                if (currentStats != null &&
                                                    (!newSelection.collapsed ||
                                                        newSelection.end != currentStats.markerEndOffset)
                                                ) {
                                                    dismissActiveCheckInStatsWithInsert(targetValue)
                                                } else {
                                                    editValue = targetValue
                                                    if (targetValue.composition == null &&
                                                        targetValue.text == editorHistory.current.text
                                                    ) {
                                                        editorHistory.updateSelectionOnly(newSelection)
                                                    }
                                                }
                                            }
                                        )
                                ) {
                                    innerTextField()
                                }
                            }
                        )

                        // 图片九宫格与视频压缩进度放在 BasicTextField 外部，避免长按拖动图片触发
                        // BasicTextField 的长按选词与复制菜单；同时拦截空隙点击，避免误触外层退出编辑。
                        if (videoCompressionProgress != null || editAttachments.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusProperties { canFocus = false }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {}
                                    )
                            ) {
                                if (videoCompressionProgress != null) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    VideoCompressionProgressBanner(
                                        progress = videoCompressionProgress,
                                        onCancel = onCancelVideoImport
                                    )
                                }

                                if (editAttachments.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    EditableAttachmentGrid(
                                        attachments = editAttachments,
                                        onReorder = { reordered ->
                                            if (reordered != editAttachments) {
                                                pendingDeleteConfirm = false
                                                editAttachments = reordered
                                                editorHistory.recordAttachmentChange(
                                                    text = editValue.text,
                                                    selection = editValue.selection,
                                                    attachments = reordered
                                                )
                                                onAttachmentsChange(reordered)
                                            }
                                        },
                                        onRemove = { removeIdx ->
                                            if (removeIdx in editAttachments.indices) {
                                                pendingDeleteConfirm = false
                                                val updated = editAttachments.toMutableList().apply {
                                                    removeAt(removeIdx)
                                                }
                                                editAttachments = updated
                                                editorHistory.recordAttachmentChange(
                                                    text = editValue.text,
                                                    selection = editValue.selection,
                                                    attachments = updated
                                                )
                                                onAttachmentsChange(updated)
                                            }
                                        },
                                        onPreview = { previewIdx ->
                                            onGalleryClick(editAttachments, previewIdx)
                                        },
                                        onDragStart = {
                                            if (!editValue.selection.collapsed) {
                                                editValue = editValue.copy(
                                                    selection = TextRange(editValue.selection.end)
                                                )
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 收起单行浏览状态下：仅当该条笔记存在未来闹钟时，在行末极淡显示闹钟图标与时间；
            // 展开浏览态的闹钟已移至正文下方，确保展开浏览与编辑模式正文行宽完全一致。
            if (!isEditing && !isExpanded) {
                val activeAlarmMillis = note.alarmTimeMillis?.takeIf {
                    it > System.currentTimeMillis()
                }
                if (activeAlarmMillis != null) {
                    val mutedColor = actionMutedColor()
                    Row(
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .offset(y = bulletVerticalOffset)
                            .heightIn(min = 28.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .then(
                                if (allowAlarm) {
                                    Modifier.clickable(onClick = onAlarmClick)
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AlarmClockIcon(
                            color = mutedColor,
                            strokeWidthDp = 1.4f,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = NoteAlarmScheduler.formatCompactAlarmTime(
                                activeAlarmMillis,
                                note.dateString
                            ),
                            fontSize = 12.sp,
                            color = mutedColor,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // 编辑工具栏放在整行最外层 Column 下方，与正文区留出 10.dp 垂直呼吸缓冲；
        // 左侧删除图标严格对齐左上角项目符号正下方（位于正文左边界之外），避免点击正文末行行首误触，
        // 并采用两段式原位确认（点击一次切换为「确认删除」，再点即移入回收站）。
        if (isEditing) {
            val activeAlarmMillis = note.alarmTimeMillis?.takeIf {
                it > System.currentTimeMillis()
            }
            val hasEditVideo = editAttachments.any { it.isVideo }
            val hasEditImages = editAttachments.any { !it.isVideo }
            val isCompressingThisNote = videoCompressionProgress != null
            val imageActionBlocked = isImportingImages || isCompressingThisNote || hasEditVideo
            val videoActionBlocked = isImportingImages || isAnyVideoImporting || hasEditImages || hasEditVideo
            val toolbarIconTint = MaterialTheme.colorScheme.onSurfaceVariant
            val toolbarMutedTint = hintMutedColor()
            val hasQuickPasteClip = rememberCanShowQuickPaste(enabled = isEditing)
            val canShowQuickPaste = hasQuickPasteClip &&
                editValue.selection.collapsed &&
                editingHintNoteId == null &&
                !pendingDeleteConfirm

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .focusProperties { canFocus = false }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
            ) {
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!pendingDeleteConfirm) {
                        Box(
                            modifier = Modifier
                                .width(32.dp)
                                .height(44.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .focusProperties { canFocus = false }
                                .clickable { pendingDeleteConfirm = true }
                                .semantics { contentDescription = "删除笔记" },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Box(
                                modifier = Modifier.width(28.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                DeleteTrashIcon(
                                    color = if (isEInkTheme) toolbarIconTint else toolbarMutedTint,
                                    strokeWidthDp = 1.75f,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isEInkTheme) {
                                        MaterialTheme.colorScheme.surface
                                    } else {
                                        MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                                    }
                                )
                                .border(
                                    width = if (isEInkTheme) 1.2.dp else 0.8.dp,
                                    color = if (isEInkTheme) {
                                        MaterialTheme.colorScheme.outline
                                    } else {
                                        MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                                    },
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .focusProperties { canFocus = false }
                                .clickable {
                                    pendingDeleteConfirm = false
                                    finishHintCardEditing(restoreMainFocus = false)
                                    onDeleteNote()
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "确认删除",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isEInkTheme) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                maxLines = 1
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (canShowQuickPaste) {
                            IconButton(
                                onClick = {
                                    val pasted = ClipboardPasteTracker.readAndConsumeText(context)
                                    if (pasted != null) {
                                        val pastedValue = insertPastedTextAtCursor(editValue, pasted)
                                        val newValue = resolveAndApplyCheckInDismissal(
                                            baseValue = pastedValue,
                                            dismissActiveStats = activeCheckInStats != null
                                        )
                                        editValue = newValue
                                        onContentChange(newValue.text)
                                        if (newValue.composition == null) {
                                            editorHistory.recordTextChange(
                                                newText = newValue.text,
                                                newSelection = newValue.selection,
                                                currentAttachments = editAttachments
                                            )
                                        }
                                        checkInCandidateEnabled = false
                                        dismissedCandidateMarkerOffset = null
                                    }
                                },
                                modifier = Modifier
                                    .width(38.dp)
                                    .height(44.dp)
                                    .focusProperties { canFocus = false }
                                    .semantics { contentDescription = "粘贴剪贴板内容" }
                            ) {
                                PasteClipboardIcon(
                                    color = toolbarIconTint,
                                    strokeWidthDp = 1.75f,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        if (allowAlarm) {
                            val alarmTint = if (activeAlarmMillis != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                toolbarIconTint
                            }
                            val showAlarmTimeLabel = activeAlarmMillis != null && !pendingDeleteConfirm
                            Row(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .height(44.dp)
                                    .widthIn(min = 36.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .focusProperties { canFocus = false }
                                    .clickable(onClick = onAlarmClick)
                                    .padding(horizontal = if (showAlarmTimeLabel) 8.dp else 0.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AlarmClockIcon(
                                    color = alarmTint,
                                    strokeWidthDp = 1.75f,
                                    modifier = Modifier.size(20.dp)
                                )
                                if (showAlarmTimeLabel && activeAlarmMillis != null) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = NoteAlarmScheduler.formatCompactAlarmTime(
                                            activeAlarmMillis,
                                            note.dateString
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = alarmTint,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = {
                                when {
                                    isImportingImages || isCompressingThisNote -> Unit
                                    hasEditVideo -> onMediaHintMessage("已有视频的笔记不能添加图片，请先删除视频")
                                    else -> onRequestPickImages()
                                }
                            },
                            enabled = !isImportingImages && !isCompressingThisNote,
                            modifier = Modifier
                                .width(38.dp)
                                .height(44.dp)
                                .focusProperties { canFocus = false }
                        ) {
                            InsertImageIcon(
                                color = if (imageActionBlocked) toolbarMutedTint else toolbarIconTint,
                                strokeWidthDp = 1.75f,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                when {
                                    isImportingImages -> Unit
                                    isAnyVideoImporting -> onMediaHintMessage("正在压缩视频，请稍候")
                                    hasEditImages -> onMediaHintMessage("已有图片的笔记不能添加视频，请先删除图片")
                                    hasEditVideo -> onMediaHintMessage("每条笔记最多只能附加一个视频")
                                    else -> onRequestPickVideo()
                                }
                            },
                            enabled = !isImportingImages,
                            modifier = Modifier
                                .width(38.dp)
                                .height(44.dp)
                                .focusProperties { canFocus = false }
                        ) {
                            InsertVideoIcon(
                                color = if (videoActionBlocked) toolbarMutedTint else toolbarIconTint,
                                strokeWidthDp = 1.75f,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        EditorActionButton(
                            symbol = EditorActionSymbol.Undo,
                            contentDescription = "撤销编辑",
                            tint = toolbarIconTint,
                            enabled = canUndoEdit,
                            buttonWidth = 38.dp,
                            onClick = { performUndoEdit() }
                        )

                        EditorActionButton(
                            symbol = EditorActionSymbol.Redo,
                            contentDescription = "恢复编辑",
                            tint = toolbarIconTint,
                            enabled = canRedoEdit,
                            buttonWidth = 38.dp,
                            onClick = { performRedoEdit() }
                        )

                        EditorActionButton(
                            symbol = EditorActionSymbol.Collapse,
                            contentDescription = "收起编辑",
                            tint = toolbarIconTint,
                            buttonWidth = 38.dp,
                            onClick = {
                                finishHintCardEditing(restoreMainFocus = false)
                                onCloseEdit()
                            }
                        )
                    }
                }
            }
        }

        // 展开浏览态有效闹钟置于正文/附件下方右对齐，既不占用正文行宽，也不与正文点击收起手势冲突。
        if (!isEditing && isExpanded) {
            val expandedActiveAlarmMillis = note.alarmTimeMillis?.takeIf {
                it > System.currentTimeMillis()
            }
            if (expandedActiveAlarmMillis != null) {
                val mutedColor = actionMutedColor()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 36.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 26.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .then(
                                if (allowAlarm) {
                                    Modifier.clickable(onClick = onAlarmClick)
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AlarmClockIcon(
                            color = mutedColor,
                            strokeWidthDp = 1.4f,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = NoteAlarmScheduler.formatCompactAlarmTime(
                                expandedActiveAlarmMillis,
                                note.dateString
                            ),
                            fontSize = 12.sp,
                            color = mutedColor,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (isEditing && visibleCheckInCandidates.isNotEmpty() && currentCheckInCandidateState != null) {
            Spacer(modifier = Modifier.height(4.dp))
            CheckInCandidateCard(
                candidates = visibleCheckInCandidates,
                canManage = canManageCheckInItems,
                isManageMode = isCheckInManageMode && canManageCheckInItems,
                onToggleManageMode = { enabled ->
                    isCheckInManageMode = enabled && canManageCheckInItems
                },
                onSelect = { selectedItem ->
                    val markerStart = currentCheckInCandidateState.markerStartOffset
                        .coerceIn(0, editValue.text.length)
                    val cursorEnd = editValue.selection.end
                        .coerceIn(markerStart, editValue.text.length)
                    val insertion = "${CheckInEngine.MARKER}${selectedItem.displayName}${CheckInEngine.MARKER}"
                    val updatedText = editValue.text.substring(0, markerStart) +
                        insertion +
                        editValue.text.substring(cursorEnd)
                    val updatedCursor = markerStart + insertion.length
                    pendingDeleteConfirm = false
                    isCheckInManageMode = false
                    editValue = TextFieldValue(
                        text = updatedText,
                        selection = TextRange(updatedCursor),
                        composition = null
                    )
                    lastCheckedEditText = updatedText
                    onContentChange(updatedText)
                    editorHistory.recordTextChange(
                        newText = updatedText,
                        newSelection = TextRange(updatedCursor),
                        currentAttachments = editAttachments
                    )
                    checkInCandidateEnabled = false
                    dismissedCandidateMarkerOffset = null
                    activeCheckInStats = CheckInEngine.detectCursorState(updatedText, updatedCursor)
                        as? CheckInCursorState.AtClosedMarker
                },
                onReorder = { orderedNormalizedNames ->
                    onReorderCheckInItems(orderedNormalizedNames)
                },
                onDelete = { targetItem ->
                    val strip = CheckInEngine.stripItemMarkers(
                        content = editValue.text,
                        targetNormalizedName = targetItem.normalizedName
                    )
                    if (strip.removedPairCount > 0 && strip.newContent != editValue.text) {
                        val newStart = strip.mapOffset(editValue.selection.start)
                            .coerceIn(0, strip.newContent.length)
                        val newEnd = strip.mapOffset(editValue.selection.end)
                            .coerceIn(0, strip.newContent.length)
                        val newSelection = TextRange(newStart, newEnd)
                        val prevDismissed = dismissedCandidateMarkerOffset
                        if (prevDismissed != null) {
                            dismissedCandidateMarkerOffset = strip.mapOffset(prevDismissed)
                                .coerceIn(0, strip.newContent.length)
                        }
                        editValue = TextFieldValue(
                            text = strip.newContent,
                            selection = newSelection,
                            composition = null
                        )
                        lastCheckedEditText = strip.newContent
                        editorHistory.recordTextChange(
                            newText = strip.newContent,
                            newSelection = newSelection,
                            currentAttachments = editAttachments
                        )
                    }
                    if (activeCheckInStats?.normalizedName == targetItem.normalizedName) {
                        activeCheckInStats = null
                        pendingCheckInInsert = null
                    }
                    onDeleteCheckInItem(targetItem.normalizedName, targetItem.displayName)
                },
                onDismiss = {
                    isCheckInManageMode = false
                    dismissedCandidateMarkerOffset = currentCheckInCandidateState.markerStartOffset
                    checkInCandidateEnabled = false
                }
            )
        } else if (isEditing && activeCheckInStats != null) {
            val closedMarker = activeCheckInStats!!
            Spacer(modifier = Modifier.height(4.dp))
            CheckInStatsCard(
                itemName = activeCheckInComparisonStats?.displayName ?: closedMarker.itemName,
                comparisonStats = activeCheckInComparisonStats,
                onDismiss = { dismissActiveCheckInStatsWithInsert(editValue) }
            )
        } else if (isEditing && activeHintKeyword != null && displayedHintNotes.isNotEmpty()) {
            val safePageIndex = hintPageIndex.coerceIn(0, displayedHintNotes.lastIndex)
            val currentHintNote = displayedHintNotes[safePageIndex]

            Spacer(modifier = Modifier.height(4.dp))
            KeywordHintCard(
                hintNote = currentHintNote,
                pageIndex = safePageIndex,
                totalPages = displayedHintNotes.size,
                displayDateFormatter = displayDateFormatter,
                isExpanded = expandedHintNoteId == currentHintNote.id,
                isEditingHint = editingHintNoteId == currentHintNote.id,
                isBrowseMode = isBrowseMode,
                onLookupWord = onLookupWord,
                onNavigatePage = { delta ->
                    if (displayedHintNotes.size > 1) {
                        finishHintCardEditing(restoreMainFocus = false)
                        expandedHintNoteId = null
                        hintPageIndex = (safePageIndex + delta + displayedHintNotes.size) % displayedHintNotes.size
                    }
                },
                onDismiss = {
                    finishHintCardEditing(restoreMainFocus = true)
                    activeHintKeyword?.let { normalized ->
                        if (normalized !in dismissedHintKeywords) {
                            dismissedHintKeywords.add(normalized)
                        }
                    }
                    activeHintKeyword = null
                    expandedHintNoteId = null
                    hintPageIndex = 0
                },
                onBulletClick = {
                    if (!isBrowseMode) {
                        val toggledNext = when (currentHintNote.bulletType) {
                            BulletType.SQUARE, BulletType.CHECKED -> BulletType.BULLET_DOT
                            BulletType.BULLET_DOT -> BulletType.STAR
                            BulletType.STAR -> BulletType.SQUARE
                        }
                        if (pinnedEditingHintNote?.id == currentHintNote.id) {
                            pinnedEditingHintNote = currentHintNote.copy(bulletType = toggledNext)
                        }
                        onHintBulletClick(currentHintNote)
                    }
                },
                onBulletLongClick = {
                    onHintBulletLongClick(currentHintNote)
                },
                onToggleExpand = { shouldExpand ->
                    expandedHintNoteId = if (shouldExpand) currentHintNote.id else null
                },
                onEnterEdit = {
                    expandedHintNoteId = null
                    pinnedEditingHintNote = currentHintNote
                    editingHintNoteId = currentHintNote.id
                },
                onContentChange = { newText ->
                    if (pinnedEditingHintNote?.id == currentHintNote.id) {
                        pinnedEditingHintNote = pinnedEditingHintNote?.copy(content = newText)
                    }
                    onHintContentChange(currentHintNote.id, newText)
                },
                onTaskToggle = { newText ->
                    if (pinnedEditingHintNote?.id == currentHintNote.id) {
                        pinnedEditingHintNote = pinnedEditingHintNote?.copy(content = newText)
                    }
                    onHintContentChange(currentHintNote.id, newText)
                    onHintEditFinished(currentHintNote.id)
                },
                onCollapseHintEdit = {
                    finishHintCardEditing(restoreMainFocus = true)
                },
                onImageClick = onImageClick,
                onGalleryClick = onGalleryClick
            )
        }
    }
}

@Composable
private fun NoteBulletGlyph(
    bulletType: BulletType,
    color: Color
) {
    when (bulletType) {
        BulletType.SQUARE, BulletType.CHECKED -> {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .border(
                        1.5.dp,
                        color,
                        RoundedCornerShape(3.dp)
                    )
            )
        }

        BulletType.BULLET_DOT -> {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color, CircleShape)
            )
        }

        BulletType.STAR -> {
            Canvas(modifier = Modifier.size(18.dp)) {
                val scale = size.width / 18f
                val starPath = Path().apply {
                    moveTo(9f * scale, 0f)
                    lineTo(11.1f * scale, 6.2f * scale)
                    lineTo(17.7f * scale, 6.5f * scale)
                    lineTo(12.6f * scale, 10.6f * scale)
                    lineTo(14.4f * scale, 17.2f * scale)
                    lineTo(9f * scale, 13.4f * scale)
                    lineTo(3.6f * scale, 17.2f * scale)
                    lineTo(5.4f * scale, 10.6f * scale)
                    lineTo(0.3f * scale, 6.5f * scale)
                    lineTo(6.9f * scale, 6.2f * scale)
                    close()
                }
                drawPath(path = starPath, color = color)
            }
        }
    }
}

/**
 * 编辑态输入 `&` 时内嵌展示的历史打卡项目候选卡片（不抢焦点、不收软键盘）。
 * - 默认态：紧凑标签流，点选即补全 `&项目名&`；
 * - 整理态：流式多列标签，左侧回收站点击触发顶栏原位确认删除，按住项目名称 380ms 即可跨行拖拽排序。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CheckInCandidateCard(
    candidates: List<CheckInItemSummary>,
    canManage: Boolean,
    isManageMode: Boolean,
    onToggleManageMode: (Boolean) -> Unit,
    onSelect: (CheckInItemSummary) -> Unit,
    onReorder: (List<String>) -> Unit,
    onDelete: (CheckInItemSummary) -> Unit,
    onDismiss: () -> Unit
) {
    val isEInk = LocalIsEInkTheme.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val headerMutedColor = if (isEInk) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val chipBg = if (isEInk) {
        MaterialTheme.colorScheme.surface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
    }
    val chipBorderColor = if (isEInk) {
        MaterialTheme.colorScheme.outline
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val manageChipBorderColor = if (isEInk) {
        MaterialTheme.colorScheme.outline
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    }
    val hairlineColor = if (isEInk) {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    }
    val dropIndicatorColor = if (isEInk) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.primary
    }

    val orderedItems = remember { mutableStateListOf<CheckInItemSummary>() }
    val itemBounds = remember { mutableStateMapOf<String, Rect>() }
    var flowContainerCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragChipTopLeft by remember { mutableStateOf(Offset.Zero) }
    var dragPointerPos by remember { mutableStateOf(Offset.Zero) }
    var dropTarget by remember { mutableStateOf<CheckInFlowDropTarget?>(null) }
    var pendingDeleteKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(candidates, draggingKey) {
        if (draggingKey == null) {
            orderedItems.clear()
            orderedItems.addAll(candidates)
            val validKeys = candidates.map { it.normalizedName }.toSet()
            itemBounds.keys.retainAll(validKeys)
            if (pendingDeleteKey != null && pendingDeleteKey !in validKeys) {
                pendingDeleteKey = null
            }
        }
    }

    LaunchedEffect(isManageMode) {
        pendingDeleteKey = null
        draggingKey = null
        dropTarget = null
        itemBounds.clear()
    }

    LaunchedEffect(pendingDeleteKey) {
        if (pendingDeleteKey != null) {
            delay(3000L)
            pendingDeleteKey = null
        }
    }

    val pendingDeleteItem = remember(isManageMode, pendingDeleteKey, orderedItems.size) {
        if (!isManageMode || pendingDeleteKey == null) {
            null
        } else {
            orderedItems.firstOrNull { it.normalizedName == pendingDeleteKey }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = 1.dp,
                color = if (isEInk) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(8.dp)
            )
            .focusProperties { canFocus = false }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    if (pendingDeleteKey != null) {
                        pendingDeleteKey = null
                    } else if (isManageMode) {
                        onToggleManageMode(false)
                    }
                }
            )
            .padding(top = 4.dp, bottom = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (pendingDeleteItem != null) {
                Text(
                    text = "移除「${pendingDeleteItem.displayName}」(${pendingDeleteItem.recordCount}次)？",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isEInk) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .focusProperties { canFocus = false }
                        .clickable { pendingDeleteKey = null }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "取消",
                        style = MaterialTheme.typography.labelMedium,
                        color = headerMutedColor,
                        maxLines = 1
                    )
                }
                Spacer(modifier = Modifier.width(2.dp))
                Box(
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (isEInk) {
                                MaterialTheme.colorScheme.surface
                            } else {
                                MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                            }
                        )
                        .border(
                            width = if (isEInk) 1.2.dp else 0.8.dp,
                            color = if (isEInk) {
                                MaterialTheme.colorScheme.outline
                            } else {
                                MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                            },
                            shape = RoundedCornerShape(6.dp)
                        )
                        .focusProperties { canFocus = false }
                        .clickable {
                            val confirmed = pendingDeleteItem
                            pendingDeleteKey = null
                            onDelete(confirmed)
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "确认",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isEInk) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        maxLines = 1
                    )
                }
            } else {
                Text(
                    text = "打卡项目",
                    style = MaterialTheme.typography.labelMedium,
                    color = headerMutedColor,
                    modifier = Modifier.weight(1f),
                    maxLines = 1
                )
                if (isManageMode) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .focusProperties { canFocus = false }
                            .clickable {
                                pendingDeleteKey = null
                                onToggleManageMode(false)
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "完成",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isEInk) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            maxLines = 1
                        )
                    }
                    Spacer(modifier = Modifier.width(2.dp))
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .focusProperties { canFocus = false }
                        .clickable(onClick = onDismiss)
                        .semantics { contentDescription = "关闭打卡项目列表" },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        tint = headerMutedColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        if (!isManageMode) {
            Spacer(modifier = Modifier.height(4.dp))

            val normalGapDp = 6.dp
            val normalGapPx = with(density) { normalGapDp.toPx() }
            val normalScrollState = rememberScrollState()
            val draggingFromIndex = remember(draggingKey, orderedItems.size) {
                draggingKey?.let { dk -> orderedItems.indexOfFirst { it.normalizedName == dk } } ?: -1
            }
            val draggingItem = remember(draggingKey, orderedItems.size) {
                draggingKey?.let { dk -> orderedItems.firstOrNull { it.normalizedName == dk } }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 128.dp)
                    .verticalScroll(normalScrollState, enabled = draggingKey == null)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coords ->
                            flowContainerCoords = coords
                        }
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(normalGapDp),
                        verticalArrangement = Arrangement.spacedBy(normalGapDp)
                    ) {
                        for (item in orderedItems) {
                            key(item.normalizedName) {
                                val isDragging = draggingKey == item.normalizedName
                                val latestItem by rememberUpdatedState(item)
                                val latestOnSelect by rememberUpdatedState(onSelect)
                                val latestOnReorder by rememberUpdatedState(onReorder)
                                val latestOnToggleManageMode by rememberUpdatedState(onToggleManageMode)
                                var chipCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

                                Box(
                                    modifier = Modifier
                                        .onGloballyPositioned { coords ->
                                            chipCoords = coords
                                            val parent = flowContainerCoords
                                            if (parent != null && parent.isAttached && coords.isAttached) {
                                                itemBounds[item.normalizedName] =
                                                    parent.localBoundingBoxOf(coords, clipBounds = false)
                                            }
                                        }
                                        .alpha(if (isDragging) 0.30f else 1f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(chipBg)
                                        .border(
                                            width = if (isEInk) 1.dp else 0.75.dp,
                                            color = chipBorderColor,
                                            shape = RoundedCornerShape(6.dp)
                                        )
                                        .focusProperties { canFocus = false }
                                        .pointerInput(item.normalizedName, canManage, normalGapPx) {
                                            val touchSlop = viewConfiguration.touchSlop
                                            val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
                                            awaitEachGesture {
                                                val down = awaitFirstDown(requireUnconsumed = false)
                                                val downId = down.id
                                                val downPos = down.position
                                                var dragActivated = false

                                                try {
                                                    val preLongPress = withTimeoutOrNull(longPressTimeoutMs) {
                                                        while (true) {
                                                            val event = awaitPointerEvent(PointerEventPass.Main)
                                                            val change = event.changes.firstOrNull { it.id == downId }
                                                                ?: return@withTimeoutOrNull PreLongPressOutcome.Cancelled

                                                            if (event.changes.count { it.pressed } > 1) {
                                                                return@withTimeoutOrNull PreLongPressOutcome.Cancelled
                                                            }

                                                            if (!change.pressed) {
                                                                return@withTimeoutOrNull if (change.isConsumed) {
                                                                    PreLongPressOutcome.Cancelled
                                                                } else {
                                                                    change.consume()
                                                                    PreLongPressOutcome.Tapped(change.position)
                                                                }
                                                            }

                                                            if (change.isConsumed ||
                                                                (change.position - downPos).getDistance() > touchSlop
                                                            ) {
                                                                return@withTimeoutOrNull PreLongPressOutcome.Cancelled
                                                            }
                                                        }
                                                    }

                                                    when (preLongPress) {
                                                        is PreLongPressOutcome.Tapped -> {
                                                            latestOnSelect(latestItem)
                                                            return@awaitEachGesture
                                                        }

                                                        PreLongPressOutcome.Cancelled -> {
                                                            return@awaitEachGesture
                                                        }

                                                        null -> {
                                                            // 过滤子集状态下禁止进入整理或重排，避免覆盖完整排序
                                                            if (!canManage) return@awaitEachGesture

                                                            val chipRect = itemBounds[item.normalizedName]
                                                            val parent = flowContainerCoords
                                                            val cc = chipCoords
                                                            val startPointerInParent = if (
                                                                parent != null && parent.isAttached &&
                                                                cc != null && cc.isAttached
                                                            ) {
                                                                parent.localPositionOf(cc, downPos)
                                                            } else {
                                                                chipRect?.center ?: Offset.Zero
                                                            }

                                                            dragActivated = true
                                                            draggingKey = item.normalizedName
                                                            dragChipTopLeft = chipRect?.topLeft ?: Offset.Zero
                                                            dragPointerPos = startPointerInParent
                                                            dropTarget = null
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)

                                                            var movedBeyondSlop = false
                                                            while (true) {
                                                                val event = awaitPointerEvent(PointerEventPass.Main)
                                                                val change = event.changes.firstOrNull { it.id == downId }
                                                                    ?: break

                                                                if (!change.pressed) {
                                                                    change.consume()
                                                                    val finalInsertIdx = dropTarget?.insertIndex
                                                                    draggingKey = null
                                                                    dropTarget = null
                                                                    dragActivated = false

                                                                    if (!movedBeyondSlop) {
                                                                        // 长按 380ms 原地松手：进入带左侧回收站的整理态
                                                                        latestOnToggleManageMode(true)
                                                                    } else if (finalInsertIdx != null) {
                                                                        // 长按直接拖拽并松手：零跳动完成本次排序并保持在普通点选态
                                                                        val fromIdx = orderedItems.indexOfFirst {
                                                                            it.normalizedName == item.normalizedName
                                                                        }
                                                                        if (fromIdx >= 0) {
                                                                            val targetIdx = (
                                                                                if (finalInsertIdx > fromIdx) {
                                                                                    finalInsertIdx - 1
                                                                                } else {
                                                                                    finalInsertIdx
                                                                                }
                                                                            ).coerceIn(0, orderedItems.lastIndex)
                                                                            if (targetIdx != fromIdx) {
                                                                                val moved = orderedItems.removeAt(fromIdx)
                                                                                orderedItems.add(targetIdx, moved)
                                                                                latestOnReorder(
                                                                                    orderedItems.map { it.normalizedName }
                                                                                )
                                                                            }
                                                                        }
                                                                    }
                                                                    break
                                                                }

                                                                val delta = change.position - change.previousPosition
                                                                if (delta != Offset.Zero) {
                                                                    change.consume()
                                                                    if (orderedItems.size > 1) {
                                                                        dragChipTopLeft += delta
                                                                        dragPointerPos += delta
                                                                        if (!movedBeyondSlop &&
                                                                            (dragPointerPos - startPointerInParent)
                                                                                .getDistance() > touchSlop
                                                                        ) {
                                                                            movedBeyondSlop = true
                                                                        }
                                                                        if (movedBeyondSlop) {
                                                                            val prevInsert = dropTarget?.insertIndex
                                                                            val nextTarget = resolveCheckInFlowDropTarget(
                                                                                items = orderedItems,
                                                                                itemBounds = itemBounds,
                                                                                pointer = dragPointerPos,
                                                                                gapPx = normalGapPx
                                                                            )
                                                                            dropTarget = nextTarget
                                                                            val fromIdx = orderedItems.indexOfFirst {
                                                                                it.normalizedName == item.normalizedName
                                                                            }
                                                                            val nextInsert = nextTarget?.insertIndex
                                                                            if (nextInsert != null &&
                                                                                nextInsert != prevInsert &&
                                                                                nextInsert != fromIdx &&
                                                                                nextInsert != fromIdx + 1
                                                                            ) {
                                                                                haptic.performHapticFeedback(
                                                                                    HapticFeedbackType.TextHandleMove
                                                                                )
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                } finally {
                                                    if (dragActivated && draggingKey == item.normalizedName) {
                                                        draggingKey = null
                                                        dropTarget = null
                                                    }
                                                }
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = item.displayName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // 默认态直接长按拖拽时的竖向落点指示线
                    val activeDrop = dropTarget
                    if (draggingKey != null &&
                        activeDrop != null &&
                        activeDrop.insertIndex != draggingFromIndex &&
                        activeDrop.insertIndex != draggingFromIndex + 1
                    ) {
                        Canvas(
                            modifier = Modifier
                                .matchParentSize()
                                .zIndex(15f)
                        ) {
                            val strokePx = 2.dp.toPx()
                            val x = activeDrop.indicatorX.coerceIn(
                                strokePx,
                                (size.width - strokePx).coerceAtLeast(strokePx)
                            )
                            drawLine(
                                color = dropIndicatorColor,
                                start = Offset(x, activeDrop.indicatorTop),
                                end = Offset(x, activeDrop.indicatorBottom),
                                strokeWidth = strokePx,
                                cap = StrokeCap.Round
                            )
                        }
                    }

                    // 默认态长按浮起预览标签
                    if (draggingItem != null) {
                        Box(
                            modifier = Modifier
                                .zIndex(20f)
                                .offset {
                                    IntOffset(
                                        x = dragChipTopLeft.x.roundToInt(),
                                        y = dragChipTopLeft.y.roundToInt()
                                    )
                                }
                                .graphicsLayer {
                                    scaleX = 1.04f
                                    scaleY = 1.04f
                                    shadowElevation = if (isEInk) 0f else 6.dp.toPx()
                                    shape = RoundedCornerShape(6.dp)
                                    clip = true
                                }
                                .background(MaterialTheme.colorScheme.surface)
                                .border(
                                    width = if (isEInk) 1.5.dp else 1.dp,
                                    color = dropIndicatorColor,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = draggingItem.displayName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        } else {
            Spacer(modifier = Modifier.height(2.dp))
            HorizontalDivider(
                thickness = 0.5.dp,
                color = hairlineColor,
                modifier = Modifier.padding(horizontal = 10.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))

            val manageGapDp = 9.dp
            val manageGapPx = with(density) { manageGapDp.toPx() }
            val manageScrollState = rememberScrollState()
            val canDragReorder = orderedItems.size > 1
            val draggingFromIndex = remember(draggingKey, orderedItems.size) {
                draggingKey?.let { dk -> orderedItems.indexOfFirst { it.normalizedName == dk } } ?: -1
            }
            val draggingItem = remember(draggingKey, orderedItems.size) {
                draggingKey?.let { dk -> orderedItems.firstOrNull { it.normalizedName == dk } }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(manageScrollState, enabled = draggingKey == null)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coords ->
                            flowContainerCoords = coords
                        }
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(manageGapDp),
                        verticalArrangement = Arrangement.spacedBy(manageGapDp)
                    ) {
                        for (item in orderedItems) {
                            key(item.normalizedName) {
                                val isDragging = draggingKey == item.normalizedName
                                val isPendingDelete = pendingDeleteKey == item.normalizedName
                                var nameBoxCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

                                Row(
                                    modifier = Modifier
                                        .onGloballyPositioned { coords ->
                                            val parent = flowContainerCoords
                                            if (parent != null && parent.isAttached && coords.isAttached) {
                                                itemBounds[item.normalizedName] =
                                                    parent.localBoundingBoxOf(coords, clipBounds = false)
                                            }
                                        }
                                        .alpha(if (isDragging) 0.30f else 1f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(
                                            when {
                                                isPendingDelete && !isEInk ->
                                                    MaterialTheme.colorScheme.error.copy(alpha = 0.08f)
                                                else -> chipBg
                                            }
                                        )
                                        .border(
                                            width = when {
                                                isPendingDelete && isEInk -> 1.5.dp
                                                isPendingDelete -> 1.dp
                                                isEInk -> 1.dp
                                                else -> 0.85.dp
                                            },
                                            color = when {
                                                isPendingDelete && isEInk -> MaterialTheme.colorScheme.outline
                                                isPendingDelete -> MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
                                                else -> manageChipBorderColor
                                            },
                                            shape = RoundedCornerShape(6.dp)
                                        ),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // 左侧回收站图标：独立点击区触发顶栏原位确认删除，不参与拖拽
                                    Box(
                                        modifier = Modifier
                                            .focusProperties { canFocus = false }
                                            .clickable {
                                                pendingDeleteKey = if (isPendingDelete) {
                                                    null
                                                } else {
                                                    item.normalizedName
                                                }
                                            }
                                            .padding(start = 7.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                                            .semantics { contentDescription = "删除打卡项目${item.displayName}" },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        DeleteTrashIcon(
                                            color = when {
                                                isPendingDelete && !isEInk -> MaterialTheme.colorScheme.error
                                                isEInk -> MaterialTheme.colorScheme.onSurface
                                                else -> headerMutedColor
                                            },
                                            strokeWidthDp = 1.55f,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .width(0.5.dp)
                                            .height(13.dp)
                                            .background(hairlineColor)
                                    )

                                    // 项目名称区域：长按 380ms（全局统一时长）后跨行拖拽排序
                                    Box(
                                        modifier = Modifier
                                            .focusProperties { canFocus = false }
                                            .onGloballyPositioned { coords ->
                                                nameBoxCoords = coords
                                            }
                                            .then(
                                                if (canDragReorder) {
                                                    Modifier.pointerInput(item.normalizedName, manageGapPx) {
                                                        detectDragGesturesAfterLongPress(
                                                            onDragStart = { localOffset ->
                                                                val chipRect = itemBounds[item.normalizedName]
                                                                    ?: return@detectDragGesturesAfterLongPress
                                                                val parent = flowContainerCoords
                                                                val nc = nameBoxCoords
                                                                val pointerInParent = if (
                                                                    parent != null && parent.isAttached &&
                                                                    nc != null && nc.isAttached
                                                                ) {
                                                                    parent.localPositionOf(nc, localOffset)
                                                                } else {
                                                                    chipRect.center
                                                                }
                                                                pendingDeleteKey = null
                                                                draggingKey = item.normalizedName
                                                                dragChipTopLeft = chipRect.topLeft
                                                                dragPointerPos = pointerInParent
                                                                dropTarget = resolveCheckInFlowDropTarget(
                                                                    items = orderedItems,
                                                                    itemBounds = itemBounds,
                                                                    pointer = pointerInParent,
                                                                    gapPx = manageGapPx
                                                                )
                                                                haptic.performHapticFeedback(
                                                                    HapticFeedbackType.LongPress
                                                                )
                                                            },
                                                            onDrag = { change, dragAmount ->
                                                                change.consume()
                                                                dragChipTopLeft += dragAmount
                                                                dragPointerPos += dragAmount
                                                                val prevInsert = dropTarget?.insertIndex
                                                                val nextTarget = resolveCheckInFlowDropTarget(
                                                                    items = orderedItems,
                                                                    itemBounds = itemBounds,
                                                                    pointer = dragPointerPos,
                                                                    gapPx = manageGapPx
                                                                )
                                                                dropTarget = nextTarget
                                                                val fromIdx = orderedItems.indexOfFirst {
                                                                    it.normalizedName == item.normalizedName
                                                                }
                                                                val nextInsert = nextTarget?.insertIndex
                                                                if (nextInsert != null &&
                                                                    nextInsert != prevInsert &&
                                                                    nextInsert != fromIdx &&
                                                                    nextInsert != fromIdx + 1
                                                                ) {
                                                                    haptic.performHapticFeedback(
                                                                        HapticFeedbackType.TextHandleMove
                                                                    )
                                                                }
                                                            },
                                                            onDragEnd = {
                                                                val fromIdx = orderedItems.indexOfFirst {
                                                                    it.normalizedName == item.normalizedName
                                                                }
                                                                val insertIdx = dropTarget?.insertIndex
                                                                draggingKey = null
                                                                dropTarget = null
                                                                if (fromIdx >= 0 && insertIdx != null) {
                                                                    val targetIdx = (
                                                                        if (insertIdx > fromIdx) {
                                                                            insertIdx - 1
                                                                        } else {
                                                                            insertIdx
                                                                        }
                                                                    ).coerceIn(0, orderedItems.lastIndex)
                                                                    if (targetIdx != fromIdx) {
                                                                        val moved = orderedItems.removeAt(fromIdx)
                                                                        orderedItems.add(targetIdx, moved)
                                                                        onReorder(orderedItems.map { it.normalizedName })
                                                                    }
                                                                }
                                                            },
                                                            onDragCancel = {
                                                                draggingKey = null
                                                                dropTarget = null
                                                            }
                                                        )
                                                    }
                                                } else {
                                                    Modifier
                                                }
                                            )
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                onClick = {
                                                    if (pendingDeleteKey != null) {
                                                        pendingDeleteKey = null
                                                    }
                                                }
                                            )
                                            .padding(start = 7.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)
                                    ) {
                                        Text(
                                            text = item.displayName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 拖动过程中的竖向插入落点指示线（避免流式布局实时折行抖动）
                    val activeDrop = dropTarget
                    if (draggingKey != null &&
                        activeDrop != null &&
                        activeDrop.insertIndex != draggingFromIndex &&
                        activeDrop.insertIndex != draggingFromIndex + 1
                    ) {
                        Canvas(
                            modifier = Modifier
                                .matchParentSize()
                                .zIndex(15f)
                        ) {
                            val strokePx = 2.dp.toPx()
                            val x = activeDrop.indicatorX.coerceIn(strokePx, (size.width - strokePx).coerceAtLeast(strokePx))
                            drawLine(
                                color = dropIndicatorColor,
                                start = Offset(x, activeDrop.indicatorTop),
                                end = Offset(x, activeDrop.indicatorBottom),
                                strokeWidth = strokePx,
                                cap = StrokeCap.Round
                            )
                        }
                    }

                    // 拖动中的浮起预览标签
                    if (draggingItem != null) {
                        Row(
                            modifier = Modifier
                                .zIndex(20f)
                                .offset {
                                    IntOffset(
                                        x = dragChipTopLeft.x.roundToInt(),
                                        y = dragChipTopLeft.y.roundToInt()
                                    )
                                }
                                .graphicsLayer {
                                    scaleX = 1.03f
                                    scaleY = 1.03f
                                    shadowElevation = if (isEInk) 0f else 6.dp.toPx()
                                    shape = RoundedCornerShape(6.dp)
                                    clip = true
                                }
                                .background(MaterialTheme.colorScheme.surface)
                                .border(
                                    width = if (isEInk) 1.5.dp else 1.dp,
                                    color = dropIndicatorColor,
                                    shape = RoundedCornerShape(6.dp)
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier.padding(start = 7.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                DeleteTrashIcon(
                                    color = if (isEInk) MaterialTheme.colorScheme.onSurface else headerMutedColor,
                                    strokeWidthDp = 1.55f,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .width(0.5.dp)
                                    .height(13.dp)
                                    .background(hairlineColor)
                            )
                            Box(
                                modifier = Modifier.padding(start = 7.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)
                            ) {
                                Text(
                                    text = draggingItem.displayName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class CheckInFlowDropTarget(
    val insertIndex: Int,
    val indicatorX: Float,
    val indicatorTop: Float,
    val indicatorBottom: Float
)

private fun resolveCheckInFlowDropTarget(
    items: List<CheckInItemSummary>,
    itemBounds: Map<String, Rect>,
    pointer: Offset,
    gapPx: Float
): CheckInFlowDropTarget? {
    val entries = items.mapIndexedNotNull { idx, item ->
        itemBounds[item.normalizedName]?.let { rect -> idx to rect }
    }
    if (entries.isEmpty()) return null

    val rows = mutableListOf<MutableList<Pair<Int, Rect>>>()
    for (entry in entries) {
        val currentRow = rows.lastOrNull()
        if (currentRow == null) {
            rows.add(mutableListOf(entry))
        } else {
            val rowAnchor = currentRow.first().second
            if (abs(entry.second.center.y - rowAnchor.center.y) <= rowAnchor.height * 0.55f) {
                currentRow.add(entry)
            } else {
                rows.add(mutableListOf(entry))
            }
        }
    }

    val targetRow = rows.minByOrNull { row ->
        val rowTop = row.minOf { it.second.top }
        val rowBottom = row.maxOf { it.second.bottom }
        when {
            pointer.y < rowTop -> rowTop - pointer.y
            pointer.y > rowBottom -> pointer.y - rowBottom
            else -> 0f
        }
    } ?: return null

    val rowTop = targetRow.minOf { it.second.top }
    val rowBottom = targetRow.maxOf { it.second.bottom }
    val halfGap = gapPx * 0.5f

    for (pos in targetRow.indices) {
        val (idx, rect) = targetRow[pos]
        if (pointer.x < rect.center.x) {
            val lineX = if (pos == 0) {
                (rect.left - halfGap).coerceAtLeast(1f)
            } else {
                (targetRow[pos - 1].second.right + rect.left) * 0.5f
            }
            return CheckInFlowDropTarget(
                insertIndex = idx,
                indicatorX = lineX,
                indicatorTop = rowTop,
                indicatorBottom = rowBottom
            )
        }
    }

    val lastEntry = targetRow.last()
    return CheckInFlowDropTarget(
        insertIndex = lastEntry.first + 1,
        indicatorX = lastEntry.second.right + halfGap,
        indicatorTop = rowTop,
        indicatorBottom = rowBottom
    )
}

/**
 * 打卡项目闭合标记 `&项目名&` 后内嵌展示的统计对比卡片：
 * - 仅展示聚合统计数值，不列历次明细；
 * - 总跨度 > 30 天时展示「近7天」「近30天」「全部」三组；8~30 天时展示「近7天」「近N天」两组；≤ 7 天时仅展示「近N天」一行以避免重复；
 * - 不抢输入框焦点，用户在标记符后继续录入数值时立即自动消失。
 */
private data class PendingCheckInInsert(
    val anchorOffset: Int,
    val block: String
)

private fun insertCheckInStatsBelowLine(
    value: TextFieldValue,
    anchorOffset: Int,
    statsBlock: String
): TextFieldValue {
    if (statsBlock.isBlank()) return value
    val text = value.text
    val safeAnchor = anchorOffset.coerceIn(0, text.length)
    val lineEnd = text.indexOf('\n', safeAnchor).let { if (it < 0) text.length else it }
    val inserted = "\n$statsBlock"
    val updatedText = text.substring(0, lineEnd) + inserted + text.substring(lineEnd)
    val delta = inserted.length
    val newSelStart = if (value.selection.start > lineEnd) {
        (value.selection.start + delta).coerceIn(0, updatedText.length)
    } else {
        value.selection.start.coerceIn(0, updatedText.length)
    }
    val newSelEnd = if (value.selection.end > lineEnd) {
        (value.selection.end + delta).coerceIn(0, updatedText.length)
    } else {
        value.selection.end.coerceIn(0, updatedText.length)
    }
    val newComp = value.composition?.let { comp ->
        val cStart = if (comp.start > lineEnd) (comp.start + delta).coerceIn(0, updatedText.length) else comp.start
        val cEnd = if (comp.end > lineEnd) (comp.end + delta).coerceIn(0, updatedText.length) else comp.end
        TextRange(cStart, cEnd)
    }
    return TextFieldValue(
        text = updatedText,
        selection = TextRange(newSelStart, newSelEnd),
        composition = newComp
    )
}

@Composable
private fun CheckInStatsCard(
    itemName: String,
    comparisonStats: CheckInComparisonStats?,
    onDismiss: () -> Unit
) {
    val isEInk = LocalIsEInkTheme.current
    val mutedColor = if (isEInk) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val dividerColor = if (isEInk) {
        MaterialTheme.colorScheme.outline
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = 1.dp,
                color = dividerColor,
                shape = RoundedCornerShape(8.dp)
            )
            .focusProperties { canFocus = false }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(top = 4.dp, bottom = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = itemName,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .focusProperties { canFocus = false }
                    .clickable(onClick = onDismiss)
                    .semantics { contentDescription = "关闭打卡统计" },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = mutedColor,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        if (comparisonStats == null) {
            Text(
                text = "首次记录，继续输入数值即可",
                style = MaterialTheme.typography.bodySmall,
                color = mutedColor,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 2.dp)
            )
        } else {
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "区间",
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedColor,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.weight(1.2f)
                )
                Text(
                    text = "均值",
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedColor,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.weight(1.1f)
                )
                Text(
                    text = "频率(次数)",
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedColor,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.weight(1.3f)
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                thickness = 0.6.dp,
                color = dividerColor.copy(alpha = if (isEInk) 1f else 0.7f)
            )

            val showRecent30Row =
                comparisonStats.recent30Days.spanDays > comparisonStats.recent7Days.spanDays
            val showAllTimeRow =
                comparisonStats.allTime.spanDays > comparisonStats.recent30Days.spanDays
            val avgDecimalPlaces = CheckInEngine.resolveConsistentDecimalPlaces(
                buildList {
                    add(comparisonStats.recent7Days.averageValue)
                    if (showRecent30Row) add(comparisonStats.recent30Days.averageValue)
                    if (showAllTimeRow) add(comparisonStats.allTime.averageValue)
                }
            )

            CheckInPeriodStatsRow(
                periodLabel = "近${comparisonStats.recent7Days.spanDays}天",
                stats = comparisonStats.recent7Days,
                avgDecimalPlaces = avgDecimalPlaces,
                mutedColor = mutedColor
            )

            if (showRecent30Row) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    thickness = 0.5.dp,
                    color = dividerColor.copy(alpha = if (isEInk) 0.7f else 0.45f)
                )

                CheckInPeriodStatsRow(
                    periodLabel = "近${comparisonStats.recent30Days.spanDays}天",
                    stats = comparisonStats.recent30Days,
                    avgDecimalPlaces = avgDecimalPlaces,
                    mutedColor = mutedColor
                )
            }

            if (showAllTimeRow) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    thickness = 0.5.dp,
                    color = dividerColor.copy(alpha = if (isEInk) 0.7f else 0.45f)
                )

                CheckInPeriodStatsRow(
                    periodLabel = "全部(${comparisonStats.allTime.spanDays}天)",
                    stats = comparisonStats.allTime,
                    avgDecimalPlaces = avgDecimalPlaces,
                    mutedColor = mutedColor
                )
            }

            if (comparisonStats.allTime.excludedUnitMismatchCount > 0) {
                Text(
                    text = "另有 ${comparisonStats.allTime.excludedUnitMismatchCount} 条不同单位记录未计入均值",
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedColor,
                    modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun CheckInPeriodStatsRow(
    periodLabel: String,
    stats: CheckInPeriodStats,
    avgDecimalPlaces: Int,
    mutedColor: Color
) {
    val valueColor = MaterialTheme.colorScheme.onSurface
    val avgText = stats.averageValue?.let { avg ->
        "${CheckInEngine.formatNumericValue(avg, avgDecimalPlaces)}${stats.displayUnit}"
    } ?: "—"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = periodLabel,
            style = MaterialTheme.typography.bodySmall,
            color = mutedColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.2f)
        )
        Text(
            text = avgText,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = valueColor,
            textAlign = TextAlign.End,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.1f)
        )
        Column(
            modifier = Modifier.weight(1.3f),
            horizontalAlignment = Alignment.End
        ) {
            Text(
                text = "${stats.frequencyPercent}%(${stats.recordCount}次)",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = valueColor,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            if (stats.activeDays > 0 && stats.activeDays != stats.recordCount) {
                Text(
                    text = "${stats.activeDays}天",
                    style = MaterialTheme.typography.labelSmall,
                    color = mutedColor,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/**
 * 笔记编辑态下内联展示的关键字即时提示卡片：
 * - 紧贴当前编辑笔记的工具栏下方，不抢焦点；
 * - 多条命中时支持右上角 ‹ 1/N › 循环翻页与卡片区域左右滑动切页；
 * - 与主界面操作逻辑统一：多行提示单击在 3 行预览与展开态间切换，长按原地松手于长按处落光标原地编辑。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KeywordHintCard(
    hintNote: NoteEntity,
    pageIndex: Int,
    totalPages: Int,
    displayDateFormatter: DateTimeFormatter,
    isExpanded: Boolean,
    isEditingHint: Boolean,
    isBrowseMode: Boolean = false,
    onLookupWord: (String) -> Unit = {},
    onNavigatePage: (Int) -> Unit,
    onDismiss: () -> Unit,
    onBulletClick: () -> Unit,
    onBulletLongClick: () -> Unit,
    onToggleExpand: (Boolean) -> Unit,
    onEnterEdit: () -> Unit,
    onContentChange: (String) -> Unit,
    onTaskToggle: (String) -> Unit,
    onCollapseHintEdit: () -> Unit,
    onImageClick: (String) -> Unit,
    onGalleryClick: (List<NoteImageAttachment>, Int) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val bulletColor = actionMutedColor(eInkStrong = true)
    val bodyLineHeight = MaterialTheme.typography.bodyLarge.lineHeight
    val hintFocusRequester = remember { FocusRequester() }
    val cardInteractionSource = remember { MutableInteractionSource() }

    val hintAttachments = remember(hintNote.attachmentsJson) {
        NoteImageStore.parseAttachments(hintNote.attachmentsJson)
    }

    var firstLineHeightPx by remember(hintNote.id) { mutableStateOf(0f) }
    var isPreviewOverflow by remember(hintNote.id, hintNote.content) { mutableStateOf(false) }

    val lines = remember(hintNote.content) { hintNote.content.split('\n') }
    val hasMoreThan3Paragraphs = lines.size > 3
    val hasLocalImage = remember(hintNote.content) { NoteImageStore.containsLocalImage(hintNote.content) }
    val isTruncatedPreview = !isExpanded && (hasMoreThan3Paragraphs || isPreviewOverflow || hasLocalImage || hintAttachments.isNotEmpty())

    val firstLineHeightDp = with(density) { firstLineHeightPx.toDp() }
    val bulletVerticalOffset = if (firstLineHeightPx > 0f) {
        (firstLineHeightDp - 28.dp) / 2
    } else {
        0.dp
    }

    val hintHitTester = remember(hintNote.id, isExpanded, hintNote.content, hintNote.attachmentsJson) { MarkdownHitTester() }
    var hintContentCoords by remember(hintNote.id) { mutableStateOf<LayoutCoordinates?>(null) }
    var isHintLongPressReady by remember(hintNote.id, isEditingHint) { mutableStateOf(false) }
    var pendingHintTapCursorOffset by remember(hintNote.id) { mutableStateOf<Int?>(null) }
    val latestHintExpanded = rememberUpdatedState(isExpanded)
    val latestHintTruncated = rememberUpdatedState(isTruncatedPreview)
    val latestHintContent = rememberUpdatedState(hintNote.content)
    val latestHintAttachments = rememberUpdatedState(hintAttachments)
    val latestHintHitTester = rememberUpdatedState(hintHitTester)

    var hintEditValue by remember(hintNote.id, isEditingHint) {
        val initialCursor = if (isEditingHint) {
            (pendingHintTapCursorOffset ?: hintNote.content.length).coerceIn(0, hintNote.content.length)
        } else {
            hintNote.content.length
        }
        mutableStateOf(
            TextFieldValue(
                hintNote.content,
                selection = TextRange(initialCursor)
            )
        )
    }
    LaunchedEffect(isEditingHint) {
        if (!isEditingHint) {
            pendingHintTapCursorOffset = null
        }
    }

    LaunchedEffect(isEditingHint, hintNote.id) {
        if (isEditingHint) {
            withFrameNanos { }
            runCatching { hintFocusRequester.requestFocus() }
        }
    }

    val formattedDate = remember(hintNote.dateString, displayDateFormatter) {
        runCatching {
            LocalDate.parse(hintNote.dateString).format(displayDateFormatter)
        }.getOrDefault(hintNote.dateString)
    }

    val isEInkHint = LocalIsEInkTheme.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = 1.dp,
                color = if (isEInkHint) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(8.dp)
            )
            // 吸收卡片空白区域点击，防止误触外层关闭主编辑器的逻辑。
            .clickable(
                interactionSource = cardInteractionSource,
                indication = null,
                onClick = {}
            )
            .then(
                if (!isEditingHint && totalPages > 1) {
                    Modifier.pointerInput(hintNote.id, totalPages, pageIndex) {
                        var totalHorizontalDrag = 0f
                        val swipeThreshold = with(density) { 48.dp.toPx() }
                        detectHorizontalDragGestures(
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                totalHorizontalDrag += dragAmount
                            },
                            onDragEnd = {
                                when {
                                    totalHorizontalDrag <= -swipeThreshold -> onNavigatePage(1)
                                    totalHorizontalDrag >= swipeThreshold -> onNavigatePage(-1)
                                }
                                totalHorizontalDrag = 0f
                            },
                            onDragCancel = {
                                totalHorizontalDrag = 0f
                            }
                        )
                    }
                } else {
                    Modifier
                }
            )
            .padding(top = 4.dp, bottom = 8.dp)
    ) {
        // 卡片顶栏：“提示” + 淡化日期 + 多条翻页符号（仅 >1 条显示）+ 关闭按钮
        // 右侧留 10.dp 内边距 + 28.dp 关闭热区，使 × 中心位于卡片右边距 24.dp 处，
        // 与下方原地编辑栏（48.dp IconButton，中心距右边 24.dp）及上方主编辑栏收起符号完全垂直对齐。
        val headerMutedColor = if (isEInkHint) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "提示",
                maxLines = 1,
                softWrap = false,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = headerMutedColor
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = formattedDate,
                maxLines = 1,
                softWrap = false,
                style = MaterialTheme.typography.labelSmall,
                color = headerMutedColor
            )
            Spacer(modifier = Modifier.weight(1f))

            if (totalPages > 1) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { onNavigatePage(-1) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "‹",
                        style = MaterialTheme.typography.titleMedium,
                        color = headerMutedColor
                    )
                }
                Text(
                    text = "${pageIndex + 1}/$totalPages",
                    maxLines = 1,
                    softWrap = false,
                    style = MaterialTheme.typography.labelSmall,
                    color = headerMutedColor
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { onNavigatePage(1) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "›",
                        style = MaterialTheme.typography.titleMedium,
                        color = headerMutedColor
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "关闭提示",
                    tint = actionMutedColor(),
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, bottom = 6.dp)
                .height(0.5.dp)
                .background(
                    if (isEInkHint) MaterialTheme.colorScheme.outlineVariant
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
                )
        )

        // 卡片内单条笔记区：左侧符号 + 右侧正文（与主界面操作逻辑保持一致）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp),
            verticalAlignment = Alignment.Top
        ) {
            val hintBulletInteractionSource = remember(isBrowseMode) { MutableInteractionSource() }
            val latestHintBrowseMode = rememberUpdatedState(isBrowseMode)
            val latestHintBulletClick = rememberUpdatedState(onBulletClick)
            val latestHintBulletLongClick = rememberUpdatedState(onBulletLongClick)
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .offset(y = bulletVerticalOffset)
                    .clip(RoundedCornerShape(4.dp))
                    .then(
                        if (isBrowseMode) {
                            Modifier.combinedClickable(
                                interactionSource = hintBulletInteractionSource,
                                indication = null,
                                onClick = {},
                                onLongClick = { latestHintBulletLongClick.value() }
                            )
                        } else {
                            Modifier.combinedClickable(
                                onClick = {
                                    if (!latestHintBrowseMode.value) {
                                        latestHintBulletClick.value()
                                    }
                                },
                                onLongClick = { latestHintBulletLongClick.value() }
                            )
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                NoteBulletGlyph(
                    bulletType = hintNote.bulletType,
                    color = if (isEInkHint) MaterialTheme.colorScheme.onSurface else bulletColor
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (!isEditingHint && isHintLongPressReady && !isEInkHint) {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                        } else {
                            Color.Transparent
                        }
                    )
                    .then(
                        if (!isEditingHint && isHintLongPressReady && isEInkHint) {
                            Modifier.border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outline,
                                shape = RoundedCornerShape(6.dp)
                            )
                        } else {
                            Modifier
                        }
                    )
                    .then(
                        if (!isEditingHint) {
                            Modifier
                                .onGloballyPositioned { hintContentCoords = it }
                                .noteBrowseGestures(
                                    key = hintNote.id,
                                    canDrag = false,
                                    onLongPressReadyChanged = { ready ->
                                        isHintLongPressReady = ready
                                    },
                                    onTap = { tapLocalOffset ->
                                        if (latestHintExpanded.value) {
                                            val clickedAttIdx = latestHintHitTester.value.findAttachmentIndexAt(
                                                hintContentCoords,
                                                tapLocalOffset
                                            )
                                            if (clickedAttIdx != null && latestHintAttachments.value.isNotEmpty()) {
                                                onGalleryClick(latestHintAttachments.value, clickedAttIdx)
                                            } else {
                                                val clickedImage = latestHintHitTester.value.findImageAt(
                                                    hintContentCoords,
                                                    tapLocalOffset
                                                )
                                                if (clickedImage != null) {
                                                    onImageClick(clickedImage)
                                                } else {
                                                    val taskIdx = latestHintHitTester.value.findTaskToggleIndexAt(
                                                        hintContentCoords,
                                                        tapLocalOffset
                                                    )
                                                    val toggled = taskIdx?.let {
                                                        NoteTextFormatting.applyTaskToggle(latestHintContent.value, it)
                                                    }
                                                    if (toggled != null) {
                                                        onTaskToggle(toggled)
                                                    } else {
                                                        val url = latestHintHitTester.value.findLinkAt(
                                                            hintContentCoords,
                                                            tapLocalOffset
                                                        )
                                                        if (url != null) {
                                                            openSafeMarkdownUrl(context, url)
                                                        } else {
                                                            onToggleExpand(false)
                                                        }
                                                    }
                                                }
                                            }
                                        } else if (latestHintTruncated.value) {
                                            onToggleExpand(true)
                                        } else {
                                            val taskIdx = latestHintHitTester.value.findTaskToggleIndexAt(
                                                hintContentCoords,
                                                tapLocalOffset
                                            )
                                            val toggled = taskIdx?.let {
                                                NoteTextFormatting.applyTaskToggle(latestHintContent.value, it)
                                            }
                                            if (toggled != null) {
                                                onTaskToggle(toggled)
                                            } else {
                                                val url = latestHintHitTester.value.findLinkAt(
                                                    hintContentCoords,
                                                    tapLocalOffset
                                                )
                                                if (url != null) {
                                                    openSafeMarkdownUrl(context, url)
                                                }
                                            }
                                        }
                                    },
                                    onLongPressEdit = { pressLocalOffset ->
                                        if (isBrowseMode) {
                                            val lookupTarget = latestHintHitTester.value.findLookupWordAt(
                                                containerCoords = hintContentCoords,
                                                localInContainer = pressLocalOffset
                                            )
                                            if (!lookupTarget.isNullOrBlank()) {
                                                onLookupWord(lookupTarget)
                                            }
                                        } else {
                                            val rawOffset = latestHintHitTester.value.findRawOffsetAt(
                                                containerCoords = hintContentCoords,
                                                localInContainer = pressLocalOffset,
                                                fallbackLength = latestHintContent.value.length
                                            )
                                            pendingHintTapCursorOffset = rawOffset
                                            onEnterEdit()
                                        }
                                    }
                                )
                        } else {
                            Modifier
                        }
                    )
            ) {
                val hintFormatPalette = rememberNoteFormatPalette()
                val hintParagraphStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                    lineHeight = bodyLineHeight
                )
                val hintVisualTransformation = rememberNoteVisualTransformation(
                    baseTextStyle = hintParagraphStyle,
                    palette = hintFormatPalette
                )
                if (!isEditingHint) {
                    if (isExpanded) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 10.dp)
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (hintNote.content.isNotBlank() || hintAttachments.isEmpty()) {
                                    MarkdownExpandedContent(
                                        noteId = hintNote.id,
                                        content = hintNote.content,
                                        baseTextStyle = hintParagraphStyle,
                                        onFirstLineHeightMeasured = { h -> firstLineHeightPx = h },
                                        hitTester = hintHitTester,
                                        onToggleTask = onTaskToggle,
                                        visualTransformation = hintVisualTransformation,
                                        palette = hintFormatPalette
                                    )
                                }
                                if (hintAttachments.isNotEmpty()) {
                                    if (hintNote.content.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }
                                    BrowseAttachmentGrid(
                                        noteId = hintNote.id,
                                        attachments = hintAttachments,
                                        fallbackRawOffset = hintNote.content.length,
                                        hitTester = hintHitTester,
                                        isFirstVisualBlock = hintNote.content.isBlank(),
                                        onFirstLineHeightMeasured = { h -> firstLineHeightPx = h }
                                    )
                                }
                            }
                        }
                    } else {
                        // 默认最多展开 3 行；保留有序/无序列表原样符号与悬挂缩进。
                        val emptyFallback = when {
                            hintAttachments.any { it.isVideo } -> "[视频]"
                            hintAttachments.size == 1 -> "[图片]"
                            hintAttachments.size > 1 -> "[${hintAttachments.size} 张图片]"
                            else -> " "
                        }
                        MarkdownPreviewText(
                            content = hintNote.content,
                            maxLines = 3,
                            textStyle = hintParagraphStyle,
                            modifier = Modifier.padding(end = 10.dp),
                            emptyPlaceholder = emptyFallback,
                            onFirstLineHeightMeasured = { h -> firstLineHeightPx = h },
                            onOverflowChanged = { overflow -> isPreviewOverflow = overflow },
                            hitTester = hintHitTester
                        )
                    }
                } else {
                    val hintSmartSelectionController = remember(hintNote.id, isEditingHint) {
                        SmartSelectionController()
                    }
                    var hintEditTextLayout by remember(hintNote.id, isEditingHint) {
                        mutableStateOf<TextLayoutResult?>(null)
                    }
                    val formattedHintEdit = hintVisualTransformation.format(hintEditValue.text)
                    hintSmartSelectionController.offsetMapping = formattedHintEdit.offsetMapping
                    BasicTextField(
                        value = hintEditValue,
                        onValueChange = { incoming ->
                            val smartAdjusted = hintSmartSelectionController.adjustIncomingValue(
                                previous = hintEditValue,
                                incoming = incoming
                            )
                            val newValue = NoteTextFormatting.applyListAutoContinuation(
                                previous = hintEditValue,
                                incoming = smartAdjusted
                            )
                            val textChanged = newValue.text != hintEditValue.text
                            hintEditValue = newValue
                            if (textChanged) {
                                onContentChange(newValue.text)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(hintFocusRequester),
                        textStyle = hintParagraphStyle,
                        visualTransformation = hintVisualTransformation,
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        onTextLayout = { layout ->
                            hintEditTextLayout = layout
                            hintSmartSelectionController.layout = layout
                            if (layout.lineCount > 0) {
                                firstLineHeightPx =
                                    layout.getLineBottom(0) - layout.getLineTop(0)
                            }
                        },
                        keyboardOptions = KeyboardOptions.Default,
                        keyboardActions = KeyboardActions.Default,
                        decorationBox = { innerTextField ->
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(end = 10.dp)
                                        .heightIn(max = 220.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .drawNoteDecorations(
                                                formatted = formattedHintEdit,
                                                textLayout = hintEditTextLayout,
                                                palette = hintFormatPalette
                                            )
                                            .smartSelectionObserver(
                                                key = hintNote.id,
                                                controller = hintSmartSelectionController,
                                                currentValue = hintEditValue,
                                                onSelectionChange = { newSelection ->
                                                    hintEditValue = hintEditValue.copy(
                                                        selection = newSelection
                                                    )
                                                }
                                            )
                                    ) {
                                        innerTextField()
                                    }
                                }
                                val hasHintQuickPasteClip = rememberCanShowQuickPaste(enabled = isEditingHint)
                                val canShowHintQuickPaste = hasHintQuickPasteClip &&
                                    hintEditValue.selection.collapsed
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(end = 2.dp),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (canShowHintQuickPaste) {
                                        IconButton(
                                            onClick = {
                                                val pasted = ClipboardPasteTracker.readAndConsumeText(context)
                                                if (pasted != null) {
                                                    val newValue = insertPastedTextAtCursor(hintEditValue, pasted)
                                                    hintEditValue = newValue
                                                    onContentChange(newValue.text)
                                                }
                                            },
                                            modifier = Modifier
                                                .width(38.dp)
                                                .height(44.dp)
                                                .focusProperties { canFocus = false }
                                                .semantics { contentDescription = "粘贴剪贴板内容" }
                                        ) {
                                            PasteClipboardIcon(
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                strokeWidthDp = 1.75f,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                    EditorActionButton(
                                        symbol = EditorActionSymbol.Collapse,
                                        contentDescription = "收起编辑",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        onClick = onCollapseHintEdit
                                    )
                                }
                            }
                        }
                    )
                }
            }
        }
    }
}

private data class TodayStarProjection(
    val visibleNotes: List<NoteEntity>,
    val hiddenStarCount: Int,
    val totalStarCount: Int,
    val foldAnchorNoteId: Long?
)

/**
 * 今天待复习五角星笔记的极轻折叠提示行：
 * 无边框无底色，左侧与笔记正文严格对齐，点击可临时展开或收起今天其余待复习星标。
 */
@Composable
private fun TodayStarFoldToggleRow(
    modifier: Modifier = Modifier,
    expanded: Boolean,
    hiddenCount: Int,
    onClick: () -> Unit
) {
    val mutedColor = actionMutedColor()
    val label = if (expanded) "收起待复习" else "还有 $hiddenCount 条待复习"

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(modifier = Modifier.width(36.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = mutedColor,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 2.dp, vertical = 4.dp)
        )
    }
}

/**
 * 日期浏览模式下位于最后一条笔记下方的新增笔记提示条。
 * 视觉区域与单行笔记正文严格对齐，采用低透明度正文色作为背景与加号颜色。
 */
@Composable
private fun AddNoteHintRow(
    onClick: () -> Unit
) {
    val isEInk = LocalIsEInkTheme.current
    val hintBaseColor = MaterialTheme.colorScheme.onSurface
    val hintBackgroundColor = if (isEInk) {
        MaterialTheme.colorScheme.surface
    } else {
        hintBaseColor.copy(alpha = 0.06f)
    }
    val hintIconColor = actionMutedColor(eInkStrong = true)
    val bodyLineHeight = MaterialTheme.typography.bodyLarge.lineHeight

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top
    ) {
        // 左侧占位宽度（28dp 项目符号槽 + 8dp 间距）与 BulletNoteRow 保持一致，确保覆盖区域与正文完全对齐。
        Spacer(modifier = Modifier.width(36.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(6.dp))
                .background(hintBackgroundColor)
                .then(
                    if (isEInk) {
                        Modifier.border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            shape = RoundedCornerShape(6.dp)
                        )
                    } else {
                        Modifier
                    }
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            // 使用与单行笔记正文完全一致的空文本决定高度，保证随系统字体缩放自适应且高度完全一致。
            Text(
                text = " ",
                style = MaterialTheme.typography.bodyLarge.copy(
                    lineHeight = bodyLineHeight
                ),
                maxLines = 1,
                modifier = Modifier.alpha(0f)
            )
            Canvas(modifier = Modifier.size(14.dp)) {
                val strokeWidth = 1.6.dp.toPx()
                val halfW = size.width / 2f
                val halfH = size.height / 2f
                val inset = strokeWidth / 2f
                drawLine(
                    color = hintIconColor,
                    start = Offset(inset, halfH),
                    end = Offset(size.width - inset, halfH),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = hintIconColor,
                    start = Offset(halfW, inset),
                    end = Offset(halfW, size.height - inset),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

/**
 * 搜索栏笔记类型切换图标：方框 / 圆点 / 五角星 / 照片视频。
 */
@Composable
private fun SearchFilterTypeIcon(
    filter: SearchNoteFilter,
    color: Color
) {
    when (filter) {
        SearchNoteFilter.SQUARE -> {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .border(
                        width = 1.6.dp,
                        color = color,
                        shape = RoundedCornerShape(3.dp)
                    )
            )
        }
        SearchNoteFilter.BULLET_DOT -> {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color = color, shape = CircleShape)
            )
        }
        SearchNoteFilter.STAR -> {
            Canvas(modifier = Modifier.size(18.dp)) {
                val scale = size.width / 18f
                val starPath = Path().apply {
                    moveTo(9f * scale, 0.5f * scale)
                    lineTo(11.1f * scale, 6.4f * scale)
                    lineTo(17.5f * scale, 6.7f * scale)
                    lineTo(12.5f * scale, 10.7f * scale)
                    lineTo(14.3f * scale, 17.0f * scale)
                    lineTo(9f * scale, 13.3f * scale)
                    lineTo(3.7f * scale, 17.0f * scale)
                    lineTo(5.5f * scale, 10.7f * scale)
                    lineTo(0.5f * scale, 6.7f * scale)
                    lineTo(6.9f * scale, 6.4f * scale)
                    close()
                }
                drawPath(path = starPath, color = color)
            }
        }
        SearchNoteFilter.MEDIA -> {
            // 照片视频复合图标：左上方露出一角相片叠层边框，前景圆角画框内置播放三角
            Canvas(modifier = Modifier.size(19.dp)) {
                val s = size.width / 19f
                val stroke = 1.5.dp.toPx()
                val backCard = Path().apply {
                    moveTo(1.8f * s, 12.2f * s)
                    lineTo(1.8f * s, 4.4f * s)
                    quadraticTo(1.8f * s, 2.5f * s, 3.7f * s, 2.5f * s)
                    lineTo(13.2f * s, 2.5f * s)
                }
                drawPath(
                    path = backCard,
                    color = color,
                    style = Stroke(
                        width = stroke,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
                drawRoundRect(
                    color = color,
                    topLeft = Offset(4.4f * s, 5.4f * s),
                    size = Size(12.8f * s, 11.0f * s),
                    cornerRadius = CornerRadius(2.4f * s, 2.4f * s),
                    style = Stroke(width = stroke)
                )
                val playTriangle = Path().apply {
                    moveTo(9.2f * s, 8.3f * s)
                    lineTo(13.6f * s, 10.9f * s)
                    lineTo(9.2f * s, 13.5f * s)
                    close()
                }
                drawPath(path = playTriangle, color = color)
            }
        }
    }
}

/**
 * 搜索栏日期排序按钮图标：
 * - ascending = true：日期由旧到新（升序：↑ + 短中长三条横线）
 * - ascending = false：日期由新到旧（降序：↓ + 长中短三条横线）
 */
@Composable
private fun SearchSortOrderIcon(
    ascending: Boolean,
    color: Color
) {
    Canvas(modifier = Modifier.size(18.dp)) {
        val s = size.width / 18f
        val stroke = 1.55.dp.toPx()
        val arrowX = 4.6f * s
        val topY = 3.2f * s
        val bottomY = 14.8f * s

        drawLine(
            color = color,
            start = Offset(arrowX, topY),
            end = Offset(arrowX, bottomY),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        val arrowHead = Path().apply {
            if (ascending) {
                moveTo(2.0f * s, 6.0f * s)
                lineTo(arrowX, topY)
                lineTo(7.2f * s, 6.0f * s)
            } else {
                moveTo(2.0f * s, 12.0f * s)
                lineTo(arrowX, bottomY)
                lineTo(7.2f * s, 12.0f * s)
            }
        }
        drawPath(
            path = arrowHead,
            color = color,
            style = Stroke(
                width = stroke,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        val barStartX = 9.4f * s
        val barWidths = if (ascending) {
            listOf(3.4f * s, 5.4f * s, 7.2f * s)
        } else {
            listOf(7.2f * s, 5.4f * s, 3.4f * s)
        }
        val barYs = listOf(4.6f * s, 9.0f * s, 13.4f * s)
        for (i in barYs.indices) {
            drawLine(
                color = color,
                start = Offset(barStartX, barYs[i]),
                end = Offset(barStartX + barWidths[i], barYs[i]),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }
    }
}

/**
 * 新增笔记提示条下方的日期切换区：
 * - 顶部保留 22dp 防误触缓冲带，避免点偏新增条时意外翻页；
 * - 下方按 左 40%（前一天）/ 中 20%（无操作安全区）/ 右 40%（后一天）分区；
 * - 仅在开启「点击下方空白屏幕切换日期」且处于纯浏览态（非编辑、非展开、非拖拽）时，显示极淡的左右箭头并响应翻页；
 * - 关闭开关时隐藏箭头且左右区域不触发翻页；展开态下点击任意位置仅收起展开笔记而不翻页。
 */
@Composable
private fun DateNavFooter(
    totalHeight: Dp,
    canNavigateDate: Boolean,
    hasExpandedOrEditing: Boolean,
    onPrevDay: () -> Unit,
    onNextDay: () -> Unit,
    onDismissActiveState: () -> Unit
) {
    val chevronColor = hintMutedColor()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(totalHeight)
            .then(
                if (hasExpandedOrEditing) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismissActiveState
                    )
                } else {
                    Modifier
                }
            )
    ) {
        // 顶部防误触缓冲带：紧贴新增笔记提示条，不响应翻页。
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .weight(0.4f)
                    .fillMaxHeight()
                    .then(
                        if (canNavigateDate) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onPrevDay
                            )
                        } else {
                            Modifier
                        }
                    )
                    .padding(bottom = 22.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                if (canNavigateDate) {
                    DateNavChevron(
                        pointingRight = false,
                        color = chevronColor
                    )
                }
            }

            // 中间 20% 无操作安全死区，避免中线附近误判方向。
            Spacer(
                modifier = Modifier
                    .weight(0.2f)
                    .fillMaxHeight()
            )

            Box(
                modifier = Modifier
                    .weight(0.4f)
                    .fillMaxHeight()
                    .then(
                        if (canNavigateDate) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onNextDay
                            )
                        } else {
                            Modifier
                        }
                    )
                    .padding(bottom = 22.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                if (canNavigateDate) {
                    DateNavChevron(
                        pointingRight = true,
                        color = chevronColor
                    )
                }
            }
        }
    }
}

@Composable
private fun DateNavChevron(
    pointingRight: Boolean,
    color: Color
) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val strokeWidth = 2.dp.toPx()
        val midY = size.height / 2f
        val topY = size.height * 0.18f
        val bottomY = size.height * 0.82f
        val leftX = size.width * 0.32f
        val rightX = size.width * 0.68f
        val path = Path().apply {
            if (pointingRight) {
                moveTo(leftX, topY)
                lineTo(rightX, midY)
                lineTo(leftX, bottomY)
            } else {
                moveTo(rightX, topY)
                lineTo(leftX, midY)
                lineTo(rightX, bottomY)
            }
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = strokeWidth,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}


private data class EditorHistorySnapshot(
    val text: String,
    val selection: TextRange,
    val attachments: List<NoteImageAttachment>
)

private enum class EditorEditGroupKind {
    NONE,
    INSERT,
    DELETE,
    BOUNDARY
}

/**
 * 单次笔记编辑会话内的撤销/恢复历史栈：
 * - 同时记录正文文本、光标选区与图片/视频附件列表；
 * - 对连续同向短文本输入/退格在 700ms 内智能合并，遇到换行、粘贴、光标跳转、方向切换或附件变动自动切分新步骤。
 */
private class NoteEditorHistory(
    initialSnapshot: EditorHistorySnapshot
) {
    private val undoStack = mutableStateListOf<EditorHistorySnapshot>()
    private val redoStack = mutableStateListOf<EditorHistorySnapshot>()
    private var currentSnapshot by mutableStateOf(initialSnapshot)
    private var lastCommitTimeMs: Long = 0L
    private var lastGroupKind: EditorEditGroupKind = EditorEditGroupKind.NONE

    val current: EditorHistorySnapshot
        get() = currentSnapshot

    val canUndo: Boolean
        get() = undoStack.isNotEmpty()

    val canRedo: Boolean
        get() = redoStack.isNotEmpty()

    fun updateSelectionOnly(selection: TextRange) {
        val safeSelection = TextRange(
            selection.start.coerceIn(0, currentSnapshot.text.length),
            selection.end.coerceIn(0, currentSnapshot.text.length)
        )
        if (safeSelection != currentSnapshot.selection) {
            currentSnapshot = currentSnapshot.copy(selection = safeSelection)
            // 用户主动移动光标或改变选区后，结束当前连续输入合并窗口。
            lastGroupKind = EditorEditGroupKind.NONE
        }
    }

    fun recordTextChange(
        newText: String,
        newSelection: TextRange,
        currentAttachments: List<NoteImageAttachment>,
        nowMs: Long = SystemClock.uptimeMillis()
    ) {
        val prev = currentSnapshot
        if (newText == prev.text && currentAttachments == prev.attachments) {
            updateSelectionOnly(newSelection)
            return
        }

        val safeSelection = TextRange(
            newSelection.start.coerceIn(0, newText.length),
            newSelection.end.coerceIn(0, newText.length)
        )
        val next = EditorHistorySnapshot(
            text = newText,
            selection = safeSelection,
            attachments = currentAttachments
        )

        val delta = newText.length - prev.text.length
        val isSingleLineDelta = prev.text.count { it == '\n' } == newText.count { it == '\n' }
        val isContiguousCursor = prev.selection.collapsed &&
            safeSelection.collapsed &&
            prev.selection.end + delta == safeSelection.end

        val kind = when {
            currentAttachments != prev.attachments -> EditorEditGroupKind.BOUNDARY
            !isSingleLineDelta || !isContiguousCursor -> EditorEditGroupKind.BOUNDARY
            delta in 1..8 -> EditorEditGroupKind.INSERT
            delta in -8..-1 -> EditorEditGroupKind.DELETE
            else -> EditorEditGroupKind.BOUNDARY
        }

        val shouldMerge = kind != EditorEditGroupKind.BOUNDARY &&
            kind == lastGroupKind &&
            undoStack.isNotEmpty() &&
            (nowMs - lastCommitTimeMs) <= TEXT_MERGE_WINDOW_MS

        if (!shouldMerge) {
            pushUndo(prev)
        }
        redoStack.clear()
        currentSnapshot = next
        lastGroupKind = kind
        lastCommitTimeMs = nowMs
    }

    fun recordAttachmentChange(
        text: String,
        selection: TextRange,
        attachments: List<NoteImageAttachment>,
        nowMs: Long = SystemClock.uptimeMillis()
    ) {
        val prev = currentSnapshot
        if (text == prev.text && attachments == prev.attachments) return
        val safeSelection = TextRange(
            selection.start.coerceIn(0, text.length),
            selection.end.coerceIn(0, text.length)
        )
        pushUndo(prev)
        redoStack.clear()
        currentSnapshot = EditorHistorySnapshot(
            text = text,
            selection = safeSelection,
            attachments = attachments
        )
        lastGroupKind = EditorEditGroupKind.BOUNDARY
        lastCommitTimeMs = nowMs
    }

    fun undo(): EditorHistorySnapshot? {
        if (undoStack.isEmpty()) return null
        val previous = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(currentSnapshot)
        currentSnapshot = previous
        lastGroupKind = EditorEditGroupKind.NONE
        lastCommitTimeMs = 0L
        return previous
    }

    fun redo(): EditorHistorySnapshot? {
        if (redoStack.isEmpty()) return null
        val next = redoStack.removeAt(redoStack.lastIndex)
        pushUndo(currentSnapshot)
        currentSnapshot = next
        lastGroupKind = EditorEditGroupKind.NONE
        lastCommitTimeMs = 0L
        return next
    }

    private fun pushUndo(snapshot: EditorHistorySnapshot) {
        undoStack.add(snapshot)
        while (undoStack.size > MAX_EDITOR_HISTORY_STEPS) {
            undoStack.removeAt(0)
        }
    }

    companion object {
        private const val MAX_EDITOR_HISTORY_STEPS = 50
        private const val TEXT_MERGE_WINDOW_MS = 700L
    }
}

/** 图标按钮使用统一的 24x24 坐标系绘制，彻底避开字体字形基线差异。 */
private enum class EditorActionSymbol {
    Undo,
    Redo,
    Collapse
}

@Composable
private fun EditorActionButton(
    symbol: EditorActionSymbol,
    contentDescription: String,
    tint: Color,
    enabled: Boolean = true,
    buttonWidth: Dp = 44.dp,
    onClick: () -> Unit
) {
    val iconColor = if (enabled) {
        tint
    } else {
        hintMutedColor()
    }

    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .width(buttonWidth)
            .height(44.dp)
            .focusProperties { canFocus = false }
            .semantics { this.contentDescription = contentDescription }
    ) {
        Canvas(modifier = Modifier.size(20.dp)) {
            val scale = size.width / 24f
            val stroke = Stroke(
                width = 1.75.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            when (symbol) {
                EditorActionSymbol.Undo -> {
                    val arrowHead = Path().apply {
                        moveTo(8.6f * scale, 5.6f * scale)
                        lineTo(4.8f * scale, 9.2f * scale)
                        lineTo(8.6f * scale, 12.8f * scale)
                    }
                    val curvedShaft = Path().apply {
                        moveTo(5.2f * scale, 9.2f * scale)
                        lineTo(14.5f * scale, 9.2f * scale)
                        arcTo(
                            rect = Rect(
                                left = 10.1f * scale,
                                top = 9.2f * scale,
                                right = 18.9f * scale,
                                bottom = 18.0f * scale
                            ),
                            startAngleDegrees = -90f,
                            sweepAngleDegrees = 180f,
                            forceMoveTo = false
                        )
                        lineTo(9.8f * scale, 18.0f * scale)
                    }
                    drawPath(path = arrowHead, color = iconColor, style = stroke)
                    drawPath(path = curvedShaft, color = iconColor, style = stroke)
                }

                EditorActionSymbol.Redo -> {
                    val arrowHead = Path().apply {
                        moveTo(15.4f * scale, 5.6f * scale)
                        lineTo(19.2f * scale, 9.2f * scale)
                        lineTo(15.4f * scale, 12.8f * scale)
                    }
                    val curvedShaft = Path().apply {
                        moveTo(18.8f * scale, 9.2f * scale)
                        lineTo(9.5f * scale, 9.2f * scale)
                        arcTo(
                            rect = Rect(
                                left = 5.1f * scale,
                                top = 9.2f * scale,
                                right = 13.9f * scale,
                                bottom = 18.0f * scale
                            ),
                            startAngleDegrees = -90f,
                            sweepAngleDegrees = -180f,
                            forceMoveTo = false
                        )
                        lineTo(14.2f * scale, 18.0f * scale)
                    }
                    drawPath(path = arrowHead, color = iconColor, style = stroke)
                    drawPath(path = curvedShaft, color = iconColor, style = stroke)
                }

                EditorActionSymbol.Collapse -> {
                    val path = Path().apply {
                        moveTo(6.0f * scale, 14.8f * scale)
                        lineTo(12.0f * scale, 8.8f * scale)
                        lineTo(18.0f * scale, 14.8f * scale)
                    }
                    drawPath(path = path, color = iconColor, style = stroke)
                }
            }
        }
    }
}

/** 极简线性闹钟图标，统一采用 24x24 坐标系与编辑区其他矢量按钮保持风格一致。 */
@Composable
private fun AlarmClockIcon(
    color: Color,
    strokeWidthDp: Float = 1.75f,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val scale = size.width / 24f
        val sw = strokeWidthDp.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val center = Offset(12.0f * scale, 13.0f * scale)
        val radius = 7.2f * scale

        // 表盘圆
        drawCircle(color = color, radius = radius, center = center, style = stroke)
        // 顶部左右小闹铃耳
        drawLine(
            color = color,
            start = Offset(4.5f * scale, 6.2f * scale),
            end = Offset(7.5f * scale, 3.8f * scale),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(19.5f * scale, 6.2f * scale),
            end = Offset(16.5f * scale, 3.8f * scale),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        // 时针与分针
        drawLine(
            color = color,
            start = center,
            end = Offset(12.0f * scale, 9.2f * scale),
            strokeWidth = sw * 0.92f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = center,
            end = Offset(14.8f * scale, 14.6f * scale),
            strokeWidth = sw * 0.92f,
            cap = StrokeCap.Round
        )
    }
}

/** 极简线性插入图片图标，统一采用 24x24 坐标系与闹钟、视频、收起图标保持风格一致。 */
@Composable
private fun InsertImageIcon(
    color: Color,
    strokeWidthDp: Float = 1.75f,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val scale = size.width / 24f
        val sw = strokeWidthDp.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val inset = 3.5f * scale
        val boxSide = 17.0f * scale

        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(boxSide, boxSide),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.2f * scale, 3.2f * scale),
            style = stroke
        )
        drawCircle(
            color = color,
            radius = 1.35f * scale,
            center = Offset(8.6f * scale, 8.8f * scale)
        )
        val mountain = Path().apply {
            moveTo(4.4f * scale, 17.8f * scale)
            lineTo(9.6f * scale, 12.6f * scale)
            lineTo(13.3f * scale, 16.0f * scale)
            lineTo(15.8f * scale, 13.5f * scale)
            lineTo(19.6f * scale, 17.4f * scale)
        }
        drawPath(path = mountain, color = color, style = stroke)
    }
}

/** 极简线性删除图标，统一采用 24x24 坐标系与编辑区其他矢量按钮保持风格一致。 */
@Composable
private fun DeleteTrashIcon(
    color: Color,
    strokeWidthDp: Float = 1.75f,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val scale = size.width / 24f
        val sw = strokeWidthDp.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        // 顶盖横线
        drawLine(
            color = color,
            start = Offset(4.5f * scale, 6.8f * scale),
            end = Offset(19.5f * scale, 6.8f * scale),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        // 顶盖提手
        val handle = Path().apply {
            moveTo(9.2f * scale, 6.8f * scale)
            lineTo(9.2f * scale, 4.6f * scale)
            lineTo(14.8f * scale, 4.6f * scale)
            lineTo(14.8f * scale, 6.8f * scale)
        }
        drawPath(path = handle, color = color, style = stroke)
        // 桶身外框
        val body = Path().apply {
            moveTo(6.5f * scale, 6.8f * scale)
            lineTo(7.4f * scale, 18.6f * scale)
            lineTo(16.6f * scale, 18.6f * scale)
            lineTo(17.5f * scale, 6.8f * scale)
        }
        drawPath(path = body, color = color, style = stroke)
        // 桶身两条极简竖线
        drawLine(
            color = color,
            start = Offset(10.3f * scale, 10.4f * scale),
            end = Offset(10.6f * scale, 15.6f * scale),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(13.7f * scale, 10.4f * scale),
            end = Offset(13.4f * scale, 15.6f * scale),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round
        )
    }
}

/** 极简线性设置齿轮图标，24x24 坐标系 + 轻盈单线轮廓，与标题栏搜索及编辑区图标视觉尺寸和线宽保持一致。 */
@Composable
private fun SettingsGearIcon(
    color: Color,
    strokeWidthDp: Float = 1.65f,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val scale = size.width / 24f
        val sw = strokeWidthDp.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val cx = 12f * scale
        val cy = 12f * scale
        val rOuter = 9.2f * scale
        val rValley = 6.85f * scale

        fun pointAt(deg: Double, radius: Float): Offset {
            val rad = Math.toRadians(deg)
            return Offset(
                x = cx + (kotlin.math.cos(rad) * radius).toFloat(),
                y = cy + (kotlin.math.sin(rad) * radius).toFloat()
            )
        }

        val gearPath = Path().apply {
            val toothCount = 6
            val step = 360.0 / toothCount
            for (i in 0 until toothCount) {
                val centerDeg = -90.0 + i * step
                val baseLeft = pointAt(centerDeg - 15.0, rValley)
                val tipLeft = pointAt(centerDeg - 9.5, rOuter)
                val tipRight = pointAt(centerDeg + 9.5, rOuter)
                val baseRight = pointAt(centerDeg + 15.0, rValley)
                val valleyMid = pointAt(centerDeg + step / 2.0, rValley * 0.97f)
                val nextBaseLeft = pointAt(centerDeg + step - 15.0, rValley)

                if (i == 0) {
                    moveTo(baseLeft.x, baseLeft.y)
                }
                lineTo(tipLeft.x, tipLeft.y)
                lineTo(tipRight.x, tipRight.y)
                lineTo(baseRight.x, baseRight.y)
                quadraticTo(valleyMid.x, valleyMid.y, nextBaseLeft.x, nextBaseLeft.y)
            }
            close()
        }

        drawPath(path = gearPath, color = color, style = stroke)
        drawCircle(
            color = color,
            radius = 2.85f * scale,
            center = Offset(cx, cy),
            style = stroke
        )
    }
}

/** 极简线性搜索放大镜图标，与标题栏右侧齿轮图标采用相同 24x24 坐标系、20dp 尺寸和 1.65dp 线宽。 */
@Composable
private fun SearchGlassIcon(
    color: Color,
    strokeWidthDp: Float = 1.65f,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val scale = size.width / 24f
        val sw = strokeWidthDp.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val cx = 10.4f * scale
        val cy = 10.4f * scale
        val radius = 6.5f * scale

        drawCircle(
            color = color,
            radius = radius,
            center = Offset(cx, cy),
            style = stroke
        )
        drawLine(
            color = color,
            start = Offset(15.2f * scale, 15.2f * scale),
            end = Offset(19.9f * scale, 19.9f * scale),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun AlarmPermissionPromptDialog(
    prompt: NoteViewModel.AlarmPermissionPromptState,
    onRequestExactAlarm: () -> Unit,
    onRequestNotification: () -> Unit,
    onRequestFullScreenIntent: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onDismiss: () -> Unit
) {
    val isEInk = LocalIsEInkTheme.current
    val mutedColor = if (isEInk) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "开启闹钟息屏提醒权限",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "检测到 ${prompt.futureAlarmCount} 个待响闹钟（${prompt.sourceLabel}）。为确保手机息屏锁屏时准时响铃，请开启以下权限：",
                    style = MaterialTheme.typography.bodySmall,
                    color = mutedColor
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AlarmPermissionChecklistRow(
                        title = "精确闹钟",
                        subtitle = "用于按时唤醒系统闹钟",
                        granted = prompt.status.hasExactAlarm,
                        actionLabel = "去开启",
                        onAction = onRequestExactAlarm
                    )
                }

                AlarmPermissionChecklistRow(
                    title = "通知权限",
                    subtitle = "用于展示闹钟提醒与关闭按钮",
                    granted = prompt.status.hasNotification,
                    actionLabel = "去开启",
                    onAction = onRequestNotification
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    AlarmPermissionChecklistRow(
                        title = "锁屏全屏提醒",
                        subtitle = "用于在息屏锁屏状态直接弹出响铃页",
                        granted = prompt.status.hasFullScreenIntent,
                        actionLabel = "去开启",
                        onAction = onRequestFullScreenIntent
                    )
                }

                AlarmPermissionChecklistRow(
                    title = "省电策略设为无限制",
                    subtitle = "避免息屏后系统冻结进程延迟响铃；建议在应用详情中同时允许自启动与锁屏显示",
                    granted = prompt.status.isIgnoringBatteryOptimizations,
                    actionLabel = "去设置",
                    onAction = onRequestBatteryUnrestricted
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(if (prompt.status.hasAnyMissing) "稍后" else "完成")
            }
        }
    )
}

@Composable
private fun AlarmPermissionChecklistRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    val isEInk = LocalIsEInkTheme.current
    val borderColor = if (isEInk) {
        MaterialTheme.colorScheme.outline
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val mutedColor = if (isEInk) {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                width = if (isEInk) 1.dp else 0.75.dp,
                color = borderColor,
                shape = RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = mutedColor
            )
        }

        if (granted) {
            Text(
                text = "已开启",
                style = MaterialTheme.typography.labelMedium,
                color = if (isEInk) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.primary
                },
                maxLines = 1
            )
        } else {
            Box(
                modifier = Modifier
                    .heightIn(min = 30.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (isEInk) {
                            MaterialTheme.colorScheme.surface
                        } else {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        }
                    )
                    .border(
                        width = if (isEInk) 1.2.dp else 0.8.dp,
                        color = if (isEInk) {
                            MaterialTheme.colorScheme.outline
                        } else {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                        },
                        shape = RoundedCornerShape(6.dp)
                    )
                    .clickable(onClick = onAction)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isEInk) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    maxLines = 1
                )
            }
        }
    }
}

private fun extractUrisFromPickerIntent(data: Intent?): List<Uri> {
    if (data == null) return emptyList()
    val result = LinkedHashSet<Uri>()
    val clip = data.clipData
    if (clip != null) {
        for (i in 0 until clip.itemCount) {
            clip.getItemAt(i)?.uri?.let { result.add(it) }
        }
    }
    data.data?.let { result.add(it) }
    return result.toList()
}
