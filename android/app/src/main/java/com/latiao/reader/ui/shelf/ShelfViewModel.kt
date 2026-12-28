package com.latiao.reader.ui.shelf

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.latiao.reader.ReaderApplication
import com.latiao.reader.data.collections.CollectionItem
import com.latiao.reader.data.collections.CollectionsState
import com.latiao.reader.data.collections.CollectionsStore
import com.latiao.reader.data.collections.deleteCollectionCover
import com.latiao.reader.data.repo.BookRepository
import com.latiao.reader.model.Book
import com.latiao.reader.util.ReaderPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ImportState(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val error: String? = null
)

class ShelfViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ReaderApplication
    private val repository: BookRepository = app.repository
    private val collections: CollectionsStore = app.collections

    val books: StateFlow<List<Book>> =
        repository.books.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 界面偏好（动态磁贴开关等） */
    val prefs: StateFlow<ReaderPrefs> = app.settings.prefs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReaderPrefs())

    /** 合集全量状态（书单 / 书籍归属变化时驱动界面重组） */
    val collectionsState: StateFlow<CollectionsState> = app.collections.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CollectionsState())

    /** 书单（books 合集，与 RSS 分类共用一套模型） */
    val booklists: StateFlow<List<CollectionItem>> = app.collections.state
        .map { st -> st.collections.filter { it.kind == CollectionsStore.KIND_BOOKS }.sortedBy { it.order } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedBooklist = MutableStateFlow<String?>(null)
    val selectedBooklist: StateFlow<String?> = _selectedBooklist.asStateFlow()

    /** 当前显示的书籍：全部藏书或某个书单（删掉的书单自动回到全部） */
    val visibleBooks: StateFlow<List<Book>> = combine(
        books, app.collections.state, _selectedBooklist
    ) { list, st, sel ->
        val valid = sel != null && st.collections.any { it.id == sel && it.kind == CollectionsStore.KIND_BOOKS }
        if (!valid) list
        else list.filter { b -> (st.bookLinks[b.id.toString()] ?: emptyList()).contains(sel) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    var showSettings by mutableStateOf(false)
        private set

    var importState by mutableStateOf(ImportState())
        private set

    var toastMessage by mutableStateOf<String?>(null)
        private set

    fun openSettings() { showSettings = true }
    fun closeSettings() { showSettings = false }

    fun consumeToast() { toastMessage = null }

    // ------------------------------------------------------------ 书单
    fun selectBooklist(id: String?) {
        _selectedBooklist.value = id
    }

    /** 若当前选中的书单已被删除，回到全部藏书（界面刷新时兜底） */
    fun ensureSelectionValid() {
        val sel = _selectedBooklist.value ?: return
        if (collections.collection(sel)?.kind != CollectionsStore.KIND_BOOKS) _selectedBooklist.value = null
    }

    fun addBooklist(name: String, note: String = "", cover: String = "", color: String? = null): CollectionItem? {
        val item = collections.add(CollectionsStore.KIND_BOOKS, name, note, cover, color)
        toastMessage = if (item != null) "已新建书单「${item.name}」" else "书单名不能为空、不能与已有书单重复"
        return item
    }

    fun updateBooklist(id: String, name: String, note: String, cover: String, color: String) {
        val old = collections.collection(id)
        val ok = collections.update(id, name = name, note = note, cover = cover, color = color)
        if (ok && old != null && old.cover != cover) deleteCollectionCover(old.cover)
        toastMessage = if (ok) "已保存" else "保存失败：书单名为空或与其他书单重名"
    }

    fun removeBooklist(id: String) {
        val old = collections.collection(id)
        val ok = collections.remove(id)
        if (ok) {
            deleteCollectionCover(old?.cover)
            if (_selectedBooklist.value == id) _selectedBooklist.value = null
        }
        toastMessage = if (ok) "已删除书单，书没有被删除" else "删除失败"
    }

    fun moveBooklist(id: String, dir: Int) { collections.move(id, dir) }

    fun toggleBookInBooklist(bookId: Long, booklistId: String) {
        collections.toggleLink(CollectionsStore.KIND_BOOKS, bookId.toString(), booklistId)
    }

    fun bookCollectionIds(bookId: Long): List<String> = collections.bookLinksOf(bookId)

    // ------------------------------------------------------------ 导入 / 删除
    fun importFiles(uris: List<Uri>, mimes: Map<Uri, String> = emptyMap()) {
        if (uris.isEmpty()) return
        importState = ImportState(running = true, total = uris.size)
        viewModelScope.launch {
            var done = 0
            var error: String? = null
            for (uri in uris) {
                val result = runCatching { repository.importBook(uri, mimes[uri]) }
                if (result.isSuccess) done++ else error = result.exceptionOrNull()?.message
            }
            importState = ImportState(running = false, done = done, total = uris.size, error = error)
            toastMessage = if (error == null) "已导入 $done 本" else "导入完成：$done 成功，$error"
        }
    }

    fun importPending() {
        val uri = app.pendingImport ?: return
        app.pendingImport = null
        importFiles(listOf(uri))
    }

    fun deleteBook(book: Book) {
        viewModelScope.launch {
            repository.deleteBook(book)
            collections.forgetBook(book.id)
            toastMessage = "已删除《${book.title}》"
        }
    }

    fun jumpToLast(): Book? = books.value.firstOrNull { it.lastReadAt > 0 }
        ?: books.value.firstOrNull()
}
