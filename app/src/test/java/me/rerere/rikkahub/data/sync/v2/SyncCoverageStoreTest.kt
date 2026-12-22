package me.rerere.rikkahub.data.sync.v2

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity
import me.rerere.rikkahub.data.db.entity.UsageRecordEntity
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.db.migrations.Migration_32_33
import me.rerere.rikkahub.data.db.migrations.Migration_33_34
import me.rerere.rikkahub.data.db.migrations.Migration_34_35
import me.rerere.rikkahub.data.db.migrations.Migration_35_36
import me.rerere.rikkahub.data.db.migrations.Migration_36_37
import me.rerere.rikkahub.data.db.migrations.Migration_37_38
import me.rerere.rikkahub.data.model.SshWorkspaceSettings
import me.rerere.rikkahub.utils.JsonInstant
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
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class SyncCoverageStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val databases = mutableListOf<AppDatabase>()

    private fun device(name: String, decryptOverride: ((String) -> String)? = null): Triple<File, AppDatabase, SyncCoverageStore> {
        val root = temporary.newFolder(name)
        val app = ApplicationProvider.getApplicationContext<Context>()
        val context = object : ContextWrapper(app) {
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences("$name-$key", mode)
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        databases.add(db)
        val store = SyncCoverageStore(context, db, encrypt = { "$name:$it" }, decrypt =
            decryptOverride ?: { it.removePrefix("$name:") })
        return Triple(root, db, store)
    }

    @After fun close() {
        databases.forEach { it.close() }
    }

    @Test
    fun `legacy version 32 migration creates sync tables index and preserves tombstones`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val schema = javaClass.classLoader!!.getResourceAsStream(
            "me.rerere.rikkahub.data.db.AppDatabase/32.json"
        )!!.bufferedReader().use {
            JsonInstant.parseToJsonElement(it.readText()).jsonObject.getValue("database").jsonObject
        }
        val name = File(temporary.newFolder("legacy-v32"), "legacy.db").absolutePath
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(32) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        schema.getValue("entities").jsonArray.forEach { element ->
                            val entity = element.jsonObject
                            val table = entity.getValue("tableName").jsonPrimitive.content
                            db.execSQL(
                                entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)
                            )
                            entity["indices"]?.jsonArray?.forEach { index ->
                                db.execSQL(
                                    index.jsonObject.getValue("createSql").jsonPrimitive.content
                                        .replace("\${TABLE_NAME}", table)
                                )
                            }
                        }
                        schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS sync_tombstone (" +
                                "entity_type TEXT NOT NULL, id TEXT NOT NULL, deleted_at INTEGER NOT NULL)"
                        )
                        db.execSQL(
                            "INSERT INTO sync_tombstone (entity_type, id, deleted_at) " +
                                "VALUES ('conversation', 'deleted-conversation', 123)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        val db = helper.writableDatabase
        Migration_32_33.migrate(db)

        assertTrue(
            db.query(
                "SELECT 1 FROM sqlite_master WHERE type = 'index' " +
                    "AND name = 'index_message_node_conversation_id_node_index'"
            ).use { it.moveToFirst() }
        )
        assertFalse(
            db.query(
                "SELECT 1 FROM sqlite_master WHERE type = 'index' " +
                    "AND name = 'index_message_node_conversation_id'"
            ).use { it.moveToFirst() }
        )
        db.query("SELECT mutation_id, entity_type, entity_id, created_at FROM sync_outbox").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("legacy-tomb-conversation-deleted-conversation", cursor.getString(0))
            assertEquals("conversation", cursor.getString(1))
            assertEquals("deleted-conversation", cursor.getString(2))
            assertEquals(123L, cursor.getLong(3))
        }
        helper.close()
    }

    @Test
    fun `credentials from another devices backup preserve opaque records and isolate only affected workspaces`() = runBlocking {
        var repaired = false
        val (_, db, store) = device("restored") {
            if (!repaired) throw javax.crypto.AEADBadTagException()
            it.removePrefix("foreign:")
        }
        val localId = Uuid.random().toString()
        db.workspaceDao().upsert(WorkspaceEntity(localId, "本地", localId, createdAt = 1, updatedAt = 1))
        val settings =
            SshWorkspaceSettings("host", username = "me", remoteDir = "/srv", encryptedPassword = "foreign:password")
        val passwordId = Uuid.random().toString()
        val keyId = Uuid.random().toString()
        val password = WorkspaceEntity(
            passwordId,
            "密码工作区",
            passwordId,
            createdAt = 1,
            updatedAt = 1,
            type = "SSH",
            sshConfig = JsonInstant.encodeToString(settings)
        )
        val key = password.copy(
            id = keyId,
            root = keyId,
            name = "私钥工作区",
            sshConfig = JsonInstant.encodeToString(
                settings.copy(encryptedPassword = null, encryptedPrivateKey = "foreign:key")
            )
        )
        db.workspaceDao().upsert(password)
        db.workspaceDao().upsert(key)
        val snapshot = store.snapshot()
        assertTrue(snapshot.containsKey("workspace" to localId))
        assertFalse(snapshot.containsKey("workspace" to passwordId))
        assertFalse(snapshot.containsKey("workspace" to keyId))
        assertEquals(2, store.issues.size)
        assertTrue(store.issues.any { it.message.contains("密码工作区") && it.message.contains("SSH 密码") })
        assertTrue(store.issues.any { it.message.contains("私钥工作区") && it.message.contains("SSH 私钥") })
        assertFalse(store.issues.any { it.message.contains("foreign:") })
        assertEquals(password.sshConfig, db.workspaceDao().getById(passwordId)!!.sshConfig)
        assertEquals(key.sshConfig, db.workspaceDao().getById(keyId)!!.sshConfig)
        repaired = true
        assertEquals(3, store.snapshot().keys.count { it.first == "workspace" })
        assertTrue(store.issues.isEmpty())
    }

    @Test
    fun `workspace configuration and ssh credentials round trip between independent devices`() = runBlocking {
        val (phoneFiles, phoneDb, phone) = device("phone")
        val (watchFiles, watchDb, watch) = device("watch")
        val id = Uuid.random().toString()
        phoneDb.workspaceDao().upsert(WorkspaceEntity(id, "本地项目", id, "READY", 1, 2, shellCompatibilityMode = true))
        watchDb.workspaceDao().upsert(WorkspaceEntity(id, "旧名称", "watch-root", "DISABLED", 1, 2))
        val privateFile = File(phoneFiles, "workspaces/$id/files/private.txt").apply {
            parentFile!!.mkdirs()
            writeText("phone only")
        }
        val watchPrivate = File(watchFiles, "workspaces/watch-root/files/private.txt").apply {
            parentFile!!.mkdirs()
            writeText("watch only")
        }
        val sshId = Uuid.random().toString()
        phoneDb.workspaceDao().upsert(WorkspaceEntity(
            sshId,
            "服务器",
            sshId,
            createdAt = 1,
            updatedAt = 2,
            type = "SSH",
            sshConfig = JsonInstant.encodeToString(SshWorkspaceSettings(
                "server",
                username = "me",
                remoteDir = "/srv",
                encryptedPassword = "phone:password",
                encryptedPrivateKey = "phone:key",
                encryptedPassphrase = "phone:phrase"
            ))
        ))
        val snapshot = phone.snapshot()
        assertTrue(snapshot.keys.all { it.first == "workspace" })
        snapshot.forEach { (key, value) -> watch.apply(key.first, key.second, value) }
        val local = watchDb.workspaceDao().getById(id)!!
        assertEquals("本地项目", local.name)
        assertEquals("watch-root", local.root)
        assertEquals("DISABLED", local.shellStatus)
        assertFalse(local.shellCompatibilityMode)
        assertEquals("watch:password", watchDb.workspaceDao().getById(sshId)!!.sshSettings()!!.encryptedPassword)
        assertEquals("watch:key", watchDb.workspaceDao().getById(sshId)!!.sshSettings()!!.encryptedPrivateKey)
        watch.apply("workspace", id, null)
        assertEquals("phone only", privateFile.readText())
        assertEquals("watch only", watchPrivate.readText())
    }

    @Test
    fun `skills wait for every blob and install nested resources as one bundle`() = runBlocking {
        val (sourceFiles, _, source) = device("source")
        val (targetFiles, targetDb, target) = device("target")
        File(sourceFiles, "skills/demo/SKILL.md").apply {
            parentFile!!.mkdirs()
            writeText("---\nname: demo\ndescription: demo\n---\nbody")
        }
        File(sourceFiles, "skills/demo/references/data.txt").apply {
            parentFile!!.mkdirs()
            writeText("nested")
        }
        val entry = source.snapshot().entries.single { it.key.first == "skill_bundle" }
        target.apply(entry.key.first, entry.key.second, entry.value)
        target.materializeResources()
        assertFalse(File(targetFiles, "skills/demo").exists())
        assertEquals(entry.value, target.snapshot()[entry.key])
        File(sourceFiles, "sync_blobs").copyRecursively(File(targetFiles, "sync_blobs"), overwrite = true)
        target.materializeResources()
        assertEquals("nested", File(targetFiles, "skills/demo/references/data.txt").readText())
        assertTrue(
            targetDb.syncCoverageDao().resource(entry.key.first, entry.key.second)!!.materializedHash.isNotBlank()
        )
        assertEquals(entry.value, target.snapshot()[entry.key])
        target.apply(entry.key.first, entry.key.second, null)
        assertFalse(File(targetFiles, "skills/demo").exists())
        assertFalse(target.snapshot().containsKey(entry.key))
    }

    @Test
    fun `fifteen matching foreground downloads do not create background conflicts`() = runBlocking {
        val (sourceFiles, _, source) = device("source")
        val (targetFiles, targetDb, target) = device("target")
        repeat(15) { i ->
            File(sourceFiles, "upload/$i.jpg").apply { parentFile!!.mkdirs(); writeText("image-$i") }
        }
        val entries = source.snapshot().filterKeys { it.first == "file_asset" }
        assertEquals(15, entries.size)
        entries.forEach { (k, v) -> target.apply(k.first, k.second, v) }
        for (dir in listOf("upload", "sync_blobs")) {
            File(sourceFiles, dir).copyRecursively(File(targetFiles, dir), overwrite = true)
        }
        repeat(2) { target.materializeResources() }
        assertTrue(targetDb.syncV2Dao().getUnresolvedConflicts().isEmpty())
        entries.keys.forEach { k ->
            assertTrue(targetDb.syncCoverageDao().resource(k.first, k.second)!!.materializedHash.isNotEmpty())
        }
    }

    @Test
    fun `foreground installation rejects a superseded manifest and reuses a verified blob`() = runBlocking {
        val (sourceFiles, _, source) = device("source")
        val (targetFiles, targetDb, target) = device("target")
        val path = "upload/sample.jpg"
        for (version in listOf("first", "second version")) {
            File(sourceFiles, path).apply { parentFile!!.mkdirs(); writeText(version) }
            val entry = source.snapshot().entries.single { it.key.first == "file_asset" }
            val previous = target.managedAsset(path)
            target.apply(entry.key.first, entry.key.second, entry.value)
            File(sourceFiles, "sync_blobs").copyRecursively(File(targetFiles, "sync_blobs"), overwrite = true)
            if (previous != null) assertFalse(target.installManagedAsset(previous))
            assertTrue(target.installManagedAsset(target.managedAsset(path)!!))
            assertEquals(version, File(targetFiles, path).readText())
        }
        target.materializeResources()
        assertTrue(targetDb.syncV2Dao().getUnresolvedConflicts().isEmpty())
    }

    @Test
    fun `remote file updates preserve local changes made while blobs are downloading`() = runBlocking {
        val (sourceFiles, _, source) = device("source")
        val (targetFiles, targetDb, target) = device("target")
        File(sourceFiles, "upload/data.txt").apply {
            parentFile!!.mkdirs()
            writeText("remote")
        }
        val local = File(targetFiles, "upload/data.txt").apply {
            parentFile!!.mkdirs()
            writeText("old")
        }
        val entry = source.snapshot().entries.single { it.key.first == "file_asset" }
        target.apply(entry.key.first, entry.key.second, entry.value)
        assertEquals(entry.value, target.snapshot()[entry.key])
        val originalTime = local.lastModified()
        local.writeText("new")
        assertTrue(local.setLastModified(originalTime))
        File(sourceFiles, "sync_blobs").copyRecursively(File(targetFiles, "sync_blobs"), overwrite = true)
        target.materializeResources()
        assertEquals("remote", local.readText())
        val conflict = targetDb.syncV2Dao().getUnresolvedConflicts().single()
        val saved = JsonInstant.decodeFromString<SyncBlobFile>(conflict.localPayload)
        assertTrue(conflict.title.contains("data.txt"))
        assertEquals("new", File(targetFiles, saved.blobPath).readText())
    }

    @Test
    fun `same numeric local usage id does not overwrite a different devices record or duplicate a retry`() = runBlocking {
        val (_, sourceDb, source) = device("source")
        val (_, targetDb, target) = device("target")
        fun usage(tokens: Int) = UsageRecordEntity(createdAt = 1, source = "CHAT", providerId = null, modelId = null,
            modelName = null, assistantId = null, conversationId = null, promptTokens = tokens, completionTokens = 1, cachedTokens = 0)
        sourceDb.usageRecordDao().insert(usage(10))
        targetDb.usageRecordDao().insert(usage(20))
        val entry = source.snapshot().entries.single { it.key.first == "usage_record" }
        repeat(3) { target.apply(entry.key.first, entry.key.second, entry.value) }
        assertEquals(2, targetDb.syncCoverageDao().usage().size)
        assertEquals(30L, targetDb.usageRecordDao().getTotals().promptTokens)
    }

    @Test
    fun `schema 33 migrates without data loss and generates stable ids across restored backups`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val schema = javaClass.classLoader!!.getResourceAsStream(
            "me.rerere.rikkahub.data.db.AppDatabase/33.json"
        )!!.bufferedReader().use {
            JsonInstant.parseToJsonElement(
                it.readText()
            ).jsonObject.getValue("database").jsonObject
        }
        suspend fun migrate(name: String, firstId: Int): List<String> {
            val helper = FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                    .callback(object : SupportSQLiteOpenHelper.Callback(33) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            schema.getValue("entities").jsonArray.forEach { element ->
                                val entity = element.jsonObject
                                val table = entity.getValue("tableName").jsonPrimitive.content
                                db.execSQL(
                                    entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)
                                )
                                entity["indices"]?.jsonArray?.forEach {
                                    db.execSQL(
                                        it.jsonObject.getValue(
                                            "createSql"
                                        ).jsonPrimitive.content.replace("\${TABLE_NAME}", table)
                                    )
                                }
                            }
                            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
                            repeat(2) { offset ->
                                db.execSQL(
                                    "INSERT INTO usage_record (id, created_at, source, prompt_tokens, completion_tokens, cached_tokens) VALUES (?, 10, 'CHAT', 7, 2, 0)",
                                    arrayOf(firstId + offset)
                                )
                                db.execSQL(
                                    "INSERT INTO genmediaentity (id, path, model_id, prompt, create_at, type) VALUES (?, 'images/example.png', 'model', 'prompt', 10, 'image_generation')",
                                    arrayOf(firstId + offset)
                                )
                            }
                        }
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    }).build()
            )
            helper.writableDatabase
            helper.close()
            val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .allowMainThreadQueries().addMigrations(Migration_33_34, Migration_34_35, Migration_35_36, Migration_36_37, Migration_37_38).build()
            databases.add(db)
            val usage = db.syncCoverageDao().usage()
            val media = db.syncCoverageDao().generatedMedia()
            assertEquals(2, usage.size)
            assertEquals(2, media.size)
            assertEquals(2, usage.map { it.syncId }.toSet().size)
            assertEquals(14L, db.usageRecordDao().getTotals().promptTokens)
            assertTrue(db.syncCoverageDao().resources().isEmpty())
            return usage.map { it.syncId } + media.map { it.syncId }
        }
        assertEquals(migrate("old-phone", 1), migrate("restored-watch", 91))
    }

    @Test
    fun `official version 34 gains sync tables and stable ids without losing records`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = File(temporary.newFolder("official-v34"), "legacy.db").absolutePath
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(34) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE workspaces (" +
                                "id TEXT NOT NULL PRIMARY KEY, storage_mounts TEXT NOT NULL DEFAULT '[]')"
                        )
                        db.execSQL("INSERT INTO workspaces (id, storage_mounts) VALUES ('workspace', '[]')")
                        db.execSQL(
                            "CREATE TABLE usage_record (" +
                                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                                "created_at INTEGER NOT NULL, source TEXT NOT NULL, provider_id TEXT, " +
                                "model_id TEXT, model_name TEXT, assistant_id TEXT, conversation_id TEXT, " +
                                "prompt_tokens INTEGER NOT NULL, completion_tokens INTEGER NOT NULL, cached_tokens INTEGER NOT NULL)"
                        )
                        db.execSQL("CREATE INDEX index_usage_record_created_at ON usage_record (created_at)")
                        db.execSQL(
                            "INSERT INTO usage_record (created_at, source, prompt_tokens, completion_tokens, cached_tokens) " +
                                "VALUES (10, 'CHAT', 7, 2, 0)"
                        )
                        db.execSQL(
                            "CREATE TABLE genmediaentity (" +
                                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, path TEXT NOT NULL, model_id TEXT NOT NULL, " +
                                "prompt TEXT NOT NULL, create_at INTEGER NOT NULL, type TEXT NOT NULL, source_paths TEXT)"
                        )
                        db.execSQL(
                            "INSERT INTO genmediaentity (path, model_id, prompt, create_at, type) " +
                                "VALUES ('images/example.png', 'model', 'prompt', 10, 'image_generation')"
                        )
                        db.execSQL(
                            "CREATE TABLE message_node (" +
                                "id TEXT NOT NULL PRIMARY KEY, conversation_id TEXT NOT NULL, node_index INTEGER NOT NULL, " +
                                "messages TEXT NOT NULL, select_index INTEGER NOT NULL)"
                        )
                        db.execSQL(
                            "CREATE INDEX index_message_node_conversation_id_node_index " +
                                "ON message_node (conversation_id, node_index)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        val db = helper.writableDatabase
        Migration_34_35.migrate(db)

        val usageId = db.query("SELECT sync_id FROM usage_record").use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getString(0)
        }
        val mediaId = db.query("SELECT sync_id FROM genmediaentity").use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getString(0)
        }
        assertTrue(usageId.isNotBlank())
        assertTrue(mediaId.isNotBlank())
        assertEquals(
            "[]",
            db.query("SELECT storage_mounts FROM workspaces WHERE id = 'workspace'").use {
                assertTrue(it.moveToFirst())
                it.getString(0)
            },
        )
        assertTrue(
            db.query("PRAGMA table_info(workspaces)").use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                buildSet { while (cursor.moveToNext()) add(cursor.getString(nameIndex)) }.contains("storage_mounts")
            }
        )
        assertTrue(
            db.query("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sync_outbox'")
                .use { it.moveToFirst() }
        )
        assertTrue(
            db.query(
                "SELECT 1 FROM sqlite_master WHERE type = 'index' " +
                    "AND name = 'index_message_node_conversation_id_node_index'"
            ).use { it.moveToFirst() }
        )
        assertEquals(1, db.query("SELECT COUNT(*) FROM usage_record").use { it.moveToFirst(); it.getInt(0) })
        assertEquals(1, db.query("SELECT COUNT(*) FROM genmediaentity").use { it.moveToFirst(); it.getInt(0) })
        helper.close()
    }

    @Test
    fun `first received deletion suppresses old local asset without removing referenced bytes`() = runBlocking {
        val (files, _, store) = device("device")
        val file = File(files, "upload/old.txt").apply {
            parentFile!!.mkdirs()
            writeText("old")
        }
        store.apply("file_asset", SyncCoverageStore.pathId("upload/old.txt"), null)
        assertTrue(file.isFile)
        assertTrue(store.snapshot().keys.none { it.first == "file_asset" })
    }

    @Test
    fun `confirming a selected conflict version waits for its bytes without reuploading old disk content`() = runBlocking {
        val (sourceFiles, _, source) = device("source")
        val (targetFiles, targetDb, target) = device("target")
        File(sourceFiles, "upload/data.txt").apply {
            parentFile!!.mkdirs()
            writeText("chosen conflict")
        }
        File(targetFiles, "upload/data.txt").apply {
            parentFile!!.mkdirs()
            writeText("old authoritative")
        }
        val entry = source.snapshot().entries.single { it.key.first == "file_asset" }
        target.apply(entry.key.first, entry.key.second, entry.value)
        target.confirmLocal(entry.key.first, entry.key.second, entry.value)
        assertTrue(targetDb.syncV2Dao().getAllOutboxOrdered().isEmpty())
        File(sourceFiles, "sync_blobs").copyRecursively(File(targetFiles, "sync_blobs"), overwrite = true)
        target.materializeResources()
        assertEquals("chosen conflict", File(targetFiles, "upload/data.txt").readText())
    }

    @Test
    fun `memory progress waits for a deferred conversation instead of becoming a local deletion`() = runBlocking {
        val (_, db, store) = device("device")
        val id = Uuid.random().toString()
        val nodeId = Uuid.random().toString()
        val message = UIMessage(role = MessageRole.USER, parts = emptyList())
        val ids = listOf("$nodeId:${message.id}")
        val payload = JsonInstant.encodeToString(MemoryProgressSyncPayload(
            id,
            42,
            CanonicalSyncHash.sha256Hex(ids.joinToString("\n")),
            ids
        ))
        store.apply("memory_progress", id, payload)
        repeat(2) { assertEquals(payload, store.snapshot()["memory_progress" to id]) }
        db.conversationDao().insert(ConversationEntity(id, "assistant", "title", "[]", 1, 1, "[]", false))
        db.messageNodeDao().insert(MessageNodeEntity(nodeId, id, 0, JsonInstant.encodeToString(listOf(message)), 0))
        store.snapshot()
        assertEquals(42L, db.memoryConsolidationDao().getConsolidatedAt(id))
        store.apply("memory_progress", id, null)
        assertTrue(store.snapshot().keys.none { it.first == "memory_progress" })
    }
}
