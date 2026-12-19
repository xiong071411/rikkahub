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

    @Query("SELECT * FROM study_pack WHERE id = :packId")
    suspend fun getPackById(packId: String): StudyPackEntity?

    @Query("SELECT * FROM study_pack WHERE id = :packId")
    fun observePackById(packId: String): Flow<StudyPackEntity?>

    @Query("SELECT * FROM study_pack")
    suspend fun getAllPacks(): List<StudyPackEntity>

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

    @Query("SELECT * FROM study_qa_link WHERE conversationId = :conversationId")
    suspend fun getQaLinksByConversation(conversationId: String): List<StudyQaLinkEntity>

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

    @Query("SELECT COUNT(*) FROM study_qa_link WHERE packId = :packId AND EXISTS (SELECT 1 FROM ConversationEntity c WHERE c.id = study_qa_link.conversationId)")
    suspend fun countActiveQaLinksByPack(packId: String): Int

    @Query(
        """
        SELECT b.* FROM study_block b
        LEFT JOIN study_node n ON n.id = b.nodeId
        WHERE b.title LIKE '%' || :query || '%'
           OR b.plainText LIKE '%' || :query || '%'
           OR b.contentMd LIKE '%' || :query || '%'
           OR COALESCE(n.title, '') LIKE '%' || :query || '%'
        ORDER BY b.updatedAt DESC
        LIMIT :limit
        """,
    )
    suspend fun searchBlocksLocal(query: String, limit: Int = 40): List<StudyBlockEntity>

    /**
     * 原子替换某期资料包的结构、内容块与远端答疑标记，确保云端已清理的失效标记同步移除。
     */
    @Transaction
    suspend fun replacePackBundle(
        pack: StudyPackEntity,
        nodes: List<StudyNodeEntity>,
        blocks: List<StudyBlockEntity>,
        assets: List<StudyBlockAssetEntity>,
        remoteQaLinks: List<StudyQaLinkEntity>,
    ) {
        upsertPack(pack)
        deleteNodesByPack(pack.id)
        deleteBlocksByPack(pack.id)
        deleteAssetsByPack(pack.id)
        deleteQaLinksByPack(pack.id)
        if (nodes.isNotEmpty()) insertNodes(nodes)
        if (blocks.isNotEmpty()) insertBlocks(blocks)
        if (assets.isNotEmpty()) insertAssets(assets)
        if (remoteQaLinks.isNotEmpty()) upsertQaLinks(remoteQaLinks)
    }
}
