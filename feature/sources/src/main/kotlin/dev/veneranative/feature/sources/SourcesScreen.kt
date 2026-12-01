package dev.veneranative.feature.sources

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.veneranative.core.designsystem.VeneraNativeTheme
import dev.veneranative.core.model.InstalledSource
import dev.veneranative.core.model.SourceId
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.source.SourceLoginCheckOutcome
import dev.veneranative.data.source.defaultVeneraSourceCatalogUrl
import kotlin.math.abs

/** Top speed, in pixels per frame, of the list's edge auto-scroll during a long-press drag. */
private const val MAX_EDGE_SCROLL = 14f

/** Gap between cards; also the space the dragged card adds to its own height when making room. */
private val SourceCardSpacing = 10.dp

/** Horizontal inset of the installed-source list; the drag overlay must match it. */
private val SourceListHorizontalPadding = 16.dp

/**
 * The installed sources and nothing else.
 *
 * This page answers one question — "what is installed, and does it work?" A card carries the enable
 * switch and any state that needs action (update, broken login, error). Tapping a card opens its
 * detail page. Sorting is an explicit mode in the top bar; long-pressing a card still drags it as a
 * shortcut, so the gesture is never the only way to reorder.
 *
 * Adding lives behind one "添加" action with four routes, because four entry points scattered across
 * the page was the main reason this screen was hard to learn.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesScreen(
    state: SourcesUiState,
    onAction: (SourcesAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenDiscovery: () -> Unit = {},
    onOpenComicSearch: () -> Unit = {},
    onRequestScript: (((String) -> Unit) -> Unit) = {},
    onOpenSettings: (SourceId) -> Unit = {},
) {
    var sorting by rememberSaveable { mutableStateOf(false) }
    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var showLinkDialog by rememberSaveable { mutableStateOf(false) }
    var link by rememberSaveable { mutableStateOf("") }
    var pendingScript by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(state.sources.size) {
        if (state.sources.size < 2) sorting = false
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(if (sorting) "排序来源" else "漫画源") },
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        androidx.compose.material3.Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                actions = {
                    if (sorting) {
                        TextButton(
                            onClick = { sorting = false },
                            modifier = Modifier.testTag(SORT_DONE_TAG),
                        ) { Text("完成") }
                    } else {
                        TextButton(
                            onClick = { sorting = true },
                            enabled = state.sources.size >= 2,
                            modifier = Modifier.testTag(SORT_ACTION_TAG),
                        ) { Text("排序") }
                        TextButton(
                            onClick = { showAddSheet = true },
                            modifier = Modifier.testTag(ADD_SOURCE_TAG),
                        ) { Text("添加") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { contentPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(contentPadding)) {
            state.message?.let { message ->
                MessageBanner(message = message, onDismiss = { onAction(SourcesAction.DismissMessage) })
            }
            when (state.status) {
                SourcesStatus.Loading -> CenteredNotice {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp).testTag(LOADING_TAG))
                    Text("正在读取已安装来源…", style = MaterialTheme.typography.bodyMedium)
                }

                SourcesStatus.Failed -> CenteredNotice {
                    Text("无法读取本机来源列表。", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "这不代表没有来源，请重试。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = { onAction(SourcesAction.Retry) }) { Text("重试") }
                }

                SourcesStatus.Ready -> if (state.sources.isEmpty()) {
                    EmptySources(
                        onAddSource = { showAddSheet = true },
                        onImportScript = {
                            onRequestScript { location -> pendingScript = location }
                        },
                    )
                } else {
                    InstalledSources(
                        state = state,
                        sorting = sorting,
                        onAction = onAction,
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }
    }

    if (showAddSheet) {
        ModalBottomSheet(onDismissRequest = { showAddSheet = false }) {
            AddSourceSheet(
                onOpenDiscovery = {
                    showAddSheet = false
                    onOpenDiscovery()
                },
                onOpenComicSearch = {
                    showAddSheet = false
                    onOpenComicSearch()
                },
                onInstallFromLink = {
                    showAddSheet = false
                    link = ""
                    showLinkDialog = true
                },
                onImportScript = {
                    showAddSheet = false
                    onRequestScript { location -> pendingScript = location }
                },
            )
        }
    }

    if (showLinkDialog) {
        AlertDialog(
            onDismissRequest = { showLinkDialog = false },
            title = { Text("从链接安装") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = link,
                        onValueChange = { link = it },
                        label = { Text("脚本 https 地址") },
                        placeholder = { Text("https://example.com/source.js") },
                        singleLine = true,
                        enabled = !state.installing,
                    )
                    Text(
                        "漫画源是第三方脚本，可访问网络，并可能读取该来源保存的账号信息。只安装你信任的来源。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = link.isNotBlank() && !state.installing,
                    onClick = {
                        onAction(SourcesAction.InstallLocationChanged(link.trim()))
                        onAction(SourcesAction.Install)
                        showLinkDialog = false
                    },
                ) { Text(if (state.installing) "安装中…" else "安装") }
            },
            dismissButton = { TextButton(onClick = { showLinkDialog = false }) { Text("取消") } },
        )
    }

    pendingScript?.let { location ->
        AlertDialog(
            onDismissRequest = { pendingScript = null },
            title = { Text("导入脚本文件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        location,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "漫画源是第三方脚本，可访问网络，并可能读取该来源保存的账号信息。只安装你信任的来源。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !state.installing,
                    onClick = {
                        pendingScript = null
                        onAction(SourcesAction.InstallLocationChanged(location))
                        onAction(SourcesAction.Install)
                    },
                ) { Text(if (state.installing) "安装中…" else "安装") }
            },
            dismissButton = { TextButton(onClick = { pendingScript = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun EmptySources(onAddSource: () -> Unit, onImportScript: () -> Unit) {
    CenteredNotice {
        Text("还没有安装漫画源", style = MaterialTheme.typography.titleMedium)
        Text(
            "漫画源让你从不同站点搜索和阅读漫画。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onAddSource, modifier = Modifier.testTag(EMPTY_ADD_TAG)) {
            Text("添加漫画源")
        }
        TextButton(onClick = onImportScript) { Text("导入脚本文件") }
    }
}

@Composable
private fun InstalledSources(
    state: SourcesUiState,
    sorting: Boolean,
    onAction: (SourcesAction) -> Unit,
    onOpenSettings: (SourceId) -> Unit,
) {
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val spacingPx = with(density) { SourceCardSpacing.toPx() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    // Finger-derived drag state. The dragged card is drawn by an overlay placed from
    // grabCentre + dragDeltaY, so no input depends on a layout offset: auto-scrolling can
    // move or dispose the card's slot without moving the card or ending the gesture.
    var grabCentre by remember { mutableFloatStateOf(0f) }
    var slotHeight by remember { mutableFloatStateOf(0f) }
    var dragDeltaY by remember { mutableFloatStateOf(0f) }
    // Height of the dragged card plus the gap it leaves behind. Settled cards between the
    // original slot and the target slot move by exactly this much.
    var slotExtent by remember { mutableFloatStateOf(0f) }
    // Insertion index if the card were dropped now, resolved from the finger against the
    // visible source slots. -1 means no drag is active.
    var targetIndex by remember { mutableIntStateOf(-1) }
    var autoScroll by remember { mutableFloatStateOf(0f) }
    val latestSourceIds = rememberUpdatedState(state.sources.map { it.sourceId })
    val draggedIndex = state.sources.indexOfFirst { it.sourceId.value == draggingId }
    val draggedSource = state.sources.firstOrNull { it.sourceId.value == draggingId }

    fun visibleSourceSlots(): List<DragSlot> {
        val ids = latestSourceIds.value
        return listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
            val key = info.key as? String ?: return@mapNotNull null
            val index = ids.indexOfFirst { it.value == key }
            if (index < 0) return@mapNotNull null // the summary is not a source
            DragSlot(index, info.offset.toFloat(), (info.offset + info.size).toFloat())
        }
    }

    fun updateTargetIndex() {
        if (draggingId == null) return
        val target = targetIndexAt(grabCentre + dragDeltaY, visibleSourceSlots()) ?: return
        if (target != targetIndex) {
            targetIndex = target
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    fun resetDrag() {
        draggingId = null
        dragDeltaY = 0f
        targetIndex = -1
        autoScroll = 0f
    }

    fun applyDrop() {
        val dragged = draggingId
        if (dragged != null && targetIndex >= 0) {
            sourceIdsAfterDrag(latestSourceIds.value, SourceId(dragged), targetIndex)?.let { ids ->
                // LazyList anchors the first visible item by key, so with the dragged first
                // card moving down it would scroll the whole list to follow it. Pin the
                // viewport by index instead; the cards are already drawn where the drop
                // will land them.
                listState.requestScrollToItem(
                    listState.firstVisibleItemIndex,
                    listState.firstVisibleItemScrollOffset,
                )
                onAction(SourcesAction.ReorderSources(ids))
            }
        }
        resetDrag()
    }

    // Holding the card against either edge scrolls the list, so sources beyond the
    // viewport can be reached. Slots move, the finger-derived centre does not, and the
    // target index is re-resolved against the new slots every frame.
    LaunchedEffect(draggingId) {
        if (draggingId == null) return@LaunchedEffect
        while (true) {
            if (autoScroll != 0f) {
                // dispatchRawDelta is the non-suspend scroll used for drag-style panning.
                listState.dispatchRawDelta(autoScroll)
                updateTargetIndex()
            }
            withFrameNanos { }
        }
    }

    // The gesture lives on the container, not on a card: edge scrolling can push the
    // grabbed card's slot out of composition, and a pointer input owned by that slot would
    // be cancelled with it — the drag would end and the card would snap back.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(spacingPx) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { position ->
                        val slot = slotAt(position.y, visibleSourceSlots())
                        if (slot != null) {
                            grabCentre = (slot.top + slot.bottom) / 2f
                            slotHeight = slot.bottom - slot.top
                            slotExtent = slotHeight + spacingPx
                            dragDeltaY = 0f
                            targetIndex = slot.index
                            autoScroll = 0f
                            draggingId = latestSourceIds.value[slot.index].value
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    },
                    onDragEnd = { applyDrop() },
                    onDragCancel = { resetDrag() },
                ) { change, amount ->
                    // Long presses on the summary or empty space are not drags.
                    if (draggingId != null) {
                        change.consume()
                        dragDeltaY += amount.y
                        val visualCentre = grabCentre + dragDeltaY
                        val viewport = listState.layoutInfo.viewportSize.height.toFloat()
                        val edge = with(density) { 72.dp.toPx() }
                        autoScroll = when {
                            visualCentre < edge ->
                                -((edge - visualCentre) / edge).coerceAtMost(1f) * MAX_EDGE_SCROLL
                            visualCentre > viewport - edge ->
                                ((visualCentre - (viewport - edge)) / edge).coerceAtMost(1f) * MAX_EDGE_SCROLL
                            else -> 0f
                        }
                        updateTargetIndex()
                    }
                }
            },
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = SourceListHorizontalPadding,
                end = SourceListHorizontalPadding,
                top = 10.dp,
                bottom = 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(SourceCardSpacing),
            // The drag detector owns the pointer; letting the list scroll as well would
            // start two gestures from one finger.
            userScrollEnabled = draggingId == null,
        ) {
            item(key = "summary") {
                SourceSummary(
                    state = state,
                    sorting = sorting,
                    onUpdateAll = { onAction(SourcesAction.UpdateAllOutdated) },
                    onOpenFirstBroken = {
                        state.sources.firstOrNull {
                            val outcome = state.loginCheckOutcomes[it.sourceId]
                            outcome == SourceLoginCheckOutcome.Invalid ||
                                outcome == SourceLoginCheckOutcome.Failed
                        }?.let { onOpenSettings(it.sourceId) }
                    },
                )
            }
            if (sorting) {
                item(key = "sort-hint") {
                    Text(
                        "长按并拖动来源调整顺序。顺序决定搜索、聚合和换源页中的排列。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
            itemsIndexed(state.sources, key = { _, source -> source.sourceId.value }) { index, source ->
                val dragging = draggingId == source.sourceId.value
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            // The overlay draws the dragged card; this slot only reserves
                            // its space so the gap shows where the drop will insert it.
                            alpha = if (dragging) 0f else 1f
                            // The data order never changes mid-drag: settled cards slide
                            // one slot towards the gap being left behind.
                            translationY = if (dragging) 0f
                            else dragShift(index, draggedIndex, targetIndex, slotExtent)
                        },
                ) {
                    Column {
                        SourceCard(
                            source = source,
                            update = state.catalogUpdateFor(source),
                            state = state,
                            sorting = sorting,
                            dragging = dragging,
                            onOpenSettings = { onOpenSettings(source.sourceId) },
                            onUpdate = { onAction(SourcesAction.UpdateSource(source.sourceId)) },
                            onEnabledChange = { enabled ->
                                onAction(SourcesAction.SetEnabled(source.sourceId, enabled))
                            },
                        )
                        state.sourceErrors[source.sourceId]?.let { error ->
                            SourceErrorRow(
                                sourceId = source.sourceId,
                                message = error,
                                onRetry = { onAction(SourcesAction.UpdateSource(source.sourceId)) },
                                onDismiss = { onAction(SourcesAction.DismissSourceError(source.sourceId)) },
                            )
                        }
                    }
                }
            }
        }
        if (draggedSource != null) {
            // One floating card follows the finger. It sits inside the list's clip and
            // carries no semantics so the hidden slot is not announced twice.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(1f)
                    .clearAndSetSemantics { }
                    .graphicsLayer {
                        translationY = draggedTop(grabCentre + dragDeltaY, slotHeight)
                    }
                    .padding(horizontal = SourceListHorizontalPadding),
            ) {
                SourceCard(
                    source = draggedSource,
                    update = state.catalogUpdateFor(draggedSource),
                    state = state,
                    sorting = sorting,
                    dragging = true,
                    onOpenSettings = {},
                    onUpdate = {},
                    onEnabledChange = {},
                )
            }
        }
    }
}

/**
 * Only speaks when something needs attention. A page that always shows "all good" trains the user
 * to stop reading the bar, so the quiet state is no bar at all.
 */
@Composable
private fun SourceSummary(
    state: SourcesUiState,
    sorting: Boolean,
    onUpdateAll: () -> Unit,
    onOpenFirstBroken: () -> Unit,
) {
    val broken = state.loginBrokenCount
    val updates = state.catalogUpdateCount
    val allDisabled = state.sources.isNotEmpty() && state.enabledCount == 0
    if ((broken == 0 && updates == 0 && !allDisabled) || sorting) return

    Surface(
        modifier = Modifier.fillMaxWidth().testTag(SUMMARY_TAG),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
            if (updates > 0) {
                SummaryLine(
                    text = if (state.updatingAll) {
                        "正在更新来源…"
                    } else {
                        "已添加目录中有 $updates 个来源可更新"
                    },
                    action = if (state.updatingAll) null else if (updates == 1) "更新" else "全部更新",
                    onAction = onUpdateAll,
                )
            }
            if (broken > 0) {
                SummaryLine(
                    text = "$broken 个来源登录状态需要处理",
                    action = "查看",
                    onAction = onOpenFirstBroken,
                    emphasized = true,
                )
            }
            if (allDisabled) {
                SummaryLine(
                    text = "所有来源已停用，搜索将没有结果。逐个打开右侧开关即可恢复。",
                    action = null,
                    onAction = {},
                )
            }
            if (state.updatingAll) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp))
            }
        }
    }
}

@Composable
private fun SummaryLine(
    text: String,
    action: String?,
    onAction: () -> Unit,
    emphasized: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = if (emphasized) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        if (action != null) {
            TextButton(onClick = onAction) { Text(action) }
        }
    }
}

/**
 * One source, one row: avatar, name, version and the states that need action.
 *
 * Tapping the name block opens details; the switch only toggles. The update chip is itself the
 * button, so updating one source never requires leaving the list.
 */
@Composable
private fun SourceCard(
    source: InstalledSource,
    update: SourceCatalogEntry?,
    state: SourcesUiState,
    sorting: Boolean,
    dragging: Boolean,
    onOpenSettings: () -> Unit,
    onUpdate: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
) {
    val check = state.loginCheckOutcomes[source.sourceId]
    val loginBroken = check == SourceLoginCheckOutcome.Invalid || check == SourceLoginCheckOutcome.Failed
    val updating = source.sourceId in state.updatingSourceIds
    val busy = source.sourceId in state.busySourceIds
    val disabled = !source.enabled

    val chips = buildList {
        if (disabled) add(SourceStatus.Disabled)
        if (loginBroken) add(SourceStatus.LoginBroken(check == SourceLoginCheckOutcome.Failed))
        if (update != null) add(SourceStatus.UpdateAvailable(update.version.orEmpty(), updating))
    }.take(2)
    val metaColor = when {
        loginBroken -> MaterialTheme.colorScheme.error
        update != null -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(SOURCE_CARD_TAG)
            .alpha(if (disabled && !dragging) 0.7f else 1f),
        shape = RoundedCornerShape(16.dp),
        color = if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (dragging) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.outlineVariant,
        ),
        tonalElevation = if (dragging) 4.dp else 0.dp,
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .then(
                            if (sorting) Modifier
                            else Modifier
                                .clickable(onClick = onOpenSettings)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = buildString {
                                        append(source.name)
                                        append("，版本 ${source.version}")
                                        if (disabled) append("，已停用")
                                        if (loginBroken) append("，登录已失效")
                                        if (update != null) append("，可更新到 ${update.version}")
                                        append("，点击打开设置")
                                    }
                                },
                        )
                        .padding(vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SourceAvatar(
                        name = source.name,
                        sourceId = source.sourceId.value,
                        dimmed = disabled,
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = source.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (disabled) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "v${source.version}",
                                style = MaterialTheme.typography.bodySmall,
                                color = metaColor,
                                maxLines = 1,
                            )
                            chips.forEach { chip ->
                                if (chip is SourceStatus.UpdateAvailable) {
                                    UpdateChip(
                                        label = "可更新 ${chip.version}",
                                        updating = chip.updating,
                                        onClick = onUpdate,
                                    )
                                } else {
                                    StatusChip(chip)
                                }
                            }
                        }
                    }
                }
                when {
                    sorting -> Text(
                        "≡",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 14.dp)
                            .testTag(SOURCE_DRAG_HANDLE_TAG)
                            .semantics { contentDescription = "拖动 ${source.name} 排序" },
                    )

                    else -> Switch(
                        checked = source.enabled,
                        onCheckedChange = onEnabledChange,
                        enabled = !busy,
                        modifier = Modifier
                            .testTag(SOURCE_ENABLED_TAG)
                            .semantics { contentDescription = "${source.name} 的启用开关" },
                    )
                }
            }
            if (updating) {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp).testTag(SOURCE_PROGRESS_TAG),
                )
            }
        }
    }
}

private sealed interface SourceStatus {
    data object Disabled : SourceStatus
    data class LoginBroken(val failed: Boolean) : SourceStatus
    data class UpdateAvailable(val version: String, val updating: Boolean) : SourceStatus
}

@Composable
private fun StatusChip(status: SourceStatus) {
    val (text, color) = when (status) {
        SourceStatus.Disabled -> "已停用" to MaterialTheme.colorScheme.surfaceContainerHighest
        is SourceStatus.LoginBroken -> Pair(
            if (status.failed) "登录检测失败" else "登录已失效",
            MaterialTheme.colorScheme.errorContainer,
        )
        is SourceStatus.UpdateAvailable -> Pair(
            "可更新 ${status.version}",
            MaterialTheme.colorScheme.primaryContainer,
        )
    }
    val contentColor = when (status) {
        SourceStatus.Disabled -> MaterialTheme.colorScheme.onSurfaceVariant
        is SourceStatus.LoginBroken -> MaterialTheme.colorScheme.onErrorContainer
        is SourceStatus.UpdateAvailable -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
        )
    }
}

/** The update chip is also the button: one tap updates this source without opening details. */
@Composable
private fun UpdateChip(label: String, updating: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier
            .testTag(SOURCE_UPDATE_TAG)
            .clickable(enabled = !updating, onClick = onClick)
            .semantics {
                contentDescription = if (updating) "正在更新 $label" else "更新 $label"
            },
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Text(
            text = if (updating) "更新中…" else label,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = if (updating) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 1,
        )
    }
}

@Composable
private fun SourceErrorRow(
    sourceId: SourceId,
    message: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 4.dp, top = 2.dp)
            .testTag(SOURCE_ERROR_TAG),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            modifier = Modifier.weight(1f).semantics {
                contentDescription = "${sourceId.value} 更新失败：$message"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(onClick = onRetry) { Text("重试") }
        TextButton(onClick = onDismiss) { Text("忽略") }
    }
}

/**
 * A letter badge standing in for the missing artwork.
 *
 * Sources ship no icon, and a list of bare names reads as a spreadsheet. The tint is derived from
 * the source id so the same source keeps the same colour across sessions without storing anything.
 */
@Composable
internal fun SourceAvatar(name: String, sourceId: String, size: Dp = 38.dp, dimmed: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val palette = listOf(
        scheme.primaryContainer to scheme.onPrimaryContainer,
        scheme.tertiaryContainer to scheme.onTertiaryContainer,
        scheme.secondaryContainer to scheme.onSecondaryContainer,
        scheme.surfaceContainerHighest to scheme.onSurfaceVariant,
    )
    val tint = palette[abs(sourceId.hashCode()) % palette.size]
    Surface(
        modifier = Modifier.size(size).alpha(if (dimmed) 0.45f else 1f),
        shape = RoundedCornerShape(size * 0.3f),
        color = tint.first,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = name.trim().take(1).ifBlank { "?" },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = tint.second,
            )
        }
    }
}

@Composable
private fun AddSourceSheet(
    onOpenDiscovery: () -> Unit,
    onOpenComicSearch: () -> Unit,
    onInstallFromLink: () -> Unit,
    onImportScript: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "添加漫画源",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        AddSourceOption("目录", "浏览来源目录", "从来源目录中挑选并安装", onOpenDiscovery)
        AddSourceOption("扫描", "按作品查找来源", "先搜索一部漫画，再安装能读的来源", onOpenComicSearch)
        AddSourceOption("链接", "从链接安装", "粘贴来源脚本的 https 地址", onInstallFromLink)
        AddSourceOption("文件", "导入脚本文件", "选择本机 .js 文件", onImportScript)
        TextButton(
            onClick = onOpenDiscovery,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp),
        ) { Text("管理来源目录 ›") }
    }
}

@Composable
private fun AddSourceOption(
    badge: String,
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    badge,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun MessageBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                message,
                modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    }
}

@Composable
private fun CenteredNotice(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) { content() }
}

internal const val LOADING_TAG = "sources-loading"
internal const val SOURCE_ENABLED_TAG = "source-enabled-switch"
internal const val SOURCE_CARD_TAG = "source-card"
internal const val SOURCE_SETTINGS_TAG = "source-settings"
internal const val SOURCE_UPDATE_TAG = "source-update"
internal const val SOURCE_PROGRESS_TAG = "source-update-progress"
internal const val SOURCE_ERROR_TAG = "source-error"
internal const val SOURCE_DRAG_HANDLE_TAG = "source-drag-handle"
internal const val SORT_ACTION_TAG = "sources-sort-action"
internal const val SORT_DONE_TAG = "sources-sort-done"
internal const val ADD_SOURCE_TAG = "sources-add"
internal const val EMPTY_ADD_TAG = "sources-empty-add"
internal const val SUMMARY_TAG = "sources-summary"

/**
 * The source slot containing [y], or null when the press lands in a gap.
 *
 * Hit-testing replaces per-card pointer inputs: the gesture must belong to the list container so
 * that auto-scrolling can dispose the grabbed card's slot without cancelling the drag.
 */
internal fun slotAt(y: Float, slots: List<DragSlot>): DragSlot? =
    slots.firstOrNull { y >= it.top && y < it.bottom }

/**
 * Top edge of the floating dragged card, derived from its finger-pinned centre.
 *
 * No layout offset participates: auto-scrolling moves the list under the overlay without moving the
 * card, which is what keeps the card under the finger at the viewport edge.
 */
internal fun draggedTop(visualCentre: Float, slotHeight: Float): Float =
    visualCentre - slotHeight / 2f

/**
 * A visible source slot in viewport coordinates, mapped back to its position in the data list.
 * [top] and [bottom] are the slot's bounds; [index] is the source's data index.
 */
internal data class DragSlot(val index: Int, val top: Float, val bottom: Float)

/**
 * Insertion index for the dragged card from the finger's visual centre.
 *
 * The slot containing the centre wins. In the gap between slots, or beyond the visible ones, the
 * nearest slot centre decides, so auto-scrolling keeps moving the target as new slots pass under a
 * stationary finger. Null means no source is visible and there is nothing to aim at.
 */
internal fun targetIndexAt(visualCentre: Float, slots: List<DragSlot>): Int? {
    if (slots.isEmpty()) return null
    slots.firstOrNull { visualCentre >= it.top && visualCentre < it.bottom }?.let { return it.index }
    return slots.minByOrNull { abs((it.top + it.bottom) / 2f - visualCentre) }?.index
}

/**
 * Draw offset for a settled card while another card is dragged.
 *
 * Cards between the dragged card's original slot and the target slot move one slot towards the gap
 * the dragged card leaves behind, so the drop inserts exactly where the gap is drawn. The data order
 * itself is not touched until the drop: reordering mid-gesture changes which card is first visible,
 * and LazyList answers that by scrolling the whole page to keep the old first card anchored.
 */
internal fun dragShift(index: Int, draggedIndex: Int, targetIndex: Int, slotExtent: Float): Float {
    if (draggedIndex < 0 || targetIndex < 0) return 0f
    return when {
        draggedIndex < targetIndex && index in (draggedIndex + 1)..targetIndex -> -slotExtent
        index in targetIndex until draggedIndex -> slotExtent
        else -> 0f
    }
}

/**
 * Final source order after dropping [from] at [targetIndex], or null when nothing moves.
 *
 * [targetIndex] is a position in the data list, not a layout index: the gesture maps visible layout
 * keys back to source positions first, so an update banner above the list cannot shift it.
 */
internal fun sourceIdsAfterDrag(
    current: List<SourceId>,
    from: SourceId,
    targetIndex: Int,
): List<SourceId>? {
    if (targetIndex < 0) return null
    val fromIndex = current.indexOf(from)
    if (fromIndex < 0) return null
    val toIndex = targetIndex.coerceAtMost(current.lastIndex)
    if (fromIndex == toIndex) return null
    return current.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }.toList()
}

@Preview(showBackground = true)
@Composable
private fun SourcesScreenPreview() {
    val catalog = defaultVeneraSourceCatalogUrl()
    VeneraNativeTheme {
        SourcesScreen(
            state = SourcesUiState(
                status = SourcesStatus.Ready,
                sources = listOf(
                    InstalledSource(SourceId("demo"), "极简漫画", "1.2.3", true, "content://demo/source.js"),
                    InstalledSource(SourceId("copy"), "拷貝漫畫", "1.8.0", true, "content://copy/source.js"),
                    InstalledSource(SourceId("off"), "Copy Manga", "2.1.0", false, "content://off/source.js"),
                ),
                catalogs = listOf(
                    SourceCatalogUiState(
                        location = catalog,
                        status = CatalogStatus.Ready,
                        entries = listOf(
                            SourceCatalogEntry(
                                "MangaDex",
                                "manga_dex",
                                "2.0.0",
                                "Public source",
                                "https://example.com/source.js",
                                catalog,
                            ),
                        ),
                    ),
                ),
                catalogListLoaded = true,
            ),
            onAction = {},
            onBack = {},
        )
    }
}
