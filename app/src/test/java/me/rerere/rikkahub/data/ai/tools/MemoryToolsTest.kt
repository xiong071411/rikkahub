package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.repository.FakeMemoryDAO
import me.rerere.rikkahub.data.repository.MemoryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class MemoryToolsTest {
    private val repository = MemoryRepository(FakeMemoryDAO())
    private val tools = buildMemoryTools(repository, "assistant").associateBy { it.name }

    private suspend fun call(name: String, args: JsonObjectBuilder.() -> Unit): JsonObject {
        val output = tools.getValue(name).execute(buildJsonObject(args))
        return Json.parseToJsonElement((output.single() as UIMessagePart.Text).text).jsonObject
    }

    private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.content

    @Test
    fun `a written file can be read back and edited with the returned version`() = runBlocking {
        val written = call(MemoryToolNames.WRITE) {
            put("path", "/topics/food.md")
            put("content", "- [stated] Likes noodles\n")
            put("if_version", "new")
        }
        val read = call(MemoryToolNames.READ) {
            put("path", buildJsonArray { add("/topics/food.md"); add("/topics/none.md") })
        }
        val file = read.getValue("files").jsonArray.single().jsonObject

        assertEquals(written.string("version"), file.string("version"))
        assertEquals("- [stated] Likes noodles\n", file.string("content"))
        assertEquals(listOf("/topics/none.md"), read.getValue("not_found").jsonArray.map { it.jsonPrimitive.content })

        val appended = call(MemoryToolNames.APPEND) {
            put("path", "/topics/food.md")
            put("content", "- [stated] Allergic to peanuts")
            put("if_version", file.string("version"))
        }
        assertNull(appended["error"])
        assertEquals(
            "- [stated] Likes noodles\n- [stated] Allergic to peanuts\n",
            repository.getFile("assistant", "/topics/food.md")?.content,
        )
    }

    @Test
    fun `learning search keeps complete chapters and falls back to original text when uncertain`() = runBlocking {
        val path = "/areas/learning/math.md"
        val original = "# 共性\n先核对定义域\n## 圆锥曲线\n- 双曲线离心率\n  注意反例\n- 渐近线\n## 数列\n- 等差\n## 立体几何\n- 线面角"
        call(MemoryToolNames.WRITE) {
            put("path", path)
            put("content", original)
            put("if_version", "new")
        }
        val search = learningMemoryTool(repository, "assistant")
        suspend fun find(vararg topics: String): JsonObject {
            val output = search.execute(buildJsonObject {
                put("path", path)
                put("topics", buildJsonArray { topics.forEach { add(it) } })
                put("assistant_id", "other")
            })
            return Json.parseToJsonElement((output.single() as UIMessagePart.Text).text).jsonObject
        }
        val matched = find("双曲线", "渐近线")
        assertEquals("chapters", matched.string("mode"))
        val chapter = matched.getValue("files").jsonArray.single().jsonObject
        assertEquals(original.substringBefore("## 数列"), chapter.string("content"))
        assertFalse(chapter.containsKey("version"))
        for (topics in listOf(listOf("双曲线", "未知概念"), listOf("双曲线", "等差"), listOf("整卷复习"), emptyList())) {
            val result = find(*topics.toTypedArray())
            assertEquals("full", result.string("mode"))
            assertEquals(original, result.getValue("files").jsonArray.single().jsonObject.string("content"))
        }
        val other = learningMemoryTool(repository, "other").execute(buildJsonObject {
            put("path", path)
            put("topics", "离心率")
            put("assistant_id", "assistant")
        })
        assertFalse((other.single() as UIMessagePart.Text).text.contains("注意反例"))
        assertFalse(tools.containsKey(MemoryToolNames.SEARCH_LEARNING))
    }

    @Test
    fun `memory_read accepts a single path string`() = runBlocking {
        repository.writeFile("assistant", "/profile.md", "- [stated] Name is Lin\n")

        val read = call(MemoryToolNames.READ) { put("path", "/profile.md") }

        assertEquals("/profile.md", read.getValue("files").jsonArray.single().jsonObject.string("path"))
    }

    @Test
    fun `a version conflict returns the latest content so the edit can be retried`() = runBlocking {
        repository.writeFile("assistant", "/topics/food.md", "- [stated] Likes noodles\n")
        val current = repository.getFile("assistant", "/topics/food.md")!!

        val conflict = call(MemoryToolNames.STR_REPLACE) {
            put("path", "/topics/food.md")
            put("old_str", "noodles")
            put("new_str", "rice")
            put("if_version", "stale")
        }

        assertNotNull(conflict["error"])
        assertEquals(current.version, conflict.string("current_version"))
        assertEquals(current.content, conflict.string("current_content"))

        val retried = call(MemoryToolNames.STR_REPLACE) {
            put("path", "/topics/food.md")
            put("old_str", "noodles")
            put("new_str", "rice")
            put("if_version", conflict.string("current_version"))
        }
        assertNull(retried["error"])
        assertEquals("- [stated] Likes rice\n", repository.getFile("assistant", "/topics/food.md")?.content)
    }

    @Test
    fun `editing a missing file points to creating it`() = runBlocking {
        val result = call(MemoryToolNames.APPEND) {
            put("path", "/topics/none.md")
            put("content", "- line")
            put("if_version", "abc")
        }

        assertTrue(result.string("error")!!.contains("does not exist"))
        assertNull(result["current_content"])
    }

    @Test
    fun `card and ID numbers are refused and nothing is written`() = runBlocking {
        val card = call(MemoryToolNames.WRITE) {
            put("path", "/topics/finance.md")
            put("content", "- [stated] Card number is 4111 1111 1111 1111\n")
            put("if_version", "new")
        }
        val id = call(MemoryToolNames.WRITE) {
            put("path", "/profile.md")
            put("content", "- [stated] 身份证号11010519491231002X\n")
            put("if_version", "new")
        }

        assertTrue(card.string("error")!!.contains("bank card number"))
        assertTrue(id.string("error")!!.contains("ID number"))
        assertTrue(repository.getFiles("assistant").isEmpty())
    }

    @Test
    fun `ordinary numbers are not mistaken for card or ID numbers`() {
        assertNull(findForbiddenMemoryContent("Phone is +86 138 0013 8000, order 2026100812345678"))
        assertNull(findForbiddenMemoryContent("Born 1990-05-17, moved in 2021"))
        assertNotNull(findForbiddenMemoryContent("SSN 123-45-6789"))
    }

    @Test
    fun `memory_delete removes the file and memory_list reflects it`() = runBlocking {
        repository.writeFile("assistant", "/people/mom.md", "content")
        repository.writeFile("assistant", "/topics/food.md", "content")
        val version = repository.getFile("assistant", "/people/mom.md")!!.version

        val people = call(MemoryToolNames.LIST) { put("path_prefix", "/people/") }
        assertEquals(listOf("/people/mom.md"), people.getValue("files").jsonArray.map { it.jsonObject.string("path") })

        val deleted = call(MemoryToolNames.DELETE) {
            put("path", "/people/mom.md")
            put("if_version", version)
        }
        assertEquals("true", deleted.string("deleted"))
        assertFalse(call(MemoryToolNames.LIST) {}.toString().contains("/people/mom.md"))
    }

    @Test
    fun `cross-assistant memory tools can list, search, and read all assistants and global memory`() = runBlocking {
        val currentId = Uuid.parse("10000000-0000-0000-0000-000000000001")
        val tutorId = Uuid.parse("10000000-0000-0000-0000-000000000002")
        val globalUserId = Uuid.parse("10000000-0000-0000-0000-000000000003")
        val assistants = listOf(
            Assistant(id = currentId, name = "总管助手", enableCrossAssistantSearch = true),
            Assistant(id = tutorId, name = "全科辅导助手", enableMemory = true),
            Assistant(id = globalUserId, name = "生活助手", enableMemory = true, useGlobalMemory = true),
        )
        repository.writeFile(currentId.toString(), "/profile.md", "- [stated] Current profile\n")
        repository.writeFile(
            tutorId.toString(),
            "/areas/learning/physics.md",
            "---\nname: physics\ntitle: 物理薄弱点\ndescription: 电磁感应与洛伦兹力错题\n---\n\n- [observed] 电磁感应楞次定律容易判断反\n",
        )
        repository.writeFile(
            MemoryRepository.GLOBAL_MEMORY_ID,
            "/topics/food.md",
            "- [stated] 不吃香菜\n",
        )

        val crossTools = buildMemoryTools(
            repository = repository,
            assistantId = currentId.toString(),
            crossAssistantScope = CrossAssistantMemoryScope(assistants = assistants),
            readOnly = true,
        ).associateBy { it.name }

        // 只读模式下不暴露写工具
        assertEquals(setOf(MemoryToolNames.READ, MemoryToolNames.LIST), crossTools.keys)

        suspend fun callCross(name: String, args: JsonObjectBuilder.() -> Unit): JsonObject {
            val output = crossTools.getValue(name).execute(buildJsonObject(args))
            return Json.parseToJsonElement((output.single() as UIMessagePart.Text).text).jsonObject
        }

        // 1. 不带过滤参数时列出所有助手与全局记忆
        val allListed = callCross(MemoryToolNames.LIST) {}
        val allFiles = allListed.getValue("files").jsonArray.map { it.jsonObject }
        assertEquals(3, allFiles.size)
        assertTrue(allFiles.any { it.string("assistant_id") == tutorId.toString() && it.string("assistant_name") == "全科辅导助手" })
        assertTrue(allFiles.any { it.string("assistant_id") == MemoryRepository.GLOBAL_MEMORY_ID })

        // 2. 关键词检索支持跨助手正文匹配并返回摘要片段
        val searched = callCross(MemoryToolNames.LIST) { put("query", "楞次定律") }
        val hit = searched.getValue("files").jsonArray.single().jsonObject
        assertEquals(tutorId.toString(), hit.string("assistant_id"))
        assertEquals("/areas/learning/physics.md", hit.string("path"))
        assertTrue(hit.string("snippet")!!.contains("楞次定律"))

        // 3. 传入使用全局记忆的助手 UUID，自动解析到 __global__ 记忆库
        val globalRead = callCross(MemoryToolNames.READ) {
            put("assistant_id", globalUserId.toString())
            put("path", buildJsonArray { add("/topics/food.md") })
        }
        val globalFile = globalRead.getValue("files").jsonArray.single().jsonObject
        assertEquals(MemoryRepository.GLOBAL_MEMORY_ID, globalFile.string("assistant_id"))
        assertTrue(globalFile.string("content")!!.contains("不吃香菜"))

        // 4. 跨助手读取隔离助手的记忆文件
        val tutorRead = callCross(MemoryToolNames.READ) {
            put("assistant_id", tutorId.toString())
            put("path", "/areas/learning/physics.md")
        }
        val tutorFile = tutorRead.getValue("files").jsonArray.single().jsonObject
        assertEquals("全科辅导助手", tutorFile.string("assistant_name"))
        assertTrue(tutorFile.string("content")!!.contains("电磁感应"))
    }
}
