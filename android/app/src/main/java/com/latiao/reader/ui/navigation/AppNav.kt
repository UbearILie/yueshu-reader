package com.latiao.reader.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.latiao.reader.ReaderApplication
import com.latiao.reader.ui.badges.BadgeScreen
import com.latiao.reader.ui.bookmark.BookmarkScreen
import com.latiao.reader.ui.note.NoteScreen
import com.latiao.reader.ui.rss.RssArticleScreen
import com.latiao.reader.ui.rss.RssArticleViewModelFactory
import com.latiao.reader.ui.rss.RssListScreen
import com.latiao.reader.ui.rss.RssViewModel
import com.latiao.reader.ui.reader.ReaderScreen
import com.latiao.reader.ui.reader.ReaderViewModel
import com.latiao.reader.ui.reader.readerViewModel
import com.latiao.reader.ui.settings.SettingsSheet
import com.latiao.reader.ui.shelf.ShelfScreen
import com.latiao.reader.ui.shelf.ShelfViewModel
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroBottomBar
import com.latiao.reader.ui.theme.MetroTab
import com.latiao.reader.util.MotivationManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 导航骨架（v1.8.0 Metro 单手操作改版）：
 * - 书架 / 书城 / RSS / 设置四个主入口**全部下移到底栏**，拇指可达；
 * - 底栏只在三个主页面出现，阅读页 / 文章页 / 书签 / 笔记保持沉浸式全屏；
 * - startDestination 固定为书架，「自动打开上次阅读」改成启动后的一次性跳转，
 *   这样底栏的根始终是书架，切页与返回键行为都稳定。
 */
@Composable
fun AppNav() {
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApplication
    val navController = rememberNavController()
    val metro = LocalMetroColors.current

    val backEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backEntry?.destination?.route
    // v3.0.0：书库收进书架，作为书架的次级页面；底栏只保留 书架 / RSS / 设置 三个主入口
    val mainRoutes = setOf(Route.SHELF, Route.RSS)
    val showBottomBar = currentRoute in mainRoutes

    /** 设置是底栏第 3 项，但它是动作（弹面板）不是页面 */
    var showSettings by remember { mutableStateOf(false) }

    val tabs = remember {
        listOf(
            MetroTab(Route.SHELF, "书架", Icons.AutoMirrored.Filled.MenuBook),
            MetroTab(Route.RSS, "RSS", Icons.Default.RssFeed),
            MetroTab("settings", "设置", Icons.Default.Settings)
        )
    }

    fun selectTab(key: String) {
        if (key == "settings") {
            showSettings = true
            return
        }
        if (key == currentRoute) return
        navController.navigate(key) {
            popUpTo(Route.SHELF) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    // 启动项的判定放在首帧之后，NavHost 先以书架出图，避免白屏等数据
    LaunchedEffect(Unit) {
        val prefs = app.settings.prefs.first()
        val fromNotif = app.openRequests.value.takeIf { it > 0 }
        app.consumeOpenRequest()
        val last = app.repository.lastReadBook()
        when {
            fromNotif != null -> navController.navigate(Route.reader(fromNotif))
            prefs.autoOpenLast && last != null -> navController.navigate(Route.reader(last.id))
            else -> Unit // 停在书架
        }
    }

    // Activity 已在前台时（onNewIntent）从通知点进来的情况
    LaunchedEffect(Unit) {
        app.openRequests.collect { id ->
            if (id > 0) {
                app.consumeOpenRequest()
                navController.navigate(Route.reader(id))
            }
        }
    }

    // 勋章通知点进来 → 打开勋章页
    LaunchedEffect(Unit) {
        app.badgeOpenRequests.collect { v ->
            if (v > 0) {
                app.consumeBadgeRequest()
                navController.navigate(Route.BADGES)
            }
        }
    }

    // 回前台可靠补发劝学通知（覆盖国产 ROM 杀后台导致闹钟不触发）
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    MotivationManager.maybeNudge()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(modifier = Modifier.fillMaxSize().background(metro.background)) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            NavHost(navController = navController, startDestination = Route.SHELF) {

                composable(Route.SHELF) {
                    val vm: ShelfViewModel = viewModel()
                    ShelfScreen(
                        vm = vm,
                        onOpenBook = { book -> navController.navigate(Route.reader(book.id)) },
                        onOpenSettings = { showSettings = true },
                        onOpenBadges = { navController.navigate(Route.BADGES) },
                        onOpenDiscover = { navController.navigate(Route.DISCOVER) },
                        onOpenRss = { selectTab(Route.RSS) }
                    )
                }

                composable(Route.DISCOVER) {
                    val vm: com.latiao.reader.ui.discover.DiscoverViewModel =
                        viewModel(factory = com.latiao.reader.ui.discover.DiscoverViewModelFactory(app.opds))
                    val downloads by app.opds.downloads.collectAsState()
                    com.latiao.reader.ui.discover.DiscoverScreen(
                        vm = vm,
                        downloads = downloads,
                        onBack = { navController.popBackStack() },
                        onOpenBook = { bookId -> navController.navigate(Route.reader(bookId)) }
                    )
                }

                composable(Route.RSS) {
                    val vm: RssViewModel = viewModel()
                    RssListScreen(
                        vm = vm,
                        onOpenArticle = { id -> navController.navigate(Route.rssArticle(id)) },
                        onOpenSettings = { showSettings = true }
                    )
                }

                composable(
                    route = Route.RSS_ARTICLE,
                    arguments = listOf(navArgument("articleId") { type = NavType.LongType })
                ) { entry ->
                    val articleId = entry.arguments?.getLong("articleId") ?: 0L
                    val vm: com.latiao.reader.ui.rss.RssArticleViewModel = viewModel(
                        factory = RssArticleViewModelFactory(app, articleId)
                    )
                    RssArticleScreen(vm = vm, onBack = { navController.popBackStack() })
                }

                composable(Route.BADGES) {
                    BadgeScreen(onBack = { navController.popBackStack() })
                }

                composable(
                    route = Route.READER,
                    arguments = listOf(navArgument("bookId") { type = NavType.LongType })
                ) { entry ->
                    val bookId = entry.arguments?.getLong("bookId") ?: 0L
                    val vm: ReaderViewModel = readerViewModel(bookId)
                    ReaderScreen(
                        vm = vm,
                        onBack = {
                            if (!navController.popBackStack()) navController.navigate(Route.SHELF)
                        },
                        onOpenBookmarks = { navController.navigate(Route.bookmarks(bookId)) },
                        onOpenNotes = { navController.navigate(Route.notes(bookId)) },
                        onOpenShelf = {
                            navController.navigate(Route.SHELF) {
                                popUpTo(Route.SHELF) { inclusive = false }
                                launchSingleTop = true
                            }
                        }
                    )
                }

                composable(
                    route = Route.BOOKMARKS,
                    arguments = listOf(navArgument("bookId") { type = NavType.LongType })
                ) { entry ->
                    val bookId = entry.arguments?.getLong("bookId") ?: 0L
                    val vm: ReaderViewModel = readerViewModel(bookId)
                    BookmarkScreen(vm = vm, onBack = { navController.popBackStack() })
                }

                composable(
                    route = Route.NOTES,
                    arguments = listOf(navArgument("bookId") { type = NavType.LongType })
                ) { entry ->
                    val bookId = entry.arguments?.getLong("bookId") ?: 0L
                    val vm: ReaderViewModel = readerViewModel(bookId)
                    NoteScreen(vm = vm, onBack = { navController.popBackStack() })
                }
            }
        }

        if (showBottomBar) {
            MetroBottomBar(
                tabs = tabs,
                currentKey = currentRoute,
                onSelect = ::selectTab
            )
        }
    }

    if (showSettings) {
        SettingsSheet(settings = app.settings, onDismiss = { showSettings = false })
    }
}
