package com.latiao.reader.model

import androidx.compose.ui.text.AnnotatedString

/**
 * 支持的书籍格式
 */
enum class BookType { EPUB, PDF, TXT, MD }

/**
 * 书架条目
 */
data class Book(
    val id: Long = 0L,
    val title: String,
    val author: String = "",
    val type: BookType,
    val filePath: String,
    val coverPath: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = 0L,
    /** 当前章节序号（EPUB=spine 序号，TXT=自动章节序号，PDF=0） */
    val chapterIndex: Int = 0,
    /** 章节内段落序号，用于滚动定位 */
    val blockIndex: Int = 0,
    /** PDF 页码 */
    val pageIndex: Int = 0,
    /** 总进度 0f..1f */
    val ratio: Float = 0f,
    /** 仅运行时由 BookRepository 标注：coverPath 是旧版 generateCover 生成的假封面（不写库） */
    val coverGenerated: Boolean = false
) {
    /** 是否有可满铺磁贴的真实封面；旧版生成的文字封面不算 */
    val hasRealCover: Boolean get() = !coverPath.isNullOrBlank() && !coverGenerated
}

/**
 * 目录条目
 */
data class TocEntry(
    val label: String,
    /** EPUB 原始 href（可能带 fragment），TXT 为空 */
    val href: String = "",
    /** 目标章节序号 */
    val chapterIndex: Int = 0,
    /** 章节内锚点段落（TXT 使用） */
    val blockIndex: Int = 0,
    val level: Int = 0
)

enum class TextKind { TITLE, SUBTITLE, PARAGRAPH, QUOTE, CODE, LIST, DIVIDER }

/**
 * 正文内容块
 */
sealed class Block {
    abstract val index: Int

    data class Text(
        override val index: Int,
        val text: String,
        val kind: TextKind = TextKind.PARAGRAPH,
        /** Markdown 行内富文本（粗体 / 斜体 / 行内代码 / 链接），为 null 时按纯文本渲染 */
        val annotated: AnnotatedString? = null,
        /** 缩进层级，列表与引用嵌套使用 */
        val indent: Int = 0
    ) : Block()

    data class Image(
        override val index: Int,
        /** epub zip 内的绝对路径 */
        val zipPath: String = "",
        val alt: String = "",
        /** Markdown 引用的本地图片绝对路径（zipPath 为空时使用） */
        val filePath: String? = null
    ) : Block()
}

/**
 * 一个章节的正文
 */
data class ChapterContent(
    val index: Int,
    val title: String,
    val href: String,
    val blocks: List<Block>
)

/**
 * 书籍元信息（导入时解析出来的，不入库的部分）
 */
data class BookMeta(
    val title: String,
    val author: String,
    val toc: List<TocEntry>,
    val chapterCount: Int,
    /** epub 封面在 zip 内的路径 */
    val coverHref: String? = null
)

/**
 * 统一的阅读定位点，书签 / 笔记 / 进度都用它
 */
data class Locator(
    val chapterIndex: Int = 0,
    val blockIndex: Int = 0,
    val pageIndex: Int = 0,
    val chapterTitle: String = "",
    val ratio: Float = 0f
)
