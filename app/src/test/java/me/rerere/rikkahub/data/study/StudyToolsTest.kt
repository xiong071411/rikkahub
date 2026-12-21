package me.rerere.rikkahub.data.study

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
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
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.SyncServerConfig
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.StudyDAO
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.data.db.entity.StudyPackEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.data.model.StudyAskDraft
import me.rerere.rikkahub.data.model.StudyBlockDto
import me.rerere.rikkahub.data.model.StudyNodeDto
import me.rerere.rikkahub.data.model.StudyPackBundleDto
import me.rerere.rikkahub.data.model.StudyPackDto
import me.rerere.rikkahub.data.model.StudySearchResponseDto
import me.rerere.rikkahub.data.model.StudySearchResultDto
import me.rerere.rikkahub.data.repository.StudyRepository
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

            override suspend fun readBlockForTool(blockId: String, assistantId: String, packId: String?): StudyBlockToolSnapshot? {
                val blk = dao.getBlockById(blockId) ?: return null
                val p = dao.getPackById(blk.packId) ?: return null
                if (!accessible(p, assistantId)) return null
                val n = dao.getNodeById(blk.nodeId)
                return StudyBlockToolSnapshot(p, n, "${p.title} · ${n?.title.orEmpty()}", blk, dao.getAssetsByBlock(blockId))
            }

            override suspend fun readNodeForTool(nodeId: String, assistantId: String, packId: String?): StudyNodeToolSnapshot? {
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

    @Test
    fun `remote search hit triggers on demand bundle sync for read block with and without pack id`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.studyDao()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val dsFile = temporary.newFile("study_sync_settings.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { dsFile }
            val settingsStore = SettingsStore(dataStore, scope)
            settingsStore.update {
                it.copy(
                    syncServerConfig = SyncServerConfig(
                        serverUrl = "http://sync.test.local:8765",
                        authToken = "test-token",
                    ),
                )
            }
            val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
            val jsonMedia = "application/json; charset=utf-8".toMediaType()
            var bundleRequests = 0
            val remotePackId = "p-remote-2"
            val remoteOtherPackId = "p-remote-other"
            val client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    val path = req.url.encodedPath
                    val body = when {
                        path == "/api/sync/v2/study/search" -> codec.encodeToString(
                            StudySearchResponseDto(
                                results = listOf(
                                    StudySearchResultDto(
                                        packId = remotePackId,
                                        packTitle = "第2周复习",
                                        nodeId = "n-remote-1",
                                        nodeTitle = "远程电磁题",
                                        blockId = "b-remote-1",
                                        subject = "物理",
                                        title = "远程推导",
                                        snippet = "安培力平衡方程",
                                    ),
                                ),
                            ),
                        )

                        path == "/api/sync/v2/study/packs/$remotePackId/bundle" -> {
                            bundleRequests++
                            codec.encodeToString(
                                StudyPackBundleDto(
                                    pack = StudyPackDto(id = remotePackId, assistantId = "ast-a", title = "第2周复习", revision = 2L, nodeCount = 1),
                                    nodes = listOf(StudyNodeDto(id = "n-remote-1", packId = remotePackId, subject = "物理", title = "远程电磁题")),
                                    blocks = listOf(
                                        StudyBlockDto(
                                            id = "b-remote-1",
                                            packId = remotePackId,
                                            nodeId = "n-remote-1",
                                            title = "远程推导",
                                            contentMd = "F = BIL 平衡推导正文",
                                            plainText = "F = BIL 平衡推导正文",
                                        ),
                                    ),
                                ),
                            )
                        }

                        path == "/api/sync/v2/study/packs/$remoteOtherPackId/bundle" -> {
                            bundleRequests++
                            codec.encodeToString(
                                StudyPackBundleDto(
                                    pack = StudyPackDto(id = remoteOtherPackId, assistantId = "ast-b", title = "他助手私密包", revision = 1L, nodeCount = 1),
                                    nodes = listOf(StudyNodeDto(id = "n-other-1", packId = remoteOtherPackId, subject = "物理", title = "私密题")),
                                    blocks = listOf(
                                        StudyBlockDto(
                                            id = "b-other-1",
                                            packId = remoteOtherPackId,
                                            nodeId = "n-other-1",
                                            title = "私密推导",
                                            contentMd = "不应被 ast-a 读取",
                                            plainText = "不应被 ast-a 读取",
                                        ),
                                    ),
                                ),
                            )
                        }

                        else -> """{"links":[]}"""
                    }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody(jsonMedia))
                        .build()
                }
                .build()
            val repo = StudyRepository(context, dao, settingsStore, client, codec, db.conversationDao())
            val tools = createStudyTools(repo, "ast-a").associateBy { it.name }

            // 1. 先跨期搜索未缓存资料包，再不传 pack_id（走内存映射兜底）调用 read_block
            tools.getValue(StudyToolNames.SEARCH).execute(buildJsonObject { put("query", "安培力") })
            val fallbackRead = (tools.getValue(StudyToolNames.READ_BLOCK).execute(buildJsonObject {
                put("block_id", "b-remote-1")
            }).single() as UIMessagePart.Text).text
            val fallbackObj = Json.parseToJsonElement(fallbackRead).jsonObject
            assertEquals("F = BIL 平衡推导正文", fallbackObj.getValue("contentMd").jsonPrimitive.content)
            assertEquals(1, bundleRequests)

            // 2. 清空本地块后显式传 pack_id 也能按需强制补拉（覆盖本地 cachedRevision >= revision 的旧缓存）
            dao.deleteBlocksByPack(remotePackId)
            val explicitRead = (tools.getValue(StudyToolNames.READ_BLOCK).execute(buildJsonObject {
                put("block_id", "b-remote-1")
                put("pack_id", remotePackId)
            }).single() as UIMessagePart.Text).text
            val explicitObj = Json.parseToJsonElement(explicitRead).jsonObject
            assertEquals("F = BIL 平衡推导正文", explicitObj.getValue("contentMd").jsonPrimitive.content)
            assertEquals(2, bundleRequests)

            // 3. 跨助手隔离依然生效：ast-a 即使指定他助手 pack_id 也读不到正文
            val deniedRead = (tools.getValue(StudyToolNames.READ_BLOCK).execute(buildJsonObject {
                put("block_id", "b-other-1")
                put("pack_id", remoteOtherPackId)
            }).single() as UIMessagePart.Text).text
            assertTrue(deniedRead.contains("error"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `prompt context deduplicates repeated block refs chronologically and enforces total budget`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.studyDao()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val dsFile = temporary.newFile("study_ctx_settings.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { dsFile }
            val settingsStore = SettingsStore(dataStore, scope)
            val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
            val repo = StudyRepository(context, dao, settingsStore, OkHttpClient(), codec, db.conversationDao())

            val longBody1 = "磁场洛伦兹力推导步骤".repeat(120)
            val longBody2 = "电磁感应楞次定律说明".repeat(120)
            val longBody3 = "动量守恒碰撞模型分析".repeat(120)
            dao.upsertPacks(listOf(pack("p-ctx", "ast-a", "复习包")))
            dao.insertNodes(listOf(node("n-ctx", "p-ctx", "", "物理", "综合题", 0)))
            dao.insertBlocks(
                listOf(
                    block("b-1", "p-ctx", "n-ctx", longBody1),
                    block("b-2", "p-ctx", "n-ctx", longBody2),
                    block("b-3", "p-ctx", "n-ctx", longBody3),
                ),
            )
            dao.upsertQaLinks(
                listOf(
                    qaLink("qa-1", "p-ctx", "n-ctx", "b-1", "conv-ctx", "第一问").copy(messageId = "m1", quoteText = "片段1", createdAt = 10L),
                    qaLink("qa-2", "p-ctx", "n-ctx", "b-1", "conv-ctx", "第二问").copy(messageId = "m2", quoteText = "片段2", createdAt = 20L),
                    qaLink("qa-3", "p-ctx", "n-ctx", "b-1", "conv-ctx", "第三问").copy(messageId = "m3", quoteText = "片段3", createdAt = 30L),
                    qaLink("qa-4", "p-ctx", "n-ctx", "b-2", "conv-ctx", "第四问").copy(messageId = "m4", quoteText = "片段4", createdAt = 40L),
                    qaLink("qa-5", "p-ctx", "n-ctx", "b-3", "conv-ctx", "第五问").copy(messageId = "m5", quoteText = "片段5", createdAt = 50L),
                ),
            )

            // 前缀稳定性：追加 m3 后，m1 与 m2 的注入文本必须逐字不变
            val prefixTwo = repo.buildPromptContextForMessages("conv-ctx", listOf("m1", "m2"))
            val prefixThree = repo.buildPromptContextForMessages("conv-ctx", listOf("m1", "m2", "m3"))
            assertEquals(prefixTwo.getValue("m1"), prefixThree.getValue("m1"))
            assertEquals(prefixTwo.getValue("m2"), prefixThree.getValue("m2"))
            assertTrue(prefixThree.getValue("m1").contains("[资料中心引用上下文]"))
            assertTrue(prefixThree.getValue("m1").contains(longBody1.take(200)))
            assertTrue(prefixThree.getValue("m2").contains("[资料中心引用上下文（精简）]"))
            assertTrue(prefixThree.getValue("m2").contains("片段2"))
            assertFalse(prefixThree.getValue("m2").contains(longBody1.take(200)))
            assertTrue(prefixThree.getValue("m3").contains("[资料中心引用上下文（精简）]"))
            assertTrue(prefixThree.getValue("m3").contains("片段3"))

            // 总预算控制：跨多块超出 totalBudgetChars 时后续新块降级为精简且总长度受 hardMaxChars 限制
            val budgeted = repo.buildPromptContextForMessages(
                conversationId = "conv-ctx",
                orderedMessageIds = listOf("m1", "m2", "m4", "m5"),
                singleMaxChars = 1500,
                totalBudgetChars = 1700,
                hardMaxChars = 2300,
            )
            assertTrue(budgeted.getValue("m1").contains("[资料中心引用上下文]"))
            assertTrue(budgeted.getValue("m2").contains("[资料中心引用上下文（精简）]"))
            assertTrue(budgeted.getValue("m4").contains("[资料中心引用上下文（精简）]"))
            assertTrue(budgeted.getValue("m5").contains("[资料中心引用上下文（精简）]"))
            assertTrue(budgeted.values.sumOf { it.length } <= 2300)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `resolveQaConversationId isolates sessions per subject and self heals deleted binding`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.studyDao()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val dsFile = temporary.newFile("study_subj_settings.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { dsFile }
            val settingsStore = SettingsStore(dataStore, scope)
            val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
            val repo = StudyRepository(context, dao, settingsStore, OkHttpClient(), codec, db.conversationDao())

            db.conversationDao().insert(ConversationEntity("conv-eng", "ast-a", "英语答疑", "[]", 1, 1, "[]", false))
            db.conversationDao().insert(ConversationEntity("conv-phys-1", "ast-a", "物理答疑1", "[]", 1, 1, "[]", false))
            db.conversationDao().insert(ConversationEntity("conv-phys-ind", "ast-a", "物理独立会话", "[]", 1, 1, "[]", false))
            db.conversationDao().insert(ConversationEntity("conv-phys-2", "ast-a", "物理答疑2", "[]", 1, 1, "[]", false))
            dao.upsertPacks(
                listOf(
                    pack("p-iso", "ast-a", "阶段复习").copy(
                        defaultConversationId = "conv-eng",
                        subjectConversationsJson = """{"英语":"conv-eng"}""",
                    ),
                ),
            )
            dao.insertNodes(listOf(node("n-phys", "p-iso", "", "物理", "物理题", 0)))

            // 1. 即使存在遗留 defaultConversationId 与英语绑定，物理也绝不回退进英语会话
            val (physFirstId, physFirstNew) = repo.resolveQaConversationId("p-iso", "物理", createNew = false)
            assertTrue(physFirstNew)
            assertNotEquals("conv-eng", physFirstId)

            // 2. 写入物理默认绑定：仅更新 subjectConversations["物理"]，不改写 defaultConversationId 和英语绑定
            repo.recordQaLinkLocal(
                draft = StudyAskDraft(
                    targetConversationId = "conv-phys-1",
                    packId = "p-iso",
                    nodeId = "n-phys",
                    blockId = "",
                    titlePath = "阶段复习 · 物理",
                    quoteText = "受力分析",
                    subject = "物理",
                    bindDefaultConversation = true,
                ),
                conversationId = "conv-phys-1",
                messageId = "m-phys-1",
                nodeMsgId = "nm-phys-1",
                questionPreview = "为什么受静摩擦力？",
            )
            val afterPhysBind = dao.getPackById("p-iso")!!
            assertEquals("conv-eng", afterPhysBind.defaultConversationId)
            val map1 = codec.decodeFromString<Map<String, String>>(afterPhysBind.subjectConversationsJson)
            assertEquals("conv-eng", map1["英语"])
            assertEquals("conv-phys-1", map1["物理"])

            val (physReuseId, physReuseNew) = repo.resolveQaConversationId("p-iso", "物理", createNew = false)
            assertFalse(physReuseNew)
            assertEquals("conv-phys-1", physReuseId)
            val (mathId, mathNew) = repo.resolveQaConversationId("p-iso", "数学", createNew = false)
            assertTrue(mathNew)
            assertNotEquals("conv-eng", mathId)
            assertNotEquals("conv-phys-1", mathId)

            // 3. 长按新开独立会话（bindDefaultConversation = false）不覆盖物理默认绑定
            repo.recordQaLinkLocal(
                draft = StudyAskDraft(
                    targetConversationId = "conv-phys-ind",
                    packId = "p-iso",
                    nodeId = "n-phys",
                    blockId = "",
                    titlePath = "阶段复习 · 物理",
                    quoteText = "牛顿第三定律",
                    subject = "物理",
                    bindDefaultConversation = false,
                ),
                conversationId = "conv-phys-ind",
                messageId = "m-phys-ind",
                nodeMsgId = "nm-phys-ind",
                questionPreview = "独立提问",
            )
            val map2 = codec.decodeFromString<Map<String, String>>(dao.getPackById("p-iso")!!.subjectConversationsJson)
            assertEquals("conv-phys-1", map2["物理"])

            // 4. 删除物理会话后：解析自动新建，下次默认提问自动自愈重绑
            db.conversationDao().deleteById("conv-phys-1")
            val (physHealedCandidate, physHealedNew) = repo.resolveQaConversationId("p-iso", "物理", createNew = false)
            assertTrue(physHealedNew)
            assertNotEquals("conv-phys-1", physHealedCandidate)
            repo.recordQaLinkLocal(
                draft = StudyAskDraft(
                    targetConversationId = "conv-phys-2",
                    packId = "p-iso",
                    nodeId = "n-phys",
                    blockId = "",
                    titlePath = "阶段复习 · 物理",
                    quoteText = "动能定理",
                    subject = "物理",
                    bindDefaultConversation = true,
                ),
                conversationId = "conv-phys-2",
                messageId = "m-phys-2",
                nodeMsgId = "nm-phys-2",
                questionPreview = "合外力做功",
            )
            val map3 = codec.decodeFromString<Map<String, String>>(dao.getPackById("p-iso")!!.subjectConversationsJson)
            assertEquals("conv-phys-2", map3["物理"])
            assertEquals("conv-eng", map3["英语"])
        } finally {
            scope.cancel()
        }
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
