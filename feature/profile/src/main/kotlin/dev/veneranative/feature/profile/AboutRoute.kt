package dev.veneranative.feature.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.veneranative.data.update.SelfUpdateGateway

data class InstalledAppInfo(val versionName: String, val versionCode: Long)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutRoute(info: InstalledAppInfo, gateway: SelfUpdateGateway, onBack: () -> Unit) {
    val model: AboutViewModel = viewModel { AboutViewModel(gateway, info.versionCode) }
    val state by model.state.collectAsStateWithLifecycle()
    AboutScreen(info, state, model::onAction, onBack)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AboutScreen(
    info: InstalledAppInfo,
    state: AboutUiState,
    onAction: (AboutAction) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("关于") }, navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回我的") }
            })
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(88.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text("V", style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Text("Venera Native", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("Android 原生漫画阅读器", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                ListItem(headlineContent = { Text("版本") }, trailingContent = { Text(info.versionName) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                ListItem(headlineContent = { Text("构建版本") }, trailingContent = { Text(info.versionCode.toString()) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
            }
            UpdateCard(state, onAction)
            if (state.forceDownloadAvailable) {
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    ListItem(
                        headlineContent = { Text("强制重新下载") },
                        supportingContent = { Text("无视版本号，重新下载最新 Release 的 APK（测试用）") },
                        leadingContent = { Icon(Icons.Default.Refresh, null, tint = MaterialTheme.colorScheme.tertiary) },
                        modifier = Modifier.fillMaxWidth().testTag("about_force_download").clickable(
                            enabled = state.phase == AboutUpdatePhase.IDLE,
                            onClick = { onAction(AboutAction.StartDownload) },
                        ),
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    )
                }
            }
            Text("受 Venera 启发的非官方原生实现", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * One card owns the whole update flow: check button, checking spinner, download progress and the
 * install button are states of the same container. No dialogs, so nothing stacks over the page.
 */
@Composable
private fun UpdateCard(state: AboutUiState, onAction: (AboutAction) -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.Refresh, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("应用更新", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        updateSupportingText(state),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.problem != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            when (state.phase) {
                AboutUpdatePhase.IDLE -> when {
                    state.problem == AboutUpdateProblem.DOWNLOAD && state.apk != null ->
                        Button(onClick = { onAction(AboutAction.StartDownload) }, modifier = Modifier.fillMaxWidth()) {
                            Text("重试下载")
                        }
                    else -> Button(
                        onClick = { onAction(AboutAction.CheckForUpdate) },
                        modifier = Modifier.fillMaxWidth().testTag("about_check_update"),
                    ) { Text("检测更新") }
                }
                AboutUpdatePhase.CHECKING -> LinearProgressIndicator(Modifier.fillMaxWidth())
                AboutUpdatePhase.DOWNLOADING -> {
                    val fraction = state.downloadProgress
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    ReleaseNotes(state)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { onAction(AboutAction.CancelUpdate) }) { Text("取消") }
                    }
                }
                AboutUpdatePhase.READY -> {
                    ReleaseNotes(state)
                    Button(onClick = { onAction(AboutAction.InstallUpdate) }, modifier = Modifier.fillMaxWidth()) {
                        Text("安装")
                    }
                }
                AboutUpdatePhase.INSTALLING -> LinearProgressIndicator(Modifier.fillMaxWidth())
                AboutUpdatePhase.INSTALLED -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onAction(AboutAction.InstallUpdate) }) { Text("重新安装") }
                }
            }
        }
    }
}

@Composable
private fun ReleaseNotes(state: AboutUiState) {
    val notes = state.release?.notes?.trim().orEmpty()
    if (notes.isNotEmpty()) {
        Text(
            notes,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun updateSupportingText(state: AboutUiState): String = when (state.phase) {
    AboutUpdatePhase.CHECKING -> "正在检查更新…"
    AboutUpdatePhase.DOWNLOADING -> {
        val version = state.newVersionName?.let { " v$it" } ?: ""
        val percent = state.downloadProgress?.let { " · ${(it.coerceIn(0f, 1f) * 100).toInt()}%" } ?: ""
        "正在下载$version$percent"
    }
    AboutUpdatePhase.READY -> when {
        state.problem == AboutUpdateProblem.INSTALL -> "安装未完成，请重试"
        state.upToDate -> "APK 已下载，可以安装"
        state.newVersionName != null -> "新版本 v${state.newVersionName} 已下载，可以安装"
        else -> "APK 已下载，可以安装"
    }
    AboutUpdatePhase.INSTALLING -> "正在打开系统安装页面…"
    AboutUpdatePhase.INSTALLED -> "已打开系统安装页面，安装完成后应用会自动重启"
    AboutUpdatePhase.IDLE -> when {
        state.problem != null -> problemText(state.problem)
        state.upToDate -> "已是最新版本"
        else -> "从 GitHub 检查并自动下载更新"
    }
}

private fun problemText(problem: AboutUpdateProblem): String = when (problem) {
    AboutUpdateProblem.NETWORK -> "暂时无法连接 GitHub，请稍后重试"
    AboutUpdateProblem.NO_RELEASE -> "还没有发布任何版本"
    AboutUpdateProblem.NO_INSTALLABLE_APK -> "新版本未提供可自动安装的 APK"
    AboutUpdateProblem.DOWNLOAD -> "安装包下载失败，请重试"
    AboutUpdateProblem.INSTALL -> "安装未完成，请重试"
}
