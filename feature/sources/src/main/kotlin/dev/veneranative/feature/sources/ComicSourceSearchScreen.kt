package dev.veneranative.feature.sources

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.veneranative.core.designsystem.component.ComicCoverCard
import dev.veneranative.core.image.ComicImageRequest
import dev.veneranative.core.model.Comic
import dev.veneranative.core.model.ComicKey
import dev.veneranative.core.model.InstalledSource
import dev.veneranative.data.comic.CatalogComicMatch
import dev.veneranative.data.comic.CatalogProbeFailureStage
import dev.veneranative.data.comic.ComicAvailabilityCandidate
import dev.veneranative.data.comic.ComicAvailabilityRow
import dev.veneranative.data.comic.ComicAvailabilityState
import dev.veneranative.data.comic.ComicResultQuality
import dev.veneranative.data.comic.ComicScanPhase
import dev.veneranative.data.comic.ComicVerificationFailure
import dev.veneranative.data.comic.ComicVerificationState

/** Submit action of the scan form; disabled until a catalog can answer. */
internal const val COMIC_SCAN_SUBMIT_TAG = "comic_scan_submit"

@Composable
fun ComicSourceSearchScreen(
    state: SourcesUiState,
    onAction: (SourcesAction) -> Unit,
    onBack: () -> Unit,
    onOpenComic: (ComicKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.comicSearchPerformed) {
        ComicScanResultsScreen(
            state = state,
            onAction = onAction,
            onOpenComic = onOpenComic,
            onBackToForm = { onAction(SourcesAction.EditCatalogComicSearch) },
            modifier = modifier,
        )
    } else {
        ComicScanFormScreen(state, onAction, onBack, modifier)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComicScanFormScreen(
    state: SourcesUiState,
    onAction: (SourcesAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text("按漫画查找来源") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回漫画源")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "搜索已添加目录和已安装来源，并验证章节与首张图片；找到但首图打不开的来源会单独标出。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = state.comicQuery,
                onValueChange = { onAction(SourcesAction.ComicQueryChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("漫画名称") },
                singleLine = true,
            )
            OutlinedTextField(
                value = state.comicAliases,
                onValueChange = { onAction(SourcesAction.ComicAliasesChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("别名或译名（可选）") },
                supportingText = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("多个译名用 / 或 、 分隔；只在原名找不到时才逐个尝试。")
                        if (!state.comicAliasesEdited && state.comicAliases.isBlank() && state.comicAliasMemory.isNotEmpty()) {
                            Text("已记住：${state.comicAliasMemory.joinToString("、")}，直接搜索会自动使用。")
                        }
                    }
                },
                singleLine = true,
            )
            Button(
                onClick = { onAction(SourcesAction.SearchCatalogForComic) },
                modifier = Modifier.fillMaxWidth().testTag(COMIC_SCAN_SUBMIT_TAG),
                enabled = state.comicQuery.isNotBlank() && state.catalogStatus == CatalogStatus.Ready,
            ) { Text("搜索并验证") }
            if (state.catalogStatus == CatalogStatus.Loading) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("正在读取漫画源目录…", style = MaterialTheme.typography.bodyMedium)
                }
            } else if (state.catalogStatus == CatalogStatus.Failed) {
                Text(
                    "来源目录读取失败，请返回发现来源页刷新后重试。",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else if (state.catalogStatus == CatalogStatus.Idle) {
                Text(
                    "还没有添加来源目录。请返回漫画源页，通过“添加 → 目录”添加来源目录后再扫描。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComicScanResultsScreen(
    state: SourcesUiState,
    onAction: (SourcesAction) -> Unit,
    onOpenComic: (ComicKey) -> Unit,
    onBackToForm: () -> Unit,
    modifier: Modifier,
) {
    BackHandler(onBack = onBackToForm)
    val rows = state.comicSearchRows
    val readableRows = rows.filter { it.readableCandidates.isNotEmpty() }
    val possibleRows = rows.filter { it.readableCandidates.isEmpty() && it.candidates.isNotEmpty() }
    val otherRows = rows.filter { it.candidates.isEmpty() }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(state.comicQuery, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBackToForm) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回搜索")
                    }
                },
                actions = {
                    if (state.comicSearchLoading) {
                        TextButton(onClick = { onAction(SourcesAction.CancelCatalogComicSearch) }) { Text("取消") }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (rows.isEmpty() && !state.comicSearchLoading) {
                Text(
                    "没有可搜索的来源。",
                    Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                    item(key = "scan-summary") { ScanSummary(state) }
                    sourceSection(
                        sectionKey = "readable",
                        title = "可阅读",
                        rows = readableRows,
                        state = state,
                        onAction = onAction,
                        onOpenComic = onOpenComic,
                    )
                    sourceSection(
                        sectionKey = "possible",
                        title = "可能相关 · 未确认首图",
                        rows = possibleRows,
                        state = state,
                        onAction = onAction,
                        onOpenComic = onOpenComic,
                    )
                    sourceSection(
                        sectionKey = "other",
                        title = if (state.comicSearchLoading) "其他来源" else "没有找到或搜索失败",
                        rows = otherRows,
                        state = state,
                        onAction = onAction,
                        onOpenComic = onOpenComic,
                    )
                }
            }
        }
    }
}

@Composable
private fun ScanSummary(state: SourcesUiState) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (state.comicSearchLoading) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Column {
                    Text(scanPhaseLabel(state.comicScanPhase), style = MaterialTheme.typography.titleSmall)
                    Text(
                        "已检查 ${state.comicCompletedSourceCount}/${state.comicSearchRows.size} 个来源" +
                            if (state.comicReadableSourceCount > 0) " · ${state.comicReadableSourceCount} 个可读" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (state.comicScanPhase == null) {
            Text(
                "扫描已取消，可返回重新搜索。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                "${state.comicReadableSourceCount} 个来源可读",
                style = MaterialTheme.typography.titleMedium,
                color = if (state.comicReadableSourceCount > 0) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "共检查 ${state.comicSearchRows.size} 个来源",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.comicScanTimedOut) {
            Text(
                "扫描超时，只保留了已完成的结果；可返回缩小范围后重试。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (state.comicScanAnchors.isNotEmpty()) {
            Text(
                "作者线索：${state.comicScanAnchors.joinToString("、")}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.comicAuthorSearchIncomplete) {
            Text(
                "作者匹配阶段超时，部分来源未按作者重试。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun scanPhaseLabel(phase: ComicScanPhase?): String = when (phase) {
    ComicScanPhase.Searching -> "正在逐个来源搜索…"
    ComicScanPhase.Verifying -> "正在验证章节与首图…"
    ComicScanPhase.AuthorMatching -> "正在用作者匹配译名版本…"
    ComicScanPhase.Complete, null -> "正在完成…"
}

private fun LazyListScope.sourceSection(
    sectionKey: String,
    title: String,
    rows: List<ComicAvailabilityRow>,
    state: SourcesUiState,
    onAction: (SourcesAction) -> Unit,
    onOpenComic: (ComicKey) -> Unit,
) {
    if (rows.isEmpty()) return
    item(key = "$sectionKey-header") {
        Text(
            "$title（${rows.size}）",
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    items(rows, key = { "$sectionKey:${it.sourceKey()}" }) { row ->
        SourceScanRow(
            row = row,
            state = state,
            onInstall = { comic -> onAction(SourcesAction.InstallComicMatch(CatalogComicMatch(row.source, comic))) },
            onOpenComic = onOpenComic,
        )
        HorizontalDivider()
    }
}

@Composable
private fun SourceScanRow(
    row: ComicAvailabilityRow,
    state: SourcesUiState,
    onInstall: (Comic) -> Unit,
    onOpenComic: (ComicKey) -> Unit,
) {
    val installed = state.installedSourceFor(row.source)
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        row.source.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (installed != null) {
                        Text(
                            if (installed.enabled) "已安装" else "已停用",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                RowStatusLine(row)
            }
            ScanAddButton(
                row = row,
                installed = installed,
                installing = state.installing,
                onAdd = { row.bestCandidate?.comic?.let(onInstall) },
            )
        }
        if (row.candidates.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(row.candidates, key = { it.comic.key.remoteId.value }) { candidate ->
                    ComicCoverCard(
                        title = candidate.comic.title,
                        request = candidate.comic.coverUrl?.let {
                            ComicImageRequest(it, sourceId = candidate.comic.key.sourceId, variant = "comic-cover")
                        },
                        chapterLabel = candidate.readabilityLabel(),
                        sourceLabel = candidate.matchLabel(),
                        onClick = { if (installed != null) onOpenComic(candidate.comic.key) },
                        modifier = Modifier.width(132.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RowStatusLine(row: ComicAvailabilityRow) {
    val style = MaterialTheme.typography.bodySmall
    when (row.state) {
        ComicAvailabilityState.Searching -> Text("搜索中…", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ComicAvailabilityState.Verifying -> Text("正在验证章节与首图…", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ComicAvailabilityState.Cancelled -> Text("已取消", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ComicAvailabilityState.TimedOut -> Text("扫描超时", style = style, color = MaterialTheme.colorScheme.error)
        ComicAvailabilityState.Failed -> Text(
            "搜索失败：${row.failureStage?.displayName() ?: "未知原因"}",
            style = style,
            color = MaterialTheme.colorScheme.error,
        )
        ComicAvailabilityState.Ready -> {
            val notes = row.readyNotes()
            if (notes.isEmpty()) {
                Text("没有找到匹配结果", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                notes.forEach { (text, isError) ->
                    Text(
                        text,
                        style = style,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun ComicAvailabilityRow.readyNotes(): List<Pair<String, Boolean>> {
    val notes = mutableListOf<Pair<String, Boolean>>()
    when (resultQuality) {
        ComicResultQuality.AuthorMatched -> {
            val anchor = candidates.firstNotNullOfOrNull { it.authorAnchor }
            notes += "通过作者「${anchor.orEmpty()}」找到。" to false
        }
        ComicResultQuality.SmallUnrelatedSet ->
            notes += "结果较少且名称相似度低，可能是译名版本。" to false
        ComicResultQuality.KeywordIgnored ->
            notes += "来源未按关键词过滤，只显示其中几条。" to false
        ComicResultQuality.Filtered -> {
            if (candidates.isEmpty() && totalResults == 0) return notes
            if (totalResults > 0) notes += "找到 $totalResults 条可能结果。" to false
        }
    }
    if (hiddenResults > 0) notes += "另有 $hiddenResults 条低相关内容未显示。" to false
    if (candidates.isEmpty() && resultQuality != ComicResultQuality.Filtered) {
        notes += "没有可打开的候选结果。" to true
    }
    return notes
}

@Composable
private fun ScanAddButton(
    row: ComicAvailabilityRow,
    installed: InstalledSource?,
    installing: Boolean,
    onAdd: () -> Unit,
) {
    if (row.bestCandidate == null) {
        if (installed != null) {
            Text(
                "已安装",
                Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val sameCatalog = installed != null && installed.catalogLocation == row.source.catalogLocation
    when {
        installed != null && sameCatalog && installed.version == row.source.version -> Text(
            "已添加",
            Modifier.padding(horizontal = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        installed != null && sameCatalog -> TextButton(onClick = onAdd, enabled = !installing) {
            Text(if (installing) "更新中" else "更新")
        }
        installed != null -> TextButton(onClick = onAdd, enabled = !installing) {
            Text(if (installing) "切换中" else "切换")
        }
        else -> Button(onClick = onAdd, enabled = !installing) {
            Text(if (installing) "添加中" else "添加")
        }
    }
}

private fun ComicAvailabilityCandidate.readabilityLabel(): String = when {
    pageState == ComicVerificationState.Verified ->
        chapterCount?.let { "可读 · $it 话" } ?: "可读"
    pageState == ComicVerificationState.Checking -> "验证首图…"
    chapterState == ComicVerificationState.Checking -> "读取章节…"
    pageState == ComicVerificationState.Failed ->
        chapterCount?.let { "章节 $it · ${verificationFailure.shortLabel()}" }
            ?: verificationFailure.shortLabel()
    chapterState == ComicVerificationState.Failed -> verificationFailure.shortLabel()
    pageState == ComicVerificationState.Unavailable -> "来源不可用"
    else -> chapterCount?.let { "章节 $it · 未验证" } ?: "未验证"
}

private fun ComicVerificationFailure?.shortLabel(): String = when (this) {
    ComicVerificationFailure.Image -> "首图失败"
    ComicVerificationFailure.Pages -> "没有图片"
    ComicVerificationFailure.NoChapters -> "没有章节"
    ComicVerificationFailure.Detail -> "详情失败"
    ComicVerificationFailure.Timeout -> "验证超时"
    ComicVerificationFailure.Source -> "来源异常"
    null -> "未验证"
}

private fun ComicAvailabilityCandidate.matchLabel(): String = when {
    authorAnchor != null -> "作者匹配"
    matchedAlias != null -> "译名匹配"
    match == dev.veneranative.data.comic.ComicTitleMatch.Strong -> "原名匹配"
    else -> "名称相似"
}

private fun ComicAvailabilityRow.sourceKey(): String =
    "${source.catalogLocation.orEmpty()}\u0000${source.scriptUrl}"

private fun CatalogProbeFailureStage.displayName(): String = when (this) {
    CatalogProbeFailureStage.RuntimeUnavailable -> "脚本运行时不可用"
    CatalogProbeFailureStage.PrepareSource -> "获取或读取来源脚本"
    CatalogProbeFailureStage.InstallSource -> "安装来源脚本"
    CatalogProbeFailureStage.Search -> "搜索请求"
    CatalogProbeFailureStage.Timeout -> "探测超时"
}
