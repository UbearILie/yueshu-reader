package com.latiao.reader.data.repo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.latiao.reader.data.db.AppDatabase
import com.latiao.reader.data.db.BookDao
import com.latiao.reader.data.db.BookEntity
import com.latiao.reader.data.db.BookmarkDao
import com.latiao.reader.data.db.BookmarkEntity
import com.latiao.reader.data.db.NoteDao
import com.latiao.reader.data.db.NoteEntity
import com.latiao.reader.data.db.toEntity
import com.latiao.reader.data.db.toModel
import com.latiao.reader.data.parser.EpubParser
import com.latiao.reader.data.parser.MdParser
import com.latiao.reader.data.parser.PdfDocument
import com.latiao.reader.data.parser.TxtParser
import com.latiao.reader.model.Book
import com.latiao.reader.model.BookType
import com.latiao.reader.model.ChapterContent
import com.latiao.reader.model.Locator
import com.latiao.reader.model.TocEntry
import com.latiao.reader.util.FileUtils
import com.latiao.reader.util.ReadingProgressStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import android.content.SharedPreferences

/** 书架 / 阅读内容的唯一入口。所有磁盘与数据库操作都切换至 Dispatchers.IO。 */
class BookRepository(context: Context) {

    private val appContext = context.applicationContext
    private val db = AppDatabase.get(appContext)
    private val bookDao: BookDao = db.bookDao()
    private val bookmarkDao: BookmarkDao = db.bookmarkDao()
    private val noteDao: NoteDao = db.noteDao()

    private val epubCache = HashMap<Long, EpubParser.EpubStructure>()
    private val tocCache = HashMap<Long, List<TocEntry>>()
    private val txtCache = HashMap<Long, TxtParser.TxtContent>()
    private val mdCache = HashMap<Long, MdParser.MdContent>()
    private val chapterCache = HashMap<Long, ChapterContent>()
    private val cacheMutex = Mutex()
    /** 进度即时镜像：独立于 Room，不升版本、不新增实体字段 */
    private val progressStore = ReadingProgressStore(appContext)

    /** 旧版生成的假封面识别结果（只存 SharedPreferences，不升 Room、不改实体字段） */
    private val coverFlags: SharedPreferences =
        appContext.getSharedPreferences("reader_cover_flags", Context.MODE_PRIVATE)

    /**
     * 给实体标注 coverGenerated：旧的 generateCover 生成封面（360×520 且与重新生成的位图逐像素一致）
     * 与无封面书都归为「无真实封面」，磁贴层会画纯色文字磁贴；新导入无封面不再生成封面文件。
     * 结果缓存进 SharedPreferences；新书首次出现时在 IO 线程比对一次。
     */
    private fun classifyCovers(entities: List<BookEntity>): Set<Long> {
        val checked = coverFlags.getStringSet("checked", emptySet())?.toMutableSet() ?: mutableSetOf()
        val generated = coverFlags.getStringSet("generated", emptySet())?.toMutableSet() ?: mutableSetOf()
        var dirty = false
        for (e in entities) {
            val key = e.id.toString()
            if (key in checked) continue
            dirty = true
            checked.add(key)
            val path = e.coverPath
            if (path.isNullOrBlank()) {
                generated.add(key)
                continue
            }
            var isGen = false
            try {
                val bmp = BitmapFactory.decodeFile(path)
                if (bmp == null) {
                    isGen = true
                } else if (bmp.width == 360 && bmp.height == 520) {
                    val type = runCatching { BookType.valueOf(e.type) }.getOrDefault(BookType.EPUB)
                    val probe = FileUtils.generateCover(e.title, e.author, type)
                    isGen = probe.sameAs(bmp)
                    if (!probe.isRecycled) probe.recycle()
                }
                if (bmp != null && !bmp.isRecycled) bmp.recycle()
            } catch (_: Throwable) {
                // 文件损坏或不可读时按无真实封面处理
                isGen = true
            }
            if (isGen) generated.add(key) else generated.remove(key)
        }
        if (dirty) {
            coverFlags.edit()
                .putStringSet("checked", checked)
                .putStringSet("generated", generated)
                .apply()
        }
        return generated.mapNotNull { it.toLongOrNull() }.toSet()
    }

    val books: Flow<List<Book>> = bookDao.observeAll().map { entities ->
        val gen = classifyCovers(entities)
        entities.map { it.toModel().copy(coverGenerated = it.id in gen) }
    }.flowOn(Dispatchers.IO)

    // ------------------------------------------------------------------ 书架

    suspend fun getBook(id: Long): Book? = withContext(Dispatchers.IO) {
        bookDao.getById(id)?.toModel()
    }

    suspend fun lastReadBook(): Book? = withContext(Dispatchers.IO) {
        bookDao.getLastRead()?.toModel()
    }

    suspend fun importBook(uri: Uri, mime: String?, name: String? = null): Book? =
        withContext(Dispatchers.IO) {
            val displayName = FileUtils.queryDisplayName(appContext.contentResolver, uri) ?: name
            val type = FileUtils.typeOf(displayName, mime)
                ?: throw IllegalArgumentException("只支持 EPUB / PDF / TXT / MD")
            val file = FileUtils.copyToInternal(appContext, uri, type.name.lowercase(Locale.ROOT))
            var title = displayName?.substringBeforeLast('.') ?: file.nameWithoutExtension
            var author = ""
            var cover: Bitmap? = null
            when (type) {
                BookType.EPUB -> {
                    val structure = EpubParser.parseStructure(file)
                    if (structure.title.isNotBlank()) title = structure.title
                    author = structure.author
                    cover = EpubParser.extractCover(file, structure)
                }
                BookType.PDF -> {
                    runCatching {
                        val pdf = PdfDocument(file)
                        cover = pdf.renderPage(0, 480)
                        pdf.close()
                    }
                }
                BookType.TXT -> Unit
                BookType.MD -> {
                    val mdTitle = MdParser.parse(file).title
                    if (mdTitle.isNotBlank()) title = mdTitle
                }
            }
            register(file, type, title, author, cover)
        }

    suspend fun importDownloaded(
        file: File,
        type: BookType,
        title: String,
        author: String?,
        cover: Bitmap?
    ): Book? = withContext(Dispatchers.IO) {
        register(file, type, title, author.orEmpty(), cover)
    }

    private suspend fun register(
        file: File,
        type: BookType,
        title: String,
        author: String,
        cover: Bitmap?
    ): Book = withContext(Dispatchers.IO) {
        val entity = Book(
            title = title,
            author = author,
            type = type,
            filePath = file.absolutePath
        ).toEntity()
        val id = bookDao.insert(entity)
        // 没有真实封面就留空，磁贴层画纯色文字磁贴，不再生成带书名的假封面（避免与磁贴文字重叠）
        val saved = if (cover != null) {
            val coverPath = FileUtils.saveCover(appContext, id, cover)
            entity.copy(id = id, coverPath = coverPath)
        } else {
            entity.copy(id = id, coverPath = null)
        }
        bookDao.update(saved)
        saved.toModel()
    }

    /**
     * 把 assets/guide_android.md 作为一本书放进书架。
     * - 首次启动：走 register() 常规导入路径，用 SharedPreferences 标记防止重复建书；
     *   用户之后把说明移出书架，也不会再被加回来。
     * - 之后的每次启动：若说明文案随版本更新过，就**只覆盖同名文件的内容**。
     *   书 id、书签、笔记、阅读进度全部保留，且不重新入库。
     *   （v1.8.0 底部导航改版后，老用户书架里那份「右上角四图标」的旧说明必须同步更新。）
     * 全程不改动 Room 任何实体或版本。
     */
    suspend fun ensureBuiltinGuide(): Boolean = withContext(Dispatchers.IO) {
        val sp = appContext.getSharedPreferences("reader_builtin", Context.MODE_PRIVATE)
        try {
            val text = appContext.assets.open("guide_android.md")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val file = File(FileUtils.booksDir(appContext), "builtin_guide_android.md")
            if (!sp.getBoolean(KEY_GUIDE, false)) {
                file.writeText(text, Charsets.UTF_8)
                register(file, BookType.MD, "阅书 Reader 使用说明（安卓版）", "阅书 Reader", null)
                sp.edit().putBoolean(KEY_GUIDE, true).apply()
                return@withContext true
            }
            if (!file.exists() || file.readText(Charsets.UTF_8) != text) {
                file.writeText(text, Charsets.UTF_8)
                return@withContext true
            }
            false
        } catch (e: Exception) {
            android.util.Log.w("BookRepository", "内置说明注入失败", e)
            false
        }
    }

    suspend fun deleteBook(book: Book): Unit = withContext(Dispatchers.IO) {
        bookDao.deleteById(book.id)
        bookmarkDao.deleteByBook(book.id)
        noteDao.deleteByBook(book.id)
        FileUtils.deleteQuietly(File(book.filePath))
        book.coverPath?.let { FileUtils.deleteQuietly(File(it)) }
        progressStore.clear(book.id)
        cacheMutex.withLock {
            epubCache.remove(book.id)
            tocCache.remove(book.id)
            txtCache.remove(book.id)
            mdCache.remove(book.id)
            chapterCache.keys.removeAll { it / 1_000_000L == book.id }
        }
    }

    // ------------------------------------------------------------------ 目录 / 正文（带缓存）

    private suspend fun epubStructure(book: Book): EpubParser.EpubStructure =
        cacheMutex.withLock { epubCache[book.id] } ?: withContext(Dispatchers.IO) {
            val parsed = EpubParser.parseStructure(File(book.filePath))
            cacheMutex.withLock { epubCache[book.id] = parsed }
            parsed
        }

    private suspend fun txtContent(book: Book): TxtParser.TxtContent =
        cacheMutex.withLock { txtCache[book.id] } ?: withContext(Dispatchers.IO) {
            val parsed = TxtParser.parse(File(book.filePath))
            cacheMutex.withLock { txtCache[book.id] = parsed }
            parsed
        }

    private suspend fun mdContent(book: Book): MdParser.MdContent =
        cacheMutex.withLock { mdCache[book.id] } ?: withContext(Dispatchers.IO) {
            val parsed = MdParser.parse(File(book.filePath))
            cacheMutex.withLock { mdCache[book.id] = parsed }
            parsed
        }

    suspend fun loadToc(book: Book): List<TocEntry> = withContext(Dispatchers.IO) {
        cacheMutex.withLock { tocCache[book.id] }?.let { return@withContext it }
        val toc = when (book.type) {
            BookType.EPUB -> epubStructure(book).toc
            BookType.TXT -> txtContent(book).toc
            BookType.MD -> mdContent(book).toc
            BookType.PDF -> emptyList()
        }
        cacheMutex.withLock { tocCache[book.id] = toc }
        toc
    }

    suspend fun chapterCount(book: Book): Int = withContext(Dispatchers.IO) {
        when (book.type) {
            BookType.EPUB -> epubStructure(book).spine.size
            BookType.TXT, BookType.MD -> 1
            BookType.PDF -> 0
        }
    }

    suspend fun loadChapter(book: Book, index: Int): ChapterContent = withContext(Dispatchers.IO) {
        val key = book.id * 1_000_000L + index
        cacheMutex.withLock { chapterCache[key] }?.let { return@withContext it }
        val content = when (book.type) {
            BookType.EPUB -> EpubParser.loadChapter(File(book.filePath), epubStructure(book), index)
            BookType.TXT -> TxtParser.toChapter(txtContent(book))
            BookType.MD -> MdParser.toChapter(mdContent(book))
            BookType.PDF -> ChapterContent(index, "", "", emptyList())
        }
        cacheMutex.withLock { chapterCache[key] = content }
        content
    }

    suspend fun loadEpubImage(book: Book, zipPath: String): Bitmap? = withContext(Dispatchers.IO) {
        EpubParser.loadImage(File(book.filePath), zipPath)
    }

    fun openPdf(book: Book): PdfDocument = PdfDocument(File(book.filePath))

    // ------------------------------------------------------------------ 进度

    /**
     * 恢复时取「较新的一份」：Room 主存储 vs 即时镜像。
     * 镜像比 Room 新，说明上次退出时 Room 的异步写入没赶上（协程被取消 / 进程被回收），
     * 这时以镜像为准，并立刻回写 Room，让两份存储重新对齐。
     * 老版本没有镜像文件时返回 Room 的值，完全兼容。
     */
    suspend fun resolveProgress(book: Book): Locator = withContext(Dispatchers.IO) {
        val room = Locator(
            chapterIndex = book.chapterIndex,
            blockIndex = book.blockIndex,
            pageIndex = book.pageIndex,
            ratio = book.ratio
        )
        val mirror = progressStore.load(book.id)
        if (mirror != null && mirror.isMeaningful() && mirror.savedAt > book.lastReadAt) {
            saveProgress(book.id, mirror.locator)
            mirror.locator
        } else {
            room
        }
    }

    /** 每次滚动即时写内存镜像：同步调用、不依赖协程作用域，退出 / 杀进程也不丢。 */
    fun saveProgressImmediate(id: Long, locator: Locator) {
        runCatching { progressStore.save(id, locator) }
    }

    /** 退出 / 切后台时把镜像强制同步刷盘。 */
    fun flushProgress() {
        runCatching { progressStore.flush() }
    }

    /** 主存储与即时镜像一起写，时间戳共用同一个值，便于下次启动做新旧仲裁。 */
    suspend fun saveProgress(id: Long, locator: Locator): Unit = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        progressStore.save(id, locator, now)
        bookDao.updateProgress(
            id,
            locator.chapterIndex,
            locator.blockIndex,
            locator.pageIndex,
            locator.ratio,
            now
        )
    }

    // ------------------------------------------------------------------ 书签

    suspend fun addBookmark(bookId: Long, locator: Locator, excerpt: String): Boolean =
        withContext(Dispatchers.IO) {
            if (bookmarkDao.countSame(
                    bookId, locator.chapterIndex, locator.blockIndex, locator.pageIndex
                ) > 0
            ) {
                return@withContext false
            }
            bookmarkDao.insert(
                BookmarkEntity(
                    bookId = bookId,
                    chapterIndex = locator.chapterIndex,
                    blockIndex = locator.blockIndex,
                    pageIndex = locator.pageIndex,
                    chapterTitle = locator.chapterTitle,
                    excerpt = excerpt
                )
            )
            true
        }

    suspend fun deleteBookmark(id: Long): Unit = withContext(Dispatchers.IO) {
        bookmarkDao.deleteById(id)
    }

    fun bookmarks(bookId: Long): Flow<List<BookmarkEntity>> = bookmarkDao.observeByBook(bookId)

    fun allBookmarks(): Flow<List<BookmarkEntity>> = bookmarkDao.observeAll()

    // ------------------------------------------------------------------ 笔记

    suspend fun addNote(bookId: Long, locator: Locator, quote: String, content: String): Long =
        withContext(Dispatchers.IO) {
            noteDao.insert(
                NoteEntity(
                    bookId = bookId,
                    chapterIndex = locator.chapterIndex,
                    blockIndex = locator.blockIndex,
                    pageIndex = locator.pageIndex,
                    chapterTitle = locator.chapterTitle,
                    quote = quote,
                    content = content
                )
            )
        }

    suspend fun updateNote(n: NoteEntity): Unit = withContext(Dispatchers.IO) {
        noteDao.update(n)
    }

    suspend fun deleteNote(n: NoteEntity): Unit = withContext(Dispatchers.IO) {
        noteDao.delete(n)
    }

    fun notes(bookId: Long): Flow<List<NoteEntity>> = noteDao.observeByBook(bookId)

    fun allNotes(): Flow<List<NoteEntity>> = noteDao.observeAll()

    private companion object {
        const val KEY_GUIDE = "guide_android_v1"
    }
}
