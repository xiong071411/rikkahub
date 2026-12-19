package me.rerere.rikkahub.data.study

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.StudyBlockToolSnapshot
import me.rerere.rikkahub.data.ai.tools.StudyNodeToolSnapshot
import me.rerere.rikkahub.data.ai.tools.StudyToolDataSource
import me.rerere.rikkahub.data.ai.tools.StudyToolNames
import me.rerere.rikkahub.data.ai.tools.createStudyTools
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.StudyDAO
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.data.db.entity.StudyPackEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.data.model.StudySearchResultDto
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class StudyToolsTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var db: AppDatabase
    private lateinit var dao: StudyDAO
    private lateinit var fakeFilesDir: File

    private fun setupFixtures(): StudyToolDataSource = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.studyDao()
        fakeFilesDir = temporary.newFolder("study_tool_assets")
        val imgFiles = (1..3).associate { idx ->
            "asset-$idx" to File(fakeFilesDir, "fig_$idx.png").apply { writeBytes(byteArrayOf(1, 2, 3, idx.toByte())) }
        }

        dao.upsertPacks(
            listOf(
                pack("p-a", "ast-a", "第1周复习"),
                pack("p-shared", "", "公共公式库"),
                pack("p-b", "ast-b", "其他助手私密包"),
            ),
        )
        dao.insertNodes(
            listOf(
                node("n-vol", "p-a", "", "物理", "物理分册", 0),
                node("n-q1", "p-a", "n-vol", "物理", "[A层] 58号卷选3｜正方形磁场", 1),
                node("n-math", "p-a", "", "数学", "[B层] 双曲线定义与性质", 1),
                node("n-b", "p-b", "", "物理", "私密题目", 0),
            ),
        )
        dao.insertBlocks(
            listOf(
                block("b-q1", "p-a", "n-q1", "洛伦兹力与圆周轨迹推导" + "公式步骤".repeat(80)),
                block("b-q1-m", "p-a", "n-q1", "易错点：半径与周期不能混淆"),
                block("b-math", "p-a", "n-math", "双曲线定义与洛伦兹力无直接关系"),
                block("b-b", "p-b", "n-b", "洛伦兹力私密内容"),
            ),
        )
        dao.insertAssets(
            (1..3).map { idx ->
                StudyBlockAssetEntity(
                    id = "ba-$idx",
                    packId = "p-a",
                    nodeId = "n-q1",
                    blockId = "b-q1",
                    assetId = "asset-$idx",
                    sha256 = "sha$idx",
                    relPath = "study_assets/0$idx/fig_$idx.png",
                    assetKind = if (idx == 3) "diagram" else "raw_source",
                    mimeType = "image/png",
                    width = 100,
                    height = 80,
                    relation = if (idx == 3) "diagram" else "raw_source",
                    caption = "图 $idx",
                    humanLoc = "物理第 $idx 处",
                    sortOrder = idx,
                )
            },
        )
        db.conversationDao().insert(ConversationEntity("conv-alive", "ast-a", "有效对话", "[]", 1, 1, "[]", false))
        dao.upsertQaLinks(
            listOf(
                qaLink("qa-alive", "p-a", "n-q1", "b-q1", "conv-alive", "有效答疑"),
                qaLink("qa-dead", "p-a", "n-q1", "b-q1", "conv-deleted", "失效答疑"),
                qaLink("qa-other", "p-b", "n-b", "b-b", "conv-alive", "他助手答疑"),
            ),
        )

        object : StudyToolDataSource {
            private fun accessible(pack: StudyPackEntity, assistantId: String) =
                pack.assistantId.isBlank() || pack.assistantId == assistantId

            override suspend fun listAccessiblePacks(assistantId: String) = dao.getPacksForAssistant(assistantId)

            override suspend fun getPackOutline(packId: String, assistantId: String): Pair<StudyPackEntity, List<StudyNodeEntity>>? {
                val p = dao.getPackById(packId) ?: return null
                if (!accessible(p, assistantId)) return null
                return p to dao.getNodesByPack(packId)
            }

            override suspend fun searchForTool(
                query: String,
                assistantId: String,
                packId: String?,
                subject: String?,
                limit: Int,
            ): List<StudySearchResultDto> {
                val blocks = dao.searchBlocksLocal(query, assistantId, packId, subject, limit)
                return blocks.map { blk ->
                    val n = dao.getNodeById(blk.nodeId)
                    val p = dao.getPackById(blk.packId)
                    StudySearchResultDto(
                        packId = blk.packId,
                        packTitle = p?.title.orEmpty(),
                        nodeId = blk.nodeId,
                        nodeTitle = n?.title.orEmpty(),
                        blockId = blk.id,
                        subject = n?.subject.orEmpty(),
                        title = blk.title,
                        snippet = blk.plainText.take(60),
                    )
                }
            }

            override suspend fun readBlockForTool(blockId: String, assistantId: String): StudyBlockToolSnapshot? {
                val blk = dao.getBlockById(blockId) ?: return null
                val p = dao.getPackById(blk.packId) ?: return null
                if (!accessible(p, assistantId)) return null
                val n = dao.getNodeById(blk.nodeId)
                return StudyBlockToolSnapshot(p, n, "${p.title} · ${n?.title.orEmpty()}", blk, dao.getAssetsByBlock(blockId))
            }

            override suspend fun readNodeForTool(nodeId: String, assistantId: String): StudyNodeToolSnapshot? {
                val n = dao.getNodeById(nodeId) ?: return null
                val p = dao.getPackById(n.packId) ?: return null
                if (!accessible(p, assistantId)) return null
                return StudyNodeToolSnapshot(p, n, "${p.title} · ${n.title}", dao.getBlocksByNode(nodeId), dao.getAssetsByNode(nodeId))
            }

            override suspend fun getQaHistoryForTool(
                assistantId: String,
                packId: String?,
                nodeId: String?,
                blockId: String?,
                limit: Int,
            ): List<StudyQaLinkEntity> = when {
                !blockId.isNullOrBlank() -> dao.getQaLinksByBlock(blockId, limit)
                !nodeId.isNullOrBlank() -> dao.getQaLinksByNode(nodeId, limit)
                !packId.isNullOrBlank() -> dao.getQaLinksByPack(packId, limit)
                else -> dao.getRecentQaLinksForAssistant(assistantId, limit)
            }

            override suspend fun getSourceAssetsForTool(
                assistantId: String,
                assetId: String?,
                blockId: String?,
                nodeId: String?,
                packId: String?,
                relation: String?,
            ): List<StudyBlockAssetEntity> {
                val list = when {
                    !assetId.isNullOrBlank() -> listOfNotNull(dao.getAssetByAssetId(assetId))
                    !blockId.isNullOrBlank() -> dao.getAssetsByBlock(blockId)
                    !nodeId.isNullOrBlank() -> dao.getAssetsByNode(nodeId)
                    !packId.isNullOrBlank() -> dao.getAssetsByPack(packId)
                    else -> emptyList()
                }
                return if (relation.isNullOrBlank()) list else list.filter { it.relation == relation }
            }

            override suspend fun resolveAssetFileForTool(asset: StudyBlockAssetEntity): File? = imgFiles[asset.assetId]
        }
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
    }

    @Test
    fun `list packs and search enforce assistant isolation and subject filter`() = runBlocking {
        val tools = createStudyTools(setupFixtures(), "ast-a").associateBy { it.name }

        val listOut = (tools.getValue(StudyToolNames.LIST_PACKS).execute(buildJsonObject {}) .single() as UIMessagePart.Text).text
        val packs = Json.parseToJsonElement(listOut).jsonObject.getValue("packs").jsonArray
        assertEquals(setOf("p-a", "p-shared"), packs.mapTo(HashSet()) { it.jsonObject.getValue("packId").jsonPrimitive.content })

        val outlineOut = (tools.getValue(StudyToolNames.LIST_PACKS).execute(buildJsonObject {
            put("pack_id", "p-a")
            put("subject", "物理")
        }).single() as UIMessagePart.Text).text
        val nodes = Json.parseToJsonElement(outlineOut).jsonObject.getValue("nodes").jsonArray
        assertEquals(setOf("n-vol", "n-q1"), nodes.mapTo(HashSet()) { it.jsonObject.getValue("nodeId").jsonPrimitive.content })

        val searchOut = (tools.getValue(StudyToolNames.SEARCH).execute(buildJsonObject {
            put("query", "洛伦兹力")
            put("subject", "物理")
        }).single() as UIMessagePart.Text).text
        val hits = Json.parseToJsonElement(searchOut).jsonObject.getValue("results").jsonArray
        assertEquals(listOf("b-q1"), hits.map { it.jsonObject.getValue("blockId").jsonPrimitive.content })
    }

    @Test
    fun `read block supports pagination and node reading`() = runBlocking {
        val tools = createStudyTools(setupFixtures(), "ast-a").associateBy { it.name }
        val readTool = tools.getValue(StudyToolNames.READ_BLOCK)

        val page1Text = (readTool.execute(buildJsonObject {
            put("block_id", "b-q1")
            put("max_chars", 200)
        }).single() as UIMessagePart.Text).text
        val page1 = Json.parseToJsonElement(page1Text).jsonObject
        assertTrue(page1.getValue("truncated").jsonPrimitive.boolean)
        assertEquals(200, page1.getValue("nextOffset").jsonPrimitive.int)
        assertEquals(3, page1.getValue("assets").jsonArray.size)

        val nodeText = (readTool.execute(buildJsonObject { put("node_id", "n-q1") }).single() as UIMessagePart.Text).text
        val nodeObj = Json.parseToJsonElement(nodeText).jsonObject
        assertEquals("node", nodeObj.getValue("mode").jsonPrimitive.content)
        assertEquals(2, nodeObj.getValue("blockCount").jsonPrimitive.int)
    }

    @Test
    fun `qa history hides deleted conversations and other assistants`() = runBlocking {
        val tools = createStudyTools(setupFixtures(), "ast-a").associateBy { it.name }
        val qaText = (tools.getValue(StudyToolNames.GET_QA_HISTORY).execute(buildJsonObject {}).single() as UIMessagePart.Text).text
        val links = Json.parseToJsonElement(qaText).jsonObject.getValue("qaLinks").jsonArray
        assertEquals(listOf("qa-alive"), links.map { it.jsonObject.getValue("id").jsonPrimitive.content })
    }

    @Test
    fun `get source defaults to metadata and hard caps attached images at two`() = runBlocking {
        val tools = createStudyTools(setupFixtures(), "ast-a").associateBy { it.name }
        val sourceTool = tools.getValue(StudyToolNames.GET_SOURCE)

        val metaOnly = sourceTool.execute(buildJsonObject { put("block_id", "b-q1") })
        assertEquals(1, metaOnly.size)
        assertFalse(metaOnly.any { it is UIMessagePart.Image })

        val withImages = sourceTool.execute(buildJsonObject {
            put("block_id", "b-q1")
            put("include_images", true)
            put("max_images", 5)
        })
        val images = withImages.filterIsInstance<UIMessagePart.Image>()
        assertEquals(2, images.size)
        assertTrue(images.all { it.url.startsWith("file://") })
        val metaJson = Json.parseToJsonElement((withImages.first() as UIMessagePart.Text).text).jsonObject
        assertEquals(2, metaJson.getValue("attachedCount").jsonPrimitive.int)
    }

    private fun pack(id: String, assistantId: String, title: String) = StudyPackEntity(
        id = id, assistantId = assistantId, title = title, subtitle = "",
        periodStart = "2026-12-01", periodEnd = "2026-12-07", subjectsJson = "[]", tagsJson = "[]",
        defaultConversationId = "", subjectConversationsJson = "{}", revision = 1L,
        nodeCount = 1, qaCount = 0, assetCount = 0, updatedAt = 100L, cachedRevision = 1L,
    )

    private fun node(id: String, packId: String, parentId: String, subject: String, title: String, depth: Int) =
        StudyNodeEntity(
            id = id, packId = packId, parentId = parentId, nodeType = "question", subject = subject,
            title = title, subtitle = "", summary = "摘要", sortOrder = 0, depth = depth,
            metaJson = "{}", updatedAt = 100L,
        )

    private fun block(id: String, packId: String, nodeId: String, content: String) = StudyBlockEntity(
        id = id, packId = packId, nodeId = nodeId, blockType = "explanation", title = "推导",
        contentMd = content, plainText = content, sortOrder = 0, metaJson = "{}", updatedAt = 100L,
    )

    private fun qaLink(id: String, packId: String, nodeId: String, blockId: String, convId: String, preview: String) =
        StudyQaLinkEntity(
            id = id, packId = packId, nodeId = nodeId, blockId = blockId, conversationId = convId,
            messageId = "m-$id", nodeMsgId = "nm-$id", quoteText = "引用", titlePath = "物理",
            questionPreview = preview, createdAt = 100L,
        )
}
