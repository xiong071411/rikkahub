package me.rerere.rikkahub.data.db.migrations

import android.util.Log
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import me.rerere.rikkahub.data.db.DatabaseMigrationTracker

private const val TAG = "Migration_36_37"

/**
 * 新增学习模式「资料中心」离线缓存表与索引（study_pack / study_node / study_block / study_block_asset / study_qa_link）。
 * 所有列名、类型、非空约束与索引名严格匹配 StudyEntities.kt。
 */
val Migration_36_37 = object : Migration(36, 37) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Log.i(TAG, "migrate: start migrate from 36 to 37 (study hub cache)")
        DatabaseMigrationTracker.onMigrationStart(36, 37)
        try {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `study_pack` (
                    `id` TEXT NOT NULL,
                    `assistantId` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `subtitle` TEXT NOT NULL,
                    `periodStart` TEXT NOT NULL,
                    `periodEnd` TEXT NOT NULL,
                    `subjectsJson` TEXT NOT NULL,
                    `tagsJson` TEXT NOT NULL,
                    `defaultConversationId` TEXT NOT NULL,
                    `subjectConversationsJson` TEXT NOT NULL,
                    `revision` INTEGER NOT NULL,
                    `nodeCount` INTEGER NOT NULL,
                    `qaCount` INTEGER NOT NULL,
                    `assetCount` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    `cachedRevision` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `study_node` (
                    `id` TEXT NOT NULL,
                    `packId` TEXT NOT NULL,
                    `parentId` TEXT NOT NULL,
                    `nodeType` TEXT NOT NULL,
                    `subject` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `subtitle` TEXT NOT NULL,
                    `summary` TEXT NOT NULL,
                    `sortOrder` INTEGER NOT NULL,
                    `depth` INTEGER NOT NULL,
                    `metaJson` TEXT NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_study_node_pack` ON `study_node` (`packId`, `parentId`, `sortOrder`)",
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `study_block` (
                    `id` TEXT NOT NULL,
                    `packId` TEXT NOT NULL,
                    `nodeId` TEXT NOT NULL,
                    `blockType` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `contentMd` TEXT NOT NULL,
                    `plainText` TEXT NOT NULL,
                    `sortOrder` INTEGER NOT NULL,
                    `metaJson` TEXT NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_study_block_node` ON `study_block` (`nodeId`, `sortOrder`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_study_block_pack` ON `study_block` (`packId`)",
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `study_block_asset` (
                    `id` TEXT NOT NULL,
                    `packId` TEXT NOT NULL,
                    `nodeId` TEXT NOT NULL,
                    `blockId` TEXT NOT NULL,
                    `assetId` TEXT NOT NULL,
                    `sha256` TEXT NOT NULL,
                    `relPath` TEXT NOT NULL,
                    `assetKind` TEXT NOT NULL,
                    `mimeType` TEXT NOT NULL,
                    `width` INTEGER NOT NULL,
                    `height` INTEGER NOT NULL,
                    `relation` TEXT NOT NULL,
                    `caption` TEXT NOT NULL,
                    `humanLoc` TEXT NOT NULL,
                    `sortOrder` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_study_asset_node` ON `study_block_asset` (`nodeId`, `blockId`, `sortOrder`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_study_asset_pack` ON `study_block_asset` (`packId`)",
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `study_qa_link` (
                    `id` TEXT NOT NULL,
                    `packId` TEXT NOT NULL,
                    `nodeId` TEXT NOT NULL,
                    `blockId` TEXT NOT NULL,
                    `conversationId` TEXT NOT NULL,
                    `messageId` TEXT NOT NULL,
                    `nodeMsgId` TEXT NOT NULL,
                    `quoteText` TEXT NOT NULL,
                    `titlePath` TEXT NOT NULL,
                    `questionPreview` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_study_qa_node` ON `study_qa_link` (`packId`, `nodeId`, `blockId`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `idx_study_qa_conv` ON `study_qa_link` (`conversationId`, `createdAt`)",
            )
            Log.i(TAG, "migrate: migrate from 36 to 37 success")
        } finally {
            DatabaseMigrationTracker.onMigrationEnd()
        }
    }
}
