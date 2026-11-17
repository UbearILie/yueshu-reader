package com.latiao.reader.data.parser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.kxml2.io.KXmlParser
import com.latiao.reader.model.Block
import com.latiao.reader.model.BookMeta
import com.latiao.reader.model.ChapterContent
import com.latiao.reader.model.TextKind
import com.latiao.reader.model.TocEntry
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.File
import java.io.StringReader
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

/** EPUB 解析器：只读 OPF / nav / ncx / XHTML，输出与 UI 无关的模型。 */
object EpubParser {

    data class EpubStructure(
        val title: String,
        val author: String,
        val opfBase: String,
        val spine: List<String>,
        val toc: List<TocEntry>,
        val coverHref: String?,
        val manifest: Map<String, String>
    )

    private val entityMap = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "ndash" to "–", "mdash" to "—", "hellip" to "…",
        "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
        "middot" to "·", "bull" to "•", "copy" to "©", "reg" to "®", "trade" to "™",
        "times" to "×", "divide" to "÷", "laquo" to "«", "raquo" to "»"
    )

    // ------------------------------------------------------------------ 诊断
    // 解析过程中的关键步骤与异常记入内存，由 UI/Repository 在白屏时写出到文件，
    // 便于真机定位（见 Diagnostic.writeEpubLog）。
    private val diagLog = StringBuilder()
    fun takeDiagnostics(): String {
        val s = diagLog.toString()
        diagLog.setLength(0)
        return s
    }
    private fun diag(line: String) {
        if (diagLog.length > 8000) diagLog.setLength(0)
        diagLog.append(line).append('\n')
        android.util.Log.w("EpubParser", line)
    }

    private val encodingRegex = Regex("encoding=[\"']([-a-zA-Z0-9_]+)[\"']")
    private val nameRegex = Regex("&(#?[a-zA-Z0-9]+);")
    private val scriptRegex = Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>")
    private val brRegex = Regex("(?is)<br\\s*/?>")
    private val blockEndRegex = Regex("(?is)</(p|div|h[1-6]|li|tr|blockquote|section|article)>")
    private val tagRegex = Regex("(?is)<[^>]+>")
    private val imageTagRegex = Regex("(?is)<img[^>]*>")

    // ------------------------------------------------------------------ 基础工具

    /** BOM -> 声明编码 -> UTF-8 严格 -> GBK -> ISO-8859-1。 */
    fun decodeBytes(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }
        val head = String(bytes, 0, minOf(bytes.size, 512), StandardCharsets.ISO_8859_1)
        val declared = encodingRegex.find(head)?.groupValues?.getOrNull(1)
        val candidates = listOfNotNull(declared, "UTF-8", "GBK", "ISO-8859-1")
        for (name in candidates) {
            val charset = runCatching { Charset.forName(name) }.getOrNull() ?: continue
            val decoded = runCatching {
                charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
            }.getOrNull()
            if (decoded != null) return decoded
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    /** 相对 zip 内路径解析，去掉 fragment。 */
    fun resolve(baseDir: String, relative: String): String {
        // 注意：Kotlin 的 substringBefore 第二参数是「找不到分隔符时的返回值」。
        // 绝不能写成 substringBefore('#', "")——那会让所有不带 # 的普通文件路径
        // 变成空字符串，导致全书 spine/toc/封面路径全空（真机「章节文件读取失败」
        // 与早期白屏的真正根因）。省略第二参数时默认返回原字符串，才是正确语义。
        val trimmed = relative.substringBefore('#').trim()
        if (trimmed.isEmpty()) return baseDir
        if (trimmed.startsWith("/")) return normalize(trimmed.removePrefix("/"))
        val parts = ArrayDeque<String>()
        (baseDir.split('/').filter { it.isNotEmpty() } + trimmed.split('/'))
            .forEach { seg ->
                when (seg) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeLast()
                    else -> parts.addLast(seg)
                }
            }
        return parts.joinToString("/")
    }

    private fun normalize(path: String): String = resolve("", path)

    private fun sanitizeEntities(s: String): String = nameRegex.replace(s) { m ->
        val name = m.groupValues[1]
        if (name.startsWith("#")) m.value else entityMap[name] ?: m.value
    }

    /**
     * 统一使用 kxml2（KXmlParser）：这是 Android XmlPullParser 的参考实现之一，
     * 与桌面端、验证脚本的行为完全一致。部分机型自带的 ExpatPullParser 对
     * XHTML 自闭合标签 / 命名空间属性处理有差异，曾导致正文解析为空（白屏）。
     */
    private fun newParser(xml: String): XmlPullParser =
        KXmlParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            val cleaned = xml.trimStart('\uFEFF')
                // 去掉 XML 声明（编码由 decodeBytes 已处理，保留声明反而可能误导 parser）
                .replace(Regex("^\\s*<\\?xml[^>]*\\?>"), "")
            setInput(StringReader(cleaned))
        }

    private fun localName(parser: XmlPullParser): String =
        (parser.name ?: "").substringAfterLast(':')

    private fun attr(parser: XmlPullParser, name: String): String? {
        // 注意：END_TAG 事件的 attributeCount 为 -1，属性只能在 START_TAG 读取。
        if (parser.attributeCount <= 0) return null
        for (i in 0 until parser.attributeCount) {
            val raw = parser.getAttributeName(i) ?: continue
            // 精确匹配，或忽略命名空间前缀匹配（如 xlink:href 也能按 href 找到）
            if (raw.equals(name, ignoreCase = true) ||
                raw.substringAfterLast(':').equals(name, ignoreCase = true)) {
                return parser.getAttributeValue(i)
            }
        }
        return null
    }

    private fun skipSubTree(parser: XmlPullParser) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
            }
        }
    }

    private fun spineIndexOf(spine: List<String>, target: String): Int {
        val direct = spine.indexOf(target)
        if (direct >= 0) return direct
        val base = target.substringAfterLast('/')
        return spine.indexOfFirst { it.substringAfterLast('/') == base }
    }

    /**
     * 在 ZIP 中鲁棒定位条目。
     * 关键：很多 EPUB 的 OPF 里 href 与实际 zip 条目名对不上（多一层 OEBPS/、
     * URL 编码、大小写、前导 ./、反斜杠等）。仅靠 getEntry(path) 精确匹配会全部失败，
     * 这正是真机「章节文件读取失败」的根因。这里按由严到宽的顺序逐级兜底。
     */
    private fun findEntry(zip: ZipFile, path: String): java.util.zip.ZipEntry? {
        if (path.isBlank()) return null
        // 1) 原样 / URL 解码后精确匹配（覆盖绝大多数 EPUB）
        zip.getEntry(path)?.let { return it }
        val decoded = decode(path)
        if (decoded != path) zip.getEntry(decoded)?.let { return it }

        // 2) 归一化比较：统一反斜杠、去 ./ 、去重复斜杠、URL 解码、忽略大小写
        fun canon(s: String): String = decode(s)
            .replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() && it != "." }
            .joinToString("/")
        val wanted = canon(path)
        val entries = zip.entries().toList()
        entries.firstOrNull { !it.isDirectory && canon(it.name) == wanted }?.let { return it }

        // 3) basename 匹配（去掉目录后文件名相同）——正文 html 名通常唯一，命中率极高
        val base = wanted.substringAfterLast('/')
        entries.firstOrNull { !it.isDirectory && canon(it.name).substringAfterLast('/') == base }
            ?.let { return it }
        // 3b) basename 忽略大小写
        entries.firstOrNull {
            !it.isDirectory && canon(it.name).substringAfterLast('/').equals(base, ignoreCase = true)
        }?.let { return it }

        // 4) 后缀包含匹配：OPF 路径是实际路径的子串（如路径多/少一层目录）
        entries.firstOrNull { !it.isDirectory && canon(it.name).endsWith(wanted, ignoreCase = true) }
            ?.let { return it }
        entries.firstOrNull { !it.isDirectory && wanted.endsWith(canon(it.name), ignoreCase = true) }
            ?.let { return it }
        return null
    }

    private fun readEntryText(zip: ZipFile, path: String): String? {
        val entry = findEntry(zip, path) ?: return null
        return zip.getInputStream(entry).use { decodeBytes(it.readBytes()) }
    }

    private fun readOpfPath(zip: ZipFile): String {
        val entry = zip.getEntry("META-INF/container.xml")
            ?: throw IllegalArgumentException("不是合法的 EPUB：缺少 container.xml")
        val xml = zip.getInputStream(entry).use { String(it.readBytes(), StandardCharsets.UTF_8) }
        val parser = newParser(xml)
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && localName(parser) == "rootfile") {
                val full = attr(parser, "full-path")
                if (!full.isNullOrBlank()) return decode(full)
            }
            parser.next()
        }
        return zip.entries().toList().firstOrNull { it.name.endsWith(".opf", true) }?.name
            ?: throw IllegalArgumentException("不是合法的 EPUB：缺少 OPF 文件")
    }

    // ------------------------------------------------------------------ 结构解析

    fun parseStructure(file: File): EpubStructure {
        diag("parseStructure: ${file.name} size=${file.length()}")
        val zip = ZipFile(file)
        try {
            val opfPath = readOpfPath(zip)
            diag("  opfPath=$opfPath")
            val opfBase = opfPath.substringBeforeLast('/', "")
            val opfText = readEntryText(zip, opfPath)
                ?: throw IllegalArgumentException("不是合法的 EPUB：无法读取 OPF")
            val parser = newParser(opfText)

            var title = ""
            var author = ""
            var coverId: String? = null
            var ncxId: String? = null
            var inMetadata = false
            var inSpine = false
            var textTag: String? = null
            val textBuf = StringBuilder()
            val manifest = LinkedHashMap<String, String>()
            val mediaTypes = HashMap<String, String>()
            val properties = HashMap<String, String>()
            val spine = ArrayList<String>()

            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> {
                        when (localName(parser)) {
                            "metadata" -> inMetadata = true
                            "spine" -> {
                                inSpine = true
                                ncxId = attr(parser, "toc")
                            }
                            "title" -> if (inMetadata && title.isEmpty()) {
                                textTag = "title"; textBuf.clear()
                            }
                            "creator" -> if (inMetadata && author.isEmpty()) {
                                textTag = "creator"; textBuf.clear()
                            }
                            "meta" -> {
                                val name = attr(parser, "name")
                                val content = attr(parser, "content")
                                if (name.equals("cover", true) && !content.isNullOrBlank()) coverId = content
                                val prop = attr(parser, "property").orEmpty()
                                if (prop.contains("cover-image", true)) coverId = coverId ?: ""
                            }
                            "item" -> {
                                val id = attr(parser, "id").orEmpty()
                                val href = attr(parser, "href").orEmpty()
                                if (id.isNotEmpty() && href.isNotEmpty()) {
                                    manifest[id] = resolve(opfBase, href)
                                    mediaTypes[id] = attr(parser, "media-type").orEmpty()
                                    properties[id] = attr(parser, "properties").orEmpty()
                                }
                            }
                            "itemref" -> if (inSpine) {
                                val idref = attr(parser, "idref").orEmpty()
                                val path = manifest[idref]
                                val media = mediaTypes[idref].orEmpty()
                                // 空路径绝不入 spine：否则整本书会变成一堆「章节文件读取失败」
                                if (!path.isNullOrEmpty() && (media.contains("html", true) || media.isEmpty())) {
                                    spine.add(path)
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (textTag != null) {
                        textBuf.append(parser.text)
                    }
                    XmlPullParser.END_TAG -> {
                        when (localName(parser)) {
                            "metadata" -> inMetadata = false
                            "spine" -> inSpine = false
                            "title" -> if (textTag == "title") {
                                title = textBuf.toString().trim(); textTag = null
                            }
                            "creator" -> if (textTag == "creator") {
                                author = textBuf.toString().trim(); textTag = null
                            }
                        }
                    }
                }
                parser.next()
            }
            if (spine.isEmpty()) {
                manifest.entries
                    .filter { it.value.isNotEmpty() && (it.value.contains("html", true) || it.key.isBlank()) }
                    .forEach { spine.add(it.value) }
            }

            var coverHref: String? = coverId?.let { id ->
                if (mediaTypes[id].orEmpty().startsWith("image/", true)) manifest[id] else null
            }
            if (coverHref == null) {
                manifest.entries.firstOrNull {
                    mediaTypes[it.key].orEmpty().startsWith("image/", true) &&
                        properties[it.key].orEmpty().contains("cover-image", true)
                }?.let { coverHref = it.value }
            }
            if (coverHref == null) {
                manifest.entries.firstOrNull {
                    mediaTypes[it.key].orEmpty().startsWith("image/", true) &&
                        it.value.contains("cover", true)
                }?.let { coverHref = it.value }
            }

            val toc = buildToc(zip, opfBase, manifest, mediaTypes, properties, spine, ncxId)
            diag("  DONE title=$title spine=${spine.size} toc=${toc.size} cover=$coverHref")
            diag("  spine 前3项=${spine.take(3)} 空路径数=${spine.count { it.isEmpty() }}")
            return EpubStructure(title, author, opfBase, spine, toc, coverHref, manifest)
        } catch (t: Throwable) {
            diag("  parseStructure FAILED: ${t.javaClass.simpleName}: ${t.message}")
            throw t
        } finally {
            zip.close()
        }
    }

    private fun buildToc(
        zip: ZipFile,
        opfBase: String,
        manifest: Map<String, String>,
        mediaTypes: Map<String, String>,
        properties: Map<String, String>,
        spine: List<String>,
        ncxId: String?
    ): List<TocEntry> {
        val nav = manifest.entries.firstOrNull { (id, path) ->
            properties[id].orEmpty().contains("nav", true) ||
                (mediaTypes[id].orEmpty() == "application/xhtml+xml" && path.contains("nav", true))
        }
        if (nav != null) {
            val abs = resolve(opfBase, nav.value)
            val xml = readEntryText(zip, abs)
            if (xml != null) {
                val entries = parseNavXhtml(xml, abs.substringBeforeLast('/', ""), spine)
                if (entries.isNotEmpty()) return entries
            }
        }
        val ncx: String? = ncxId?.let { manifest[it] } ?: manifest.entries.firstOrNull { (id, path) ->
            mediaTypes[id].orEmpty() == "application/x-dtbncx+xml" || path.endsWith(".ncx", true)
        }?.value
        if (ncx != null) {
            val abs = resolve(opfBase, ncx)
            val xml = readEntryText(zip, abs)
            if (xml != null) {
                val entries = parseNcx(xml, abs.substringBeforeLast('/', ""), spine)
                if (entries.isNotEmpty()) return entries
            }
        }
        return emptyList()
    }

    private fun parseNavXhtml(xml: String, baseDir: String, spine: List<String>): List<TocEntry> {
        val parser = newParser(xml)
        val out = ArrayList<TocEntry>()
        var inTocNav = false
        var olDepth = 0
        var href = ""
        var labelBuf: StringBuilder? = null
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> when (localName(parser)) {
                    "nav" -> {
                        val type = attr(parser, "epub:type") ?: attr(parser, "type")
                        inTocNav = type.equals("toc", true)
                    }
                    "ol" -> if (inTocNav) olDepth++
                    "a" -> if (inTocNav) {
                        href = attr(parser, "href").orEmpty()
                        labelBuf = StringBuilder()
                    }
                    "script", "style" -> skipSubTree(parser)
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> labelBuf?.append(parser.text)
                XmlPullParser.END_TAG -> when (localName(parser)) {
                    "a" -> {
                        val label = labelBuf?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                        if (inTocNav && label.isNotEmpty()) {
                            val abs = resolve(baseDir, decode(href))
                            out.add(TocEntry(label, abs, spineIndexOf(spine, abs), 0, maxOf(0, olDepth - 1)))
                        }
                        labelBuf = null
                    }
                    "ol" -> if (inTocNav && olDepth > 0) olDepth--
                    "nav" -> inTocNav = false
                }
            }
            parser.next()
        }
        return out
    }

    private fun parseNcx(xml: String, baseDir: String, spine: List<String>): List<TocEntry> {
        val parser = newParser(xml)
        val out = ArrayList<TocEntry>()
        var depth = -1
        var inLabel = false
        var label = ""
        var labelBuf = StringBuilder()
        var pendingSrc = ""   // content 是自闭合标签，src 必须在 START_TAG 读；END_TAG 时 XmlPullParser 已无属性
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> when (localName(parser)) {
                    "navPoint" -> { depth++; label = ""; labelBuf.setLength(0) }
                    "navLabel" -> { inLabel = true; labelBuf.setLength(0) }
                    "content" -> { pendingSrc = attr(parser, "src").orEmpty() }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (inLabel) labelBuf.append(parser.text)
                XmlPullParser.END_TAG -> when (localName(parser)) {
                    "navLabel" -> {
                        label = labelBuf.toString().replace(Regex("\\s+"), " ").trim()
                        inLabel = false
                    }
                    "content" -> {
                        val src = pendingSrc
                        pendingSrc = ""
                        if (src.isNotEmpty()) {
                            val abs = resolve(baseDir, decode(src))
                            val text = label.ifBlank { abs }
                            out.add(TocEntry(text, abs, spineIndexOf(spine, abs), 0, maxOf(0, depth)))
                        }
                    }
                    "navPoint" -> if (depth >= 0) depth--
                }
            }
            parser.next()
        }
        return out
    }

    // ------------------------------------------------------------------ 正文

    fun toBookMeta(s: EpubStructure): BookMeta = BookMeta(
        title = s.title,
        author = s.author,
        toc = s.toc,
        chapterCount = s.spine.size,
        coverHref = s.coverHref
    )

    fun loadChapter(file: File, s: EpubStructure, index: Int): ChapterContent {
        // 越界保护：坏进度 / 结构变化导致 index 越界时，收敛到合法范围，绝不返回空
        val safeIndex = when {
            s.spine.isEmpty() -> -1
            index < 0 -> 0
            index >= s.spine.size -> s.spine.lastIndex
            else -> index
        }
        if (safeIndex < 0) {
            diag("loadChapter($index): spine 为空，无法读取正文")
            return ChapterContent(index, "正文不可用", "", listOf(errorBlock("EPUB 目录为空，无法读取正文")))
        }
        val path = s.spine[safeIndex]
        diag("loadChapter($index -> $safeIndex): path=$path")
        val zip = ZipFile(file)
        try {
            val raw = readEntryText(zip, path)
            if (raw == null) {
                diag("  readEntryText 返回 null: $path")
                diag("  zip 内前12个条目: " + zip.entries().toList().take(12).joinToString(" | ") { it.name })
                return ChapterContent(safeIndex, "", path, listOf(errorBlock("章节文件读取失败：$path")))
            }
            var blocks = parseXhtml(raw, path.substringBeforeLast('/', ""))
            diag("  blocks(strict+fallback)=${blocks.size}")
            // 最后兜底：正文块为空时用最朴素的标签剥离再取一次，确保屏幕上一定有字
            if (blocks.isEmpty()) {
                blocks = emergencyExtract(raw)
                diag("  emergencyExtract -> ${blocks.size}")
            }
            if (blocks.isEmpty()) {
                blocks = listOf(errorBlock("此章节没有可显示的文字内容"))
            }
            val label = s.toc.firstOrNull { it.chapterIndex == safeIndex }?.label
                ?: blocks.filterIsInstance<Block.Text>().firstOrNull { it.kind == TextKind.TITLE }?.text
                ?: "第 ${safeIndex + 1} 节"
            return ChapterContent(safeIndex, label, path, blocks)
        } catch (t: Throwable) {
            diag("  loadChapter FAILED: ${t.javaClass.simpleName}: ${t.message}")
            return ChapterContent(safeIndex, "读取失败", path, listOf(errorBlock("读取章节出错：${t.message ?: t.javaClass.simpleName}")))
        } finally {
            zip.close()
        }
    }

    /** 兜底：正则去标签，按空行分段；不再依赖任何 XML parser */
    private fun emergencyExtract(raw: String): List<Block> {
        val cleaned = sanitizeEntities(
            tagRegex.replace(
                blockEndRegex.replace(
                    brRegex.replace(scriptRegex.replace(raw, ""), "\n"),
                    "\n\n"
                ), ""
            )
        )
        return cleaned.split(Regex("\\n\\s*\\n"))
            .map { it.replace(Regex("[ \\t\\r\\n\\u00A0]+"), " ").trim() }
            .filter { it.isNotBlank() }
            .mapIndexed { i, t -> Block.Text(i, t) }
    }

    private fun errorBlock(msg: String): Block.Text = Block.Text(0, msg, TextKind.PARAGRAPH)

    /** 优先 kxml2 严格解析；失败或为空时回退「正则去标签」。 */
    fun parseXhtml(raw: String, baseDir: String): List<Block> {
        val strict = runCatching { parseXhtmlStrict(raw, baseDir) }
            .onFailure { diag("  parseXhtmlStrict 异常: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrNull()
        if (!strict.isNullOrEmpty()) return renumber(strict)
        val loose = runCatching { parseXhtmlLoose(raw) }
            .onFailure { diag("  parseXhtmlLoose 异常: ${it.javaClass.simpleName}: ${it.message}") }
            .getOrDefault(emptyList())
        return loose
    }

    private fun parseXhtmlStrict(raw: String, baseDir: String): List<Block> {
        val parser = newParser(raw)
        val out = ArrayList<Block>()
        var inBody = false
        var skipDepth = 0
        var buf = StringBuilder()
        var pendingKind = TextKind.PARAGRAPH

        fun flush() {
            val text = buf.toString().replace(Regex("[ \\t\\r\\n\\u00A0]+"), " ").trim()
            buf.setLength(0)
            if (text.isNotEmpty()) {
                out.add(Block.Text(out.size, text, pendingKind))
                pendingKind = TextKind.PARAGRAPH
            }
        }

        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    val name = localName(parser)
                    if (skipDepth > 0) {
                        skipDepth++
                        parser.next()
                        continue
                    }
                    when (name) {
                        "body" -> inBody = true
                        "script", "style", "head" -> skipDepth = 1
                        "img", "image" -> if (inBody) {
                            flush()
                            // SVG 封面用 <image xlink:href="..."/>，普通 XHTML 用 <img src="..."/>
                            val src = attr(parser, "src")
                                ?: attr(parser, "href").orEmpty()
                            if (src.isNotBlank()) {
                                out.add(
                                    Block.Image(
                                        out.size,
                                        zipPath = resolve(baseDir, src),
                                        alt = attr(parser, "alt").orEmpty()
                                    )
                                )
                            }
                        }
                        "h1", "h2" -> if (inBody) { flush(); pendingKind = TextKind.TITLE }
                        "h3", "h4", "h5", "h6" -> if (inBody) { flush(); pendingKind = TextKind.SUBTITLE }
                        "blockquote" -> if (inBody) { flush(); pendingKind = TextKind.QUOTE }
                        "pre", "code" -> if (inBody) { flush(); pendingKind = TextKind.CODE }
                        "li" -> if (inBody) { flush(); pendingKind = TextKind.LIST }
                        "p", "div", "tr", "section", "article", "table", "br" -> if (inBody) flush()
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (inBody && skipDepth == 0) {
                    buf.append(parser.text)
                }
                XmlPullParser.END_TAG -> {
                    val name = localName(parser)
                    if (skipDepth > 0) {
                        skipDepth--
                    } else if (inBody && name in setOf(
                            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "tr",
                            "blockquote", "pre", "code", "section", "article", "table"
                        )
                    ) {
                        flush()
                    }
                }
            }
            parser.next()
        }
        flush()
        return out
    }

    private fun parseXhtmlLoose(raw: String): List<Block> {
        val cleaned = sanitizeEntities(
            tagRegex.replace(
                blockEndRegex.replace(
                    brRegex.replace(scriptRegex.replace(raw, ""), "\n"),
                    "\n\n"
                ), ""
            )
        )
        val texts = cleaned.split(Regex("\\n\\s*\\n"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        return renumber(texts.map { Block.Text(0, it) })
    }

    private fun renumber(blocks: List<Block>): List<Block> = blocks.mapIndexed { index, block ->
        when (block) {
            is Block.Text -> block.copy(index = index)
            is Block.Image -> block.copy(index = index)
        }
    }

    // ------------------------------------------------------------------ 图片

    fun loadImage(file: File, zipPath: String): Bitmap? = runCatching {
        ZipFile(file).use { zip ->
            val entry = findEntry(zip, zipPath) ?: return null
            zip.getInputStream(entry).use { BitmapFactory.decodeStream(it) }
        }
    }.getOrNull()

    fun extractCover(file: File, s: EpubStructure): Bitmap? =
        s.coverHref?.let { loadImage(file, it) }
}
