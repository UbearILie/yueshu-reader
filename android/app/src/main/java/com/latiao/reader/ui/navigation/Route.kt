package com.latiao.reader.ui.navigation

object Route {
    /** 顶层 Pivot（书架 / 订阅 / 设置 三页横向滑动），作为唯一 startDestination */
    const val PIVOT = "pivot"
    const val SHELF = "shelf"
    const val DISCOVER = "discover"
    const val READER = "reader/{bookId}"
    const val BOOKMARKS = "bookmarks/{bookId}"
    const val NOTES = "notes/{bookId}"
    const val RSS = "rss"
    const val RSS_ARTICLE = "rss_article/{articleId}"
    const val BADGES = "badges"
    const val SEARCH = "search"

    fun reader(bookId: Long) = "reader/$bookId"
    fun bookmarks(bookId: Long) = "bookmarks/$bookId"
    fun notes(bookId: Long) = "notes/$bookId"
    fun rssArticle(articleId: Long) = "rss_article/$articleId"
}
