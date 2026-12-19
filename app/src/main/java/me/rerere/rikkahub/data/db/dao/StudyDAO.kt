package me.rerere.rikkahub.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.data.db.entity.StudyPackEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity

@Dao
interface StudyDAO {
    @Query("SELECT * FROM study_pack ORDER BY periodEnd DESC, updatedAt DESC")
    fun observeAllPacks(): Flow<List<StudyPackEntity>>

    @Query("SELECT * FROM study_pack WHERE assistantId = :assistantId OR assistantId = '' ORDER BY periodEnd DESC, updatedAt DESC")
    fun observePacksForAssistant(assistantId: String): Flow<List<StudyPackEntity>>

    @Query("SELECT * FROM study_pack WHERE assistantId = :assistantId OR assistantId = '' ORDER BY periodEnd DESC, updatedAt DESC")
    suspend fun getPacksForAssistant(assistantId: String): List<StudyPackEntity>

    @Query("SELECT * FROM study_pack WHERE id = :packId")
    suspend fun getPackById(packId: String): StudyPackEntity?

    @Query("SELECT * FROM study_pack WHERE id = :packId")
    fun observePackById(packId: String): Flow<StudyPackEntity?>

    @Query("SELECT * FROM study_pack")
    suspend fun getAllPacks(): List<StudyPackEntity>

    @Query("SELECT COUNT(*) FROM study_pack")
    suspend fun countAllPacks(): Int

    @Query("SELECT COUNT(*) FROM study_pack WHERE assistantId = :assistantId OR assistantId = ''")
    suspend fun countPacksForAssistant(assistantId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPack(pack: StudyPackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPacks(packs: List<StudyPackEntity>)

    @Query("DELETE FROM study_pack WHERE id = :packId")
    suspend fun deletePackById(packId: String)

    @Query("SELECT * FROM study_node WHERE packId = :packId ORDER BY sortOrder ASC, id ASC")
    fun observeNodesByPack(packId: String): Flow<List<StudyNodeEntity>>

    @Query("SELECT * FROM study_node WHERE packId = :packId ORDER BY sortOrder ASC, id ASC")
    suspend fun getNodesByPack(packId: String): List<StudyNodeEntity>

    @Query("SELECT * FROM study_node WHERE id = :nodeId")
    suspend fun getNodeById(nodeId: String): StudyNodeEntity?

    @Query("DELETE FROM study_node WHERE packId = :packId")
    suspend fun deleteNodesByPack(packId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNodes(nodes: List<StudyNodeEntity>)

    @Query("SELECT * FROM study_block WHERE nodeId = :nodeId ORDER BY sortOrder ASC, id ASC")
    fun observeBlocksByNode(nodeId: String): Flow<List<StudyBlockEntity>>

    @Query("SELECT * FROM study_block WHERE nodeId = :nodeId ORDER BY sortOrder ASC, id ASC")
    suspend fun getBlocksByNode(nodeId: String): List<StudyBlockEntity>

    @Query("SELECT * FROM study_block WHERE id = :blockId")
    suspend fun getBlockById(blockId: String): StudyBlockEntity?

    @Query("DELETE FROM study_block WHERE packId = :packId")
    suspend fun deleteBlocksByPack(packId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlocks(blocks: List<StudyBlockEntity>)

    @Query("SELECT * FROM study_block_asset WHERE packId = :packId ORDER BY sortOrder ASC, id ASC")
    fun observeAssetsByPack(packId: String): Flow<List<StudyBlockAssetEntity>>

    @Query("SELECT * FROM study_block_asset WHERE nodeId = :nodeId ORDER BY sortOrder ASC, id ASC")
    fun observeAssetsByNode(nodeId: String): Flow<List<StudyBlockAssetEntity>>

    @Query("SELECT * FROM study_block_asset WHERE nodeId = :nodeId ORDER BY sortOrder ASC, id ASC")
    suspend fun getAssetsByNode(nodeId: String): List<StudyBlockAssetEntity>

    @Query("SELECT * FROM study_block_asset WHERE blockId = :blockId ORDER BY sortOrder ASC, id ASC")
    suspend fun getAssetsByBlock(blockId: String): List<StudyBlockAssetEntity>

    @Query("SELECT * FROM study_block_asset WHERE packId = :packId ORDER BY sortOrder ASC, id ASC")
    suspend fun getAssetsByPack(packId: String): List<StudyBlockAssetEntity>

    @Query("SELECT * FROM study_block_asset WHERE assetId = :assetId LIMIT 1")
    suspend fun getAssetByAssetId(assetId: String): StudyBlockAssetEntity?

    @Query("DELETE FROM study_block_asset WHERE packId = :packId")
    suspend fun deleteAssetsByPack(packId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAssets(assets: List<StudyBlockAssetEntity>)

    // 仅展示所属会话仍存在的答疑标记：删除整个会话立即隐藏，若撤销恢复则无损还原
    @Query(
        """
        SELECT * FROM study_qa_link
        WHERE packId = :packId
          AND EXISTS (SELECT 1 FROM ConversationEntity c WHERE c.id = study_qa_link.conversationId)
        ORDER BY createdAt DESC
        """,
    )
    fun observeQaLinksByPack(packId: String): Flow<List<StudyQaLinkEntity>>

    @Query(
        """
        SELECT * FROM study_qa_link
        WHERE nodeId = :nodeId
          AND EXISTS (SELECT 1 FROM ConversationEntity c WHERE c.id = study_qa_link.conversationId)
        ORDER BY createdAt DESC
        """,
    )
    fun observeQaLinksByNode(nodeId: String): Flow<List<StudyQaLinkEntity>>

    @Query("SELECT * FROM study_qa_link WHERE conversationId = :conversationId ORDER BY createdAt DESC")
    fun observeQaLinksByConversation(conversationId: String): Flow<List<StudyQaLinkEntity>>

    @Query(
        """
        SELECT * FROM study_qa_link
        WHERE packId = :packId
          AND EXISTS (SELECT 1 FROM ConversationEntity c WHERE c.id = study_qa_link.conversationId)
        ORDER BY createdAt DESC
        LIMIT :limit
        """,
    )
    suspend fun getQaLinksByPack(packId: String, limit: Int = 30): List<StudyQaLinkEntity>

    @Query(
        """
        SELECT * FROM study_qa_link
        WHERE nodeId = :nodeId
          AND EXISTS (SELECT 1 FROM ConversationEntity c WHERE c.id = study_qa_link.conversationId)
        ORDER BY createdAt DESC
        LIMIT :limit
        """,
    )
    suspend fun getQaLinksByNode(nodeId: String, limit: Int = 30): List<StudyQaLinkEntity>

    @Query(
        """
        SELECT * FROM study_qa_link
        WHERE blockId = :blockId
          AND EXISTS (SELECT 1 FROM ConversationEntity c WHERE c.id = study_qa_link.conversationId)
        ORDER BY createdAt DESC
        LIMIT :limit
        """,
    )
    suspend fun getQaLinksByBlock(blockId: String, limit: Int = 30): List<StudyQaLinkEntity>

    @Query(
        """
        SELECT q.* FROM study_qa_link q
        INNER JOIN study_pack p ON p.id = q.packId
        WHERE (p.assistantId = :assistantId OR p.assistantId = '')
          AND EXISTS (SELECT 1 FROM ConversationEntity c WHERE c.id = q.conversationId)
        ORDER BY q.createdAt DESC
        LIMIT :limit
        """,
    )
    suspend fun getRecentQaLinksForAssistant(assistantId: String, limit: Int = 20): List<StudyQaLinkEntity>

    @Query("SELECT * FROM study_qa_link WHERE conversationId = :conversationId")
    suspend fun getQaLinksByConversation(conversationId: String): List<StudyQaLinkEntity>

    @Query("SELECT COUNT(*) FROM study_qa_link WHERE conversationId = :conversationId")
    suspend fun countQaLinksByConversation(conversationId: String): Int

    /** 查询所有尚未获得远端确认的本地答疑记录，按创建时间正序补推。 */
    @Query("SELECT * FROM study_qa_link WHERE syncState = 1 ORDER BY createdAt ASC")
    suspend fun getPendingQaLinks(): List<StudyQaLinkEntity>

    @Query("SELECT * FROM study_qa_link WHERE packId = :packId AND syncState = 1 ORDER BY createdAt ASC")
    suspend fun getPendingQaLinksByPack(packId: String): List<StudyQaLinkEntity>

    @Query("UPDATE study_qa_link SET syncState = 0 WHERE id = :linkId")
    suspend fun markQaLinkSynced(linkId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQaLink(link: StudyQaLinkEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQaLinks(links: List<StudyQaLinkEntity>)

    @Query("DELETE FROM study_qa_link WHERE id = :linkId")
    suspend fun deleteQaLinkById(linkId: String)

    @Query("DELETE FROM study_qa_link WHERE conversationId = :conversationId")
    suspend fun deleteQaLinksByConversation(conversationId: String)

    @Query("DELETE FROM study_qa_link WHERE packId = :packId")
    suspend fun deleteQaLinksByPack(packId: String)

    /** 刷新资料包时仅清理已同步的旧记录，避免覆盖或丢弃尚未推送成功的离线答疑记录。 */
    @Query("DELETE FROM study_qa_link WHERE packId = :packId AND syncState = 0")
    suspend fun deleteSyncedQaLinksByPack(packId: String)

    @Query("SELECT COUNT(*) FROM study_qa_link WHERE packId = :packId AND EXISTS (SELECT 1 FROM ConversationEntity c WHERE c.id = study_qa_link.conversationId)")
    suspend fun countActiveQaLinksByPack(packId: String): Int

    /**
     * 离线搜索关联 study_pack 强制校验助手与资料包边界，防止搜到其他助手或已下架资料残留。
     */
    @Query(
        """
        SELECT b.* FROM study_block b
        INNER JOIN study_pack p ON p.id = b.packId
        LEFT JOIN study_node n ON n.id = b.nodeId
        WHERE (:assistantId IS NULL OR :assistantId = '' OR p.assistantId = :assistantId OR p.assistantId = '')
          AND (:packId IS NULL OR :packId = '' OR b.packId = :packId)
          AND (:subject IS NULL OR :subject = '' OR n.subject = :subject)
          AND (
              b.title LIKE '%' || :query || '%'
              OR b.plainText LIKE '%' || :query || '%'
              OR b.contentMd LIKE '%' || :query || '%'
              OR COALESCE(n.title, '') LIKE '%' || :query || '%'
          )
        ORDER BY b.updatedAt DESC
        LIMIT :limit
        """,
    )
    suspend fun searchBlocksLocal(
        query: String,
        assistantId: String? = null,
        packId: String? = null,
        subject: String? = null,
        limit: Int = 40,
    ): List<StudyBlockEntity>

    /**
     * 事务级联删除已下架资料包及全部子表缓存，防止离线搜索命中有残余内容。
     */
    @Transaction
    suspend fun deletePackCascade(packId: String) {
        deletePackById(packId)
        deleteNodesByPack(packId)
        deleteBlocksByPack(packId)
        deleteAssetsByPack(packId)
        deleteQaLinksByPack(packId)
    }

    /**
     * 原子替换某期资料包的结构、内容块与已确认远端答疑标记，同时保留本地尚未上传成功的待补推记录。
     */
    @Transaction
    suspend fun replacePackBundle(
        pack: StudyPackEntity,
        nodes: List<StudyNodeEntity>,
        blocks: List<StudyBlockEntity>,
        assets: List<StudyBlockAssetEntity>,
        remoteQaLinks: List<StudyQaLinkEntity>,
    ) {
        val pendingLinks = getPendingQaLinksByPack(pack.id)
        val remoteIds = remoteQaLinks.mapTo(HashSet()) { it.id }
        val keepPendingCount = pendingLinks.count { it.id !in remoteIds }
        upsertPack(pack.copy(qaCount = maxOf(pack.qaCount, remoteQaLinks.size + keepPendingCount)))
        deleteNodesByPack(pack.id)
        deleteBlocksByPack(pack.id)
        deleteAssetsByPack(pack.id)
        deleteSyncedQaLinksByPack(pack.id)
        if (nodes.isNotEmpty()) insertNodes(nodes)
        if (blocks.isNotEmpty()) insertBlocks(blocks)
        if (assets.isNotEmpty()) insertAssets(assets)
        if (remoteQaLinks.isNotEmpty()) upsertQaLinks(remoteQaLinks)
    }
}
