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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import androidx.compose.ui.graphics.Color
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
import kotlin.math.abs

private enum class SourcesSection { Available, Installed }

/** Top speed, in pixels per frame, of the list's edge auto-scroll during a long-press drag. */
private const val MAX_EDGE_SCROLL = 14f

/** Gap between cards; also the space the dragged card adds to its own height when making room. */
private val SourceCardSpacing = 10.dp

/** Horizontal inset of the installed-source list; the drag overlay must match it. */
private val SourceListHorizontalPadding = 16.dp

/**
 * Installed sources and the catalog behind two tabs.
 *
 * This level answers only "is this source on?" and "where does it sit?". A card carries an enable
 * switch, and everything that needs room — account, script settings, update and removal — moved to
 * [SourceSettingsScreen], reached by tapping the card. Long-pressing a card drags it in place to
 * reorder: no mode to enter and no button to find, just hold and move.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesScreen(
    state: SourcesUiState,
    onAction: (SourcesAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onChooseScript: () -> Unit = {},
    onSearchByComic: () -> Unit = {},
    onOpenSettings: (SourceId) -> Unit = {},
) {
    var section by rememberSaveable { mutableStateOf(SourcesSection.Installed) }
    var manualInstallExpanded by rememberSaveable { mutableStateOf(false) }
    var showAddCatalogDialog by rememberSaveable { mutableStateOf(false) }
    var showSwitchCatalogDialog by rememberSaveable { mutableStateOf(false) }
    var newCatalogLocation by rememberSaveable { mutableStateOf("") }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("漫画源") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = onSearchByComic) {
                        Icon(Icons.Filled.Search, contentDescription = "按漫画查找来源")
                    }
                    IconButton(onClick = onChooseScript, enabled = !state.installing) {
                        Icon(Icons.Filled.Add, contentDescription = "从文件安装漫画源")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { contentPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(contentPadding)) {
            SectionTabs(section = section, state = state, onSelect = { section = it })

            state.message?.let { message ->
                MessageBanner(message = message, onDismiss = { onAction(SourcesAction.DismissMessage) })
            }

            when (section) {
                SourcesSection.Available -> Column(Modifier.weight(1f)) {
                    CatalogLocationCard(
                        location = state.catalogLocation,
                        loading = state.catalogStatus == CatalogStatus.Loading,
                        manualInstallExpanded = manualInstallExpanded,
                        onToggleManualInstall = { manualInstallExpanded = !manualInstallExpanded },
                        onAdd = { newCatalogLocation = ""; showAddCatalogDialog = true },
                        onSwitch = { showSwitchCatalogDialog = true },
                        onRefresh = { onAction(SourcesAction.RefreshCatalog) },
                    )
                    if (manualInstallExpanded) {
                        ManualInstallRow(state = state, onAction = onAction)
                    }
                    Box(Modifier.weight(1f)) {
                        CatalogContent(state = state, onAction = onAction)
                    }
                }

                SourcesSection.Installed -> Box(Modifier.weight(1f)) {
                    InstalledContent(
                        state = state,
                        onAction = onAction,
                        onDiscover = { section = SourcesSection.Available },
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }
    }

    if (showAddCatalogDialog) {
        AlertDialog(
            onDismissRequest = { showAddCatalogDialog = false },
            title = { Text("添加漫画源目录") },
            text = {
                OutlinedTextField(
                    value = newCatalogLocation,
                    onValueChange = { newCatalogLocation = it },
                    label = { Text("目录地址") },
                    placeholder = { Text("https://example.com/index.json") },
                    singleLine = true,
                    enabled = state.catalogStatus != CatalogStatus.Loading,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newCatalogLocation.isNotBlank() && state.catalogStatus != CatalogStatus.Loading,
                    onClick = {
                        val location = newCatalogLocation.trim()
                        onAction(SourcesAction.CatalogLocationChanged(location))
                        onAction(SourcesAction.RefreshCatalog)
                        showAddCatalogDialog = false
                    },
                ) { Text("添加并使用") }
            },
            dismissButton = { TextButton(onClick = { showAddCatalogDialog = false }) { Text("取消") } },
        )
    }

    if (showSwitchCatalogDialog) {
        AlertDialog(
            onDismissRequest = { showSwitchCatalogDialog = false },
            title = { Text("切换漫画源目录") },
            text = {
                if (state.catalogHistory.isEmpty()) {
                    Text("还没有其他已添加的目录。")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(state.catalogHistory, key = { it }) { location ->
                            val current = location == state.catalogLocation.trim()
                            TextButton(
                                onClick = {
                                    showSwitchCatalogDialog = false
                                    if (!current) onAction(SourcesAction.SelectCatalogLocation(location))
                                },
                                enabled = !current && state.catalogStatus != CatalogStatus.Loading,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    if (current) "正在使用 · $location" else location,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSwitchCatalogDialog = false }) { Text("关闭") } },
        )
    }
}

/** Two destinations, named after what they hold rather than how they are filtered. */
@Composable
private fun SectionTabs(
    section: SourcesSection,
    state: SourcesUiState,
    onSelect: (SourcesSection) -> Unit,
) {
    TabRow(
        selectedTabIndex = if (section == SourcesSection.Installed) 0 else 1,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.primary,
    ) {
        Tab(
            selected = section == SourcesSection.Installed,
            onClick = { onSelect(SourcesSection.Installed) },
            modifier = Modifier.testTag(INSTALLED_SECTION_TAG),
            text = {
                BadgedBox(
                    badge = {
                        if (state.catalogUpdateCount > 0) {
                            Badge { Text("${state.catalogUpdateCount}") }
                        }
                    },
                ) { Text("已安装 ${state.sources.size}") }
            },
        )
        Tab(
            selected = section == SourcesSection.Available,
            onClick = { onSelect(SourcesSection.Available) },
            modifier = Modifier.testTag(AVAILABLE_SECTION_TAG),
            text = { Text("发现来源 ${state.catalogEntries.size}") },
        )
    }
}

@Composable
private fun InstalledContent(
    state: SourcesUiState,
    onAction: (SourcesAction) -> Unit,
    onDiscover: () -> Unit,
    onOpenSettings: (SourceId) -> Unit,
) {
    when (state.status) {
        SourcesStatus.Loading -> CenteredNotice {
            CircularProgressIndicator(modifier = Modifier.size(28.dp).testTag(LOADING_TAG))
            Text("正在读取已安装来源…", style = MaterialTheme.typography.bodyMedium)
        }

        SourcesStatus.Failed -> CenteredNotice {
            Text("无法读取已安装的漫画源。", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { onAction(SourcesAction.Retry) }) { Text("重试") }
        }

        SourcesStatus.Ready -> if (state.isEmpty) {
            CenteredNotice {
                Text(
                    "还没有安装漫画源。",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    "打开「发现来源」挑选安装，或用右上角的 + 导入脚本文件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Button(onClick = onDiscover) { Text("发现漫画源") }
            }
        } else {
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
                    if (index < 0) return@mapNotNull null // the update banner is not a source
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
                            // Long presses on the update banner or empty space are not drags.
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
                    if (state.catalogUpdateCount >= 2) {
                        item(key = "update-all-banner") {
                            UpdateAllBanner(
                                count = state.catalogUpdateCount,
                                busy = state.installing,
                                onUpdateAll = { onAction(SourcesAction.UpdateAllOutdated) },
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
                            SourceCard(
                                source = source,
                                update = state.catalogUpdateFor(source),
                                state = state,
                                busy = source.sourceId in state.busySourceIds,
                                dragging = dragging,
                                onOpenSettings = { onOpenSettings(source.sourceId) },
                                onEnabledChange = { enabled -> onAction(SourcesAction.SetEnabled(source.sourceId, enabled)) },
                            )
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
                            busy = draggedSource.sourceId in state.busySourceIds,
                            dragging = true,
                            onOpenSettings = { onOpenSettings(draggedSource.sourceId) },
                            onEnabledChange = { enabled -> onAction(SourcesAction.SetEnabled(draggedSource.sourceId, enabled)) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * One source, one row: the enable switch and the signal that it needs attention. Tapping the card
 * opens its settings page; long-pressing (handled by the parent) drags the card to reorder. Keeping
 * the row this short is what makes the drag target predictable — the whole card is the handle.
 */
@Composable
private fun SourceCard(
    source: InstalledSource,
    update: SourceCatalogEntry?,
    state: SourcesUiState,
    busy: Boolean,
    dragging: Boolean,
    onOpenSettings: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
) {
    val check = state.loginCheckOutcomes[source.sourceId]
    val loginBroken = check == SourceLoginCheckOutcome.Invalid || check == SourceLoginCheckOutcome.Failed
    val meta = buildList {
        add("v${source.version}")
        if (!source.enabled) add("已停用")
        if (loginBroken) add(if (check == SourceLoginCheckOutcome.Failed) "登录检测失败" else "登录已失效")
        if (update?.version != null) add("可更新到 ${update.version}")
    }.joinToString(" · ")
    val metaColor = when {
        loginBroken -> MaterialTheme.colorScheme.error
        update != null -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = Modifier.fillMaxWidth().testTag(SOURCE_CARD_TAG),
        shape = RoundedCornerShape(16.dp),
        color = if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (dragging) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.outlineVariant,
        ),
        tonalElevation = if (dragging) 4.dp else 0.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenSettings)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "${source.name}，$meta，点击打开设置"
                    }
                    .padding(vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SourceAvatar(
                    name = source.name,
                    sourceId = source.sourceId.value,
                    dimmed = !source.enabled,
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = source.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (source.enabled) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = metaColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(2.dp))
            Switch(
                checked = source.enabled,
                onCheckedChange = onEnabledChange,
                enabled = !busy,
                modifier = Modifier
                    .testTag(SOURCE_ENABLED_TAG)
                    .semantics { contentDescription = "${source.name} 的启用开关" },
            )
        }
    }
}

/**
 * A letter badge standing in for the missing artwork.
 *
 * Sources ship no icon, and a list of bare names reads as a spreadsheet. The tint is derived from
 * the source id so the same source keeps the same colour across sessions without storing anything.
 */
@Composable
private fun SourceAvatar(name: String, sourceId: String, size: Dp = 38.dp, dimmed: Boolean = false) {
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
private fun UpdateAllBanner(count: Int, busy: Boolean, onUpdateAll: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag(UPDATE_ALL_BANNER_TAG),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$count 个来源有更新",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            TextButton(onClick = onUpdateAll, enabled = !busy) {
                Text(if (busy) "更新中…" else "全部更新")
            }
        }
    }
}

@Composable
private fun CatalogLocationCard(
    location: String,
    loading: Boolean,
    manualInstallExpanded: Boolean,
    onToggleManualInstall: () -> Unit,
    onAdd: () -> Unit,
    onSwitch: () -> Unit,
    onRefresh: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 4.dp)) {
            Text(
                "当前目录",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = location,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onSwitch, enabled = !loading) { Text("切换") }
                TextButton(onClick = onAdd, enabled = !loading) { Text("添加") }
                TextButton(onClick = onToggleManualInstall, enabled = !loading) {
                    Text(if (manualInstallExpanded) "收起手动安装" else "手动安装")
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onRefresh, enabled = !loading) {
                    Icon(Icons.Filled.Refresh, contentDescription = "刷新来源目录", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun CatalogContent(state: SourcesUiState, onAction: (SourcesAction) -> Unit) {
    when (state.catalogStatus) {
        CatalogStatus.Idle -> CenteredNotice {
            Text("尚未加载在线目录。", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { onAction(SourcesAction.RefreshCatalog) }) { Text("加载目录") }
        }

        CatalogStatus.Loading -> CenteredNotice {
            CircularProgressIndicator(modifier = Modifier.size(28.dp).testTag(CATALOG_LOADING_TAG))
            Text("正在加载漫画源目录…", style = MaterialTheme.typography.bodyMedium)
        }

        CatalogStatus.Failed -> CenteredNotice {
            Text("目录加载失败，请检查网址或网络后重试。", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { onAction(SourcesAction.RefreshCatalog) }) { Text("重试") }
        }

        CatalogStatus.Ready -> if (state.catalogEntries.isEmpty()) {
            CenteredNotice { Text("目录中没有可用的漫画源。", style = MaterialTheme.typography.bodyMedium) }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.catalogEntries, key = { it.scriptUrl }) { entry ->
                    CatalogSourceCard(
                        entry = entry,
                        installedSource = state.installedSourceFor(entry),
                        installedFromDifferentCatalog = state.isFromDifferentCatalog(entry),
                        installing = state.installing,
                        onInstall = { onAction(SourcesAction.InstallCatalogEntry(entry)) },
                    )
                }
            }
        }
    }
}

/**
 * A catalog entry. One status line and at most one action: the previous row stacked up to three
 * buttons on the right, so nothing in it could be read as the main thing to do.
 */
@Composable
private fun CatalogSourceCard(
    entry: SourceCatalogEntry,
    installedSource: InstalledSource?,
    installedFromDifferentCatalog: Boolean,
    installing: Boolean,
    onInstall: () -> Unit,
) {
    val sameCatalog = installedSource != null && installedSource.catalogLocation != null &&
        installedSource.catalogLocation == entry.catalogLocation
    val hasUpdate = sameCatalog && entry.version != null && installedSource?.version != entry.version

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SourceAvatar(name = entry.name, sourceId = entry.key ?: entry.scriptUrl, size = 34.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val status = when {
                    installedSource == null -> entry.version?.let { "v$it" }
                    installedFromDifferentCatalog -> "已在其他目录安装"
                    hasUpdate -> "已安装 v${installedSource.version} · 可更新到 ${entry.version}"
                    else -> "已安装 v${installedSource.version}"
                }
                Text(
                    text = listOfNotNull(status, entry.description?.takeIf(String::isNotBlank)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasUpdate) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            when {
                installing -> Text(
                    "处理中…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                installedSource == null -> Button(
                    onClick = onInstall,
                    modifier = Modifier.testTag(CATALOG_INSTALL_TAG),
                ) { Text("安装") }

                hasUpdate || installedFromDifferentCatalog -> FilledTonalButton(onClick = onInstall) {
                    Text(if (hasUpdate) "更新" else "切换")
                }

                else -> Text(
                    "已安装",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ManualInstallRow(state: SourcesUiState, onAction: (SourcesAction) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = state.installLocation,
            onValueChange = { onAction(SourcesAction.InstallLocationChanged(it)) },
            modifier = Modifier.weight(1f),
            label = { Text("脚本 URL 或文件路径") },
            singleLine = true,
            enabled = !state.installing,
            textStyle = MaterialTheme.typography.bodySmall,
        )
        Button(
            onClick = { onAction(SourcesAction.Install) },
            modifier = Modifier.testTag(MANUAL_INSTALL_TAG),
            enabled = state.canInstall,
        ) { Text(if (state.installing) "安装中" else "安装") }
    }
    if (state.installing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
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
internal const val CATALOG_LOADING_TAG = "source-catalog-loading"
internal const val CATALOG_INSTALL_TAG = "source-catalog-install"
internal const val AVAILABLE_SECTION_TAG = "source-section-available"
internal const val INSTALLED_SECTION_TAG = "source-section-installed"
internal const val MANUAL_INSTALL_TAG = "source-manual-install"
internal const val UPDATE_ALL_BANNER_TAG = "source-update-all-banner"
internal const val SOURCE_ENABLED_TAG = "source-enabled-switch"
internal const val SOURCE_CARD_TAG = "source-card"
internal const val SOURCE_SETTINGS_TAG = "source-settings"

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
    VeneraNativeTheme {
        SourcesScreen(
            state = SourcesUiState(
                status = SourcesStatus.Ready,
                sources = listOf(
                    InstalledSource(SourceId("demo"), "极简漫画", "1.2.3", true, "content://demo/source.js"),
                    InstalledSource(SourceId("copy"), "拷貝漫畫", "1.8.0", true, "content://copy/source.js"),
                    InstalledSource(SourceId("off"), "Copy Manga", "2.1.0", false, "content://off/source.js"),
                ),
                catalogStatus = CatalogStatus.Ready,
                catalogEntries = listOf(
                    SourceCatalogEntry("MangaDex", "manga_dex", "1.2.0", "Public source", "https://example.com/source.js"),
                ),
            ),
            onAction = {},
            onBack = {},
        )
    }
}
