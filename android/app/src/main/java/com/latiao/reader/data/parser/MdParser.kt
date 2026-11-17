package com.latiao.reader.data.parser

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.latiao.reader.model.Block
import com.latiao.reader.model.ChapterContent
import com.latiao.reader.model.TextKind
import com.latiao.reader.model.TocEntry
import java.io.File

/** Markdown：块级结构 + 行内富文本（粗体 / 斜体 / 行内代码 / 删除线 / 链接）。 */
object MdParser {

    data class MdContent(
        val blocks: List<Block>,
        val toc: List<TocEntry>,
        val title: String,
        val charCount: Int
    )

    private val headingRegex = Regex("^(#{1,6})\\s+(.+?)\\s*#*\\s*$")
    private val fenceRegex = Regex("^\\s{0,3}(```+|~~~+)(.*)$")
    private val dividerRegex = Regex("^\\s{0,3}(-{3,}|\\*{3,}|_{3,})\\s*$")
    private val quoteRegex = Regex("^\\s{0,3}(>\\s?)+")
    private val bulletRegex = Regex("^(\\s*)[-*+]\\s+(.+)$")
    private val orderedRegex = Regex("^(\\s*)(\\d{1,3})[.)]\\s+(.+)$")
    private val imageLineRegex = Regex("^\\s*!\\[([^\\]]*)\\]\\(([^)\\s]+)(?:\\s+\"[^\"]*\")?\\)\\s*$")
    private val inlineRegex = Regex(
        "(!?\\[[^\\]]*\\]\\([^)\\s]*(?:\\s+\"[^\"]*\")?\\))" +
            "|(\\*\\*[^*]+?\\*\\*)|(__[^_]+?__)|(\\*[^*\\n]+?\\*)|(~~[^~]+?~~)|(`[^`]+?`)"
    )

    private val linkColor = Color(0xFF1565C0)
    private val codeBackground = Color(0x22000000)
    private val imageColor = Color(0xFF757575)

    private fun findAtStart(regex: Regex, value: String): MatchResult? =
        regex.matchEntire(value) ?: regex.find(value)?.takeIf { it.range.first == 0 }

    private fun plainOf(value: String): String = inlineRegex.replace(value) { m ->
        val text = m.value
        when {
            text.startsWith("![") -> text.substringAfter("![").substringBefore("]")
                .ifBlank { "图片" }
            text.startsWith("[") -> text.substringAfter("[").substringBefore("]")
            else -> text.trim('*', '_', '~', '`')
        }
    }

    private fun parseInline(value: String): AnnotatedString {
        val builder = AnnotatedString.Builder()
        var cursor = 0
        for (m in inlineRegex.findAll(value)) {
            if (m.range.first > cursor) builder.append(value.substring(cursor, m.range.first))
            val text = m.value
            when {
                text.startsWith("![") -> {
                    val alt = text.substringAfter("![").substringBefore("]").trim().ifBlank { "" }
                    val mark = builder.pushStyle(SpanStyle(color = imageColor, fontStyle = FontStyle.Italic))
                    builder.append("[图片] $alt".trim())
                    builder.pop(mark)
                }
                text.startsWith("[") -> {
                    val label = text.substringAfter("[").substringBefore("]")
                    val url = text.substringAfter("](").substringBefore(")").substringBefore(" ")
                    val mark = builder.pushStyle(
                        SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
                    )
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        val link = builder.pushLink(LinkAnnotation.Url(url))
                        builder.append(label)
                        builder.pop(link)
                    } else {
                        builder.append(label)
                    }
                    builder.pop(mark)
                }
                text.startsWith("**") || text.startsWith("__") -> {
                    val mark = builder.pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    builder.append(text.trim('*', '_'))
                    builder.pop(mark)
                }
                text.startsWith("~~") -> {
                    val mark = builder.pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    builder.append(text.trim('~'))
                    builder.pop(mark)
                }
                text.startsWith("`") -> {
                    val mark = builder.pushStyle(
                        SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)
                    )
                    builder.append(text.trim('`'))
                    builder.pop(mark)
                }
                else -> {
                    val mark = builder.pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    builder.append(text.trim('*', '_'))
                    builder.pop(mark)
                }
            }
            cursor = m.range.last + 1
        }
        if (cursor < value.length) builder.append(value.substring(cursor))
        return builder.toAnnotatedString()
    }

    private fun resolveLocal(file: File, value: String): String? {
        if (value.startsWith("http://") || value.startsWith("https://") || value.startsWith("data:")) {
            return null
        }
        val target = if (value.startsWith("/")) File(value) else File(file.parentFile ?: File("/"), value)
        return if (target.exists() && target.isFile) target.absolutePath else null
    }

    fun parse(file: File): MdContent {
        val lines = EpubParser.decodeBytes(file.readBytes()).split(Regex("\\r\\n|\\n|\\r"))
        val blocks = ArrayList<Block>()
        val toc = ArrayList<TocEntry>()
        var title = file.nameWithoutExtension
        var charCount = 0

        var start = 0
        if (lines.firstOrNull()?.trim() == "---") {
            var end = 1
            while (end < lines.size && lines[end].trim() != "---") end++
            // YAML front matter 中的 title
            for (i in 1 until end) {
                val m = Regex("^\\s*title\\s*:\\s*(.+)$").find(lines[i])
                if (m != null) title = m.groupValues[1].trim().trim('\'', '"')
            }
            start = minOf(end + 1, lines.size)
        }

        val paragraph = ArrayList<String>()
        val table = ArrayList<String>()

        fun flushParagraph() {
            if (paragraph.isEmpty()) return
            val joined = paragraph.joinToString("\n").trim()
            paragraph.clear()
            if (joined.isNotEmpty()) {
                blocks.add(
                    Block.Text(blocks.size, plainOf(joined), TextKind.PARAGRAPH, parseInline(joined))
                )
            }
        }

        fun flushTable() {
            if (table.isEmpty()) return
            blocks.add(Block.Text(blocks.size, table.joinToString("\n"), TextKind.CODE))
            table.clear()
        }

        fun flushAll() {
            flushParagraph()
            flushTable()
        }

        var i = start
        while (i < lines.size) {
            val raw = lines[i].replace('\u00A0', ' ')
            val line = raw.trim()
            i++
            val fence = fenceRegex.matchEntire(raw)
            if (fence != null) {
                flushAll()
                val marker = fence.groupValues[1].firstOrNull().toString()
                val lang = fence.groupValues[2].trim()
                val code = StringBuilder()
                if (lang.isNotEmpty()) code.append("[$lang]\n")
                while (i < lines.size) {
                    val next = lines[i]
                    i++
                    val endFence = fenceRegex.matchEntire(next)
                    if (endFence != null && endFence.groupValues[1].firstOrNull().toString() == marker) break
                    code.append(next).append('\n')
                }
                val text = code.toString().trimEnd()
                blocks.add(Block.Text(blocks.size, text, TextKind.CODE))
                charCount += text.length
                continue
            }
            when {
                line.isEmpty() -> flushAll()
                dividerRegex.matches(raw) -> {
                    flushAll()
                    blocks.add(Block.Text(blocks.size, "", TextKind.DIVIDER))
                }
                headingRegex.matchEntire(line) != null -> {
                    flushAll()
                    val match = headingRegex.matchEntire(line)!!
                    val level = match.groupValues[1].length
                    val text = plainOf(match.groupValues[2])
                    if (level == 1) title = text
                    toc.add(TocEntry(text, "", 0, blocks.size, level - 1))
                    blocks.add(
                        Block.Text(
                            blocks.size, text,
                            if (level <= 2) TextKind.TITLE else TextKind.SUBTITLE,
                            parseInline(match.groupValues[2])
                        )
                    )
                    charCount += text.length
                }
                line.startsWith("|") -> {
                    flushParagraph()
                    table.add(line)
                }
                findAtStart(quoteRegex, raw) != null -> {
                    flushAll()
                    val match = findAtStart(quoteRegex, raw)!!
                    val depth = match.value.count { it == '>' }.coerceAtMost(3)
                    val text = raw.substring(match.value.length).trim()
                    blocks.add(
                        Block.Text(
                            blocks.size, plainOf(text), TextKind.QUOTE, parseInline(text), depth - 1
                        )
                    )
                    charCount += text.length
                }
                imageLineRegex.matchEntire(raw) != null -> {
                    flushAll()
                    val match = imageLineRegex.matchEntire(raw)!!
                    blocks.add(
                        Block.Image(
                            blocks.size,
                            alt = match.groupValues[1],
                            filePath = resolveLocal(file, match.groupValues[2])
                        )
                    )
                }
                bulletRegex.matchEntire(raw) != null -> {
                    flushAll()
                    val match = bulletRegex.matchEntire(raw)!!
                    val indent = (match.groupValues[1].length / 2).coerceAtMost(3)
                    val text = "• ${match.groupValues[2].trim()}"
                    blocks.add(
                        Block.Text(blocks.size, plainOf(text), TextKind.LIST, parseInline(text), indent)
                    )
                    charCount += text.length
                }
                orderedRegex.matchEntire(raw) != null -> {
                    flushAll()
                    val match = orderedRegex.matchEntire(raw)!!
                    val indent = (match.groupValues[1].length / 2).coerceAtMost(3)
                    val text = "${match.groupValues[2]}. ${match.groupValues[3].trim()}"
                    blocks.add(
                        Block.Text(blocks.size, plainOf(text), TextKind.LIST, parseInline(text), indent)
                    )
                    charCount += text.length
                }
                else -> {
                    flushTable()
                    paragraph.add(line)
                    charCount += line.length
                }
            }
        }
        flushAll()
        return MdContent(blocks, toc, title, charCount)
    }

    fun toChapter(c: MdContent): ChapterContent = ChapterContent(0, c.title, "", c.blocks)
}
