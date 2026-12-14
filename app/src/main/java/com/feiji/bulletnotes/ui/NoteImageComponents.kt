package com.feiji.bulletnotes.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.feiji.bulletnotes.data.NoteImageAttachment
import com.feiji.bulletnotes.data.NoteImageStore
import com.feiji.bulletnotes.ui.theme.LocalIsEInkTheme
import kotlinx.coroutines.delay

private sealed class TileGestureOutcome {
    data object Tapped : TileGestureOutcome()
    data object Cancelled : TileGestureOutcome()
}

/**
 * 编辑态图片附件九宫格：
 * - 固定 3 列正方形缩略图，限高 2 行（超过 6 张自动内部纵向滚动，不挤占键盘和编辑区）；
 * - 单击缩略图全屏预览，右上角 × 删除该图；
 * - 支持长按图片后跨行跨列拖拽调整图片顺序，并支持超过 2 行时边缘自动滚动。
 */
@Composable
fun EditableAttachmentGrid(
    attachments: List<NoteImageAttachment>,
    onReorder: (List<NoteImageAttachment>) -> Unit,
    onRemove: (Int) -> Unit,
    onPreview: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onDragStart: () -> Unit = {}
) {
    if (attachments.isEmpty()) return

    if (attachments.size == 1 && attachments[0].isVideo) {
        VideoAttachmentCard(
            attachment = attachments[0],
            modifier = modifier,
            compactEditMode = true,
            onClick = { onPreview(0) },
            onRemove = { onRemove(0) }
        )
        return
    }

    val isEInk = LocalIsEInkTheme.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scrollState = rememberScrollState()

    val latestAttachments by rememberUpdatedState(attachments)
    val latestOnReorder by rememberUpdatedState(onReorder)
    val latestOnRemove by rememberUpdatedState(onRemove)
    val latestOnPreview by rememberUpdatedState(onPreview)
    val latestOnDragStart by rememberUpdatedState(onDragStart)

    var draggingFile by remember { mutableStateOf<String?>(null) }
    var draggedList by remember { mutableStateOf<List<NoteImageAttachment>?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }

    val activeItems = draggedList ?: attachments

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columns = 3
        val gap = 6.dp
        val tileSize = ((maxWidth - gap * (columns - 1)) / columns).coerceAtLeast(56.dp)
        val stepDp = tileSize + gap
        val tileSizePx = with(density) { tileSize.toPx() }
        val stepPx = with(density) { stepDp.toPx() }

        val rows = ((activeItems.size + columns - 1) / columns).coerceAtLeast(1)
        val totalHeightDp = tileSize * rows + gap * (rows - 1)
        val maxViewportHeightDp = tileSize * 2 + gap
        val maxViewportHeightPx = with(density) { maxViewportHeightDp.toPx() }
        val edgeZonePx = with(density) { 28.dp.toPx() }
        val autoScrollStepPx = with(density) { 7.dp.toPx() }

        // 超过 2 行（> 6 张）时，长按拖到上下边缘自动平滑滚动并同步调整目标槽位。
        LaunchedEffect(draggingFile) {
            val fileKey = draggingFile ?: return@LaunchedEffect
            while (draggingFile == fileKey) {
                delay(16)
                val list = draggedList ?: break
                if (list.size <= columns * 2) continue
                val curIdx = list.indexOfFirst { it.file == fileKey }
                if (curIdx < 0) break

                val curSlotY = (curIdx / columns) * stepPx
                val visualCenterY = curSlotY + dragOffset.y + tileSizePx / 2f
                val viewportCenterY = visualCenterY - scrollState.value

                val deltaScroll = when {
                    viewportCenterY > maxViewportHeightPx - edgeZonePx && scrollState.value < scrollState.maxValue -> {
                        autoScrollStepPx
                    }
                    viewportCenterY < edgeZonePx && scrollState.value > 0 -> {
                        -autoScrollStepPx
                    }
                    else -> 0f
                }

                if (deltaScroll != 0f) {
                    val consumed = scrollState.scrollBy(deltaScroll)
                    if (consumed != 0f) {
                        val updatedOffset = Offset(dragOffset.x, dragOffset.y + consumed)
                        dragOffset = updatedOffset
                        val curSlotX = (curIdx % columns) * stepPx
                        val nextCenterX = curSlotX + updatedOffset.x + tileSizePx / 2f
                        val nextCenterY = curSlotY + updatedOffset.y + tileSizePx / 2f
                        val targetCol = (nextCenterX / stepPx).toInt().coerceIn(0, columns - 1)
                        val maxRow = (list.size - 1) / columns
                        val targetRow = (nextCenterY / stepPx).toInt().coerceIn(0, maxRow)
                        val targetIdx = (targetRow * columns + targetCol).coerceIn(0, list.lastIndex)
                        if (targetIdx != curIdx) {
                            val mutable = list.toMutableList()
                            val moved = mutable.removeAt(curIdx)
                            mutable.add(targetIdx, moved)
                            val newSlotX = (targetIdx % columns) * stepPx
                            val newSlotY = (targetIdx / columns) * stepPx
                            dragOffset = Offset(
                                x = updatedOffset.x - (newSlotX - curSlotX),
                                y = updatedOffset.y - (newSlotY - curSlotY)
                            )
                            draggedList = mutable
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxViewportHeightDp)
                .verticalScroll(scrollState, enabled = draggingFile == null)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(totalHeightDp)
            ) {
                val seenCounts = HashMap<String, Int>(activeItems.size)
                activeItems.forEachIndexed { index, attachment ->
                    val occurrence = seenCounts.getOrDefault(attachment.file, 0)
                    seenCounts[attachment.file] = occurrence + 1
                    val stableKey = if (occurrence == 0) attachment.file else "${attachment.file}#$occurrence"

                    key(stableKey) {
                        val isDragging = draggingFile == attachment.file && occurrence == 0
                        val targetX = stepDp * (index % columns)
                        val targetY = stepDp * (index / columns)
                        val animatedX by animateDpAsState(targetValue = targetX, label = "att_x")
                        val animatedY by animateDpAsState(targetValue = targetY, label = "att_y")
                        val displayX = if (isDragging) targetX else animatedX
                        val displayY = if (isDragging) targetY else animatedY
                        val scale by animateFloatAsState(
                            targetValue = if (isDragging) 1.06f else 1f,
                            label = "att_scale"
                        )

                        val borderColor = if (isDragging) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }

                        Box(
                            modifier = Modifier
                                .offset(x = displayX, y = displayY)
                                .size(tileSize)
                                .zIndex(if (isDragging) 10f else 0f)
                                .graphicsLayer {
                                    if (isDragging) {
                                        translationX = dragOffset.x
                                        translationY = dragOffset.y
                                        shadowElevation = if (isEInk) 0f else 10.dp.toPx()
                                    }
                                    scaleX = scale
                                    scaleY = scale
                                }
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (isEInk) MaterialTheme.colorScheme.surface
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
                                )
                                .border(
                                    width = if (isDragging) (if (isEInk) 2.dp else 1.5.dp) else (if (isEInk) 1.dp else 0.5.dp),
                                    color = borderColor,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .focusProperties { canFocus = false }
                                .pointerInput(stableKey, stepPx, tileSizePx) {
                                    val touchSlop = viewConfiguration.touchSlop
                                    val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = true)
                                        val downId = down.id
                                        val downPos = down.position
                                        var dragActive = false

                                        try {
                                            val outcome = withTimeoutOrNull(longPressTimeoutMs) {
                                                while (true) {
                                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                                    val change = event.changes.firstOrNull { it.id == downId }
                                                        ?: return@withTimeoutOrNull TileGestureOutcome.Cancelled
                                                    if (event.changes.count { it.pressed } > 1) {
                                                        return@withTimeoutOrNull TileGestureOutcome.Cancelled
                                                    }
                                                    if (!change.pressed) {
                                                        return@withTimeoutOrNull if (change.isConsumed) {
                                                            TileGestureOutcome.Cancelled
                                                        } else {
                                                            change.consume()
                                                            TileGestureOutcome.Tapped
                                                        }
                                                    }
                                                    if (change.isConsumed || (change.position - downPos).getDistance() > touchSlop) {
                                                        return@withTimeoutOrNull TileGestureOutcome.Cancelled
                                                    }
                                                }
                                            }

                                            when (outcome) {
                                                TileGestureOutcome.Tapped -> {
                                                    if (draggingFile == null) {
                                                        val tapIdx = latestAttachments.indexOfFirst { it.file == attachment.file }
                                                        if (tapIdx >= 0) {
                                                            latestOnPreview(tapIdx)
                                                        }
                                                    }
                                                    return@awaitEachGesture
                                                }
                                                TileGestureOutcome.Cancelled -> return@awaitEachGesture
                                                null -> {
                                                    if (draggingFile != null) return@awaitEachGesture
                                                    dragActive = true
                                                    draggingFile = attachment.file
                                                    draggedList = latestAttachments.toList()
                                                    dragOffset = Offset.Zero
                                                    latestOnDragStart()
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                }
                                            }

                                            var lastPos = downPos
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                val change = event.changes.firstOrNull { it.id == downId }
                                                if (change == null) {
                                                    break
                                                }
                                                if (!change.pressed) {
                                                    change.consume()
                                                    val finalOrder = draggedList
                                                    if (finalOrder != null && finalOrder != latestAttachments) {
                                                        latestOnReorder(finalOrder)
                                                    }
                                                    break
                                                }
                                                change.consume()
                                                val pos = change.position
                                                val delta = pos - lastPos
                                                lastPos = pos

                                                val list = draggedList ?: continue
                                                val curIdx = list.indexOfFirst { it.file == attachment.file }
                                                if (curIdx < 0) continue

                                                val updatedOffset = dragOffset + delta
                                                val curSlotX = (curIdx % columns) * stepPx
                                                val curSlotY = (curIdx / columns) * stepPx
                                                val centerX = curSlotX + updatedOffset.x + tileSizePx / 2f
                                                val centerY = curSlotY + updatedOffset.y + tileSizePx / 2f
                                                val targetCol = (centerX / stepPx).toInt().coerceIn(0, columns - 1)
                                                val maxRow = (list.size - 1) / columns
                                                val targetRow = (centerY / stepPx).toInt().coerceIn(0, maxRow)
                                                val targetIdx = (targetRow * columns + targetCol).coerceIn(0, list.lastIndex)

                                                if (targetIdx != curIdx) {
                                                    val mutable = list.toMutableList()
                                                    val moved = mutable.removeAt(curIdx)
                                                    mutable.add(targetIdx, moved)
                                                    val newSlotX = (targetIdx % columns) * stepPx
                                                    val newSlotY = (targetIdx / columns) * stepPx
                                                    dragOffset = Offset(
                                                        x = updatedOffset.x - (newSlotX - curSlotX),
                                                        y = updatedOffset.y - (newSlotY - curSlotY)
                                                    )
                                                    draggedList = mutable
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                } else {
                                                    dragOffset = updatedOffset
                                                }
                                            }
                                        } finally {
                                            if (dragActive) {
                                                draggingFile = null
                                                draggedList = null
                                                dragOffset = Offset.Zero
                                            }
                                        }
                                    }
                                }
                        ) {
                            AttachmentThumbnailImage(
                                filename = attachment.file,
                                contentDescription = NoteImageStore.displayLabelWithoutExt(attachment.name),
                                maxDimPx = 360,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )

                            if (!isDragging) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(3.dp)
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.56f))
                                        .focusProperties { canFocus = false }
                                        .clickable {
                                            val removeIdx = latestAttachments.indexOfFirst { it.file == attachment.file }
                                            if (removeIdx >= 0) {
                                                latestOnRemove(removeIdx)
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Canvas(modifier = Modifier.size(8.dp)) {
                                        val sw = 1.5.dp.toPx()
                                        drawLine(
                                            color = Color.White,
                                            start = Offset(0f, 0f),
                                            end = Offset(size.width, size.height),
                                            strokeWidth = sw,
                                            cap = StrokeCap.Round
                                        )
                                        drawLine(
                                            color = Color.White,
                                            start = Offset(size.width, 0f),
                                            end = Offset(0f, size.height),
                                            strokeWidth = sw,
                                            cap = StrokeCap.Round
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 展开浏览态微信朋友圈风格图片附件区（不限高度）：
 * - 1 张图：自适应原图比例展示；
 * - 4 张图：经典 2×2 宫格；
 * - 2/3/5+ 张图：3 列正方形网格；
 * - 每张缩略图向 MarkdownHitTester 注册坐标，使外层统一手势支持：
 *   单击图片打开全屏画廊（不收起笔记）、单击空白收起笔记、长按进入编辑或拖动排序。
 */
@Composable
fun BrowseAttachmentGrid(
    noteId: Long,
    attachments: List<NoteImageAttachment>,
    fallbackRawOffset: Int,
    hitTester: MarkdownHitTester?,
    isFirstVisualBlock: Boolean,
    onFirstLineHeightMeasured: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    if (attachments.isEmpty()) return

    val density = LocalDensity.current
    LaunchedEffect(isFirstVisualBlock) {
        if (isFirstVisualBlock) {
            onFirstLineHeightMeasured(with(density) { 28.dp.toPx() })
        }
    }

    if (attachments.size == 1) {
        val att = attachments[0]
        val segmentKey = "att_${noteId}_0"
        DisposableEffect(hitTester, segmentKey) {
            onDispose { hitTester?.unregister(segmentKey) }
        }
        if (att.isVideo) {
            VideoAttachmentCard(
                attachment = att,
                modifier = modifier.onGloballyPositioned { coords ->
                    hitTester?.registerAttachment(segmentKey, coords, 0, fallbackRawOffset)
                }
            )
        } else {
            SingleBrowseAttachmentTile(
                attachment = att,
                modifier = modifier.onGloballyPositioned { coords ->
                    hitTester?.registerAttachment(segmentKey, coords, 0, fallbackRawOffset)
                }
            )
        }
        return
    }

    val isEInk = LocalIsEInkTheme.current
    val columns = if (attachments.size == 4) 2 else 3
    val gap = 6.dp

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        // 4 图 2×2 也沿用 3 列单格尺寸，保持朋友圈视觉节奏一致。
        val tileSize = ((maxWidth - gap * 2) / 3f).coerceAtLeast(56.dp)
        val rows = attachments.chunked(columns)

        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            rows.forEachIndexed { rowIdx, rowItems ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    rowItems.forEachIndexed { colIdx, att ->
                        val flatIdx = rowIdx * columns + colIdx
                        val segmentKey = "att_${noteId}_$flatIdx"
                        DisposableEffect(hitTester, segmentKey) {
                            onDispose { hitTester?.unregister(segmentKey) }
                        }
                        Box(
                            modifier = Modifier
                                .size(tileSize)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (isEInk) MaterialTheme.colorScheme.surface
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
                                )
                                .border(
                                    width = if (isEInk) 1.dp else 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .onGloballyPositioned { coords ->
                                    hitTester?.registerAttachment(segmentKey, coords, flatIdx, fallbackRawOffset)
                                }
                        ) {
                            AttachmentThumbnailImage(
                                filename = att.file,
                                contentDescription = NoteImageStore.displayLabelWithoutExt(att.name),
                                maxDimPx = 360,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SingleBrowseAttachmentTile(
    attachment: NoteImageAttachment,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val imageRevision by NoteImageStore.imageRevision.collectAsState()
    var bitmap by remember(attachment.file) {
        mutableStateOf(
            NoteImageStore.getCachedBitmap(attachment.file, 1080)
                ?: NoteImageStore.getCachedBitmap(attachment.file, 360)
        )
    }
    var loadFinished by remember(attachment.file) { mutableStateOf(bitmap != null) }

    LaunchedEffect(attachment.file, imageRevision) {
        val loaded = NoteImageStore.loadBitmap(context, attachment.file, maxDimPx = 1080)
        bitmap = loaded
        loadFinished = true
    }

    val isEInk = LocalIsEInkTheme.current
    val currentBitmap = bitmap
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    val placeholderBg = if (isEInk) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant

    if (currentBitmap != null && !currentBitmap.isRecycled) {
        val ratio = (currentBitmap.width.toFloat() / currentBitmap.height.toFloat()).coerceIn(0.45f, 2.2f)
        val sizeModifier = if (ratio >= 1f) {
            Modifier
                .fillMaxWidth(0.86f)
                .heightIn(max = 240.dp)
                .aspectRatio(ratio, matchHeightConstraintsFirst = false)
        } else {
            Modifier
                .widthIn(max = 200.dp)
                .heightIn(max = 260.dp)
                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
        }
        Box(
            modifier = modifier
                .then(sizeModifier)
                .clip(RoundedCornerShape(8.dp))
                .background(placeholderBg)
                .border(if (isEInk) 1.dp else 0.5.dp, borderColor, RoundedCornerShape(8.dp))
        ) {
            Image(
                bitmap = currentBitmap.asImageBitmap(),
                contentDescription = NoteImageStore.displayLabelWithoutExt(attachment.name),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    } else {
        Row(
            modifier = modifier
                .width(180.dp)
                .height(56.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(placeholderBg)
                .border(if (isEInk) 1.dp else 0.5.dp, borderColor, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AttachmentPlaceholderIcon(color = mutedColor)
            Text(
                text = if (loadFinished) "图片暂不可用" else "加载图片中…",
                style = MaterialTheme.typography.bodySmall,
                color = mutedColor
            )
        }
    }
}

@Composable
private fun AttachmentThumbnailImage(
    filename: String,
    contentDescription: String,
    maxDimPx: Int,
    contentScale: ContentScale,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val imageRevision by NoteImageStore.imageRevision.collectAsState()
    var bitmap by remember(filename, maxDimPx) {
        mutableStateOf(NoteImageStore.getCachedBitmap(filename, maxDimPx))
    }
    var loadFinished by remember(filename, maxDimPx) { mutableStateOf(bitmap != null) }

    LaunchedEffect(filename, maxDimPx, imageRevision) {
        val loaded = NoteImageStore.loadBitmap(context, filename, maxDimPx = maxDimPx)
        bitmap = loaded
        loadFinished = true
    }

    val currentBitmap = bitmap
    if (currentBitmap != null && !currentBitmap.isRecycled) {
        Image(
            bitmap = currentBitmap.asImageBitmap(),
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier,
            contentAlignment = Alignment.Center
        ) {
            AttachmentPlaceholderIcon(
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                    alpha = if (loadFinished) 0.45f else 0.25f
                ),
                sizeDp = 18.dp
            )
        }
    }
}

@Composable
private fun AttachmentPlaceholderIcon(
    color: Color,
    sizeDp: Dp = 16.dp
) {
    Canvas(modifier = Modifier.size(sizeDp)) {
        val sw = 1.4.dp.toPx()
        val inset = sw / 2f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(size.width - sw, size.height - sw),
            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
            style = stroke
        )
        drawCircle(
            color = color,
            radius = size.width * 0.08f,
            center = Offset(size.width * 0.34f, size.height * 0.36f)
        )
        val mountain = Path().apply {
            moveTo(size.width * 0.16f, size.height * 0.78f)
            lineTo(size.width * 0.44f, size.height * 0.50f)
            lineTo(size.width * 0.62f, size.height * 0.68f)
            lineTo(size.width * 0.75f, size.height * 0.56f)
            lineTo(size.width * 0.86f, size.height * 0.78f)
        }
        drawPath(path = mountain, color = color, style = stroke)
    }
}

/**
 * 全屏多图滑动画廊弹窗：
 * - 支持左右滑动切换当前笔记的多张图片；
 * - 顶部极简展示可读命名（如 261128-公园1）与页码（1 / 3）；
 * - 支持双指缩放（1x–4x）、缩放后拖拽平移、双击切换放大/复原、单击关闭。
 */
@Composable
fun FullscreenImageGalleryDialog(
    attachments: List<NoteImageAttachment>,
    initialIndex: Int,
    onDismiss: () -> Unit
) {
    if (attachments.isEmpty()) return
    val safeInitial = initialIndex.coerceIn(0, attachments.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeInitial, pageCount = { attachments.size })
    var currentPageScale by remember { mutableStateOf(1f) }

    LaunchedEffect(pagerState.currentPage) {
        currentPageScale = 1f
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.95f))
        ) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = currentPageScale <= 1.05f,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val item = attachments[page]
                ZoomableAttachmentPage(
                    attachment = item,
                    isCurrentPage = pagerState.currentPage == page,
                    onScaleChanged = { nextScale ->
                        if (pagerState.currentPage == page) {
                            currentPageScale = nextScale
                        }
                    },
                    onDismiss = onDismiss
                )
            }

            // 顶部极简信息栏：图片可读名 + 页码 + 右上角关闭按钮
            val currentItem = attachments.getOrNull(pagerState.currentPage)
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (currentItem != null) {
                        Text(
                            text = NoteImageStore.displayLabelWithoutExt(currentItem.name),
                            color = Color.White.copy(alpha = 0.88f),
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (attachments.size > 1) {
                        Text(
                            text = "${pagerState.currentPage + 1} / ${attachments.size}",
                            color = Color.White.copy(alpha = 0.56f),
                            fontSize = 12.sp,
                            maxLines = 1
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(14.dp)) {
                        val sw = 1.8.dp.toPx()
                        drawLine(
                            color = Color.White,
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height),
                            strokeWidth = sw,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = Color.White,
                            start = Offset(size.width, 0f),
                            end = Offset(0f, size.height),
                            strokeWidth = sw,
                            cap = StrokeCap.Round
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableAttachmentPage(
    attachment: NoteImageAttachment,
    isCurrentPage: Boolean,
    onScaleChanged: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val imageRevision by NoteImageStore.imageRevision.collectAsState()
    var bitmap by remember(attachment.file) {
        mutableStateOf<Bitmap?>(
            NoteImageStore.getCachedBitmap(attachment.file, 2048)
                ?: NoteImageStore.getCachedBitmap(attachment.file, 1080)
                ?: NoteImageStore.getCachedBitmap(attachment.file, 360)
        )
    }
    var loadFinished by remember(attachment.file) { mutableStateOf(false) }
    var scale by remember(attachment.file) { mutableStateOf(1f) }
    var offset by remember(attachment.file) { mutableStateOf(Offset.Zero) }
    val latestOnScaleChanged by rememberUpdatedState(onScaleChanged)

    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage && scale != 1f) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    LaunchedEffect(attachment.file, imageRevision) {
        val hiRes = NoteImageStore.loadBitmap(context, attachment.file, maxDimPx = 2048)
        if (hiRes != null) {
            bitmap = hiRes
        }
        loadFinished = true
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(attachment.file) {
                detectTapGestures(
                    onTap = { onDismiss() },
                    onDoubleTap = {
                        if (scale > 1.05f) {
                            scale = 1f
                            offset = Offset.Zero
                            latestOnScaleChanged(1f)
                        } else {
                            scale = 2.5f
                            latestOnScaleChanged(2.5f)
                        }
                    }
                )
            }
            .pointerInput(attachment.file) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (zoomChange != 1f || panChange != Offset.Zero) {
                                val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
                                scale = nextScale
                                latestOnScaleChanged(nextScale)
                                if (nextScale <= 1.02f) {
                                    offset = Offset.Zero
                                } else {
                                    val maxOffsetX = (size.width * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                    val maxOffsetY = (size.height * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                    offset = Offset(
                                        x = (offset.x + panChange.x).coerceIn(-maxOffsetX, maxOffsetX),
                                        y = (offset.y + panChange.y).coerceIn(-maxOffsetY, maxOffsetY)
                                    )
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } else if (pressedCount == 1 && scale > 1.02f) {
                            val panChange = event.calculatePan()
                            if (panChange != Offset.Zero) {
                                val maxOffsetX = (size.width * (scale - 1f) / 2f).coerceAtLeast(0f)
                                val maxOffsetY = (size.height * (scale - 1f) / 2f).coerceAtLeast(0f)
                                offset = Offset(
                                    x = (offset.x + panChange.x).coerceIn(-maxOffsetX, maxOffsetX),
                                    y = (offset.y + panChange.y).coerceIn(-maxOffsetY, maxOffsetY)
                                )
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val currentBitmap = bitmap
        if (currentBitmap != null && !currentBitmap.isRecycled) {
            Image(
                bitmap = currentBitmap.asImageBitmap(),
                contentDescription = NoteImageStore.displayLabelWithoutExt(attachment.name),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
            )
        } else if (loadFinished) {
            Text(
                text = "图片暂不可用",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.72f)
            )
        }
    }
}
