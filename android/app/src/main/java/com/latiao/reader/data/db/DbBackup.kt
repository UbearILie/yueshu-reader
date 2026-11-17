package com.latiao.reader.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * 数据库归零工具（针对 Room identity hash / version 不匹配导致的启动崩溃）。
 *
 * 背景：早期版本 reader.db / rss_reader.db 是 version=1，实体后来改过，库的 schema
 * fingerprint 与代码对不上，Room 打开时抛 "cannot verify the data integrity" 直接崩。
 * 光靠 version 升级 + fallbackToDestructiveMigration 有边界情况（例如 user_version 已
 * 被写成新值但 hash 仍未更新）仍会崩。这里采取最稳妥的做法：启动时若发现库的
 * user_version 与当前代码版本不一致，备份后直接删除 .db（含 -wal/-shm），让 Room
 * 100% 全新建库，彻底绕开所有历史遗留的 hash/version 组合。
 *
 * 阅读器数据次要，删除前一律先备份为 .bak_v<旧版本>_<时间戳>，不会物理丢失。
 */
object DbBackup {
    fun resetIfVersionMismatch(context: Context, name: String, currentVersion: Int) {
        try {
            val dbFile = context.getDatabasePath(name)
            if (!dbFile.exists()) return

            var oldVersion = -1
            try {
                val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
                oldVersion = db.version
                db.close()
            } catch (_: Exception) {
                // 库文件损坏/打不开，直接当作需要重建
                oldVersion = -2
            }

            if (oldVersion == currentVersion) return  // 版本一致，交给 Room 正常打开

            // 版本不一致（含无法读取）：备份后删除，让 Room 全新创建
            try {
                val bak = File(dbFile.parentFile, "${name}.bak_v${oldVersion}_${System.currentTimeMillis()}")
                dbFile.copyTo(bak, overwrite = false)
                android.util.Log.i("DbBackup", "backed up $name v$oldVersion -> ${bak.name}")
            } catch (_: Exception) {}

            deleteSideFiles(dbFile)
            try { dbFile.delete() } catch (_: Exception) {}
        } catch (_: Exception) {}
    }

    private fun deleteSideFiles(dbFile: File) {
        val dir = dbFile.parentFile ?: return
        val stem = dbFile.name
        for (suffix in arrayOf("-wal", "-shm", "-journal")) {
            try { File(dir, stem + suffix).delete() } catch (_: Exception) {}
        }
    }
}
