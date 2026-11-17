package com.latiao.reader.ui.shelf

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.latiao.reader.ReaderApplication
import com.latiao.reader.data.repo.BookRepository
import com.latiao.reader.model.Book
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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

    val books: StateFlow<List<Book>> =
        repository.books.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    var showSettings by mutableStateOf(false)
        private set

    var importState by mutableStateOf(ImportState())
        private set

    var toastMessage by mutableStateOf<String?>(null)
        private set

    fun openSettings() { showSettings = true }
    fun closeSettings() { showSettings = false }

    fun consumeToast() { toastMessage = null }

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
            toastMessage = "已删除《${book.title}》"
        }
    }

    fun jumpToLast(): Book? = books.value.firstOrNull { it.lastReadAt > 0 }
        ?: books.value.firstOrNull()
}
