package me.rerere.rikkahub.data.study

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.data.db.entity.StudyPackEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.data.db.migrations.Migration_37_38
import me.rerere.rikkahub.data.files.StudyReadingProgress
import me.rerere.rikkahub.data.files.StudyReadingProgressStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class StudyDaoAndMigrationTest {
    @get:Rule val temporary = TemporaryFolder()
    private val databases = mutableListOf<AppDatabase>()

    @After
    fun tearDown() {
        databases.forEach { it.close() }
        databases.clear()
    }

    private fun newInMemoryDb(): AppDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { databases.add(it) }
    }

    private fun pack(id: String, assistantId: String, title: String = id) = StudyPackEntity(
        id = id,
        assistantId = assistantId,
        title = title,
        subtitle = "",
        periodStart = "2026-12-01",
        periodEnd = "2026-12-07",
        subjectsJson = "[]",
        tagsJson = "[]",
        defaultConversationId = "",
        subjectConversationsJson = "{}",
        revision = 1L,
        nodeCount = 1,
        qaCount = 0,
        assetCount = 0,
        updatedAt = 100L,
        cachedRevision = 1L,
    )

    private fun node(id: String, packId: String, title: String = id) = StudyNodeEntity(
        id = id,
        packId = packId,
        parentId = "",
        nodeType = "question",
        subject = "物理",
        title = title,
        subtitle = "",
        summary = "",
        sortOrder = 0,
        depth = 0,
        metaJson = "{}",
        updatedAt = 100L,
    )

    private fun block(id: String, packId: String, nodeId: String, content: String) = StudyBlockEntity(
        id = id,
        packId = packId,
        nodeId = nodeId,
        blockType = "explanation",
        title = "推导",
        contentMd = content,
        plainText = content,
        sortOrder = 0,
        metaJson = "{}",
        updatedAt = 100L,
    )

    private fun qaLink(
        id: String,
        packId: String,
        nodeId: String,
        convId: String,
        msgId: String,
        syncState: Int,
    ) = StudyQaLinkEntity(
        id = id,
        packId = packId,
        nodeId = nodeId,
        blockId = "b1",
        conversationId = convId,
        messageId = msgId,
        nodeMsgId = "node-$msgId",
        quoteText = "引用原文",
        titlePath = "物理",
        questionPreview = "为什么这样算",
        createdAt = 100L,
        syncState = syncState,
        bindDefaultConversation = true,
        subject = "物理",
    )

    @Test
    fun `migration 37 to 38 adds sync queue columns with defaults and keeps existing rows`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(temporary.newFolder("mig-37-38"), "study.db").absolutePath
        val schemaText = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("me.rerere.rikkahub.data.db.AppDatabase/37.json")
        ).bufferedReader().use { it.readText() }
        val databaseObj = Json.parseToJsonElement(schemaText).jsonObject.getValue("database").jsonObject

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(dbFile)
                .callback(object : SupportSQLiteOpenHelper.Callback(37) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        databaseObj.getValue("entities").jsonArray.forEach { entityEl ->
                            val e = entityEl.jsonObject
                            val tableName = e.getValue("tableName").jsonPrimitive.content
                            val createSql = e.getValue("createSql").jsonPrimitive.content
                                .replace("\${TABLE_NAME}", tableName)
                            db.execSQL(createSql)
                            e["indices"]?.jsonArray?.forEach { idxEl ->
                                val idxSql = idxEl.jsonObject.getValue("createSql").jsonPrimitive.content
                                    .replace("\${TABLE_NAME}", tableName)
                                db.execSQL(idxSql)
                            }
                        }
                        databaseObj.getValue("setupQueries").jsonArray.forEach { q ->
                            db.execSQL(q.jsonPrimitive.content)
                        }
                        db.execSQL(
                            """
                            INSERT INTO study_qa_link (
                                id, packId, nodeId, blockId, conversationId, messageId,
                                nodeMsgId, quoteText, titlePath, questionPreview, createdAt
                            ) VALUES (
                                'legacy-1', 'p1', 'n1', 'b1', 'c1', 'm1',
                                'nm1', '洛伦兹力', '物理', '旧提问', 12345
                            )
                            """.trimIndent(),
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        helper.writableDatabase
        helper.close()

        val upgraded = Room.databaseBuilder(context, AppDatabase::class.java, dbFile)
            .allowMainThreadQueries()
            .addMigrations(Migration_37_38)
            .build()
        databases.add(upgraded)

        val rows = upgraded.studyDao().getQaLinksByConversation("c1")
        assertEquals(1, rows.size)
        val row = rows.single()
        assertEquals("legacy-1", row.id)
        assertEquals(StudyQaLinkEntity.SYNC_SYNCED, row.syncState)
        assertTrue(row.bindDefaultConversation)
        assertEquals("", row.subject)
    }

    @Test
    fun `replacePackBundle preserves pending local qa links and replaces synced ones`() = runBlocking {
        val dao = newInMemoryDb().studyDao()
        dao.upsertPack(pack("p1", "ast-a"))
        dao.upsertQaLinks(
            listOf(
                qaLink("synced-old", "p1", "n1", "c1", "m1", StudyQaLinkEntity.SYNC_SYNCED),
                qaLink("pending-local", "p1", "n1", "c1", "m2", StudyQaLinkEntity.SYNC_PENDING_PUSH),
            ),
        )

        dao.replacePackBundle(
            pack = pack("p1", "ast-a").copy(revision = 2L, cachedRevision = 2L, qaCount = 1),
            nodes = listOf(node("n1", "p1", "新节点")),
            blocks = listOf(block("b1", "p1", "n1", "牛顿第二定律")),
            assets = emptyList(),
            remoteQaLinks = listOf(
                qaLink("remote-new", "p1", "n1", "c1", "m3", StudyQaLinkEntity.SYNC_SYNCED),
            ),
        )

        val remainingIds = dao.getQaLinksByConversation("c1").mapTo(HashSet()) { it.id }
        assertEquals(setOf("pending-local", "remote-new"), remainingIds)
        assertEquals(1, dao.getPendingQaLinksByPack("p1").size)
    }

    @Test
    fun `searchBlocksLocal isolates assistants and deletePackCascade cleans removed packs`() = runBlocking {
        val dao = newInMemoryDb().studyDao()
        dao.upsertPacks(
            listOf(
                pack("p-a", "ast-a"),
                pack("p-b", "ast-b"),
                pack("p-shared", ""),
                pack("p-removed", "ast-a"),
            ),
        )
        dao.insertNodes(
            listOf(
                node("n-a", "p-a"),
                node("n-b", "p-b"),
                node("n-s", "p-shared"),
                node("n-r", "p-removed"),
            ),
        )
        dao.insertBlocks(
            listOf(
                block("b-a", "p-a", "n-a", "匀强磁场洛伦兹力"),
                block("b-b", "p-b", "n-b", "匀强磁场洛伦兹力"),
                block("b-s", "p-shared", "n-s", "匀强磁场洛伦兹力"),
                block("b-r", "p-removed", "n-r", "匀强磁场洛伦兹力"),
            ),
        )
        dao.insertAssets(
            listOf(
                StudyBlockAssetEntity(
                    id = "ba-r",
                    packId = "p-removed",
                    nodeId = "n-r",
                    blockId = "b-r",
                    assetId = "asset-r",
                    sha256 = "abc",
                    relPath = "study_assets/ab/abc.png",
                    assetKind = "diagram",
                    mimeType = "image/png",
                    width = 10,
                    height = 10,
                    relation = "diagram",
                    caption = "图",
                    humanLoc = "位置",
                    sortOrder = 0,
                ),
            ),
        )
        dao.upsertQaLink(qaLink("q-r", "p-removed", "n-r", "c-r", "m-r", StudyQaLinkEntity.SYNC_SYNCED))

        dao.deletePackCascade("p-removed")
        assertTrue(dao.getNodesByPack("p-removed").isEmpty())
        assertTrue(dao.getBlocksByNode("n-r").isEmpty())
        assertTrue(dao.getAssetsByNode("n-r").isEmpty())
        assertTrue(dao.getQaLinksByConversation("c-r").isEmpty())

        val hits = dao.searchBlocksLocal(query = "洛伦兹力", assistantId = "ast-a")
        assertEquals(setOf("p-a", "p-shared"), hits.mapTo(HashSet()) { it.packId })
    }

    @Test
    fun `study reading progress store saves loads and clears cleanly`() = runBlocking {
        val store = StudyReadingProgressStore(temporary.newFolder("study_progress"))
        assertNull(store.load("pack/1", "node:2"))

        val saved = StudyReadingProgress(
            packId = "pack/1",
            nodeId = "node:2",
            firstVisibleItemIndex = 4,
            firstVisibleItemScrollOffset = 180,
            updatedAt = 999L,
        )
        store.save(saved)
        val loaded = store.load("pack/1", "node:2")
        assertNotNull(loaded)
        assertEquals(4, loaded?.firstVisibleItemIndex)
        assertEquals(180, loaded?.firstVisibleItemScrollOffset)

        store.clear("pack/1", "node:2")
        assertNull(store.load("pack/1", "node:2"))
    }
}
