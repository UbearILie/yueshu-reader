package com.latiao.reader.data.parser

import com.latiao.reader.model.Block
import com.latiao.reader.model.ChapterContent
import com.latiao.reader.model.TextKind
import com.latiao.reader.model.TocEntry
import java.io.File

/** TXT：一次解析出全部段落块与章标题锚点，阅读层据此做连续流定位。 */
object TxtParser {

    data class TxtContent(
        val blocks: List<Block>,
        val toc: List<TocEntry>,
        val charCount: Int
    )

    private val chapterRegex = Regex(
        "^\\s{0,4}(?:第\\s*[0-9零一二三四五六七八九十百千万两]+\\s*[章节回篇部卷集]" +
            "|Chapter\\s*[0-9IVXLCDMivxlcdm]+|序章|序言|自序|前言|引子|楔子|尾声|后记|附录|番外|简介)" +
            "\\s*[:：、.\\-]?.*$",
        RegexOption.IGNORE_CASE
    )

    fun parse(file: File): TxtContent {
        val text = EpubParser.decodeBytes(file.readBytes())
        val lines = text.split(Regex("\\r\\n|\\n|\\r"))
        val blocks = ArrayList<Block>()
        val toc = ArrayList<TocEntry>()
        var charCount = 0
        for (line in lines) {
            val clean = line.replace('\u00A0', ' ').trim()
            if (clean.isEmpty()) continue
            val isTitle = clean.length <= 60 && chapterRegex.matches(clean)
            val index = blocks.size
            blocks.add(Block.Text(index, clean, if (isTitle) TextKind.TITLE else TextKind.PARAGRAPH))
            if (isTitle) toc.add(TocEntry(clean, "", 0, index, 0))
            charCount += clean.length
        }
        return TxtContent(blocks, toc, charCount)
    }

    fun toChapter(c: TxtContent): ChapterContent = ChapterContent(0, "", "", c.blocks)
}
