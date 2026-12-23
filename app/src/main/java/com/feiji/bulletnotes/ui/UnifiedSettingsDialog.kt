package com.feiji.bulletnotes.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.feiji.bulletnotes.data.AppLockManager
import com.feiji.bulletnotes.data.BackupManager
import com.feiji.bulletnotes.data.LanWebDavServer
import com.feiji.bulletnotes.data.LanWebServer
import com.feiji.bulletnotes.data.MdxDictionaryManager
import com.feiji.bulletnotes.data.MemoryCurveConfig
import com.feiji.bulletnotes.data.NoteEntity
import com.feiji.bulletnotes.data.PdfPagePreset
import com.feiji.bulletnotes.data.PhotoNotesPdfExporter
import com.feiji.bulletnotes.data.ReviewFamiliarity
import com.feiji.bulletnotes.data.SpacedRepetitionEngine
import com.feiji.bulletnotes.data.TrashedMediaItem
import com.feiji.bulletnotes.data.WebDavBackupManager
import com.feiji.bulletnotes.ui.theme.AppFontScale
import com.feiji.bulletnotes.ui.theme.AppThemeMode
import com.feiji.bulletnotes.ui.theme.DarkOnlineGreen
import com.feiji.bulletnotes.ui.theme.EInkOnlineDot
import com.feiji.bulletnotes.ui.theme.LightOnlineGreen
import com.feiji.bulletnotes.ui.theme.LocalFontScale
import com.feiji.bulletnotes.ui.theme.LocalIsDarkTheme
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme
import com.feiji.bulletnotes.ui.theme.LocalThemeMode
import com.feiji.bulletnotes.ui.theme.StableFontDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private enum class SettingsTab(val label: String) {
    LAN("直连"),
    SECURITY("安全"),
    TOOLS("工具"),
    CONTROL("控制"),
    TRASH("回收")
}

private enum class SecuritySubMode(val label: String) {
    SYNC("同步"),
    BACKUP("备份"),
    ENCRYPTION("加密")
}

private enum class ToolsSubMode(val label: String) {
    MEMORY("记忆"),
    DICTIONARY("词典"),
    MEDIA("媒体")
}

/**
 * 长按回收站弹出的统一「设置」弹窗：
 * - 内部通过 4 段清晰一级标签整合「直连（默认）」「安全（同步 / 备份 / 加密）」「工具（记忆 / 词典 / 媒体）」「控制（颜色模式 / 编辑浏览 / 底部切换日期）」，消除功能交叉与多层弹窗跳转。
 */
@Composable
fun UnifiedSettingsDialog(
    lanServerState: LanWebServer.LanServerState,
    lanDiskState: LanWebDavServer.LanDiskState,
    webDavConfig: WebDavBackupManager.WebDavConfig,
    backupFiles: List<BackupManager.BackupFile>,
    backupFolderName: String?,
    memoryCurveConfig: MemoryCurveConfig,
    autoDeleteOriginalPhotos: Boolean,
    onSetAutoDeleteOriginalPhotos: (Boolean) -> Unit,
    autoDeleteOriginalVideos: Boolean,
    onSetAutoDeleteOriginalVideos: (Boolean) -> Unit,
    pdfExportState: NoteViewModel.PdfExportUiState,
    onRefreshPhotoNotesExportSummary: () -> Unit,
    onExportPhotoNotesPdf: (Uri, PdfPagePreset, Boolean) -> Unit,
    onCancelPhotoNotesPdfExport: () -> Unit,
    isBrowseMode: Boolean,
    onSetBrowseMode: (Boolean) -> Unit,
    tapBottomToSwitchDate: Boolean,
    onSetTapBottomToSwitchDate: (Boolean) -> Unit,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onSelectFontScale: (AppFontScale) -> Unit,
    onStartLanServer: () -> Unit,
    onStopLanServer: () -> Unit,
    onRefreshLanPin: () -> Unit,
    onStartLanDisk: () -> Unit,
    onStopLanDisk: () -> Unit,
    onRefreshLanDiskPin: () -> Unit,
    onSaveWebDavSettings: (
        serverUrl: String,
        username: String,
        password: String,
        encryptionPassword: String,
        wifiAutoSyncEnabled: Boolean
    ) -> Unit,
    onRefreshBackups: () -> Unit,
    onChangeBackupFolder: () -> Unit,
    onSelectBackupToRestore: (BackupManager.BackupFile) -> Unit,
    onSaveMemoryCurveConfig: (MemoryCurveConfig) -> Unit,
    trashNotes: List<NoteEntity>,
    trashedMedia: List<TrashedMediaItem>,
    onPurgeExpiredTrash: () -> Unit,
    onRestoreNote: (Long) -> Unit,
    onEmptyNoteTrash: () -> Unit,
    onRestoreMedia: (String) -> Unit,
    onDeleteMediaPermanently: (String) -> Unit,
    onEmptyMediaTrash: () -> Unit,
    onDismiss: () -> Unit
) {
    var activeTab by remember { mutableStateOf(SettingsTab.LAN) }
    var securitySubMode by remember { mutableStateOf(SecuritySubMode.SYNC) }
    var toolsSubMode by remember { mutableStateOf(ToolsSubMode.MEMORY) }
    val currentThemeMode = LocalThemeMode.current
    val isDarkTheme = LocalIsDarkTheme.current
    val isEInkTheme = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant
    val dialogSurfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val onlineGreen = when {
        isEInkTheme -> EInkOnlineDot
        isDarkTheme -> DarkOnlineGreen
        else -> LightOnlineGreen
    }

    LaunchedEffect(activeTab, securitySubMode) {
        if (activeTab == SettingsTab.SECURITY && securitySubMode == SecuritySubMode.BACKUP) {
            onRefreshBackups()
        }
        if (activeTab == SettingsTab.TRASH) {
            onPurgeExpiredTrash()
        }
    }

    var settingsLookupWord by remember { mutableStateOf<String?>(null) }

    StableFontDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        MinimalTextToolbarHost(
            onTranslateRequest = { word -> settingsLookupWord = word },
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.84f)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .border(
                        width = if (isEInkTheme) 1.5.dp else 1.dp,
                        color = if (isEInkTheme) MaterialTheme.colorScheme.outline else hairlineBorder,
                        shape = RoundedCornerShape(18.dp)
                    ),
                shape = RoundedCornerShape(18.dp),
                color = dialogSurfaceColor,
                tonalElevation = 0.dp
            ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                // 顶部标题栏：标题 + 关闭
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "设置",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = contentColor,
                        modifier = Modifier.weight(1f)
                    )

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "关闭",
                            tint = if (isEInkTheme) contentColor else contentColor.copy(alpha = 0.7f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 顶部极简标签栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                        .padding(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsTab.entries.forEach { tab ->
                        val selected = activeTab == tab
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .background(
                                    when {
                                        !selected -> Color.Transparent
                                        isEInkTheme -> MaterialTheme.colorScheme.surface
                                        else -> MaterialTheme.colorScheme.surfaceContainerHighest
                                    }
                                )
                                .then(
                                    if (selected && isEInkTheme) {
                                        Modifier.border(
                                            width = 1.2.dp,
                                            color = MaterialTheme.colorScheme.outline,
                                            shape = RoundedCornerShape(7.dp)
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable { activeTab = tab }
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                if (tab == SettingsTab.LAN && (lanServerState.running || lanDiskState.running)) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.dp)
                                            .clip(CircleShape)
                                            .background(onlineGreen)
                                    )
                                }
                                Text(
                                    text = tab.label,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    fontWeight = when {
                                        selected && isEInkTheme -> FontWeight.Bold
                                        selected -> FontWeight.SemiBold
                                        else -> FontWeight.Normal
                                    },
                                    color = if (selected) contentColor else mutedText
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = hairlineBorder)
                Spacer(modifier = Modifier.height(12.dp))

                // 内容区
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    when (activeTab) {
                        SettingsTab.LAN -> LanConnectTabContent(
                            lanServerState = lanServerState,
                            lanDiskState = lanDiskState,
                            backupFolderName = backupFolderName,
                            onlineGreen = onlineGreen,
                            onStart = onStartLanServer,
                            onStop = onStopLanServer,
                            onRefreshPin = onRefreshLanPin,
                            onStartDisk = onStartLanDisk,
                            onStopDisk = onStopLanDisk,
                            onRefreshDiskPin = onRefreshLanDiskPin
                        )

                        SettingsTab.SECURITY -> SecurityTabContent(
                            subMode = securitySubMode,
                            onSelectSubMode = { securitySubMode = it },
                            webDavConfig = webDavConfig,
                            backupFiles = backupFiles,
                            backupFolderName = backupFolderName,
                            onSaveWebDavSettings = onSaveWebDavSettings,
                            onRefreshBackups = onRefreshBackups,
                            onChangeBackupFolder = onChangeBackupFolder,
                            onSelectBackup = onSelectBackupToRestore
                        )

                        SettingsTab.TOOLS -> ToolsTabContent(
                            subMode = toolsSubMode,
                            onSelectSubMode = { toolsSubMode = it },
                            memoryCurveConfig = memoryCurveConfig,
                            onSaveMemoryCurveConfig = onSaveMemoryCurveConfig,
                            autoDeleteOriginalPhotos = autoDeleteOriginalPhotos,
                            onSetAutoDeleteOriginalPhotos = onSetAutoDeleteOriginalPhotos,
                            autoDeleteOriginalVideos = autoDeleteOriginalVideos,
                            onSetAutoDeleteOriginalVideos = onSetAutoDeleteOriginalVideos,
                            pdfExportState = pdfExportState,
                            onRefreshPhotoNotesExportSummary = onRefreshPhotoNotesExportSummary,
                            onExportPhotoNotesPdf = onExportPhotoNotesPdf,
                            onCancelPhotoNotesPdfExport = onCancelPhotoNotesPdfExport
                        )

                        SettingsTab.CONTROL -> ControlSettingsTabContent(
                            currentThemeMode = currentThemeMode,
                            onSelectThemeMode = onSelectThemeMode,
                            onSelectFontScale = onSelectFontScale,
                            isBrowseMode = isBrowseMode,
                            onSetBrowseMode = onSetBrowseMode,
                            tapBottomToSwitchDate = tapBottomToSwitchDate,
                            onSetTapBottomToSwitchDate = onSetTapBottomToSwitchDate
                        )

                        SettingsTab.TRASH -> TrashBinTabContent(
                            trashNotes = trashNotes,
                            trashedMedia = trashedMedia,
                            onRestore = onRestoreNote,
                            onEmptyTrash = onEmptyNoteTrash,
                            onRestoreMedia = onRestoreMedia,
                            onDeleteMedia = onDeleteMediaPermanently,
                            onEmptyMediaTrash = onEmptyMediaTrash
                        )
                    }
                }
            }
        }
        }
    }

    settingsLookupWord?.let { word ->
        DictionaryLookupDialog(
            initialQuery = word,
            onDismiss = { settingsLookupWord = null }
        )
    }
}

@Composable
private fun ControlSettingsTabContent(
    currentThemeMode: AppThemeMode,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onSelectFontScale: (AppFontScale) -> Unit,
    isBrowseMode: Boolean,
    onSetBrowseMode: (Boolean) -> Unit,
    tapBottomToSwitchDate: Boolean,
    onSetTapBottomToSwitchDate: (Boolean) -> Unit
) {
    val currentFontScale = LocalFontScale.current
    val isEInkTheme = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. 颜色模式切换（浅色 / 深色 / 墨水屏）
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, hairlineBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "颜色模式",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isEInkTheme) 0f else 0.55f))
                        .border(1.dp, hairlineBorder, RoundedCornerShape(8.dp))
                        .padding(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ThemeSwitchSegment(
                        label = "浅色",
                        selected = currentThemeMode == AppThemeMode.LIGHT,
                        onClick = { onSelectThemeMode(AppThemeMode.LIGHT) },
                        modifier = Modifier.weight(1f)
                    )
                    ThemeSwitchSegment(
                        label = "深色",
                        selected = currentThemeMode == AppThemeMode.DARK,
                        onClick = { onSelectThemeMode(AppThemeMode.DARK) },
                        modifier = Modifier.weight(1f)
                    )
                    ThemeSwitchSegment(
                        label = "墨水屏",
                        selected = currentThemeMode == AppThemeMode.EINK,
                        onClick = { onSelectThemeMode(AppThemeMode.EINK) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 2. 字体大小设置（小 / 标准 / 较大 / 大 / 特大）
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, hairlineBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "字体大小",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor
                    )
                    Text(
                        text = "${currentFontScale.label} · ${(currentFontScale.scale * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedText
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isEInkTheme) 0f else 0.55f))
                        .border(1.dp, hairlineBorder, RoundedCornerShape(8.dp))
                        .padding(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppFontScale.entries.forEach { option ->
                        ThemeSwitchSegment(
                            label = option.label,
                            selected = currentFontScale == option,
                            onClick = { onSelectFontScale(option) },
                            modifier = Modifier.weight(1f),
                            horizontalPadding = 2.dp
                        )
                    }
                }
                Text(
                    text = "预览效果：飞记让每一条灵感与照片记录都清晰易读。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = contentColor
                )
                Text(
                    text = "仅本机生效，覆盖应用内全部界面与词典释义（不影响导出的 PDF 排版）。",
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 17.sp,
                    color = mutedText
                )
            }
        }

        // 3. 编辑 / 浏览开关
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, hairlineBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "编辑 / 浏览",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isEInkTheme) 0f else 0.55f))
                        .border(1.dp, hairlineBorder, RoundedCornerShape(8.dp))
                        .padding(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ThemeSwitchSegment(
                        label = "编辑",
                        selected = !isBrowseMode,
                        onClick = { onSetBrowseMode(false) },
                        modifier = Modifier.weight(1f)
                    )
                    ThemeSwitchSegment(
                        label = "浏览",
                        selected = isBrowseMode,
                        onClick = { onSetBrowseMode(true) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = if (isBrowseMode) {
                        "当前为浏览状态：单击左侧符号不再切换类型，长按笔记查询长按处单词或汉字的意思。"
                    } else {
                        "当前为编辑状态：长按笔记进入编辑或拖动排序，保持原有操作方式不变。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 17.sp,
                    color = mutedText
                )
            }
        }

        // 3. 点击下方空白屏幕切换日期开关
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, hairlineBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSetTapBottomToSwitchDate(!tapBottomToSwitchDate) }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "点击下方空白屏幕切换日期",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = tapBottomToSwitchDate,
                        onCheckedChange = { enabled -> onSetTapBottomToSwitchDate(enabled) },
                        colors = if (isEInkTheme) {
                            SwitchDefaults.colors(
                                checkedThumbColor = MaterialTheme.colorScheme.surface,
                                checkedTrackColor = MaterialTheme.colorScheme.onSurface,
                                checkedBorderColor = MaterialTheme.colorScheme.onSurface,
                                uncheckedThumbColor = MaterialTheme.colorScheme.onSurface,
                                uncheckedTrackColor = MaterialTheme.colorScheme.surface,
                                uncheckedBorderColor = MaterialTheme.colorScheme.outline
                            )
                        } else {
                            SwitchDefaults.colors()
                        }
                    )
                }
                Text(
                    text = if (tapBottomToSwitchDate) {
                        "已开启：点击笔记列表下方空白区域的左右两侧可切换日期，并在屏幕下端显示左右箭头。"
                    } else {
                        "已关闭：点击笔记列表下方空白区域的左右两侧不再调整日期，同时隐藏底部左右箭头。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 17.sp,
                    color = mutedText
                )
            }
        }
    }
}

@Composable
private fun ThemeSwitchSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: androidx.compose.ui.unit.Dp = 8.dp
) {
    val isEInkTheme = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(
                when {
                    !selected -> Color.Transparent
                    isEInkTheme -> MaterialTheme.colorScheme.surface
                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                }
            )
            .then(
                if (selected && isEInkTheme) {
                    Modifier.border(
                        width = 1.2.dp,
                        color = MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(6.dp)
                    )
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            maxLines = 1,
            softWrap = false,
            fontWeight = when {
                selected && isEInkTheme -> FontWeight.Bold
                selected -> FontWeight.SemiBold
                else -> FontWeight.Normal
            },
            color = if (selected) contentColor else mutedColor
        )
    }
}

private enum class LanSubMode(val label: String) {
    DISK("网络磁盘"),
    EDITOR("电脑写作")
}

@Composable
private fun LanConnectTabContent(
    lanServerState: LanWebServer.LanServerState,
    lanDiskState: LanWebDavServer.LanDiskState,
    backupFolderName: String?,
    onlineGreen: Color,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRefreshPin: () -> Unit,
    onStartDisk: () -> Unit,
    onStopDisk: () -> Unit,
    onRefreshDiskPin: () -> Unit
) {
    val context = LocalContext.current
    val isEInkTheme = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant
    var subMode by remember {
        mutableStateOf(
            if (lanServerState.running && !lanDiskState.running) LanSubMode.EDITOR else LanSubMode.DISK
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部二级分段切换：网络磁盘 / 电脑写作
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, hairlineBorder, RoundedCornerShape(9.dp))
                .padding(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LanSubMode.entries.forEach { mode ->
                val selected = subMode == mode
                val modeRunning = if (mode == LanSubMode.EDITOR) lanServerState.running else lanDiskState.running
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 31.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            when {
                                !selected -> Color.Transparent
                                isEInkTheme -> MaterialTheme.colorScheme.surface
                                else -> MaterialTheme.colorScheme.surfaceContainerHighest
                            }
                        )
                        .then(
                            if (selected && isEInkTheme) {
                                Modifier.border(
                                    width = 1.2.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                    shape = RoundedCornerShape(7.dp)
                                )
                            } else {
                                Modifier
                            }
                        )
                        .clickable { subMode = mode },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (modeRunning) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(onlineGreen)
                            )
                        }
                        Text(
                            text = mode.label,
                            fontSize = 12.sp,
                            fontWeight = when {
                                selected && isEInkTheme -> FontWeight.Bold
                                selected -> FontWeight.SemiBold
                                else -> FontWeight.Normal
                            },
                            color = if (selected) contentColor else mutedText
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (subMode == LanSubMode.EDITOR) {
            LanEditorSubTab(
                lanServerState = lanServerState,
                onlineGreen = onlineGreen,
                onStart = onStart,
                onStop = onStop,
                onRefreshPin = onRefreshPin,
                modifier = Modifier.weight(1f)
            )
        } else {
            LanDiskSubTab(
                lanDiskState = lanDiskState,
                backupFolderName = backupFolderName,
                onlineGreen = onlineGreen,
                onStartDisk = onStartDisk,
                onStopDisk = onStopDisk,
                onRefreshDiskPin = onRefreshDiskPin,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun LanEditorSubTab(
    lanServerState: LanWebServer.LanServerState,
    onlineGreen: Color,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRefreshPin: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant

    var previewUrls by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(lanServerState.running, lanServerState.port) {
        if (!lanServerState.running) {
            previewUrls = withContext(Dispatchers.IO) {
                LanWebServer.previewLanUrls(lanServerState.port)
            }
        }
    }

    val rawUrls = if (lanServerState.running) lanServerState.urls else previewUrls
    val displayUrls = if (rawUrls.isNotEmpty()) {
        rawUrls
    } else {
        listOf("http://127.0.0.1:${lanServerState.port}")
    }

    val formattedPin = if (lanServerState.running && lanServerState.pin.length == 6) {
        lanServerState.pin.substring(0, 3) + " " + lanServerState.pin.substring(3)
    } else if (lanServerState.running && lanServerState.pin.isNotEmpty()) {
        lanServerState.pin
    } else {
        "--- ---"
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            if (lanServerState.running) onlineGreen
                            else mutedText.copy(alpha = 0.4f)
                        )
                )
                Text(
                    text = when {
                        !lanServerState.running -> "未开启"
                        lanServerState.activeSessions > 0 && !lanServerState.lastClientIp.isNullOrBlank() ->
                            "直连运行中 · 已连接 ${lanServerState.activeSessions} 台设备（${lanServerState.lastClientIp}）"
                        else -> "直连运行中 · 等待浏览器连接"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (lanServerState.running) contentColor else mutedText
                )
            }

            Text(
                text = "浏览器链接",
                style = MaterialTheme.typography.labelMedium,
                color = mutedText
            )

            displayUrls.forEach { url ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = url,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (lanServerState.running) contentColor else contentColor.copy(alpha = 0.72f),
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("FeiNote LAN URL", url))
                            Toast.makeText(context, "已复制访问地址", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("复制", style = MaterialTheme.typography.labelMedium, color = contentColor)
                    }
                }
            }

            if (rawUrls.isEmpty()) {
                Text(
                    text = "未检测到 Wi-Fi/热点局域网 IP",
                    style = MaterialTheme.typography.labelMedium,
                    color = mutedText
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "配对码",
                        style = MaterialTheme.typography.labelMedium,
                        color = mutedText
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = formattedPin,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (lanServerState.running) contentColor else mutedText.copy(alpha = 0.55f)
                    )
                }
                if (lanServerState.running) {
                    TextButton(
                        onClick = {
                            onRefreshPin()
                            Toast.makeText(context, "配对码已刷新，旧连接已断开", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("换一个", style = MaterialTheme.typography.labelMedium, color = contentColor)
                    }
                }
            }

            lanServerState.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = hairlineBorder)
        Spacer(modifier = Modifier.height(10.dp))

        val isEInkTheme = LocalIsEInkTheme.current
        val isRunning = lanServerState.running
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    when {
                        isRunning -> Color.Transparent
                        isEInkTheme -> MaterialTheme.colorScheme.surface
                        else -> MaterialTheme.colorScheme.primary
                    }
                )
                .then(
                    when {
                        isRunning -> Modifier.border(
                            width = 1.dp,
                            color = if (isEInkTheme) MaterialTheme.colorScheme.outline
                            else MaterialTheme.colorScheme.error.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(10.dp)
                        )
                        isEInkTheme -> Modifier.border(
                            width = 1.5.dp,
                            color = MaterialTheme.colorScheme.outline,
                            shape = RoundedCornerShape(10.dp)
                        )
                        else -> Modifier
                    }
                )
                .clickable {
                    if (isRunning) onStop() else onStart()
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (isRunning) "停止直连" else "开启直连",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isEInkTheme) FontWeight.Bold else FontWeight.SemiBold,
                color = when {
                    isRunning -> MaterialTheme.colorScheme.error
                    isEInkTheme -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onPrimary
                }
            )
        }
    }
}

@Composable
private fun LanDiskSubTab(
    lanDiskState: LanWebDavServer.LanDiskState,
    backupFolderName: String?,
    onlineGreen: Color,
    onStartDisk: () -> Unit,
    onStopDisk: () -> Unit,
    onRefreshDiskPin: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isEInkTheme = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant

    var previewIps by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(lanDiskState.running, lanDiskState.port) {
        if (!lanDiskState.running) {
            previewIps = withContext(Dispatchers.IO) {
                LanWebDavServer.previewLocalIps()
            }
        }
    }

    val effectiveIps = if (lanDiskState.running) lanDiskState.ips else previewIps
    val primaryIp = effectiveIps.firstOrNull() ?: "127.0.0.1"
    val pinToken = if (lanDiskState.running && lanDiskState.pin.isNotEmpty()) lanDiskState.pin else "<配对码>"
    val windowsUncPath = "\\\\$primaryIp@${lanDiskState.port}\\dav\\$pinToken\\"
    val webDavUrl = "http://$primaryIp:${lanDiskState.port}/dav/$pinToken/"

    val mappedLabel = when {
        lanDiskState.running && lanDiskState.mappedFolderLabel.isNotBlank() -> lanDiskState.mappedFolderLabel
        !backupFolderName.isNullOrBlank() -> backupFolderName
        else -> "应用私有媒体目录（图片 / 视频）"
    }

    val formattedPin = if (lanDiskState.running && lanDiskState.pin.length == 6) {
        lanDiskState.pin.substring(0, 3) + " " + lanDiskState.pin.substring(3)
    } else if (lanDiskState.running && lanDiskState.pin.isNotEmpty()) {
        lanDiskState.pin
    } else {
        "--- ---"
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(
                            if (lanDiskState.running) onlineGreen
                            else mutedText.copy(alpha = 0.4f)
                        )
                )
                Text(
                    text = when {
                        !lanDiskState.running -> "未开启 · 只读网络磁盘（WebDAV）"
                        !lanDiskState.lastClientIp.isNullOrBlank() ->
                            "网络磁盘运行中 · 最近访问 ${lanDiskState.lastClientIp}"
                        else -> "网络磁盘运行中 · 等待电脑挂载"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (lanDiskState.running) contentColor else mutedText
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "映射本地目录（只读防误删）",
                        fontSize = 11.sp,
                        color = mutedText
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = mappedLabel,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Text(
                text = "Windows 资源管理器地址（直接粘贴回车或映射驱动器）",
                style = MaterialTheme.typography.labelSmall,
                color = mutedText
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = windowsUncPath,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = if (lanDiskState.running) contentColor else contentColor.copy(alpha = 0.72f),
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("FeiNote Disk UNC", windowsUncPath))
                        Toast.makeText(context, "已复制 Windows 磁盘路径", Toast.LENGTH_SHORT).show()
                    },
                    enabled = lanDiskState.running,
                    modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(
                        "复制",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (lanDiskState.running) contentColor else mutedText
                    )
                }
            }

            Text(
                text = "WebDAV / macOS 访达（⌘K）/ 浏览器地址",
                style = MaterialTheme.typography.labelSmall,
                color = mutedText
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = webDavUrl,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = if (lanDiskState.running) contentColor else contentColor.copy(alpha = 0.72f),
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("FeiNote Disk URL", webDavUrl))
                        Toast.makeText(context, "已复制网络磁盘地址", Toast.LENGTH_SHORT).show()
                    },
                    enabled = lanDiskState.running,
                    modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(
                        "复制",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (lanDiskState.running) contentColor else mutedText
                    )
                }
            }

            if (effectiveIps.isEmpty()) {
                Text(
                    text = "未检测到 Wi-Fi/热点局域网 IP",
                    style = MaterialTheme.typography.labelMedium,
                    color = mutedText
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "访问配对码（已内嵌在上方地址，无需另输密码）",
                        fontSize = 11.sp,
                        color = mutedText
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = formattedPin,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (lanDiskState.running) contentColor else mutedText.copy(alpha = 0.55f)
                    )
                }
                if (lanDiskState.running) {
                    TextButton(
                        onClick = {
                            onRefreshDiskPin()
                            Toast.makeText(context, "配对码已刷新，旧磁盘地址已失效", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("换一个", style = MaterialTheme.typography.labelMedium, color = contentColor)
                    }
                }
            }

            Text(
                text = "支持 Windows 映射网络驱动器、macOS 访达（选“客人”直连）及浏览器看图/拖拽进度播视频；仅限局域网，30 分钟无访问自动关闭",
                style = MaterialTheme.typography.bodySmall,
                lineHeight = 16.sp,
                color = mutedText
            )

            lanDiskState.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = hairlineBorder)
        Spacer(modifier = Modifier.height(10.dp))

        val isRunning = lanDiskState.running
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    when {
                        isRunning -> Color.Transparent
                        isEInkTheme -> MaterialTheme.colorScheme.surface
                        else -> MaterialTheme.colorScheme.primary
                    }
                )
                .then(
                    when {
                        isRunning -> Modifier.border(
                            width = 1.dp,
                            color = if (isEInkTheme) MaterialTheme.colorScheme.outline
                            else MaterialTheme.colorScheme.error.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(10.dp)
                        )
                        isEInkTheme -> Modifier.border(
                            width = 1.5.dp,
                            color = MaterialTheme.colorScheme.outline,
                            shape = RoundedCornerShape(10.dp)
                        )
                        else -> Modifier
                    }
                )
                .clickable {
                    if (isRunning) onStopDisk() else onStartDisk()
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (isRunning) "停止网络磁盘" else "开启网络磁盘",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isEInkTheme) FontWeight.Bold else FontWeight.SemiBold,
                color = when {
                    isRunning -> MaterialTheme.colorScheme.error
                    isEInkTheme -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onPrimary
                }
            )
        }
    }
}

@Composable
private fun SecurityTabContent(
    subMode: SecuritySubMode,
    onSelectSubMode: (SecuritySubMode) -> Unit,
    webDavConfig: WebDavBackupManager.WebDavConfig,
    backupFiles: List<BackupManager.BackupFile>,
    backupFolderName: String?,
    onSaveWebDavSettings: (
        serverUrl: String,
        username: String,
        password: String,
        encryptionPassword: String,
        wifiAutoSyncEnabled: Boolean
    ) -> Unit,
    onRefreshBackups: () -> Unit,
    onChangeBackupFolder: () -> Unit,
    onSelectBackup: (BackupManager.BackupFile) -> Unit
) {
    val isEInkTheme = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部二级分段切换：同步 / 备份 / 加密
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, hairlineBorder, RoundedCornerShape(9.dp))
                .padding(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SecuritySubMode.entries.forEach { mode ->
                val selected = subMode == mode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 31.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            when {
                                !selected -> Color.Transparent
                                isEInkTheme -> MaterialTheme.colorScheme.surface
                                else -> MaterialTheme.colorScheme.surfaceContainerHighest
                            }
                        )
                        .then(
                            if (selected && isEInkTheme) {
                                Modifier.border(
                                    width = 1.2.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                    shape = RoundedCornerShape(7.dp)
                                )
                            } else {
                                Modifier
                            }
                        )
                        .clickable { onSelectSubMode(mode) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.label,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        fontWeight = when {
                            selected && isEInkTheme -> FontWeight.Bold
                            selected -> FontWeight.SemiBold
                            else -> FontWeight.Normal
                        },
                        color = if (selected) contentColor else mutedText
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            when (subMode) {
                SecuritySubMode.SYNC -> SecuritySyncSubTabContent(
                    webDavConfig = webDavConfig,
                    onOpenEncryptionSubTab = { onSelectSubMode(SecuritySubMode.ENCRYPTION) },
                    onSaveSync = { serverUrl, username, password, wifiAutoSync ->
                        onSaveWebDavSettings(
                            serverUrl,
                            username,
                            password,
                            webDavConfig.encryptionPassword,
                            wifiAutoSync && webDavConfig.encryptionPassword.isNotEmpty()
                        )
                    }
                )

                SecuritySubMode.BACKUP -> BackupRestoreTabContent(
                    backupFiles = backupFiles,
                    backupFolderName = backupFolderName,
                    hasEncryptionPassword = webDavConfig.encryptionPassword.isNotEmpty(),
                    onOpenEncryptionSubTab = { onSelectSubMode(SecuritySubMode.ENCRYPTION) },
                    onRefresh = onRefreshBackups,
                    onChangeBackupFolder = onChangeBackupFolder,
                    onSelectBackup = onSelectBackup
                )

                SecuritySubMode.ENCRYPTION -> SecurityEncryptionSubTabContent(
                    webDavConfig = webDavConfig,
                    onSaveEncryptionPassword = { finalEncryptionPassword ->
                        onSaveWebDavSettings(
                            webDavConfig.serverUrl,
                            webDavConfig.username,
                            webDavConfig.password,
                            finalEncryptionPassword,
                            webDavConfig.wifiAutoSyncEnabled && finalEncryptionPassword.isNotEmpty()
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun SecuritySyncSubTabContent(
    webDavConfig: WebDavBackupManager.WebDavConfig,
    onOpenEncryptionSubTab: () -> Unit,
    onSaveSync: (
        serverUrl: String,
        username: String,
        password: String,
        wifiAutoSyncEnabled: Boolean
    ) -> Unit
) {
    val context = LocalContext.current
    val hasSavedWebDavPassword = webDavConfig.password.isNotEmpty()
    val hasSavedEncryptionPassword = webDavConfig.encryptionPassword.isNotEmpty()
    val passwordKeyboardOptions = remember {
        KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false
        )
    }

    var serverUrlInput by remember(webDavConfig) { mutableStateOf(webDavConfig.serverUrl) }
    var usernameInput by remember(webDavConfig) { mutableStateOf(webDavConfig.username) }
    // 出于安全考虑，已保存的应用密码绝不回填明文到输入框中；
    // 仅在用户输入新密码的当下允许临时切换“显示/隐藏”核对，保存后立即清空界面输入态。
    var passwordInput by remember(webDavConfig) { mutableStateOf("") }
    var clearSavedWebDavPassword by remember(webDavConfig) { mutableStateOf(false) }
    var passwordVisible by remember(webDavConfig) { mutableStateOf(false) }
    var serverUrlInvalidError by remember(webDavConfig) { mutableStateOf(false) }
    var wifiAutoSyncInput by remember(webDavConfig) {
        mutableStateOf(webDavConfig.wifiAutoSyncEnabled)
    }

    val isServerUrlUnsafe = serverUrlInput.isNotBlank() &&
        !WebDavBackupManager.isAllowedServerUrl(serverUrlInput)
    val showServerUrlError = serverUrlInvalidError || isServerUrlUnsafe

    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant
    val fieldTextStyle = MaterialTheme.typography.bodyMedium
    val fieldShape = RoundedCornerShape(8.dp)

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "WebDAV 云端同步",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )
                SmartOutlinedTextField(
                    value = serverUrlInput,
                    onValueChange = {
                        serverUrlInput = it
                        serverUrlInvalidError = false
                    },
                    label = { Text("地址", style = MaterialTheme.typography.labelMedium) },
                    textStyle = fieldTextStyle,
                    shape = fieldShape,
                    singleLine = true,
                    isError = showServerUrlError,
                    modifier = Modifier.fillMaxWidth()
                )
                if (showServerUrlError) {
                    Text(
                        text = "公网 WebDAV 服务器必须使用 https:// 加密地址",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                SmartOutlinedTextField(
                    value = usernameInput,
                    onValueChange = { usernameInput = it },
                    label = { Text("账号", style = MaterialTheme.typography.labelMedium) },
                    textStyle = fieldTextStyle,
                    shape = fieldShape,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                SmartOutlinedTextField(
                    value = passwordInput,
                    onValueChange = {
                        passwordInput = it
                        if (it.isNotEmpty()) {
                            clearSavedWebDavPassword = false
                        } else {
                            passwordVisible = false
                        }
                    },
                    label = {
                        Text(
                            text = if (hasSavedWebDavPassword && !clearSavedWebDavPassword) {
                                "新应用密码（已保存，留空保持不变）"
                            } else {
                                "应用密码（留空则不上传）"
                            },
                            style = MaterialTheme.typography.labelMedium
                        )
                    },
                    textStyle = fieldTextStyle,
                    shape = fieldShape,
                    singleLine = true,
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = passwordKeyboardOptions,
                    trailingIcon = when {
                        passwordInput.isNotEmpty() -> {
                            {
                                TextButton(
                                    onClick = { passwordVisible = !passwordVisible },
                                    modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        text = if (passwordVisible) "隐藏" else "显示",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = contentColor
                                    )
                                }
                            }
                        }
                        hasSavedWebDavPassword && !clearSavedWebDavPassword -> {
                            {
                                TextButton(
                                    onClick = { clearSavedWebDavPassword = true },
                                    modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        text = "清除",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = mutedText
                                    )
                                }
                            }
                        }
                        hasSavedWebDavPassword && clearSavedWebDavPassword -> {
                            {
                                TextButton(
                                    onClick = { clearSavedWebDavPassword = false },
                                    modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        text = "撤销",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = contentColor
                                    )
                                }
                            }
                        }
                        else -> null
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (hasSavedWebDavPassword && clearSavedWebDavPassword && passwordInput.isEmpty()) {
                    Text(
                        text = "点击保存后将清除应用密码并停止云端上传",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            HorizontalDivider(color = hairlineBorder)

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val canEnableWifiSync = hasSavedEncryptionPassword
                val effectiveWifiSyncChecked = wifiAutoSyncInput && canEnableWifiSync
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "局域网自动同步",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor
                    )
                    if (!canEnableWifiSync) {
                        Text(
                            text = "去「加密」设密码",
                            style = MaterialTheme.typography.labelMedium,
                            color = contentColor.copy(alpha = 0.85f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable(onClick = onOpenEncryptionSubTab)
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = canEnableWifiSync) {
                            wifiAutoSyncInput = !effectiveWifiSyncChecked
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = effectiveWifiSyncChecked,
                        onCheckedChange = { checked -> wifiAutoSyncInput = checked },
                        enabled = canEnableWifiSync,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "同一 Wi-Fi 下同时打开时同步",
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor.copy(alpha = if (canEnableWifiSync) 1f else 0.45f)
                    )
                }
                Text(
                    text = if (canEnableWifiSync) {
                        "复用「加密」页的数据加密密码，两台设备密码一致时自动加密同步笔记与设置"
                    } else {
                        "需先在「加密」页设置数据加密密码，两台设备密码一致即可自动同步"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 16.sp,
                    color = mutedText
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = hairlineBorder)
        Spacer(modifier = Modifier.height(10.dp))

        val isEInkSync = LocalIsEInkTheme.current
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (isEInkSync) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primary)
                .then(
                    if (isEInkSync) {
                        Modifier.border(
                            width = 1.5.dp,
                            color = MaterialTheme.colorScheme.outline,
                            shape = RoundedCornerShape(10.dp)
                        )
                    } else {
                        Modifier
                    }
                )
                .clickable {
                    if (isServerUrlUnsafe) {
                        serverUrlInvalidError = true
                        return@clickable
                    }
                    val finalWebDavPassword = when {
                        passwordInput.isNotEmpty() -> passwordInput
                        hasSavedWebDavPassword && !clearSavedWebDavPassword -> webDavConfig.password
                        else -> ""
                    }
                    onSaveSync(
                        serverUrlInput,
                        usernameInput,
                        finalWebDavPassword,
                        wifiAutoSyncInput && hasSavedEncryptionPassword
                    )
                    passwordInput = ""
                    passwordVisible = false
                    clearSavedWebDavPassword = false
                    Toast.makeText(context, "同步设置已保存", Toast.LENGTH_SHORT).show()
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "保存同步设置",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isEInkSync) FontWeight.Bold else FontWeight.SemiBold,
                color = if (isEInkSync) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimary
            )
        }
    }
}

@Composable
private fun SecurityEncryptionSubTabContent(
    webDavConfig: WebDavBackupManager.WebDavConfig,
    onSaveEncryptionPassword: (finalEncryptionPassword: String) -> Unit
) {
    val context = LocalContext.current
    val isEInkTheme = LocalIsEInkTheme.current
    val hasSavedEncryptionPassword = webDavConfig.encryptionPassword.isNotEmpty()
    val passwordKeyboardOptions = remember {
        KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false
        )
    }

    // 出于安全考虑，已保存的加密密码绝不回填明文到输入框中；
    // 仅在用户输入新密码的当下允许临时切换“显示/隐藏”核对，保存后立即清空界面输入态。
    var encryptionPasswordInput by remember(webDavConfig) { mutableStateOf("") }
    var clearSavedEncryptionPassword by remember(webDavConfig) { mutableStateOf(false) }
    var encryptionPasswordVisible by remember(webDavConfig) { mutableStateOf(false) }
    var confirmEncryptionPasswordInput by remember(webDavConfig) { mutableStateOf("") }
    var confirmEncryptionPasswordVisible by remember(webDavConfig) { mutableStateOf(false) }
    var encryptionPasswordMismatchError by remember(webDavConfig) { mutableStateOf(false) }

    val isEncryptionPasswordMismatch = encryptionPasswordInput.isNotEmpty() &&
        encryptionPasswordInput != confirmEncryptionPasswordInput
    val showMismatchError = encryptionPasswordMismatchError ||
        (confirmEncryptionPasswordInput.isNotEmpty() && isEncryptionPasswordMismatch)
    val hasPendingPasswordChange = encryptionPasswordInput.isNotEmpty() ||
        (hasSavedEncryptionPassword && clearSavedEncryptionPassword)

    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant
    val fieldTextStyle = MaterialTheme.typography.bodyMedium
    val fieldShape = RoundedCornerShape(8.dp)

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val canAuthDevice = remember(context) { AppLockManager.canAuthenticate(context) }
                var appLockEnabled by remember { mutableStateOf(AppLockManager.isAppLockEnabled(context)) }
                var gracePeriodMs by remember { mutableStateOf(AppLockManager.getGracePeriodMs(context)) }
                val hostActivity = remember(context) { context.findFragmentActivity() }

                val toggleAppLock: (Boolean) -> Unit = { targetEnabled ->
                    if (targetEnabled && !AppLockManager.canAuthenticate(context)) {
                        Toast.makeText(
                            context,
                            "当前设备未设置指纹或锁屏密码，已自动保持本地数据库透明硬件加密",
                            Toast.LENGTH_LONG
                        ).show()
                    } else if (hostActivity == null) {
                        Toast.makeText(context, "当前窗口不支持系统验证", Toast.LENGTH_SHORT).show()
                    } else {
                        AppLockManager.authenticate(
                            activity = hostActivity,
                            title = if (targetEnabled) "开启应用安全锁" else "关闭应用安全锁",
                            subtitle = if (targetEnabled) {
                                "验证通过后开启，支持指纹与系统锁屏密码"
                            } else {
                                "验证通过后关闭应用安全锁"
                            },
                            onSuccess = {
                                AppLockManager.setAppLockEnabled(context, targetEnabled)
                                AppLockManager.syncWindowSecureFlag(hostActivity)
                                appLockEnabled = targetEnabled
                                Toast.makeText(
                                    context,
                                    if (targetEnabled) "已开启应用安全锁" else "已关闭应用安全锁",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            onError = { errMsg ->
                                if (!errMsg.isNullOrBlank()) {
                                    Toast.makeText(context, errMsg, Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    }
                }

                Text(
                    text = "本地数据库与应用锁",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )
                Text(
                    text = if (com.feiji.bulletnotes.data.DatabaseKeyManager.isEncryptionActive) {
                        "本地数据库已启用硬件密钥透明加密（SQLCipher Raw Key）"
                    } else {
                        "本地数据库当前以兼容模式运行，下次重启将自动重试硬件密钥加密"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 16.sp,
                    color = mutedText
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { toggleAppLock(!appLockEnabled) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = appLockEnabled,
                        onCheckedChange = { checked -> toggleAppLock(checked) },
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "应用安全锁（指纹 / 锁屏验证）",
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor
                    )
                }

                if (appLockEnabled) {
                    Text(
                        text = "退后台免重验宽限时间",
                        style = MaterialTheme.typography.labelMedium,
                        color = mutedText
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, hairlineBorder, RoundedCornerShape(8.dp))
                            .padding(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppLockManager.GRACE_PERIOD_OPTIONS.forEach { (label, optionMs) ->
                            val selected = gracePeriodMs == optionMs
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 30.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        when {
                                            !selected -> Color.Transparent
                                            isEInkTheme -> MaterialTheme.colorScheme.surface
                                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                                        }
                                    )
                                    .then(
                                        if (selected && isEInkTheme) {
                                            Modifier.border(
                                                width = 1.2.dp,
                                                color = MaterialTheme.colorScheme.outline,
                                                shape = RoundedCornerShape(6.dp)
                                            )
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .clickable {
                                        gracePeriodMs = optionMs
                                        AppLockManager.setGracePeriodMs(context, optionMs)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    fontWeight = when {
                                        selected && isEInkTheme -> FontWeight.Bold
                                        selected -> FontWeight.SemiBold
                                        else -> FontWeight.Normal
                                    },
                                    color = if (selected) contentColor else mutedText
                                )
                            }
                        }
                    }
                }

                Text(
                    text = if (canAuthDevice) {
                        "默认关闭，开关即时生效；开启后离开超过宽限时间需验证解锁，并隐藏锁屏闹钟正文与最近任务预览"
                    } else {
                        "当前设备未检测到指纹或系统锁屏密码，已自动保持本地数据库透明硬件加密"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 16.sp,
                    color = mutedText
                )
            }

            HorizontalDivider(color = hairlineBorder)

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "同步与备份加密密码",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor
                    )
                    if (hasSavedEncryptionPassword && encryptionPasswordInput.isEmpty()) {
                        if (!clearSavedEncryptionPassword) {
                            Text(
                                text = "清除密码",
                                style = MaterialTheme.typography.labelMedium,
                                color = mutedText,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable {
                                        clearSavedEncryptionPassword = true
                                        encryptionPasswordMismatchError = false
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        } else {
                            Text(
                                text = "撤销清除",
                                style = MaterialTheme.typography.labelMedium,
                                color = contentColor,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable {
                                        clearSavedEncryptionPassword = false
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = "同时用于本地备份文件、WebDAV 云端备份及局域网自动同步加密（Argon2id + AES-256-GCM）",
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 16.sp,
                    color = mutedText
                )
                if (hasSavedEncryptionPassword && encryptionPasswordInput.isEmpty()) {
                    Text(
                        text = if (clearSavedEncryptionPassword) {
                            "点击保存后将清除加密密码（关闭备份加密与局域网自动同步）"
                        } else {
                            "已设置加密密码（不回显明文；下方留空则保持不变）"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (clearSavedEncryptionPassword) MaterialTheme.colorScheme.error else mutedText
                    )
                }
                SmartOutlinedTextField(
                    value = encryptionPasswordInput,
                    onValueChange = {
                        encryptionPasswordInput = it
                        if (it.isNotEmpty()) {
                            clearSavedEncryptionPassword = false
                        } else {
                            confirmEncryptionPasswordInput = ""
                            encryptionPasswordVisible = false
                            confirmEncryptionPasswordVisible = false
                        }
                        encryptionPasswordMismatchError = false
                    },
                    label = {
                        Text(
                            text = if (hasSavedEncryptionPassword && !clearSavedEncryptionPassword) {
                                "新加密密码（留空保持不变）"
                            } else {
                                "加密密码（留空则不加密）"
                            },
                            style = MaterialTheme.typography.labelMedium
                        )
                    },
                    textStyle = fieldTextStyle,
                    shape = fieldShape,
                    singleLine = true,
                    visualTransformation = if (encryptionPasswordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = passwordKeyboardOptions,
                    trailingIcon = if (encryptionPasswordInput.isNotEmpty()) {
                        {
                            TextButton(
                                onClick = { encryptionPasswordVisible = !encryptionPasswordVisible },
                                modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text(
                                    text = if (encryptionPasswordVisible) "隐藏" else "显示",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = contentColor
                                )
                            }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (encryptionPasswordInput.isNotEmpty()) {
                    val pwd = encryptionPasswordInput
                    val charClasses = listOf(
                        pwd.any { it in 'a'..'z' },
                        pwd.any { it in 'A'..'Z' },
                        pwd.any { it.isDigit() },
                        pwd.any { !it.isLetterOrDigit() || it.code > 127 }
                    ).count { it }
                    val (strengthHint, isWeak) = when {
                        pwd.length < 8 || (pwd.length < 10 && charClasses <= 1) ->
                            "密码强度：弱（建议至少 10 位以上并混合字符，Argon2id 加密）" to true
                        (pwd.length >= 12 && charClasses >= 2) || pwd.length >= 16 ->
                            "密码强度：强（Argon2id + AES-256-GCM 加密）" to false
                        else ->
                            "密码强度：中（建议 12 位以上以提升离线抗破解强度）" to false
                    }
                    Text(
                        text = strengthHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isWeak) MaterialTheme.colorScheme.error else mutedText
                    )
                    SmartOutlinedTextField(
                        value = confirmEncryptionPasswordInput,
                        onValueChange = {
                            confirmEncryptionPasswordInput = it
                            if (it.isEmpty()) {
                                confirmEncryptionPasswordVisible = false
                            }
                            encryptionPasswordMismatchError = false
                        },
                        label = { Text("确认新加密密码", style = MaterialTheme.typography.labelMedium) },
                        textStyle = fieldTextStyle,
                        shape = fieldShape,
                        singleLine = true,
                        isError = showMismatchError,
                        visualTransformation = if (confirmEncryptionPasswordVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = passwordKeyboardOptions,
                        trailingIcon = if (confirmEncryptionPasswordInput.isNotEmpty()) {
                            {
                                TextButton(
                                    onClick = { confirmEncryptionPasswordVisible = !confirmEncryptionPasswordVisible },
                                    modifier = Modifier.defaultMinSize(minWidth = 1.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        text = if (confirmEncryptionPasswordVisible) "隐藏" else "显示",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = contentColor
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (showMismatchError) {
                    Text(
                        text = "两次输入的加密密码不一致",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = hairlineBorder)
        Spacer(modifier = Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (isEInkTheme) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primary)
                .then(
                    if (isEInkTheme) {
                        Modifier.border(
                            width = 1.5.dp,
                            color = MaterialTheme.colorScheme.outline,
                            shape = RoundedCornerShape(10.dp)
                        )
                    } else {
                        Modifier
                    }
                )
                .clickable {
                    if (isEncryptionPasswordMismatch) {
                        encryptionPasswordMismatchError = true
                        return@clickable
                    }
                    if (!hasPendingPasswordChange) {
                        Toast.makeText(
                            context,
                            if (hasSavedEncryptionPassword) "加密密码未更改" else "未设置加密密码",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@clickable
                    }
                    val finalEncryptionPassword = when {
                        encryptionPasswordInput.isNotEmpty() -> encryptionPasswordInput
                        hasSavedEncryptionPassword && !clearSavedEncryptionPassword -> webDavConfig.encryptionPassword
                        else -> ""
                    }
                    onSaveEncryptionPassword(finalEncryptionPassword)
                    // 保存后立即清空界面密码输入态，确保不残留任何明文回显
                    encryptionPasswordInput = ""
                    encryptionPasswordVisible = false
                    confirmEncryptionPasswordInput = ""
                    confirmEncryptionPasswordVisible = false
                    clearSavedEncryptionPassword = false
                    Toast.makeText(
                        context,
                        if (finalEncryptionPassword.isNotEmpty()) "加密密码已保存" else "已清除加密密码",
                        Toast.LENGTH_SHORT
                    ).show()
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (clearSavedEncryptionPassword && encryptionPasswordInput.isEmpty()) {
                    "确认清除加密密码"
                } else {
                    "保存加密密码"
                },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isEInkTheme) FontWeight.Bold else FontWeight.SemiBold,
                color = if (isEInkTheme) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimary
            )
        }
    }
}

@Composable
private fun BackupRestoreTabContent(
    backupFiles: List<BackupManager.BackupFile>,
    backupFolderName: String?,
    hasEncryptionPassword: Boolean,
    onOpenEncryptionSubTab: () -> Unit,
    onRefresh: () -> Unit,
    onChangeBackupFolder: () -> Unit,
    onSelectBackup: (BackupManager.BackupFile) -> Unit
) {
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "本地备份目录",
                    fontSize = 11.sp,
                    color = mutedText
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = backupFolderName ?: "未设置或已失效",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (backupFolderName != null) contentColor else MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, hairlineBorder, RoundedCornerShape(8.dp))
                    .clickable(onClick = onChangeBackupFolder)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (backupFolderName != null) "更换文件夹" else "选择文件夹",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = contentColor.copy(alpha = 0.85f)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, hairlineBorder, RoundedCornerShape(9.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (hasEncryptionPassword) {
                    "备份加密：已开启（Argon2id）"
                } else {
                    "备份加密：未开启（明文备份）"
                },
                fontSize = 12.sp,
                color = mutedText,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (hasEncryptionPassword) "管理" else "去设置",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = contentColor.copy(alpha = 0.85f),
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(onClick = onOpenEncryptionSubTab)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "点击任意备份文件可覆盖恢复笔记",
                fontSize = 12.sp,
                color = mutedText,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, hairlineBorder, RoundedCornerShape(8.dp))
                    .clickable(onClick = onRefresh)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "刷新",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = contentColor.copy(alpha = 0.78f)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (backupFiles.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (backupFolderName == null) {
                        "请先选择本地备份文件夹"
                    } else {
                        "没有找到飞记备份文件，或正在读取"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = mutedText
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 4.dp)
            ) {
                items(backupFiles, key = { it.uri.toString() }) { file ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                            .clickable { onSelectBackup(file) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = file.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "恢复",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = mutedText
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolsTabContent(
    subMode: ToolsSubMode,
    onSelectSubMode: (ToolsSubMode) -> Unit,
    memoryCurveConfig: MemoryCurveConfig,
    onSaveMemoryCurveConfig: (MemoryCurveConfig) -> Unit,
    autoDeleteOriginalPhotos: Boolean,
    onSetAutoDeleteOriginalPhotos: (Boolean) -> Unit,
    autoDeleteOriginalVideos: Boolean,
    onSetAutoDeleteOriginalVideos: (Boolean) -> Unit,
    pdfExportState: NoteViewModel.PdfExportUiState,
    onRefreshPhotoNotesExportSummary: () -> Unit,
    onExportPhotoNotesPdf: (Uri, PdfPagePreset, Boolean) -> Unit,
    onCancelPhotoNotesPdfExport: () -> Unit
) {
    val isEInkTheme = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部二级分段切换：记忆 / 词典 / 媒体
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, hairlineBorder, RoundedCornerShape(9.dp))
                .padding(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolsSubMode.entries.forEach { mode ->
                val selected = subMode == mode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 31.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            when {
                                !selected -> Color.Transparent
                                isEInkTheme -> MaterialTheme.colorScheme.surface
                                else -> MaterialTheme.colorScheme.surfaceContainerHighest
                            }
                        )
                        .then(
                            if (selected && isEInkTheme) {
                                Modifier.border(
                                    width = 1.2.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                    shape = RoundedCornerShape(7.dp)
                                )
                            } else {
                                Modifier
                            }
                        )
                        .clickable { onSelectSubMode(mode) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.label,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        fontWeight = when {
                            selected && isEInkTheme -> FontWeight.Bold
                            selected -> FontWeight.SemiBold
                            else -> FontWeight.Normal
                        },
                        color = if (selected) contentColor else mutedText
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            when (subMode) {
                ToolsSubMode.MEMORY -> MemoryCurveTabContent(
                    initialConfig = memoryCurveConfig,
                    onSave = onSaveMemoryCurveConfig
                )

                ToolsSubMode.DICTIONARY -> DictionarySettingsTabContent()

                ToolsSubMode.MEDIA -> MediaSettingsTabContent(
                    autoDeleteOriginalPhotos = autoDeleteOriginalPhotos,
                    onSetAutoDeleteOriginalPhotos = onSetAutoDeleteOriginalPhotos,
                    autoDeleteOriginalVideos = autoDeleteOriginalVideos,
                    onSetAutoDeleteOriginalVideos = onSetAutoDeleteOriginalVideos,
                    pdfExportState = pdfExportState,
                    onRefreshPhotoNotesExportSummary = onRefreshPhotoNotesExportSummary,
                    onExportPhotoNotesPdf = onExportPhotoNotesPdf,
                    onCancelPhotoNotesPdfExport = onCancelPhotoNotesPdfExport
                )
            }
        }
    }
}

@Composable
private fun MediaSettingsTabContent(
    autoDeleteOriginalPhotos: Boolean,
    onSetAutoDeleteOriginalPhotos: (Boolean) -> Unit,
    autoDeleteOriginalVideos: Boolean,
    onSetAutoDeleteOriginalVideos: (Boolean) -> Unit,
    pdfExportState: NoteViewModel.PdfExportUiState,
    onRefreshPhotoNotesExportSummary: () -> Unit,
    onExportPhotoNotesPdf: (Uri, PdfPagePreset, Boolean) -> Unit,
    onCancelPhotoNotesPdfExport: () -> Unit
) {
    val context = LocalContext.current
    val isEInkTheme = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant

    var selectedPreset by remember { mutableStateOf(PdfPagePreset.PHONE) }
    var sortAscending by remember { mutableStateOf(true) }

    val createPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            onExportPhotoNotesPdf(uri, selectedPreset, sortAscending)
        }
    }

    LaunchedEffect(Unit) {
        onRefreshPhotoNotesExportSummary()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, hairlineBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "导入后自动清理原文件",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSetAutoDeleteOriginalPhotos(!autoDeleteOriginalPhotos) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = autoDeleteOriginalPhotos,
                        onCheckedChange = { checked -> onSetAutoDeleteOriginalPhotos(checked) },
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "导入照片后自动删除原图",
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSetAutoDeleteOriginalVideos(!autoDeleteOriginalVideos) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = autoDeleteOriginalVideos,
                        onCheckedChange = { checked -> onSetAutoDeleteOriginalVideos(checked) },
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "导入视频后自动删除原视频",
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor
                    )
                }
                Text(
                    text = "仅在压缩落盘、校验完整并成功写入笔记后，才自动删除对应的系统相册原图/原视频；导入失败或中途取消绝不删原文件。Android 11 及以上系统因安全机制会弹出一次系统确认框，轻点「允许」即可删除。",
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 17.sp,
                    color = mutedText
                )
            }
        }

        // 导出照片笔记（PDF 图文混排）
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, hairlineBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "导出照片笔记（PDF）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )

                val summaryText = when {
                    pdfExportState.isLoadingSummary && pdfExportState.summary.noteCount == 0 ->
                        "正在统计含照片的笔记…"
                    pdfExportState.summary.noteCount == 0 ->
                        "暂无包含照片的笔记可导出（仅导出含本地照片的未删除笔记）"
                    else ->
                        "共 ${pdfExportState.summary.noteCount} 条含照片笔记 · ${pdfExportState.summary.photoCount} 张照片（图文混排，自动忽略纯文字与视频）"
                }
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 17.sp,
                    color = mutedText
                )

                // 文档尺寸切换：手机屏幕 / 电脑屏幕（A4 横版）
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "文档尺寸",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = contentColor
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                                    alpha = if (isEInkTheme) 0f else 0.55f
                                )
                            )
                            .border(1.dp, hairlineBorder, RoundedCornerShape(8.dp))
                            .padding(3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ThemeSwitchSegment(
                            label = PdfPagePreset.PHONE.label,
                            selected = selectedPreset == PdfPagePreset.PHONE,
                            onClick = {
                                if (!pdfExportState.isExporting) {
                                    selectedPreset = PdfPagePreset.PHONE
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        ThemeSwitchSegment(
                            label = PdfPagePreset.DESKTOP.label,
                            selected = selectedPreset == PdfPagePreset.DESKTOP,
                            onClick = {
                                if (!pdfExportState.isExporting) {
                                    selectedPreset = PdfPagePreset.DESKTOP
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        text = selectedPreset.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        fontSize = 11.5.sp,
                        color = mutedText
                    )
                }

                // 排序方式切换：由旧到新 / 由新到旧
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "排序方式",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = contentColor
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                                    alpha = if (isEInkTheme) 0f else 0.55f
                                )
                            )
                            .border(1.dp, hairlineBorder, RoundedCornerShape(8.dp))
                            .padding(3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ThemeSwitchSegment(
                            label = "由旧到新",
                            selected = sortAscending,
                            onClick = {
                                if (!pdfExportState.isExporting) {
                                    sortAscending = true
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        ThemeSwitchSegment(
                            label = "由新到旧",
                            selected = !sortAscending,
                            onClick = {
                                if (!pdfExportState.isExporting) {
                                    sortAscending = false
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (pdfExportState.isExporting) {
                    val progress = pdfExportState.progress
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (progress != null && progress.totalNotes > 0) {
                            val fraction = (progress.processedNotes.toFloat() / progress.totalNotes.toFloat())
                                .coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = if (isEInkTheme) contentColor else MaterialTheme.colorScheme.primary,
                                trackColor = hairlineBorder
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = if (isEInkTheme) contentColor else MaterialTheme.colorScheme.primary,
                                trackColor = hairlineBorder
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val statusText = if (progress != null && progress.totalNotes > 0) {
                                "正在排版 ${progress.processedNotes}/${progress.totalNotes} 条 · 已生成 ${progress.currentPage} 页"
                            } else {
                                "正在准备导出 PDF…"
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = mutedText,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .border(1.dp, hairlineBorder, RoundedCornerShape(6.dp))
                                    .clickable { onCancelPhotoNotesPdfExport() }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "取消",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = contentColor
                                )
                            }
                        }
                    }
                } else {
                    val canExport = !pdfExportState.isLoadingSummary && pdfExportState.summary.noteCount > 0
                    val primaryBg = when {
                        !canExport -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                            alpha = if (isEInkTheme) 0f else 0.5f
                        )
                        isEInkTheme -> MaterialTheme.colorScheme.surface
                        else -> MaterialTheme.colorScheme.primary
                    }
                    val primaryTextColor = when {
                        !canExport -> mutedText
                        isEInkTheme -> contentColor
                        else -> MaterialTheme.colorScheme.onPrimary
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(primaryBg)
                            .then(
                                if (isEInkTheme || !canExport) {
                                    Modifier.border(
                                        width = if (isEInkTheme && canExport) 1.2.dp else 1.dp,
                                        color = if (isEInkTheme && canExport) {
                                            MaterialTheme.colorScheme.outline
                                        } else {
                                            hairlineBorder
                                        },
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .clickable(enabled = canExport) {
                                val defaultName = PhotoNotesPdfExporter.buildDefaultFilename(selectedPreset)
                                createPdfLauncher.launch(defaultName)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "选择保存位置并导出 PDF",
                            fontSize = 13.sp,
                            fontWeight = if (isEInkTheme && canExport) FontWeight.Bold else FontWeight.SemiBold,
                            color = primaryTextColor
                        )
                    }

                    pdfExportState.errorMessage?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isEInkTheme) contentColor else MaterialTheme.colorScheme.error
                        )
                    }

                    pdfExportState.lastResult?.let { result ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                                        alpha = if (isEInkTheme) 0f else 0.45f
                                    )
                                )
                                .border(1.dp, hairlineBorder, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "已导出（${result.preset.label}）：共 ${result.pageCount} 页 · ${result.noteCount} 条笔记 · ${result.photoCount} 张照片",
                                style = MaterialTheme.typography.bodySmall,
                                color = mutedText
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 32.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .border(
                                            width = if (isEInkTheme) 1.2.dp else 1.dp,
                                            color = if (isEInkTheme) MaterialTheme.colorScheme.outline else hairlineBorder,
                                            shape = RoundedCornerShape(7.dp)
                                        )
                                        .clickable {
                                            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                                setDataAndType(result.uri, "application/pdf")
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            val opened = runCatching {
                                                context.startActivity(viewIntent)
                                            }.isSuccess
                                            if (!opened) {
                                                Toast.makeText(
                                                    context,
                                                    "未找到可用的 PDF 阅读器",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                        .padding(vertical = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "打开查看",
                                        fontSize = 12.sp,
                                        fontWeight = if (isEInkTheme) FontWeight.Bold else FontWeight.Medium,
                                        color = contentColor
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 32.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .border(
                                            width = if (isEInkTheme) 1.2.dp else 1.dp,
                                            color = if (isEInkTheme) MaterialTheme.colorScheme.outline else hairlineBorder,
                                            shape = RoundedCornerShape(7.dp)
                                        )
                                        .clickable {
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "application/pdf"
                                                putExtra(Intent.EXTRA_STREAM, result.uri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            val shared = runCatching {
                                                context.startActivity(
                                                    Intent.createChooser(shareIntent, "分享 PDF")
                                                )
                                            }.isSuccess
                                            if (!shared) {
                                                Toast.makeText(
                                                    context,
                                                    "无法调起系统分享",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                        .padding(vertical = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "分享",
                                        fontSize = 12.sp,
                                        fontWeight = if (isEInkTheme) FontWeight.Bold else FontWeight.Medium,
                                        color = contentColor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, hairlineBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "照片 · Q85 高清均衡档",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )
                Text(
                    text = "• 常规照片长边最高 2560px，长图 2880px，超长截屏按短边 ≤ 1440px 保真缩放\n• JPEG 85 质量压缩，700 KB 以内正向 JPEG 原样保留，完整保留拍摄参数与 GPS",
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 18.sp,
                    color = mutedText
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, hairlineBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "视频 · 1080p H.265 丝滑档",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )
                Text(
                    text = "• 短边最高 1080p，保留原帧率（最高 60fps），优先 H.265 编码（设备不支持自动回退 H.264），HDR 自动转 SDR\n• 低码率合规 MP4 免重编码直接无损保留；完整保留拍摄时间与 GPS 地理位置\n• 不限时长与体积（按手机剩余存储空间自动保护），优先直读转码免占双倍临时空间",
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 18.sp,
                    color = mutedText
                )
            }
        }
    }
}

@Composable
private fun MemoryCurveTabContent(
    initialConfig: MemoryCurveConfig,
    onSave: (MemoryCurveConfig) -> Unit
) {
    val context = LocalContext.current
    var unfamiliarText by remember(initialConfig) { mutableStateOf(initialConfig.unfamiliarDays.toString()) }
    var initialSomewhatText by remember(initialConfig) { mutableStateOf(initialConfig.initialSomewhatDays.toString()) }
    var initialVeryText by remember(initialConfig) { mutableStateOf(initialConfig.initialVeryDays.toString()) }
    var easeFactorText by remember(initialConfig) { mutableStateOf(formatCurveDecimal(initialConfig.initialEaseFactor, 2)) }
    var somewhatMultText by remember(initialConfig) { mutableStateOf(formatCurveDecimal(initialConfig.somewhatMultiplier, 2)) }
    var maxIntervalText by remember(initialConfig) { mutableStateOf(initialConfig.maxIntervalDays.toString()) }

    val draftConfig = remember(
        unfamiliarText,
        initialSomewhatText,
        initialVeryText,
        easeFactorText,
        somewhatMultText,
        maxIntervalText
    ) {
        MemoryCurveConfig(
            unfamiliarDays = unfamiliarText.toIntOrNull() ?: initialConfig.unfamiliarDays,
            initialSomewhatDays = initialSomewhatText.toIntOrNull() ?: initialConfig.initialSomewhatDays,
            initialVeryDays = initialVeryText.toIntOrNull() ?: initialConfig.initialVeryDays,
            initialEaseFactor = easeFactorText.toFloatOrNull() ?: initialConfig.initialEaseFactor,
            somewhatMultiplier = somewhatMultText.toFloatOrNull() ?: initialConfig.somewhatMultiplier,
            maxIntervalDays = maxIntervalText.toIntOrNull() ?: initialConfig.maxIntervalDays
        ).normalized()
    }

    val veryPreview = remember(draftConfig) {
        SpacedRepetitionEngine.simulateIntervals(draftConfig, ReviewFamiliarity.VERY_FAMILIAR, 4)
            .joinToString(" → ") { "${it}天" }
    }
    val somewhatPreview = remember(draftConfig) {
        SpacedRepetitionEngine.simulateIntervals(draftConfig, ReviewFamiliarity.SOMEWHAT_FAMILIAR, 4)
            .joinToString(" → ") { "${it}天" }
    }

    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "自定义五角星知识卡片的复习间隔递增规则",
                fontSize = 12.sp,
                color = mutedText
            )

            CurveIntParameterRow(
                label = "陌生重学间隔",
                unit = "天",
                text = unfamiliarText,
                min = 1,
                max = 30,
                step = 1,
                fallback = draftConfig.unfamiliarDays,
                onTextChange = { unfamiliarText = it }
            )
            CurveIntParameterRow(
                label = "首次大概了解",
                unit = "天",
                text = initialSomewhatText,
                min = 1,
                max = 60,
                step = 1,
                fallback = draftConfig.initialSomewhatDays,
                onTextChange = { initialSomewhatText = it }
            )
            CurveIntParameterRow(
                label = "首次很熟悉",
                unit = "天",
                text = initialVeryText,
                min = 1,
                max = 90,
                step = 1,
                fallback = draftConfig.initialVeryDays,
                onTextChange = { initialVeryText = it }
            )

            HorizontalDivider(color = hairlineBorder.copy(alpha = 0.7f))

            CurveFloatParameterRow(
                label = "初始熟练倍率",
                unit = "×",
                text = easeFactorText,
                min = SpacedRepetitionEngine.MIN_EASE_FACTOR,
                max = SpacedRepetitionEngine.MAX_EASE_FACTOR,
                step = 0.1f,
                fallback = draftConfig.initialEaseFactor,
                onTextChange = { easeFactorText = it }
            )
            CurveFloatParameterRow(
                label = "大概了解系数",
                unit = "×",
                text = somewhatMultText,
                min = 0.30f,
                max = 1.00f,
                step = 0.05f,
                fallback = draftConfig.somewhatMultiplier,
                onTextChange = { somewhatMultText = it }
            )
            CurveIntParameterRow(
                label = "最大间隔上限",
                unit = "天",
                text = maxIntervalText,
                min = SpacedRepetitionEngine.MIN_MAX_INTERVAL_DAYS,
                max = SpacedRepetitionEngine.HARD_MAX_INTERVAL_DAYS,
                step = 30,
                fallback = draftConfig.maxIntervalDays,
                onTextChange = { maxIntervalText = it }
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "新卡节奏预览",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = mutedText
                )
                Text(
                    text = "很熟悉：$veryPreview",
                    fontSize = 12.sp,
                    color = contentColor.copy(alpha = 0.88f)
                )
                Text(
                    text = "大概了解：$somewhatPreview",
                    fontSize = 12.sp,
                    color = mutedText
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HorizontalDivider(color = hairlineBorder)
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .height(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                    .clickable {
                        val defaults = MemoryCurveConfig()
                        unfamiliarText = defaults.unfamiliarDays.toString()
                        initialSomewhatText = defaults.initialSomewhatDays.toString()
                        initialVeryText = defaults.initialVeryDays.toString()
                        easeFactorText = formatCurveDecimal(defaults.initialEaseFactor, 2)
                        somewhatMultText = formatCurveDecimal(defaults.somewhatMultiplier, 2)
                        maxIntervalText = defaults.maxIntervalDays.toString()
                    }
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "恢复默认",
                    style = MaterialTheme.typography.bodyMedium,
                    color = mutedText
                )
            }

            val isEInkCurve = LocalIsEInkTheme.current
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isEInkCurve) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primary)
                    .then(
                        if (isEInkCurve) {
                            Modifier.border(
                                width = 1.5.dp,
                                color = MaterialTheme.colorScheme.outline,
                                shape = RoundedCornerShape(10.dp)
                            )
                        } else {
                            Modifier
                        }
                    )
                    .clickable {
                        onSave(draftConfig)
                        Toast.makeText(context, "记忆曲线参数已保存", Toast.LENGTH_SHORT).show()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "保存参数",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isEInkCurve) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (isEInkCurve) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimary
                )
            }
        }
    }
}

@Composable
private fun CurveIntParameterRow(
    label: String,
    unit: String,
    text: String,
    min: Int,
    max: Int,
    step: Int,
    fallback: Int,
    onTextChange: (String) -> Unit
) {
    CurveParameterStepperRow(
        label = label,
        unit = unit,
        text = text,
        keyboardType = KeyboardType.Number,
        onTextChange = { raw ->
            onTextChange(raw.filter { it.isDigit() }.take(4))
        },
        onDecrement = {
            val current = text.toIntOrNull() ?: fallback
            onTextChange((current - step).coerceIn(min, max).toString())
        },
        onIncrement = {
            val current = text.toIntOrNull() ?: fallback
            onTextChange((current + step).coerceIn(min, max).toString())
        }
    )
}

@Composable
private fun CurveFloatParameterRow(
    label: String,
    unit: String,
    text: String,
    min: Float,
    max: Float,
    step: Float,
    fallback: Float,
    onTextChange: (String) -> Unit
) {
    CurveParameterStepperRow(
        label = label,
        unit = unit,
        text = text,
        keyboardType = KeyboardType.Decimal,
        onTextChange = { raw ->
            var dotSeen = false
            val filtered = buildString {
                for (ch in raw) {
                    if (ch.isDigit()) {
                        append(ch)
                    } else if (ch == '.' && !dotSeen) {
                        dotSeen = true
                        append(ch)
                    }
                }
            }.take(5)
            onTextChange(filtered)
        },
        onDecrement = {
            val current = text.toFloatOrNull() ?: fallback
            val next = (((current - step) * 100f).roundToInt() / 100f).coerceIn(min, max)
            onTextChange(formatCurveDecimal(next, 2))
        },
        onIncrement = {
            val current = text.toFloatOrNull() ?: fallback
            val next = (((current + step) * 100f).roundToInt() / 100f).coerceIn(min, max)
            onTextChange(formatCurveDecimal(next, 2))
        }
    )
}

@Composable
private fun CurveParameterStepperRow(
    label: String,
    unit: String,
    text: String,
    keyboardType: KeyboardType,
    onTextChange: (String) -> Unit,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit
) {
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val borderColor = MaterialTheme.colorScheme.outlineVariant

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = contentColor,
            modifier = Modifier.weight(1f)
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .border(1.dp, borderColor, RoundedCornerShape(7.dp))
                    .clickable(onClick = onDecrement),
                contentAlignment = Alignment.Center
            ) {
                Text(text = "−", fontSize = 15.sp, color = contentColor)
            }

            Box(
                modifier = Modifier
                    .width(56.dp)
                    .height(28.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, borderColor, RoundedCornerShape(7.dp))
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                var stepperFieldValue by remember {
                    mutableStateOf(TextFieldValue(text, TextRange(text.length)))
                }
                if (stepperFieldValue.text != text) {
                    stepperFieldValue = TextFieldValue(text, TextRange(text.length))
                }
                val stepperSmartSelection = remember { SmartSelectionController() }
                BasicTextField(
                    value = stepperFieldValue,
                    onValueChange = { incoming ->
                        val adjusted = stepperSmartSelection.adjustIncomingValue(
                            previous = stepperFieldValue,
                            incoming = incoming
                        )
                        val textChanged = adjusted.text != stepperFieldValue.text
                        stepperFieldValue = adjusted
                        if (textChanged) {
                            onTextChange(adjusted.text)
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = contentColor,
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.Medium
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    onTextLayout = { layout ->
                        stepperSmartSelection.layout = layout
                    },
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { innerTextField ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .smartSelectionObserver(
                                    key = label,
                                    controller = stepperSmartSelection,
                                    currentValue = stepperFieldValue,
                                    onSelectionChange = { newSelection ->
                                        stepperFieldValue = stepperFieldValue.copy(
                                            selection = newSelection
                                        )
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            innerTextField()
                        }
                    }
                )
            }

            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .border(1.dp, borderColor, RoundedCornerShape(7.dp))
                    .clickable(onClick = onIncrement),
                contentAlignment = Alignment.Center
            ) {
                Text(text = "+", fontSize = 15.sp, color = contentColor)
            }

            Text(
                text = unit,
                fontSize = 12.sp,
                color = mutedColor,
                modifier = Modifier.width(16.dp),
                textAlign = TextAlign.Center
            )
        }
    }
}

private fun formatCurveDecimal(value: Float, digits: Int): String =
    String.format(Locale.US, "%.${digits}f", value).trimEnd('0').trimEnd('.')

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DictionarySettingsTabContent() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant
    val isEInkDict = LocalIsEInkTheme.current
    val cardBg = MaterialTheme.colorScheme.surface
    val buttonBg = if (isEInkDict) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
    val dragHighlightBg = MaterialTheme.colorScheme.surfaceContainerHigh

    LaunchedEffect(Unit) {
        MdxDictionaryManager.ensureLoaded(context)
    }

    val dictionaries by MdxDictionaryManager.dictionaries.collectAsState()
    val preferredDictId by MdxDictionaryManager.preferredDictionaryId.collectAsState()
    val defaultCssName by MdxDictionaryManager.defaultCssName.collectAsState()
    var isImporting by remember { mutableStateOf(false) }
    var pendingCssTargetDictId by remember { mutableStateOf<String?>(null) }

    val orderedDicts = remember { mutableStateListOf<MdxDictionaryManager.DictionaryEntry>() }
    var draggingDictId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(dictionaries, draggingDictId) {
        if (draggingDictId == null) {
            orderedDicts.clear()
            orderedDicts.addAll(dictionaries)
        }
    }

    val libraryPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            isImporting = true
            scope.launch {
                val res = MdxDictionaryManager.importFiles(context, uris)
                isImporting = false
                res.onSuccess { msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        err.message ?: "导入词库失败",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    val cssPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val targetId = pendingCssTargetDictId
        pendingCssTargetDictId = null
        if (uri != null) {
            isImporting = true
            scope.launch {
                val res = MdxDictionaryManager.importCss(
                    context = context,
                    uri = uri,
                    targetDictionaryId = targetId
                )
                isImporting = false
                res.onSuccess { msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        err.message ?: "导入 CSS 样式失败",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    val rowHeightDp = 54.dp
    val rowStepPx = with(density) { (rowHeightDp + 0.5.dp).toPx() }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 顶部栏：左侧「词典」标题 + 右侧「↑ 导入词库」按钮
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "词典",
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = contentColor,
                modifier = Modifier.weight(1f)
            )

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(buttonBg)
                    .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                    .clickable(enabled = !isImporting) {
                        libraryPicker.launch(arrayOf("*/*"))
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DictUploadTrayIcon(color = contentColor)
                Text(
                    text = if (isImporting) "导入中…" else "导入词库",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = contentColor,
                    maxLines = 1
                )
            }
        }

        if (orderedDicts.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(cardBg)
                    .border(1.dp, hairlineBorder, RoundedCornerShape(14.dp))
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "暂无词典",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = contentColor
                    )
                    Text(
                        text = "点击右上角「导入词库」选择 .mdx 词典文件，导入后可为每本词典单独配置 .css 样式。",
                        style = MaterialTheme.typography.bodySmall,
                        color = mutedText,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 统一圆角分组卡片：每本词典单行展示，支持拖拽排序、点选优先词典、单独配/换样式、删除
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(cardBg)
                        .border(1.dp, hairlineBorder, RoundedCornerShape(14.dp))
                ) {
                    orderedDicts.forEachIndexed { index, dict ->
                        key(dict.id) {
                            if (index > 0) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = hairlineBorder.copy(alpha = 0.65f)
                                )
                            }

                            val isDragging = draggingDictId == dict.id
                            val isPreferred = dict.id == preferredDictId
                            val hasCss = dict.cssFileName != null

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(rowHeightDp)
                                    .zIndex(if (isDragging) 10f else 0f)
                                    .graphicsLayer {
                                        translationY = if (isDragging) dragOffsetY else 0f
                                    }
                                    .background(if (isDragging) dragHighlightBg else Color.Transparent)
                                    .padding(start = 6.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // 左侧 6 点拖拽手柄
                                Box(
                                    modifier = Modifier
                                        .width(26.dp)
                                        .fillMaxHeight()
                                        .pointerInput(dict.id) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    draggingDictId = dict.id
                                                    dragOffsetY = 0f
                                                    haptic.performHapticFeedback(
                                                        HapticFeedbackType.LongPress
                                                    )
                                                },
                                                onDragEnd = {
                                                    val finalIds = orderedDicts.map { it.id }
                                                    draggingDictId = null
                                                    dragOffsetY = 0f
                                                    MdxDictionaryManager.reorderDictionaries(
                                                        context,
                                                        finalIds
                                                    )
                                                },
                                                onDragCancel = {
                                                    val finalIds = orderedDicts.map { it.id }
                                                    draggingDictId = null
                                                    dragOffsetY = 0f
                                                    MdxDictionaryManager.reorderDictionaries(
                                                        context,
                                                        finalIds
                                                    )
                                                },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    dragOffsetY += dragAmount.y
                                                    var curIdx = orderedDicts.indexOfFirst {
                                                        it.id == dict.id
                                                    }
                                                    if (curIdx < 0) return@detectDragGestures

                                                    while (
                                                        dragOffsetY > rowStepPx * 0.52f &&
                                                        curIdx < orderedDicts.lastIndex
                                                    ) {
                                                        val item = orderedDicts.removeAt(curIdx)
                                                        orderedDicts.add(curIdx + 1, item)
                                                        curIdx++
                                                        dragOffsetY -= rowStepPx
                                                        haptic.performHapticFeedback(
                                                            HapticFeedbackType.TextHandleMove
                                                        )
                                                    }
                                                    while (
                                                        dragOffsetY < -rowStepPx * 0.52f &&
                                                        curIdx > 0
                                                    ) {
                                                        val item = orderedDicts.removeAt(curIdx)
                                                        orderedDicts.add(curIdx - 1, item)
                                                        curIdx--
                                                        dragOffsetY += rowStepPx
                                                        haptic.performHapticFeedback(
                                                            HapticFeedbackType.TextHandleMove
                                                        )
                                                    }

                                                    val minY = if (curIdx == 0) 0f else -rowStepPx
                                                    val maxY = if (curIdx == orderedDicts.lastIndex) {
                                                        0f
                                                    } else {
                                                        rowStepPx
                                                    }
                                                    dragOffsetY = dragOffsetY.coerceIn(minY, maxY)
                                                }
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    DictDragDotsIcon(color = mutedText.copy(alpha = 0.65f))
                                }

                                // 词典图标（[A] / ✓）+ 词典名称，点击切换优先词典
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            MdxDictionaryManager.togglePreferredDictionary(
                                                context,
                                                dict.id
                                            )
                                        }
                                        .padding(horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier.size(20.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isPreferred) {
                                            DictCheckmarkIcon(color = contentColor)
                                        } else {
                                            DictBookAIcon(color = mutedText.copy(alpha = 0.85f))
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = dict.displayFileName,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Normal,
                                        color = contentColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                // 单本词典样式按钮（</> 样式 / </> 换样式；长按已绑定样式可清除）
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .combinedClickable(
                                            enabled = !isImporting,
                                            onClick = {
                                                pendingCssTargetDictId = dict.id
                                                cssPicker.launch(arrayOf("*/*"))
                                            },
                                            onLongClick = {
                                                if (hasCss) {
                                                    MdxDictionaryManager.clearDictionaryCss(
                                                        context,
                                                        dict.id
                                                    )
                                                    Toast.makeText(
                                                        context,
                                                        "已清除「${dict.title}」的自定义样式",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                        )
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    DictCodeStyleIcon(color = mutedText.copy(alpha = 0.85f))
                                    Text(
                                        text = if (hasCss) "换样式" else "样式",
                                        fontSize = 13.sp,
                                        color = mutedText,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }

                                // 删除按钮
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            MdxDictionaryManager.deleteDictionary(context, dict.id)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    DictTrashIcon(color = mutedText.copy(alpha = 0.85f))
                                }
                            }
                        }
                    }
                }

                if (defaultCssName != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(cardBg)
                            .border(1.dp, hairlineBorder, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "通用样式：$defaultCssName",
                            style = MaterialTheme.typography.bodySmall,
                            color = mutedText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "清除",
                            style = MaterialTheme.typography.labelMedium,
                            color = mutedText,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { MdxDictionaryManager.clearDefaultCss(context) }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DictUploadTrayIcon(color: Color) {
    Canvas(modifier = Modifier.size(15.dp)) {
        val sw = 1.4.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        // 向上箭头竖杆
        drawLine(
            color = color,
            start = Offset(w * 0.5f, h * 0.68f),
            end = Offset(w * 0.5f, h * 0.18f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        // 箭头双翼
        val arrowPath = Path().apply {
            moveTo(w * 0.28f, h * 0.38f)
            lineTo(w * 0.5f, h * 0.16f)
            lineTo(w * 0.72f, h * 0.38f)
        }
        drawPath(arrowPath, color = color, style = stroke)
        // 底部托盘
        val trayPath = Path().apply {
            moveTo(w * 0.16f, h * 0.66f)
            lineTo(w * 0.16f, h * 0.84f)
            lineTo(w * 0.84f, h * 0.84f)
            lineTo(w * 0.84f, h * 0.66f)
        }
        drawPath(trayPath, color = color, style = stroke)
    }
}

@Composable
private fun DictDragDotsIcon(color: Color) {
    Canvas(modifier = Modifier.size(width = 10.dp, height = 16.dp)) {
        val r = 1.15.dp.toPx()
        val cols = listOf(size.width * 0.28f, size.width * 0.72f)
        val rows = listOf(size.height * 0.2f, size.height * 0.5f, size.height * 0.8f)
        for (cy in rows) {
            for (cx in cols) {
                drawCircle(color = color, radius = r, center = Offset(cx, cy))
            }
        }
    }
}

@Composable
private fun DictBookAIcon(color: Color) {
    Canvas(modifier = Modifier.size(17.dp)) {
        val sw = 1.3.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        // 外框（竖版词典封面轮廓）
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.16f, h * 0.08f),
            size = Size(w * 0.68f, h * 0.84f),
            cornerRadius = CornerRadius(2.2.dp.toPx(), 2.2.dp.toPx()),
            style = stroke
        )
        // 字母 A
        val aPath = Path().apply {
            moveTo(w * 0.36f, h * 0.63f)
            lineTo(w * 0.50f, h * 0.27f)
            lineTo(w * 0.64f, h * 0.63f)
        }
        drawPath(aPath, color = color, style = stroke)
        drawLine(
            color = color,
            start = Offset(w * 0.41f, h * 0.52f),
            end = Offset(w * 0.59f, h * 0.52f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        // 底部书脊横线
        drawLine(
            color = color,
            start = Offset(w * 0.28f, h * 0.78f),
            end = Offset(w * 0.72f, h * 0.78f),
            strokeWidth = sw * 0.85f,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun DictCheckmarkIcon(color: Color) {
    Canvas(modifier = Modifier.size(17.dp)) {
        val sw = 1.7.dp.toPx()
        val path = Path().apply {
            moveTo(size.width * 0.18f, size.height * 0.52f)
            lineTo(size.width * 0.42f, size.height * 0.76f)
            lineTo(size.width * 0.84f, size.height * 0.26f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun DictCodeStyleIcon(color: Color) {
    Canvas(modifier = Modifier.size(15.dp)) {
        val sw = 1.25.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        // 折角文档轮廓
        val docPath = Path().apply {
            moveTo(w * 0.18f, h * 0.10f)
            lineTo(w * 0.62f, h * 0.10f)
            lineTo(w * 0.84f, h * 0.32f)
            lineTo(w * 0.84f, h * 0.90f)
            lineTo(w * 0.18f, h * 0.90f)
            close()
        }
        drawPath(docPath, color = color, style = stroke)
        // 右上折角线
        val foldPath = Path().apply {
            moveTo(w * 0.60f, h * 0.10f)
            lineTo(w * 0.60f, h * 0.32f)
            lineTo(w * 0.84f, h * 0.32f)
        }
        drawPath(foldPath, color = color, style = stroke)
        // <> 代码括号
        val leftChevron = Path().apply {
            moveTo(w * 0.44f, h * 0.50f)
            lineTo(w * 0.31f, h * 0.62f)
            lineTo(w * 0.44f, h * 0.74f)
        }
        val rightChevron = Path().apply {
            moveTo(w * 0.58f, h * 0.50f)
            lineTo(w * 0.71f, h * 0.62f)
            lineTo(w * 0.58f, h * 0.74f)
        }
        drawPath(leftChevron, color = color, style = stroke)
        drawPath(rightChevron, color = color, style = stroke)
    }
}

@Composable
private fun DictTrashIcon(color: Color) {
    Canvas(modifier = Modifier.size(16.dp)) {
        val sw = 1.3.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        // 桶盖顶柄
        val handlePath = Path().apply {
            moveTo(w * 0.38f, h * 0.24f)
            lineTo(w * 0.38f, h * 0.14f)
            lineTo(w * 0.62f, h * 0.14f)
            lineTo(w * 0.62f, h * 0.24f)
        }
        drawPath(handlePath, color = color, style = stroke)
        // 桶盖横线
        drawLine(
            color = color,
            start = Offset(w * 0.16f, h * 0.24f),
            end = Offset(w * 0.84f, h * 0.24f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        // 桶身
        val bodyPath = Path().apply {
            moveTo(w * 0.25f, h * 0.26f)
            lineTo(w * 0.29f, h * 0.86f)
            lineTo(w * 0.71f, h * 0.86f)
            lineTo(w * 0.75f, h * 0.26f)
        }
        drawPath(bodyPath, color = color, style = stroke)
        // 桶内两条竖纹
        drawLine(
            color = color,
            start = Offset(w * 0.42f, h * 0.42f),
            end = Offset(w * 0.43f, h * 0.72f),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(w * 0.58f, h * 0.42f),
            end = Offset(w * 0.57f, h * 0.72f),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round
        )
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}



