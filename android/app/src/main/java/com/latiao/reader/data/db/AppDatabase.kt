package com.latiao.reader.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [BookEntity::class, BookmarkEntity::class, NoteEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun bookDao(): BookDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun noteDao(): NoteDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: run {
                    // 版本不一致时备份并删除旧库，让 Room 全新建库，彻底规避 identity hash 崩溃
                    DbBackup.resetIfVersionMismatch(context.applicationContext, "reader.db", 2)
                    Room.databaseBuilder(
                        context.applicationContext,
                        AppDatabase::class.java,
                        "reader.db"
                    ).fallbackToDestructiveMigration().build().also { instance = it }
                }
            }
    }
}
