package com.latiao.reader.ui.discover
import com.latiao.reader.ui.theme.PressIconButton
import com.latiao.reader.ui.theme.PressButton
import com.latiao.reader.ui.theme.PressTextButton
import com.latiao.reader.ui.theme.PressOutlinedButton
import com.latiao.reader.ui.theme.PressFilterChip

import android.Manifest
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import com.latiao.reader.data.opds.DownloadStatus
import com.latiao.reader.data.opds.DownloadTask
import com.latiao.reader.data.opds.OpdsClient
import com.latiao.reader.data.opds.OpdsEntry
import com.latiao.reader.data.opds.OpdsSource
import com.latiao.reader.ui.theme.MetroPageHeader
import com.latiao.reader.ui.theme.MetroSquareButton
import com.latiao.reader.util.NotificationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverScreen(
    vm: DiscoverViewModel,
    downloads: Map<String, DownloadTask>,
    onBack: () -> Unit,
    onOpenBook: (Long) -> Unit
) {
    val state by vm.state.collectAsState()
    val sources by vm.sources.collectAsState()
    val current by vm.currentSource.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    // 下载进度需要通知栏权限（Android 13+）；首次下载前询问一次，拒绝也能正常下载
    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 无论结果如何都继续下载 */ }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !NotificationHelper.enabled(context)
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(state.error) {
        state.error?.let { snackbarHostState.showSnackbar(it) }
    }

    val finished = downloads.values.firstOrNull {
        it.status == DownloadStatus.DONE && it.bookId != null
    }
    LaunchedEffect(finished?.key) {
        finished?.bookId?.let {
            snackbarHostState.showSnackbar("已加入书架")
            vm.clearDownloads()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            MetroPageHeader(
                title = "书库",
                trailing = {
                    MetroSquareButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回书架",
                        onClick = onBack
                    )
                    Spacer(Modifier.width(2.dp))
                    MetroSquareButton(
                        icon = Icons.Default.LibraryBooks,
                        contentDescription = "管理书库",
                        onClick = vm::openSourceManager
                    )
                }
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // 书源切换
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                sources.forEach { s ->
                    PressFilterChip(
                        selected = s.id == current?.id,
                        onClick = { if (s.id != current?.id) vm.selectSource(s) },
                        label = { Text(s.name) }
                    )
                }
                PressFilterChip(
                    selected = false,
                    onClick = vm::openSourceManager,
                    label = { Text("＋ 书库") },
                    leadingIcon = {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                )
            }

            // 搜索框
            OutlinedTextField(
                value = state.query,
                onValueChange = vm::onQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                placeholder = { Text("书名 / 作者，例如 Dickens、論語") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                    onSearch = { vm.search() }
                ),
                trailingIcon = {
                    PressIconButton(onClick = { vm.search() }) {
                        Icon(Icons.Default.Search, contentDescription = "搜索")
                    }
                }
            )

            if (state.loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            val entries = state.feed?.entries ?: emptyList()
            if (!state.loading && entries.isEmpty() && state.error == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "输入关键词开始找书",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                return@Column
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(entries, key = { it.id.ifBlank { it.title } }) { entry ->
                    val task = downloads.values.lastOrNull { it.title == entry.title }
                    ResultRow(
                        entry = entry,
                        task = task,
                        onOpen = { vm.openDetail(entry) },
                        onDownload = { vm.download(entry) },
                        onOpenBook = onOpenBook
                    )
                }
                if (state.nextUrl != null) {
                    item {
                        PressOutlinedButton(
                            onClick = vm::loadMore,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (state.appending) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text("加载更多")
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }

    // 详情
    val detail = state.detail
    if (detail != null) {
        ModalBottomSheet(onDismissRequest = vm::closeDetail) {
            DetailSheet(
                entry = detail,
                loading = state.detailLoading,
                onDownload = { href -> vm.download(detail, href) },
                onBrowse = { vm.browseInto(detail) },
                onDismiss = vm::closeDetail
            )
        }
    }

    // 书源管理
    if (vm.showSourceManager) {
        ModalBottomSheet(onDismissRequest = vm::closeSourceManager) {
            SourceManager(
                sources = sources,
                onDelete = vm::deleteSource,
                onAdd = { name, url, user, pass, cb -> vm.addSource(name, url, user, pass, cb) }
            )
        }
    }
}

@Composable
private fun ResultRow(
    entry: OpdsEntry,
    task: DownloadTask?,
    onOpen: () -> Unit,
    onDownload: () -> Unit,
    onOpenBook: (Long) -> Unit
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverThumb(entry = entry, modifier = Modifier.size(width = 48.dp, height = 70.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                entry.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (entry.author.isNotBlank()) {
                Text(
                    entry.author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            when {
                task?.status == DownloadStatus.DOWNLOADING -> {
                    Spacer(Modifier.height(6.dp))
                    if (task.progress >= 0f) {
                        LinearProgressIndicator(
                            progress = { task.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        if (task.progress > 0f) "下载中 ${(task.progress * 100).toInt()}%" else "下载中",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                task?.status == DownloadStatus.IMPORTING -> {
                    Text("正在入库…", style = MaterialTheme.typography.labelSmall)
                }
                task?.status == DownloadStatus.FAILED -> {
                    Text(
                        task.message ?: "下载失败",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        when {
            task?.status == DownloadStatus.DONE && task.bookId != null -> {
                PressButton(onClick = { onOpenBook(task.bookId!!) }) { Text("打开") }
            }
            task?.status == DownloadStatus.DOWNLOADING ||
                task?.status == DownloadStatus.QUEUED ||
                task?.status == DownloadStatus.IMPORTING -> {
                Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
            else -> {
                PressIconButton(onClick = onDownload) {
                    Icon(Icons.Default.Download, contentDescription = "下载")
                }
            }
        }
        PressIconButton(onClick = onOpen) {
            Icon(Icons.Default.Search, contentDescription = "详情")
        }
    }
}

@Composable
private fun DetailSheet(
    entry: OpdsEntry,
    loading: Boolean,
    onDownload: (String) -> Unit,
    onBrowse: () -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp)
    ) {
        Row {
            CoverThumb(entry = entry, modifier = Modifier.size(width = 76.dp, height = 110.dp))
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(entry.title, style = MaterialTheme.typography.titleMedium)
                if (entry.author.isNotBlank()) {
                    Text(
                        entry.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        if (entry.summary.isNotBlank()) {
            Column(
                modifier = Modifier
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    entry.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("正在读取可下载的格式…", style = MaterialTheme.typography.bodySmall)
            }
        } else if (entry.downloads.isEmpty()) {
            Text(
                "这里没有可下载的文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (entry.detailUrl != null) {
                Spacer(Modifier.height(8.dp))
                PressButton(onClick = onBrowse, modifier = Modifier.fillMaxWidth()) { Text("打开这个分类") }
            }
        } else {
            Text("选择格式下载", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            entry.downloads.forEach { link ->
                val type = link.bookType
                PressOutlinedButton(
                    onClick = { onDownload(link.href) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(type?.name ?: "文件")
                    Spacer(Modifier.weight(1f))
                    Text(
                        link.title ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        PressTextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("关闭") }
    }
}

@Composable
private fun SourceManager(
    sources: List<OpdsSource>,
    onDelete: (String) -> Unit,
    onAdd: (String, String, String, String, (Boolean, String) -> Unit) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var tip by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text("已添加的书库", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        sources.forEach { s ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(s.name, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        s.baseUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!s.builtIn) {
                    PressIconButton(onClick = { onDelete(s.id) }) {
                        Icon(Icons.Default.Delete, contentDescription = "删除")
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("添加书库（OPDS）", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "任何支持 OPDS 的书库都能加，例如电脑上的 Calibre 书库：" +
                "Calibre → 连接/分享 → 启动内容服务器，填 http://电脑IP:8080/opds",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = name, onValueChange = { name = it },
            label = { Text("名称（可选）") }, singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = url, onValueChange = { url = it },
            label = { Text("书库地址") }, singleLine = true,
            placeholder = { Text("https://… 或 http://192.168.1.5:8080/opds") },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        Row {
            OutlinedTextField(
                value = user, onValueChange = { user = it },
                label = { Text("用户名") }, singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = pass, onValueChange = { pass = it },
                label = { Text("密码") }, singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(10.dp))
        PressButton(
            onClick = {
                onAdd(name, url, user, pass) { ok, msg ->
                    tip = msg
                    if (ok) { name = ""; url = ""; user = ""; pass = "" }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("添加") }

        tip?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** 网络封面；没有可用图源时显示书名首字占位块 */
@Composable
private fun CoverThumb(entry: OpdsEntry, modifier: Modifier = Modifier) {
    val client = remember { OpdsClient() }
    val raw = entry.coverUrl
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, raw) {
        value = withContext(Dispatchers.IO) {
            val src = raw?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: return@withContext null
            val bytes = client.getBytes(src) ?: return@withContext null
            runCatching {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    val shape = RoundedCornerShape(6.dp)
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(shape)
        )
    } else {
        Box(
            modifier = modifier
                .clip(shape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Text(
                entry.title.firstOrNull()?.toString() ?: "书",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}
