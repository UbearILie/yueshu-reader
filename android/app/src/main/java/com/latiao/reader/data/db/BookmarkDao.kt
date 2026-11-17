package com.latiao.reader.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface BookmarkDao {

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY chapterIndex, blockIndex, createdAt")
    fun observeByBook(bookId: Long): Flow<List<BookmarkEntity>>

    @Query(
        """SELECT COUNT(*) FROM bookmarks
           WHERE bookId = :bookId AND chapterIndex = :chapterIndex
             AND blockIndex = :blockIndex AND pageIndex = :pageIndex"""
    )
    suspend fun countSame(bookId: Long, chapterIndex: Int, blockIndex: Int, pageIndex: Int): Int

    @Insert
    suspend fun insert(b: BookmarkEntity): Long

    @Delete
    suspend fun delete(b: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM bookmarks WHERE bookId = :bookId")
    suspend fun deleteByBook(bookId: Long)
}
