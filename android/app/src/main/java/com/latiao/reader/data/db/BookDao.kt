package com.latiao.reader.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface BookDao {

    @Query("SELECT * FROM books ORDER BY lastReadAt DESC, addedAt DESC")
    fun observeAll(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun getById(id: Long): BookEntity?

    @Query("SELECT * FROM books ORDER BY lastReadAt DESC LIMIT 1")
    suspend fun getLastRead(): BookEntity?

    @Insert
    suspend fun insert(book: BookEntity): Long

    @Update
    suspend fun update(book: BookEntity)

    @Query(
        """UPDATE books SET chapterIndex = :chapterIndex, blockIndex = :blockIndex,
           pageIndex = :pageIndex, ratio = :ratio, lastReadAt = :lastReadAt WHERE id = :id"""
    )
    suspend fun updateProgress(
        id: Long,
        chapterIndex: Int,
        blockIndex: Int,
        pageIndex: Int,
        ratio: Float,
        lastReadAt: Long
    )

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun deleteById(id: Long)
}
