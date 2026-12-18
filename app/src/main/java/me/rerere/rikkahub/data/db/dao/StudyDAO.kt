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

    @Query("SELECT * FROM study_qa_link WHERE packId = :packId ORDER BY createdAt DESC")
    fun observeQaLinksByPack(packId: String): Flow<List<StudyQaLinkEntity>>

    @Query("SELECT * FROM study_qa_link WHERE nodeId = :nodeId ORDER BY createdAt DESC")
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
     * 原子替换某期资料包的结构与内容块；保留本地既有答疑标记并合并远端标记。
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
        if (nodes.isNotEmpty()) insertNodes(nodes)
        if (blocks.isNotEmpty()) insertBlocks(blocks)
        if (assets.isNotEmpty()) insertAssets(assets)
        if (remoteQaLinks.isNotEmpty()) upsertQaLinks(remoteQaLinks)
    }
}
