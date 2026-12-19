package me.rerere.rikkahub.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 资料中心本地离线缓存表（Room v36 -> v37 新增）。
 * 所有字段均与 Migration_36_37 的 DDL 严格一一对应，不依赖破坏性迁移。
 */
@Entity(tableName = "study_pack")
data class StudyPackEntity(
    @PrimaryKey
    val id: String,
    val assistantId: String,
    val title: String,
    val subtitle: String,
    val periodStart: String,
    val periodEnd: String,
    val subjectsJson: String,
    val tagsJson: String,
    val defaultConversationId: String,
    val subjectConversationsJson: String,
    val revision: Long,
    val nodeCount: Int,
    val qaCount: Int,
    val assetCount: Int,
    val updatedAt: Long,
    val cachedRevision: Long,
)

@Entity(
    tableName = "study_node",
    indices = [
        Index(value = ["packId", "parentId", "sortOrder"], name = "idx_study_node_pack"),
    ],
)
data class StudyNodeEntity(
    @PrimaryKey
    val id: String,
    val packId: String,
    val parentId: String,
    val nodeType: String,
    val subject: String,
    val title: String,
    val subtitle: String,
    val summary: String,
    val sortOrder: Int,
    val depth: Int,
    val metaJson: String,
    val updatedAt: Long,
)

@Entity(
    tableName = "study_block",
    indices = [
        Index(value = ["nodeId", "sortOrder"], name = "idx_study_block_node"),
        Index(value = ["packId"], name = "idx_study_block_pack"),
    ],
)
data class StudyBlockEntity(
    @PrimaryKey
    val id: String,
    val packId: String,
    val nodeId: String,
    val blockType: String,
    val title: String,
    val contentMd: String,
    val plainText: String,
    val sortOrder: Int,
    val metaJson: String,
    val updatedAt: Long,
)

@Entity(
    tableName = "study_block_asset",
    indices = [
        Index(value = ["nodeId", "blockId", "sortOrder"], name = "idx_study_asset_node"),
        Index(value = ["packId"], name = "idx_study_asset_pack"),
    ],
)
data class StudyBlockAssetEntity(
    @PrimaryKey
    val id: String,
    val packId: String,
    val nodeId: String,
    val blockId: String,
    val assetId: String,
    val sha256: String,
    val relPath: String,
    val assetKind: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val relation: String,
    val caption: String,
    val humanLoc: String,
    val sortOrder: Int,
)

@Entity(
    tableName = "study_qa_link",
    indices = [
        Index(value = ["packId", "nodeId", "blockId"], name = "idx_study_qa_node"),
        Index(value = ["conversationId", "createdAt"], name = "idx_study_qa_conv"),
    ],
)
data class StudyQaLinkEntity(
    @PrimaryKey
    val id: String,
    val packId: String,
    val nodeId: String,
    val blockId: String,
    val conversationId: String,
    val messageId: String,
    val nodeMsgId: String,
    val quoteText: String,
    val titlePath: String,
    val questionPreview: String,
    val createdAt: Long,
    /** 同步状态：0 已确认同步，1 待补推至服务端（防止刷新资料包抹除离线答疑记录） */
    @ColumnInfo(defaultValue = "0")
    val syncState: Int = SYNC_SYNCED,
    /** 是否绑定本期/学科默认答疑会话；false 表示用户选择了独立会话 */
    @ColumnInfo(defaultValue = "1")
    val bindDefaultConversation: Boolean = true,
    /** 所属学科，供离线队列补推时精确回传学科绑定信息 */
    @ColumnInfo(defaultValue = "")
    val subject: String = "",
) {
    companion object {
        const val SYNC_SYNCED = 0
        const val SYNC_PENDING_PUSH = 1
    }
}
