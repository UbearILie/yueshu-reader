package com.latiao.reader.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 笔记：在书签位置的基础上多了引文与用户正文。 */
@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val bookId: Long,
    val chapterIndex: Int = 0,
    val blockIndex: Int = 0,
    val pageIndex: Int = 0,
    val chapterTitle: String = "",
    val quote: String = "",
    val content: String = "",
    val createdAt: Long = System.currentTimeMillis()
)
