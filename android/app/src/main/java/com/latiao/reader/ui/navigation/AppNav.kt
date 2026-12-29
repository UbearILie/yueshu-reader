package com.latiao.reader.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.latiao.reader.ReaderApplication
import com.latiao.reader.model.Book
import com.latiao.reader.ui.badges.BadgeScreen
import com.latiao.reader.ui.bookmark.BookmarkScreen
import com.latiao.reader.ui.note.NoteScreen
import com.latiao.reader.ui.rss.RssArticleScreen
import com.latiao.reader.ui.rss.RssArticleViewModelFactory
import com.latiao.reader.ui.rss.RssListScreen
import com.latiao.reader.ui.rss.RssManagerScreen
import com.latiao.reader.ui.rss.RssViewModel
import com.latiao.reader.ui.reader.ReaderScreen
import com.latiao.reader.ui.reader.ReaderViewModel
import com.latiao.reader.ui.reader.readerViewModel
import com.latiao.reader.ui.search.SearchScreen
import com.latiao.reader.ui.settings.SettingsPage
import com.latiao.reader.ui.shelf.ShelfScreen
import com.latiao.reader.ui.shelf.ShelfViewModel
import com.latiao.reader.ui.theme.LocalMetroColors
import com.latiao.reader.ui.theme.MetroPivotStrip
import com.latiao.reader.util.MotivationManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 导航骨架（v3.3 · WP10 Pivot 化）：
 * - 顶层不再用底部导航条，而是「书架 / 订阅 / 设置」三个 Pivot 页在同一横向轨道上左右滑动，
 *   顶部大字标题条跟手平移、点标题跳页；
 * - 二级页（书库 / 搜索 / 阅读 / 文章 / 书签 / 笔记 / 勋章）压栈覆盖在 Pivot 之上；
 * - 返回键语义（D1）：从 订阅/设置 先回书架，再按一次退出；二级页返回回来源页；
 * - startDestination 固定为 Pivot，「自动打开上次阅读」是启动后的一次性跳转。
 */
@Composable
fun AppNav() {
    val context = LocalContext.current
    val app = context.applicationContext as ReaderApplication
    val navController = rememberNavController()
    val metro = LocalMetroColors.current

    // 启动项的判定放在首帧之后，NavHost 先以 Pivot（书架）出图，避免白屏等数据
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

    Box(modifier = Modifier.fillMaxSize().background(metro.background)) {
        NavHost(navController = navController, startDestination = Route.PIVOT) {

            composable(Route.PIVOT) {
                PivotHost(
                    app = app,
                    onOpenBook = { book -> navController.navigate(Route.reader(book.id)) },
                    onOpenArticle = { id -> navController.navigate(Route.rssArticle(id)) },
                    onOpenSearch = { navController.navigate(Route.SEARCH) },
                    onOpenBadges = { navController.navigate(Route.BADGES) },
                    onOpenDiscover = { navController.navigate(Route.DISCOVER) }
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
                        if (!navController.popBackStack()) navController.navigate(Route.PIVOT)
                    },
                    onOpenBookmarks = { navController.navigate(Route.bookmarks(bookId)) },
                    onOpenNotes = { navController.navigate(Route.notes(bookId)) },
                    onOpenShelf = {
                        navController.navigate(Route.PIVOT) {
                            popUpTo(Route.PIVOT) { inclusive = false }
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

            composable(Route.SEARCH) {
                SearchScreen(
                    app = app,
                    onBack = { navController.popBackStack() },
                    onOpenBook = { book -> navController.navigate(Route.reader(book.id)) },
                    onOpenArticle = { article -> navController.navigate(Route.rssArticle(article.id)) }
                )
            }
        }
    }
}

/**
 * 顶层 Pivot：书架 / 订阅 / 设置 三页横向滑动 + 顶部大字标题条。
 * 订阅页的「管理」是全屏覆盖页（与列表共用同一个 RssViewModel）。
 */
@Composable
private fun PivotHost(
    app: ReaderApplication,
    onOpenBook: (Book) -> Unit,
    onOpenArticle: (Long) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenBadges: () -> Unit,
    onOpenDiscover: () -> Unit
) {
    val c = LocalMetroColors.current
    val pagerState = rememberPagerState(pageCount = { 3 })
    val scope = rememberCoroutineScope()
    var showManager by remember { mutableStateOf(false) }

    val shelfVm: ShelfViewModel = viewModel()
    val rssVm: RssViewModel = viewModel()

    // D1：从 订阅/设置 返回先回书架；书架页由系统默认处理（退出）。管理页优先关管理页。
    BackHandler(enabled = showManager) { showManager = false }
    BackHandler(enabled = !showManager && pagerState.currentPage != 0) {
        scope.launch { pagerState.animateScrollToPage(0) }
    }

    Box(Modifier.fillMaxSize().background(c.background)) {
        Column(Modifier.fillMaxSize()) {
            MetroPivotStrip(
                titles = listOf("书架", "订阅", "设置"),
                currentPage = pagerState.currentPage,
                offsetFraction = pagerState.currentPageOffsetFraction,
                onSelect = { page -> scope.launch { pagerState.animateScrollToPage(page) } }
            )
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) { page ->
                when (page) {
                    0 -> ShelfScreen(
                        vm = shelfVm,
                        onOpenBook = onOpenBook,
                        onOpenSettings = { scope.launch { pagerState.animateScrollToPage(2) } },
                        onOpenBadges = onOpenBadges,
                        onOpenDiscover = onOpenDiscover,
                        onOpenRss = { scope.launch { pagerState.animateScrollToPage(1) } },
                        onOpenSearch = onOpenSearch
                    )
                    1 -> RssListScreen(
                        vm = rssVm,
                        onOpenArticle = onOpenArticle,
                        onOpenSettings = { scope.launch { pagerState.animateScrollToPage(2) } },
                        onOpenManager = { showManager = true }
                    )
                    else -> SettingsPage(settings = app.settings, modifier = Modifier.fillMaxSize())
                }
            }
        }

        if (showManager) {
            Box(Modifier.fillMaxSize().background(c.background)) {
                RssManagerScreen(vm = rssVm, onBack = { showManager = false })
            }
        }
    }
}
