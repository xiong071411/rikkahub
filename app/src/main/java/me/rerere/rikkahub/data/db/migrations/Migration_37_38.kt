package me.rerere.rikkahub.data.db.migrations

import android.util.Log
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import me.rerere.rikkahub.data.db.DatabaseMigrationTracker

private const val TAG = "Migration_37_38"

/**
 * 为 study_qa_link 增量补充离线同步与会话绑定字段（Room v37 -> v38）：
 * - syncState: 0=已同步，1=待补推，避免刷新资料包时丢失尚未上传成功的离线答疑记录；
 * - bindDefaultConversation: 区分是否绑定默认答疑会话（新开独立会话置为 0）；
 * - subject: 持久化所属学科，供离线队列补推时完整携带学科信息。
 */
val Migration_37_38 = object : Migration(37, 38) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Log.i(TAG, "migrate: start migrate from 37 to 38 (study_qa_link sync queue)")
        DatabaseMigrationTracker.onMigrationStart(37, 38)
        try {
            if (!hasColumn(db, "study_qa_link", "syncState")) {
                db.execSQL(
                    "ALTER TABLE `study_qa_link` ADD COLUMN `syncState` INTEGER NOT NULL DEFAULT 0",
                )
            }
            if (!hasColumn(db, "study_qa_link", "bindDefaultConversation")) {
                db.execSQL(
                    "ALTER TABLE `study_qa_link` ADD COLUMN `bindDefaultConversation` INTEGER NOT NULL DEFAULT 1",
                )
            }
            if (!hasColumn(db, "study_qa_link", "subject")) {
                db.execSQL(
                    "ALTER TABLE `study_qa_link` ADD COLUMN `subject` TEXT NOT NULL DEFAULT ''",
                )
            }
            Log.i(TAG, "migrate: migrate from 37 to 38 success")
        } finally {
            DatabaseMigrationTracker.onMigrationEnd()
        }
    }

    private fun hasColumn(db: SupportSQLiteDatabase, table: String, column: String): Boolean =
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIndex >= 0 && cursor.getString(nameIndex) == column) {
                    return@use true
                }
            }
            false
        }
}
