package dev.veneranative.feature.sources

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.veneranative.core.designsystem.VeneraNativeTheme
import dev.veneranative.core.model.InstalledSource
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.source.SourceCatalogFailure

/**
 * Browsing a source catalog.
 *
 * Separate from "我的来源": the catalog changes far more often than what is installed, and switching
 * catalogs here never rewrites the list of installed sources. A failed load keeps the entries that
 * are already visible; an empty page must mean the catalog really has nothing to offer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceDiscoveryScreen(
    state: SourcesUiState,
    onAction: (SourcesAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(DiscoveryFilter.All) }
    var showCatalogDialog by rememberSaveable { mutableStateOf(false) }
    var pendingInstall by remember { mutableStateOf<SourceCatalogEntry?>(null) }
    val matchingFilter = state.catalogEntries.filter { entry -> entry.matchesFilter(state, filter) }
    val visibleEntries = if (query.isBlank()) {
        matchingFilter
    } else {
        matchingFilter.filter { entry ->
            entry.name.contains(query, ignoreCase = true) ||
                entry.key?.contains(query, ignoreCase = true) == true ||
                entry.description?.contains(query, ignoreCase = true) == true
        }
    }
    fun requestInstall(entry: SourceCatalogEntry) {
        val installed = state.installedSourceFor(entry)
        val isUpdate = installed != null && installed.catalogLocation == entry.catalogLocation &&
            entry.version != null && entry.version != installed.version
        if (isUpdate) {
            onAction(SourcesAction.InstallCatalogEntry(entry))
        } else {
            pendingInstall = entry
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text("发现来源") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(
                        onClick = { showCatalogDialog = true },
                        modifier = Modifier.testTag(DISCOVERY_CATALOG_ACTION_TAG),
                    ) { Text("目录") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { contentPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(contentPadding)) {
            state.message?.let { message ->
                MessageBanner(message = message, onDismiss = { onAction(SourcesAction.DismissMessage) })
            }
            CatalogHeader(state = state, onRefresh = { onAction(SourcesAction.RefreshCatalog) })
            when (state.catalogStatus) {
                CatalogStatus.Idle -> if (state.catalogEntries.isEmpty()) {
                    CenteredCatalogNotice {
                        Text("尚未加载来源目录。", style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { onAction(SourcesAction.RefreshCatalog) }) { Text("加载目录") }
                    }
                } else {
                    CatalogList(
                        state = state,
                        entries = visibleEntries,
                        query = query,
                        filter = filter,
                        onFilterChange = { filter = it },
                        onQueryChange = { query = it },
                        onAction = onAction,
                        onRequestInstall = ::requestInstall,
                    )
                }

                CatalogStatus.Loading -> if (state.catalogEntries.isEmpty()) {
                    CenteredCatalogNotice {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp).testTag(CATALOG_LOADING_TAG))
                        Text("正在加载来源目录…", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    CatalogList(
                        state = state,
                        entries = visibleEntries,
                        query = query,
                        filter = filter,
                        onFilterChange = { filter = it },
                        onQueryChange = { query = it },
                        onAction = onAction,
                        onRequestInstall = ::requestInstall,
                    )
                }

                CatalogStatus.Failed -> if (state.catalogEntries.isEmpty()) {
                    CenteredCatalogNotice {
                        Text(
                            catalogFailureMessage(state.catalogFailure),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                        Button(onClick = { onAction(SourcesAction.RefreshCatalog) }) { Text("重试") }
                    }
                } else {
                    CatalogList(
                        state = state,
                        entries = visibleEntries,
                        query = query,
                        filter = filter,
                        onFilterChange = { filter = it },
                        onQueryChange = { query = it },
                        onAction = onAction,
                        onRequestInstall = ::requestInstall,
                        failure = state.catalogFailure,
                    )
                }

                CatalogStatus.Ready -> if (state.catalogEntries.isEmpty()) {
                    CenteredCatalogNotice {
                        Text("目录中没有可用的漫画源。", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    CatalogList(
                        state = state,
                        entries = visibleEntries,
                        query = query,
                        filter = filter,
                        onFilterChange = { filter = it },
                        onQueryChange = { query = it },
                        onAction = onAction,
                        onRequestInstall = ::requestInstall,
                    )
                }
            }
        }
    }

    if (showCatalogDialog) {
        CatalogDialog(
            state = state,
            onDismiss = { showCatalogDialog = false },
            onAction = onAction,
        )
    }

    pendingInstall?.let { entry ->
        val installed = state.installedSourceFor(entry)
        val switching = installed != null
        AlertDialog(
            onDismissRequest = { pendingInstall = null },
            title = { Text(if (switching) "切换来源" else "安装漫画源") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${entry.name}${entry.version?.let { " · v$it" } ?: ""}")
                    Text(
                        entry.scriptUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    entry.catalogLocation?.let { catalog ->
                        Text(
                            "来源目录：${catalogDisplayName(catalog)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (switching) {
                        Text(
                            "会替换当前已安装的同一来源脚本。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        "漫画源是第三方脚本，可访问网络，并可能读取该来源保存的账号信息。只安装你信任的来源。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingInstall = null
                        onAction(SourcesAction.InstallCatalogEntry(entry))
                    },
                    modifier = Modifier.testTag(CATALOG_CONFIRM_TAG),
                ) { Text(if (switching) "切换" else "安装") }
            },
            dismissButton = { TextButton(onClick = { pendingInstall = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun CatalogHeader(state: SourcesUiState, onRefresh: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "来源目录",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = catalogDisplayName(state.catalogLocation) +
                        if (state.catalogEntries.isNotEmpty()) " · ${state.catalogEntries.size} 个来源" else "",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onRefresh,
                enabled = state.catalogStatus != CatalogStatus.Loading,
            ) { Text(if (state.catalogStatus == CatalogStatus.Loading) "加载中…" else "刷新") }
        }
    }
}

@Composable
private fun CatalogList(
    state: SourcesUiState,
    entries: List<SourceCatalogEntry>,
    query: String,
    filter: DiscoveryFilter,
    onFilterChange: (DiscoveryFilter) -> Unit,
    onQueryChange: (String) -> Unit,
    onAction: (SourcesAction) -> Unit,
    onRequestInstall: (SourceCatalogEntry) -> Unit,
    failure: SourceCatalogFailure? = null,
) {
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp)
                .testTag(DISCOVERY_SEARCH_TAG),
            label = { Text("搜索来源名称") },
            singleLine = true,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DiscoveryFilter.entries.forEach { option ->
                val count = state.catalogEntries.count { it.matchesFilter(state, option) }
                FilterChip(
                    selected = filter == option,
                    onClick = { onFilterChange(option) },
                    label = { Text("${option.label} $count") },
                    modifier = Modifier.testTag(discoveryFilterTag(option)),
                )
            }
        }
        failure?.let {
            Text(
                catalogFailureMessage(it) + " 以下仍是上次加载成功的目录。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
        if (entries.isEmpty()) {
            CenteredCatalogNotice {
                Text(
                    if (query.isNotBlank()) "没有匹配「$query」的来源。" else "此筛选下没有来源。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (query.isNotBlank()) {
                    TextButton(onClick = { onQueryChange("") }) { Text("清除搜索") }
                } else {
                    TextButton(onClick = { onFilterChange(DiscoveryFilter.All) }) { Text("查看全部") }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(entries, key = { it.scriptUrl }) { entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CatalogSourceCard(
                            entry = entry,
                            installedSource = state.installedSourceFor(entry),
                            installedFromDifferentCatalog = state.isFromDifferentCatalog(entry),
                            installing = entry.scriptUrl in state.installingCatalogUrls,
                            onInstall = { onRequestInstall(entry) },
                        )
                        state.catalogInstallErrors[entry.scriptUrl]?.let { error ->
                            CatalogErrorRow(
                                message = error,
                                onRetry = { onRequestInstall(entry) },
                                onDismiss = {
                                    onAction(SourcesAction.DismissCatalogInstallError(entry.scriptUrl))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogErrorRow(message: String, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 4.dp)
            .testTag(CATALOG_ERROR_TAG),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(onClick = onRetry) { Text("重试") }
        TextButton(onClick = onDismiss) { Text("忽略") }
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
    val hasUpdate = sameCatalog && entry.version != null && installedSource.version != entry.version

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

                hasUpdate || installedFromDifferentCatalog -> FilledTonalButton(
                    onClick = onInstall,
                    modifier = Modifier.testTag(CATALOG_INSTALL_TAG),
                ) { Text(if (hasUpdate) "更新" else "切换") }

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
private fun CatalogDialog(
    state: SourcesUiState,
    onDismiss: () -> Unit,
    onAction: (SourcesAction) -> Unit,
) {
    var newLocation by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("来源目录") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "当前目录",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    state.catalogLocation,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.catalogHistory.isNotEmpty()) {
                    Text(
                        "已添加的目录",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
                        items(state.catalogHistory, key = { it }) { location ->
                            val current = location == state.catalogLocation.trim()
                            TextButton(
                                onClick = {
                                    onDismiss()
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
                OutlinedTextField(
                    value = newLocation,
                    onValueChange = { newLocation = it },
                    label = { Text("添加新目录") },
                    placeholder = { Text("https://example.com/index.json") },
                    singleLine = true,
                    enabled = state.catalogStatus != CatalogStatus.Loading,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = newLocation.isNotBlank() && state.catalogStatus != CatalogStatus.Loading,
                onClick = {
                    val location = newLocation.trim()
                    onAction(SourcesAction.CatalogLocationChanged(location))
                    onAction(SourcesAction.RefreshCatalog)
                    onDismiss()
                },
            ) { Text("添加并使用") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun CenteredCatalogNotice(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) { content() }
    }
}

private enum class DiscoveryFilter(val label: String) {
    All("全部"),
    Installable("可安装"),
    Updatable("可更新"),
    Installed("已安装"),
}

private fun SourceCatalogEntry.matchesFilter(state: SourcesUiState, filter: DiscoveryFilter): Boolean {
    val installed = state.installedSourceFor(this)
    return when (filter) {
        DiscoveryFilter.All -> true
        DiscoveryFilter.Installable -> installed == null
        DiscoveryFilter.Updatable -> installed != null &&
            installed.catalogLocation == catalogLocation &&
            version != null && version != installed.version
        DiscoveryFilter.Installed -> installed != null
    }
}

private fun discoveryFilterTag(filter: DiscoveryFilter): String =
    "source-discovery-filter-${filter.name.lowercase()}"

private fun catalogDisplayName(location: String): String {
    val trimmed = location.trim()
    val host = trimmed.substringAfter("://", trimmed).substringBefore('/').substringBefore('?')
    return host.ifBlank { trimmed }.ifBlank { "未选择目录" }
}

private fun catalogFailureMessage(failure: SourceCatalogFailure?): String = when (failure) {
    SourceCatalogFailure.InvalidLocation -> "目录地址无效，请检查是否为 https 地址。"
    SourceCatalogFailure.Network -> "无法连接来源目录，请检查网络后重试。"
    SourceCatalogFailure.InvalidCatalog -> "此地址返回的内容不是有效的来源目录。"
    null -> "无法加载来源目录，请重试。"
}

internal const val CATALOG_LOADING_TAG = "source-catalog-loading"
internal const val CATALOG_INSTALL_TAG = "source-catalog-install"
internal const val CATALOG_ERROR_TAG = "source-catalog-error"
internal const val CATALOG_CONFIRM_TAG = "source-catalog-confirm"
internal const val DISCOVERY_CATALOG_ACTION_TAG = "source-discovery-catalog"
internal const val DISCOVERY_SEARCH_TAG = "source-discovery-search"

@Preview(showBackground = true)
@Composable
private fun SourceDiscoveryScreenPreview() {
    VeneraNativeTheme {
        SourceDiscoveryScreen(
            state = SourcesUiState(
                status = SourcesStatus.Ready,
                catalogStatus = CatalogStatus.Ready,
                catalogEntries = listOf(
                    SourceCatalogEntry("MangaDex", "manga_dex", "1.2.0", "Public source", "https://example.com/a.js"),
                    SourceCatalogEntry("拷贝漫画", "copy_manga", "2.0.0", "中文来源", "https://example.com/b.js"),
                ),
            ),
            onAction = {},
            onBack = {},
        )
    }
}
