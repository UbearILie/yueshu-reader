package com.latiao.reader.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 书架条目的数据库表示。字段与 model.Book 一一对应，type 以枚举名字符串保存。 */
@Entity(tableName = "books")
data class BookEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String,
    val author: String = "",
    val type: String,
    val filePath: String,
    val coverPath: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = 0L,
    val chapterIndex: Int = 0,
    val blockIndex: Int = 0,
    val pageIndex: Int = 0,
    val ratio: Float = 0f
)
