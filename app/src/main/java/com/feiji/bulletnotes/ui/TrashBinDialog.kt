package com.feiji.bulletnotes.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.feiji.bulletnotes.data.MediaTrashStore
import com.feiji.bulletnotes.data.NoteEntity
import com.feiji.bulletnotes.data.NoteImageStore
import com.feiji.bulletnotes.data.NoteVideoStore
import com.feiji.bulletnotes.data.TrashedMediaItem
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme
import java.util.Locale

private const val TRASH_RETENTION_HOURS_MS = 72L * 60L * 60L * 1000L

/**
 * 极简编辑风（FeiArticle 样式）统一回收站弹窗：
 * - 统一 72 小时自动彻底清除规则（笔记与照片/视频一致）；
 * - 顶部双标签切换「笔记」与「照片与视频」，支持缩略图预览、一键还原、单条彻底删除与一键清空。
 */
@Composable
fun TrashBinDialog(
    trashNotes: List<NoteEntity>,
    trashedMedia: List<TrashedMediaItem>,
    onDismiss: () -> Unit,
    onRestore: (Long) -> Unit,
    onEmptyTrash: () -> Unit,
    onRestoreMedia: (String) -> Unit,
    onDeleteMedia: (String) -> Unit,
    onEmptyMediaTrash: () -> Unit
) {
    // 0 = 笔记, 1 = 照片与视频（若笔记回收站为空而有临时备份照片/视频，默认直达照片与视频页）
    var selectedTab by remember {
        mutableIntStateOf(if (trashNotes.isEmpty() && trashedMedia.isNotEmpty()) 1 else 0)
    }
    var showEmptyNotesConfirm by remember { mutableStateOf(false) }
    var showEmptyMediaConfirm by remember { mutableStateOf(false) }
    var pendingDeleteMedia by remember { mutableStateOf<TrashedMediaItem?>(null) }
    var previewMedia by remember { mutableStateOf<TrashedMediaItem?>(null) }

    val isEInk = LocalIsEInkTheme.current
    val contentColor = MaterialTheme.colorScheme.onSurface
    val dialogSurfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val subtleSurfaceColor = MaterialTheme.colorScheme.surfaceContainer
    val mutedText = MaterialTheme.colorScheme.onSurfaceVariant
    val hairlineBorder = MaterialTheme.colorScheme.outlineVariant
    val outerBorderColor = if (isEInk) MaterialTheme.colorScheme.outline else hairlineBorder

    val totalCount = trashNotes.size + trashedMedia.size
    val totalMediaBytes = remember(trashedMedia) {
        trashedMedia.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    }
    val canEmptyCurrentTab = if (selectedTab == 0) trashNotes.isNotEmpty() else trashedMedia.isNotEmpty()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.84f)
                .border(
                    width = if (isEInk) 1.5.dp else 1.dp,
                    color = outerBorderColor,
                    shape = RoundedCornerShape(18.dp)
                ),
            shape = RoundedCornerShape(18.dp),
            color = dialogSurfaceColor,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp)
            ) {
                // 顶部标题栏：左侧标题 + 72 小时自动清理规则；右侧清空当前页 + 关闭按钮
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (totalCount == 0) "回收站" else "回收站 · $totalCount",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = contentColor
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "进入超过 72 小时后自动彻底清除",
                            fontSize = 12.sp,
                            color = mutedText
                        )
                    }

                    if (canEmptyCurrentTab) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .border(
                                    width = 1.dp,
                                    color = hairlineBorder,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable {
                                    if (selectedTab == 0) {
                                        showEmptyNotesConfirm = true
                                    } else {
                                        showEmptyMediaConfirm = true
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "清空",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (isEInk) contentColor else contentColor.copy(alpha = 0.72f)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "关闭",
                            tint = if (isEInk) contentColor else contentColor.copy(alpha = 0.7f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // 极简双标签栏：笔记 / 照片与视频
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TrashTabChip(
                        label = if (trashNotes.isEmpty()) "笔记" else "笔记 · ${trashNotes.size}",
                        selected = selectedTab == 0,
                        isEInk = isEInk,
                        contentColor = contentColor,
                        mutedText = mutedText,
                        hairlineBorder = hairlineBorder,
                        selectedBg = subtleSurfaceColor,
                        modifier = Modifier.weight(1f),
                        onClick = { selectedTab = 0 }
                    )
                    TrashTabChip(
                        label = if (trashedMedia.isEmpty()) "照片与视频" else "照片与视频 · ${trashedMedia.size}",
                        selected = selectedTab == 1,
                        isEInk = isEInk,
                        contentColor = contentColor,
                        mutedText = mutedText,
                        hairlineBorder = hairlineBorder,
                        selectedBg = subtleSurfaceColor,
                        modifier = Modifier.weight(1f),
                        onClick = { selectedTab = 1 }
                    )
                }

                HorizontalDivider(color = hairlineBorder)

                Spacer(modifier = Modifier.height(10.dp))

                val nowMillis = System.currentTimeMillis()
                if (selectedTab == 0) {
                    if (trashNotes.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "暂无已删除的笔记",
                                style = MaterialTheme.typography.bodyMedium,
                                color = mutedText
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentPadding = PaddingValues(bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(trashNotes, key = { it.id }) { note ->
                                val deletedAt = note.deletedAt ?: note.updatedAt
                                val remainingText = formatTrashRemainingTime72h(deletedAt, nowMillis)

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(
                                            width = 1.dp,
                                            color = hairlineBorder,
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        val attachments = remember(note.attachmentsJson) {
                                            NoteImageStore.parseAttachments(note.attachmentsJson)
                                        }
                                        val hasVideo = attachments.any { it.isVideo }
                                        val attCount = attachments.size
                                        val emptyText = when {
                                            hasVideo -> "[视频]"
                                            attCount == 1 -> "[图片]"
                                            attCount > 1 -> "[$attCount 张图片]"
                                            else -> "（空笔记）"
                                        }
                                        MarkdownPreviewText(
                                            content = note.content,
                                            maxLines = 2,
                                            emptyPlaceholder = emptyText,
                                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                                color = contentColor
                                            )
                                        )
                                        Spacer(modifier = Modifier.height(5.dp))
                                        val metaSuffix = when {
                                            hasVideo && note.content.isNotBlank() -> " · 视频"
                                            attCount > 0 && note.content.isNotBlank() -> " · ${attCount}图"
                                            else -> ""
                                        }
                                        Text(
                                            text = "${note.dateString} · $remainingText$metaSuffix",
                                            fontSize = 11.sp,
                                            color = mutedText
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(8.dp))

                                    RestoreIconButton(
                                        tint = if (isEInk) contentColor else contentColor.copy(alpha = 0.75f),
                                        contentDesc = "恢复笔记",
                                        onClick = { onRestore(note.id) }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    if (trashedMedia.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(horizontal = 24.dp)
                            ) {
                                Text(
                                    text = "暂无临时备份的照片或视频",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = mutedText
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "编辑笔记时删除的照片与视频会先在此保留 72 小时，并同步保留在备份目录的临时备份文件夹中",
                                    fontSize = 11.sp,
                                    color = mutedText.copy(alpha = if (isEInk) 1f else 0.78f),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "共 ${trashedMedia.size} 项 · 占用 ${formatTrashMediaSize(totalMediaBytes)} · 点缩略图可预览",
                            fontSize = 11.sp,
                            color = mutedText,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentPadding = PaddingValues(bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(trashedMedia, key = { it.id }) { item ->
                                TrashedMediaRow(
                                    item = item,
                                    nowMillis = nowMillis,
                                    isEInk = isEInk,
                                    contentColor = contentColor,
                                    mutedText = mutedText,
                                    hairlineBorder = hairlineBorder,
                                    subtleBg = subtleSurfaceColor,
                                    onPreview = { previewMedia = item },
                                    onRestore = { onRestoreMedia(item.id) },
                                    onDelete = { pendingDeleteMedia = item }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 缩略图快速预览弹窗
    previewMedia?.let { item ->
        TrashedMediaPreviewDialog(
            item = item,
            isEInk = isEInk,
            dialogSurfaceColor = dialogSurfaceColor,
            contentColor = contentColor,
            mutedText = mutedText,
            hairlineBorder = hairlineBorder,
            onDismiss = { previewMedia = null },
            onRestore = {
                previewMedia = null
                onRestoreMedia(item.id)
            },
            onDelete = {
                previewMedia = null
                pendingDeleteMedia = item
            }
        )
    }

    if (showEmptyNotesConfirm) {
        AlertDialog(
            onDismissRequest = { showEmptyNotesConfirm = false },
            containerColor = dialogSurfaceColor,
            titleContentColor = contentColor,
            textContentColor = if (isEInk) contentColor else contentColor.copy(alpha = 0.82f),
            title = {
                Text(
                    text = "清空已删笔记",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text("确定彻底删除回收站中的全部 ${trashNotes.size} 条笔记吗？清空后无法恢复。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEmptyNotesConfirm = false
                        onEmptyTrash()
                    }
                ) {
                    Text(
                        text = "清空",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyNotesConfirm = false }) {
                    Text(text = "取消", color = mutedText)
                }
            }
        )
    }

    if (showEmptyMediaConfirm) {
        AlertDialog(
            onDismissRequest = { showEmptyMediaConfirm = false },
            containerColor = dialogSurfaceColor,
            titleContentColor = contentColor,
            textContentColor = if (isEInk) contentColor else contentColor.copy(alpha = 0.82f),
            title = {
                Text(
                    text = "清空临时照片与视频",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    "确定彻底删除全部 ${trashedMedia.size} 项照片/视频（共 ${formatTrashMediaSize(totalMediaBytes)}）吗？" +
                        "备份文件夹中的对应临时备份也会同步清除，清空后无法恢复。"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEmptyMediaConfirm = false
                        onEmptyMediaTrash()
                    }
                ) {
                    Text(
                        text = "彻底清空",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyMediaConfirm = false }) {
                    Text(text = "取消", color = mutedText)
                }
            }
        )
    }

    pendingDeleteMedia?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteMedia = null },
            containerColor = dialogSurfaceColor,
            titleContentColor = contentColor,
            textContentColor = if (isEInk) contentColor else contentColor.copy(alpha = 0.82f),
            title = {
                Text(
                    text = if (target.isVideo) "彻底删除视频" else "彻底删除照片",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text("确定彻底删除「${target.displayName}」（${formatTrashMediaSize(target.sizeBytes)}）吗？备份文件夹中的对应临时备份也会一并清除，删除后无法恢复。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = target.id
                        pendingDeleteMedia = null
                        onDeleteMedia(id)
                    }
                ) {
                    Text(
                        text = "彻底删除",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteMedia = null }) {
                    Text(text = "取消", color = mutedText)
                }
            }
        )
    }
}

@Composable
private fun TrashTabChip(
    label: String,
    selected: Boolean,
    isEInk: Boolean,
    contentColor: Color,
    mutedText: Color,
    hairlineBorder: Color,
    selectedBg: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val borderColor = when {
        selected && isEInk -> contentColor
        selected -> contentColor.copy(alpha = 0.35f)
        else -> hairlineBorder
    }
    val bgColor = when {
        selected && isEInk -> Color.Transparent
        selected -> selectedBg
        else -> Color.Transparent
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(bgColor)
            .border(
                width = if (selected && isEInk) 1.5.dp else 1.dp,
                color = borderColor,
                shape = RoundedCornerShape(9.dp)
            )
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) contentColor else mutedText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TrashedMediaRow(
    item: TrashedMediaItem,
    nowMillis: Long,
    isEInk: Boolean,
    contentColor: Color,
    mutedText: Color,
    hairlineBorder: Color,
    subtleBg: Color,
    onPreview: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(initialValue = null, item.id) {
        value = MediaTrashStore.loadTrashThumbnail(context, item, maxDimPx = 240)
    }
    val remainingText = formatTrashRemainingTime72h(item.deletedAt, nowMillis)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .border(
                width = 1.dp,
                color = hairlineBorder,
                shape = RoundedCornerShape(10.dp)
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 左侧缩略图（点击预览）
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(subtleBg)
                .border(0.8.dp, hairlineBorder, RoundedCornerShape(8.dp))
                .clickable(onClick = onPreview),
            contentAlignment = Alignment.Center
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = if (item.isVideo) "视频" else "图片",
                    fontSize = 11.sp,
                    color = mutedText
                )
            }
            if (item.isVideo) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.52f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                }
                if (item.durationMs != null && item.durationMs > 0L) {
                    Text(
                        text = NoteVideoStore.formatDuration(item.durationMs),
                        fontSize = 9.sp,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(2.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 3.dp, vertical = 0.5.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        // 中间元信息
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.displayName.ifBlank { item.internalFile },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = "${if (item.isVideo) "视频" else "照片"} · ${formatTrashMediaSize(item.sizeBytes)} · $remainingText",
                fontSize = 11.sp,
                color = mutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val sourceHint = buildString {
                if (!item.sourceNoteDate.isNullOrBlank()) {
                    append(item.sourceNoteDate)
                }
                if (!item.sourceNotePreview.isNullOrBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(item.sourceNotePreview)
                }
            }
            if (sourceHint.isNotEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "原笔记：$sourceHint",
                    fontSize = 11.sp,
                    color = mutedText.copy(alpha = if (isEInk) 1f else 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        // 还原按钮
        RestoreIconButton(
            tint = if (isEInk) contentColor else contentColor.copy(alpha = 0.78f),
            contentDesc = "还原",
            onClick = onRestore
        )

        // 单条彻底删除按钮
        DeleteTrashIconButton(
            tint = if (isEInk) contentColor else mutedText,
            contentDesc = "彻底删除",
            onClick = onDelete
        )
    }
}

@Composable
private fun TrashedMediaPreviewDialog(
    item: TrashedMediaItem,
    isEInk: Boolean,
    dialogSurfaceColor: Color,
    contentColor: Color,
    mutedText: Color,
    hairlineBorder: Color,
    onDismiss: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val previewBitmap by produceState<Bitmap?>(initialValue = null, item.id) {
        value = MediaTrashStore.loadTrashThumbnail(context, item, maxDimPx = 1080)
    }
    val remainingText = formatTrashRemainingTime72h(item.deletedAt, System.currentTimeMillis())

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.90f)
                .border(
                    width = if (isEInk) 1.5.dp else 1.dp,
                    color = hairlineBorder,
                    shape = RoundedCornerShape(16.dp)
                ),
            shape = RoundedCornerShape(16.dp),
            color = dialogSurfaceColor,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.displayName.ifBlank { item.internalFile },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "${if (item.isVideo) "视频封面预览" else "照片预览"} · ${formatTrashMediaSize(item.sizeBytes)} · $remainingText",
                            fontSize = 11.sp,
                            color = mutedText
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "关闭预览",
                            tint = mutedText,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 380.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(alpha = if (isEInk) 0.06f else 0.10f))
                        .border(0.8.dp, hairlineBorder, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = previewBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(
                                    (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat())
                                        .coerceIn(0.6f, 2.0f)
                                )
                        )
                    } else {
                        Text(
                            text = "加载预览中…",
                            fontSize = 12.sp,
                            color = mutedText
                        )
                    }
                    if (item.isVideo && item.durationMs != null && item.durationMs > 0L) {
                        Text(
                            text = "视频 · ${NoteVideoStore.formatDuration(item.durationMs)}",
                            fontSize = 11.sp,
                            color = Color.White,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.68f))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDelete) {
                        Text(
                            text = "彻底删除",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    TextButton(onClick = onRestore) {
                        Text(
                            text = "还原到笔记",
                            fontWeight = FontWeight.Bold,
                            color = contentColor
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RestoreIconButton(
    tint: Color,
    contentDesc: String,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(34.dp)
            .semantics { contentDescription = contentDesc }
    ) {
        Canvas(modifier = Modifier.size(18.dp)) {
            val strokePx = 1.7.dp.toPx()
            val stroke = Stroke(
                width = strokePx,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            val inset = strokePx + 1.2.dp.toPx()
            val arcSize = size.width - inset * 2f
            drawArc(
                color = tint,
                startAngle = -145f,
                sweepAngle = 290f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = Size(arcSize, arcSize),
                style = stroke
            )
            val arrowTipX = inset + arcSize * 0.08f
            val arrowTipY = inset + arcSize * 0.24f
            val arrowLen = arcSize * 0.28f
            val arrow = Path().apply {
                moveTo(arrowTipX, arrowTipY - arrowLen * 0.95f)
                lineTo(arrowTipX, arrowTipY)
                lineTo(arrowTipX + arrowLen, arrowTipY)
            }
            drawPath(path = arrow, color = tint, style = stroke)
        }
    }
}

@Composable
private fun DeleteTrashIconButton(
    tint: Color,
    contentDesc: String,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(32.dp)
            .semantics { contentDescription = contentDesc }
    ) {
        Canvas(modifier = Modifier.size(17.dp)) {
            val strokePx = 1.6.dp.toPx()
            val stroke = Stroke(
                width = strokePx,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            val w = size.width
            val h = size.height
            // 盖子横线与顶部提手
            drawLine(tint, Offset(w * 0.16f, h * 0.25f), Offset(w * 0.84f, h * 0.25f), strokePx, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.38f, h * 0.13f), Offset(w * 0.62f, h * 0.13f), strokePx, StrokeCap.Round)
            // 桶身
            val body = Path().apply {
                moveTo(w * 0.24f, h * 0.27f)
                lineTo(w * 0.30f, h * 0.86f)
                lineTo(w * 0.70f, h * 0.86f)
                lineTo(w * 0.76f, h * 0.27f)
            }
            drawPath(path = body, color = tint, style = stroke)
            // 桶内竖线
            drawLine(tint, Offset(w * 0.43f, h * 0.43f), Offset(w * 0.44f, h * 0.72f), strokePx, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.57f, h * 0.43f), Offset(w * 0.56f, h * 0.72f), strokePx, StrokeCap.Round)
        }
    }
}

private fun formatTrashRemainingTime72h(deletedAtMillis: Long, nowMillis: Long): String {
    val remainMs = (deletedAtMillis + TRASH_RETENTION_HOURS_MS - nowMillis).coerceAtLeast(0L)
    val remainHours = ((remainMs + 59L * 60_000L) / (60L * 60L * 1000L)).coerceIn(0L, 72L)
    return when {
        remainMs <= 60L * 60L * 1000L -> "即将自动清理"
        else -> "剩余 ${remainHours} 小时"
    }
}

private fun formatTrashMediaSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1024L -> "${safe} B"
        safe < 1024L * 1024L -> String.format(Locale.ROOT, "%.0f KB", safe / 1024.0)
        safe < 1024L * 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", safe / (1024.0 * 1024.0))
        else -> String.format(Locale.ROOT, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
    }
}
