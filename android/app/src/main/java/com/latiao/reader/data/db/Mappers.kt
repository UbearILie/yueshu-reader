package com.latiao.reader.data.db

import com.latiao.reader.model.Book
import com.latiao.reader.model.BookType

/** 数据库字符串 <-> BookType 枚举；无法识别的类型按 TXT 处理。 */
fun BookEntity.toModel(): Book = Book(
    id = id,
    title = title,
    author = author,
    type = runCatching { BookType.valueOf(type) }.getOrDefault(BookType.TXT),
    filePath = filePath,
    coverPath = coverPath,
    addedAt = addedAt,
    lastReadAt = lastReadAt,
    chapterIndex = chapterIndex,
    blockIndex = blockIndex,
    pageIndex = pageIndex,
    ratio = ratio
)

fun Book.toEntity(): BookEntity = BookEntity(
    id = id,
    title = title,
    author = author,
    type = type.name,
    filePath = filePath,
    coverPath = coverPath,
    addedAt = addedAt,
    lastReadAt = lastReadAt,
    chapterIndex = chapterIndex,
    blockIndex = blockIndex,
    pageIndex = pageIndex,
    ratio = ratio
)
