package com.latiao.reader.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 书签：位置（章 / 段 / 页）+ 摘录。同一位置由 BookRepository 去重。 */
@Entity(tableName = "bookmarks")
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val bookId: Long,
    val chapterIndex: Int = 0,
    val blockIndex: Int = 0,
    val pageIndex: Int = 0,
    val chapterTitle: String = "",
    val excerpt: String = "",
    val createdAt: Long = System.currentTimeMillis()
)
