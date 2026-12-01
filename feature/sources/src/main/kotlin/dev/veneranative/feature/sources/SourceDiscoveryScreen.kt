package dev.veneranative.feature.sources

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import dev.veneranative.data.source.SourceCatalogEntry
import dev.veneranative.data.source.SourceCatalogFailure
import dev.veneranative.data.source.defaultVeneraSourceCatalogUrl

/**
 * Browsing added source catalogs.
 *
 * All added catalogs load at once and are shown together: the same comic source in two catalogs is
 * one row with one action per catalog, so choosing a catalog is an explicit switch instead of a
 * global "current catalog" that also silently decides where updates come from. Installed sources
 * are never touched here; adding or removing a catalog only changes which directories are read.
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
    var activeCatalog by rememberSaveable { mutableStateOf<String?>(null) }
    var showManager by rememberSaveable { mutableStateOf(false) }
    var pendingInstall by remember { mutableStateOf<SourceCatalogEntry?>(null) }
    var pendingRemoval by remember { mutableStateOf<String?>(null) }

    // A catalog removed in the manager must not keep filtering the page.
    val catalogFilter = activeCatalog?.takeIf { location ->
        state.catalogs.any { it.location == location }
    }
    val groups = state.catalogSourceGroups(catalogFilter)
        .filter { it.matchesFilter(state, filter) }
        .filter { it.matchesQuery(query) }

    fun requestInstall(entry: SourceCatalogEntry) {
        when (state.catalogEntryAvailability(entry)) {
            CatalogEntryAvailability.UpdateAvailable ->
                onAction(SourcesAction.InstallCatalogEntry(entry))
            CatalogEntryAvailability.NotInstalled, CatalogEntryAvailability.OtherCatalog ->
                pendingInstall = entry
            CatalogEntryAvailability.Installed -> Unit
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
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { contentPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(contentPadding)) {
            state.message?.let { message ->
                MessageBanner(message = message, onDismiss = { onAction(SourcesAction.DismissMessage) })
            }
            CatalogOverview(
                state = state,
                onRefreshAll = { onAction(SourcesAction.RefreshCatalog) },
                onManage = { showManager = true },
            )
            when {
                !state.catalogListLoaded -> CenteredCatalogNotice(Modifier.weight(1f)) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp).testTag(CATALOG_LOADING_TAG))
                    Text("正在读取来源目录…", style = MaterialTheme.typography.bodyMedium)
                }

                state.catalogs.isEmpty() -> CenteredCatalogNotice(Modifier.weight(1f)) {
                    Text("还没有添加来源目录", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "添加一个目录即可浏览和安装漫画源。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Button(onClick = { showManager = true }) { Text("添加来源目录") }
                }

                else -> CatalogBrowser(
                    modifier = Modifier.weight(1f),
                    state = state,
                    groups = groups,
                    catalogFilter = catalogFilter,
                    query = query,
                    filter = filter,
                    onCatalogFilterChange = { activeCatalog = it },
                    onQueryChange = { query = it },
                    onFilterChange = { filter = it },
                    onAction = onAction,
                    onRequestInstall = ::requestInstall,
                )
            }
        }
    }

    if (showManager) {
        CatalogManagerSheet(
            state = state,
            onDismiss = { showManager = false },
            onAction = onAction,
            onRequestRemove = { pendingRemoval = it.location },
        )
    }

    pendingRemoval?.let { location ->
        RemoveCatalogDialog(
            displayName = catalogDisplayName(location),
            onDismiss = { pendingRemoval = null },
            onConfirm = {
                pendingRemoval = null
                onAction(SourcesAction.RemoveCatalog(location))
            },
        )
    }

    pendingInstall?.let { entry ->
        InstallCatalogDialog(
            entry = entry,
            state = state,
            onDismiss = { pendingInstall = null },
            onConfirm = {
                pendingInstall = null
                onAction(SourcesAction.InstallCatalogEntry(entry))
            },
        )
    }
}

/**
 * Catalog totals, a refresh for every catalog and the entry to catalog management.
 *
 * It stays one compact surface so the sources below keep the page's attention.
 */
@Composable
private fun CatalogOverview(
    state: SourcesUiState,
    onRefreshAll: () -> Unit,
    onManage: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "来源目录",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val summary = when {
                    !state.catalogListLoaded -> "正在读取…"
                    state.catalogs.isEmpty() -> "尚未添加目录"
                    else -> buildString {
                        append("${state.catalogs.size} 个目录 · ${state.catalogEntryCount} 个来源")
                        if (state.loadingCatalogCount > 0) append(" · 读取中")
                        if (state.failedCatalogCount > 0) append(" · ${state.failedCatalogCount} 个失败")
                    }
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onRefreshAll,
                enabled = state.catalogs.isNotEmpty() &&
                    state.loadingCatalogCount < state.catalogs.size,
            ) { Text("刷新") }
            TextButton(
                onClick = onManage,
                modifier = Modifier.testTag(DISCOVERY_CATALOG_ACTION_TAG),
            ) { Text("管理") }
        }
    }
}

@Composable
private fun CatalogBrowser(
    modifier: Modifier,
    state: SourcesUiState,
    groups: List<CatalogSourceGroup>,
    catalogFilter: String?,
    query: String,
    filter: DiscoveryFilter,
    onCatalogFilterChange: (String?) -> Unit,
    onQueryChange: (String) -> Unit,
    onFilterChange: (DiscoveryFilter) -> Unit,
    onAction: (SourcesAction) -> Unit,
    onRequestInstall: (SourceCatalogEntry) -> Unit,
) {
    Column(modifier.fillMaxSize()) {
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
            FilterChip(
                selected = catalogFilter == null,
                onClick = { onCatalogFilterChange(null) },
                label = { Text("全部 ${state.catalogEntryCount}") },
                modifier = Modifier.testTag(DISCOVERY_CATALOG_CHIP_TAG),
            )
            state.catalogs.forEach { catalog ->
                FilterChip(
                    selected = catalogFilter == catalog.location,
                    onClick = { onCatalogFilterChange(catalog.location) },
                    label = {
                        Text(
                            text = catalogChipLabel(catalog),
                            color = if (catalog.status == CatalogStatus.Failed) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    },
                    modifier = Modifier.testTag(DISCOVERY_CATALOG_CHIP_TAG),
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val countBase = state.catalogSourceGroups(catalogFilter)
            DiscoveryFilter.entries.forEach { option ->
                val count = countBase.count { it.matchesFilter(state, option) }
                FilterChip(
                    selected = filter == option,
                    onClick = { onFilterChange(option) },
                    label = { Text("${option.label} $count") },
                    modifier = Modifier.testTag(discoveryFilterTag(option)),
                )
            }
        }
        state.catalogs
            .filter { it.status == CatalogStatus.Failed }
            .forEach { catalog ->
                CatalogFailureRow(
                    catalog = catalog,
                    onRetry = { onAction(SourcesAction.RefreshCatalogLocation(catalog.location)) },
                )
            }
        val loading = state.catalogs.any {
            it.status == CatalogStatus.Loading || it.status == CatalogStatus.Idle
        }
        when {
            state.catalogEntryCount == 0 && loading -> CenteredCatalogNotice(Modifier.weight(1f)) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp).testTag(CATALOG_LOADING_TAG))
                Text("正在读取来源目录…", style = MaterialTheme.typography.bodyMedium)
            }

            state.catalogEntryCount == 0 && state.failedCatalogCount > 0 ->
                CenteredCatalogNotice(Modifier.weight(1f)) {
                    Text("来源目录暂时无法读取。", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { onAction(SourcesAction.RefreshCatalog) }) { Text("重试") }
                }

            state.catalogEntryCount == 0 -> CenteredCatalogNotice(Modifier.weight(1f)) {
                Text("已添加的目录中没有可用的漫画源。", style = MaterialTheme.typography.bodyMedium)
            }

            groups.isEmpty() -> CenteredCatalogNotice(Modifier.weight(1f)) {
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

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(groups, key = { it.identity }) { group ->
                    CatalogSourceGroupCard(
                        group = group,
                        state = state,
                        onRequestInstall = onRequestInstall,
                        onAction = onAction,
                    )
                }
            }
        }
    }
}

private fun catalogChipLabel(catalog: SourceCatalogUiState): String = when (catalog.status) {
    CatalogStatus.Loading -> "${catalog.displayName} …"
    CatalogStatus.Failed -> "${catalog.displayName} 失败"
    else -> "${catalog.displayName} ${catalog.entries.size}"
}

@Composable
private fun CatalogFailureRow(catalog: SourceCatalogUiState, onRetry: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 6.dp)
            .testTag(CATALOG_FAILURE_TAG),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${catalog.displayName}：" + catalogFailureMessage(catalog.failure) +
                if (catalog.entries.isNotEmpty()) " 仍显示上次结果。" else "",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(onClick = onRetry) { Text("重试") }
    }
}

/**
 * One source, one card, one action per catalog that offers it.
 *
 * The same source can be described by several catalogs; each catalog gets its own version and
 * action so "install", "update" and "use this catalog's copy" never depend on a page-wide state.
 */
@Composable
private fun CatalogSourceGroupCard(
    group: CatalogSourceGroup,
    state: SourcesUiState,
    onRequestInstall: (SourceCatalogEntry) -> Unit,
    onAction: (SourcesAction) -> Unit,
) {
    val installed = group.entries.firstNotNullOfOrNull { state.installedSourceFor(it) }
    val hasUpdate = group.hasUpdate(state)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SourceAvatar(name = group.name, sourceId = group.identity, size = 36.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        group.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = buildList {
                        installed?.let { add("已安装 v${it.version}") }
                        if (group.entries.size > 1) add("${group.entries.size} 个目录")
                        group.description?.takeIf(String::isNotBlank)?.let(::add)
                    }.joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Text(
                            meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hasUpdate) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            group.entries.forEach { entry ->
                if (group.entries.size > 1) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                }
                CatalogEntryRow(
                    entry = entry,
                    state = state,
                    showCatalogName = group.entries.size > 1,
                    onRequestInstall = onRequestInstall,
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

@Composable
private fun CatalogEntryRow(
    entry: SourceCatalogEntry,
    state: SourcesUiState,
    showCatalogName: Boolean,
    onRequestInstall: (SourceCatalogEntry) -> Unit,
) {
    val availability = state.catalogEntryAvailability(entry)
    val installing = entry.scriptUrl in state.installingCatalogUrls
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            if (showCatalogName) {
                Text(
                    entry.catalogLocation?.let(::catalogDisplayName) ?: "未知目录",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = entry.version?.let { "v$it" } ?: "未声明版本",
                style = MaterialTheme.typography.bodySmall,
                color = if (availability == CatalogEntryAvailability.UpdateAvailable) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        Spacer(Modifier.width(8.dp))
        when {
            installing -> Text(
                "处理中…",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            availability == CatalogEntryAvailability.NotInstalled -> Button(
                onClick = { onRequestInstall(entry) },
                modifier = Modifier.testTag(CATALOG_INSTALL_TAG),
            ) { Text("安装") }

            availability == CatalogEntryAvailability.UpdateAvailable -> FilledTonalButton(
                onClick = { onRequestInstall(entry) },
                modifier = Modifier.testTag(CATALOG_INSTALL_TAG),
            ) { Text("更新") }

            availability == CatalogEntryAvailability.OtherCatalog -> FilledTonalButton(
                onClick = { onRequestInstall(entry) },
                modifier = Modifier.testTag(CATALOG_INSTALL_TAG),
            ) { Text("改用此目录") }

            else -> Text(
                "已安装",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CatalogManagerSheet(
    state: SourcesUiState,
    onDismiss: () -> Unit,
    onAction: (SourcesAction) -> Unit,
    onRequestRemove: (SourceCatalogUiState) -> Unit,
) {
    var newLocation by rememberSaveable { mutableStateOf("") }
    val trimmed = newLocation.trim()
    val duplicate = state.catalogs.any { it.location == trimmed }
    val valid = isHttpsCatalogLocation(trimmed)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("来源目录", style = MaterialTheme.typography.titleLarge)
            Text(
                "可同时添加多个目录。同一漫画源会合并为一行，可选择使用哪个目录的版本；" +
                    "移除目录不会卸载已安装的漫画源，但不会再从该目录检查更新。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.catalogs.isEmpty()) {
                Text(
                    "还没有添加来源目录。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                state.catalogs.forEach { catalog ->
                    CatalogManagerRow(
                        catalog = catalog,
                        onRefresh = { onAction(SourcesAction.RefreshCatalogLocation(catalog.location)) },
                        onRemove = { onRequestRemove(catalog) },
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            }
            OutlinedTextField(
                value = newLocation,
                onValueChange = { newLocation = it },
                modifier = Modifier.fillMaxWidth().testTag(DISCOVERY_ADD_CATALOG_FIELD_TAG),
                label = { Text("添加目录地址") },
                placeholder = { Text("https://example.com/index.json") },
                supportingText = if (trimmed.isNotEmpty() && !valid) {
                    { Text("需要以 https:// 开头的有效地址") }
                } else {
                    null
                },
                isError = trimmed.isNotEmpty() && !valid,
                singleLine = true,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { onAction(SourcesAction.AddCatalog(trimmed)) },
                    enabled = trimmed.isNotEmpty() && !duplicate && valid,
                    modifier = Modifier.weight(1f).testTag(DISCOVERY_ADD_CATALOG_TAG),
                ) { Text(if (duplicate) "已在列表中" else "添加目录") }
                TextButton(
                    onClick = { onAction(SourcesAction.RefreshCatalog) },
                    enabled = state.catalogs.isNotEmpty(),
                ) { Text("全部刷新") }
            }
        }
    }
}

@Composable
private fun CatalogManagerRow(
    catalog: SourceCatalogUiState,
    onRefresh: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                catalog.displayName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                catalog.location,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when (catalog.status) {
                    CatalogStatus.Idle -> "尚未加载"
                    CatalogStatus.Loading -> "正在读取…"
                    CatalogStatus.Ready -> "${catalog.entries.size} 个来源"
                    CatalogStatus.Failed -> catalogFailureMessage(catalog.failure)
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (catalog.status == CatalogStatus.Failed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
            )
        }
        TextButton(onClick = onRefresh, enabled = catalog.status != CatalogStatus.Loading) {
            Text("刷新")
        }
        TextButton(
            onClick = onRemove,
            modifier = Modifier.testTag(DISCOVERY_REMOVE_CATALOG_TAG),
        ) { Text("移除") }
    }
}

@Composable
private fun RemoveCatalogDialog(
    displayName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("移除来源目录？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("「$displayName」将从目录列表移除。")
                Text(
                    "已安装的漫画源不会卸载，但不会再从这个目录检查更新。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(DISCOVERY_REMOVE_CONFIRM_TAG),
            ) { Text("移除") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun InstallCatalogDialog(
    entry: SourceCatalogEntry,
    state: SourcesUiState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val switching = state.catalogEntryAvailability(entry) == CatalogEntryAvailability.OtherCatalog
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (switching) "改用此目录" else "安装漫画源") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${entry.name}${entry.version?.let { " · v$it" } ?: ""}")
                entry.catalogLocation?.let { catalog ->
                    Text(
                        "来源目录：${catalogDisplayName(catalog)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    entry.scriptUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (switching) {
                    Text(
                        "会替换当前已安装的同一来源脚本；原目录的更新将不再适用。",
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
                onClick = onConfirm,
                modifier = Modifier.testTag(CATALOG_CONFIRM_TAG),
            ) { Text(if (switching) "改用" else "安装") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun CenteredCatalogNotice(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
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

private fun CatalogSourceGroup.matchesFilter(
    state: SourcesUiState,
    filter: DiscoveryFilter,
): Boolean = when (filter) {
    DiscoveryFilter.All -> true
    DiscoveryFilter.Installable -> entries.any {
        state.catalogEntryAvailability(it) == CatalogEntryAvailability.NotInstalled
    }
    DiscoveryFilter.Updatable -> hasUpdate(state)
    DiscoveryFilter.Installed -> isInstalled(state)
}

private fun CatalogSourceGroup.matchesQuery(query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return name.contains(needle, ignoreCase = true) ||
        description?.contains(needle, ignoreCase = true) == true ||
        entries.any { entry ->
            entry.name.contains(needle, ignoreCase = true) ||
                entry.key?.contains(needle, ignoreCase = true) == true ||
                entry.description?.contains(needle, ignoreCase = true) == true
        }
}

private fun discoveryFilterTag(filter: DiscoveryFilter): String =
    "source-discovery-filter-${filter.name.lowercase()}"

private fun catalogFailureMessage(failure: SourceCatalogFailure?): String = when (failure) {
    SourceCatalogFailure.InvalidLocation -> "目录地址无效，请检查是否为 https 地址。"
    SourceCatalogFailure.Network -> "无法连接来源目录，请检查网络后重试。"
    SourceCatalogFailure.InvalidCatalog -> "此地址返回的内容不是有效的来源目录。"
    null -> "无法加载来源目录，请重试。"
}

internal const val CATALOG_LOADING_TAG = "source-catalog-loading"
internal const val CATALOG_INSTALL_TAG = "source-catalog-install"
internal const val CATALOG_ERROR_TAG = "source-catalog-error"
internal const val CATALOG_FAILURE_TAG = "source-catalog-failure"
internal const val CATALOG_CONFIRM_TAG = "source-catalog-confirm"
internal const val DISCOVERY_CATALOG_ACTION_TAG = "source-discovery-catalog"
internal const val DISCOVERY_CATALOG_CHIP_TAG = "source-discovery-catalog-chip"
internal const val DISCOVERY_SEARCH_TAG = "source-discovery-search"
internal const val DISCOVERY_ADD_CATALOG_FIELD_TAG = "source-discovery-add-catalog-field"
internal const val DISCOVERY_ADD_CATALOG_TAG = "source-discovery-add-catalog"
internal const val DISCOVERY_REMOVE_CATALOG_TAG = "source-discovery-remove-catalog"
internal const val DISCOVERY_REMOVE_CONFIRM_TAG = "source-discovery-remove-confirm"

@Preview(showBackground = true)
@Composable
private fun SourceDiscoveryScreenPreview() {
    val primary = defaultVeneraSourceCatalogUrl()
    val secondary = "https://example.com/other/index.json"
    VeneraNativeTheme {
        SourceDiscoveryScreen(
            state = SourcesUiState(
                status = SourcesStatus.Ready,
                catalogListLoaded = true,
                catalogs = listOf(
                    SourceCatalogUiState(
                        location = primary,
                        status = CatalogStatus.Ready,
                        entries = listOf(
                            SourceCatalogEntry("MangaDex", "manga_dex", "1.2.0", "Public source", "https://example.com/a.js", primary),
                            SourceCatalogEntry("拷贝漫画", "copy_manga", "2.0.0", "中文来源", "https://example.com/b.js", primary),
                        ),
                    ),
                    SourceCatalogUiState(
                        location = secondary,
                        status = CatalogStatus.Ready,
                        entries = listOf(
                            SourceCatalogEntry("MangaDex", "manga_dex", "1.3.0", "镜像目录", "https://mirror.example/a.js", secondary),
                        ),
                    ),
                ),
            ),
            onAction = {},
            onBack = {},
        )
    }
}
