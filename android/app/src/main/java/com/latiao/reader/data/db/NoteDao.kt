package com.latiao.reader.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface NoteDao {

    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE bookId = :bookId ORDER BY chapterIndex, blockIndex, createdAt")
    fun observeByBook(bookId: Long): Flow<List<NoteEntity>>

    @Insert
    suspend fun insert(n: NoteEntity): Long

    @Update
    suspend fun update(n: NoteEntity)

    @Delete
    suspend fun delete(n: NoteEntity)

    @Query("DELETE FROM notes WHERE bookId = :bookId")
    suspend fun deleteByBook(bookId: Long)
}
