package me.rerere.rikkahub.data.study

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.model.StudyAskDraft
import me.rerere.rikkahub.data.model.StudyPackBundleDto
import me.rerere.rikkahub.data.model.StudyQaLinkCreateRequestDto
import me.rerere.rikkahub.data.model.formatStudyPromptContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyModelsAndMigrationTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun bundleDeserializationMatchesServerContract() {
        val raw = """
            {
              "pack": {
                "id": "2026-12-12-stage-review",
                "assistantId": "ast-1",
                "title": "12-12 阶段复习",
                "subjects": ["数学", "物理", "化学"],
                "defaultConversationId": "conv-1",
                "subjectConversations": {"物理": "conv-phy"},
                "revision": 3,
                "nodeCount": 1,
                "qaCount": 1,
                "assetCount": 1,
                "updatedAt": 1797600000000
              },
              "nodes": [
                {
                  "id": "n-1",
                  "packId": "2026-12-12-stage-review",
                  "parentId": "",
                  "nodeType": "item",
                  "subject": "物理",
                  "title": "第 1 题 正方形磁场",
                  "sortOrder": 1,
                  "depth": 1,
                  "updatedAt": 1797600000000
                }
              ],
              "blocks": [
                {
                  "id": "b-1",
                  "packId": "2026-12-12-stage-review",
                  "nodeId": "n-1",
                  "blockType": "markdown",
                  "title": "解题步骤",
                  "contentMd": "由洛伦兹力提供向心力",
                  "plainText": "由洛伦兹力提供向心力",
                  "sortOrder": 1,
                  "updatedAt": 1797600000000
                }
              ],
              "blockAssets": [
                {
                  "id": "ba-1",
                  "packId": "2026-12-12-stage-review",
                  "nodeId": "n-1",
                  "blockId": "b-1",
                  "assetId": "a-1",
                  "sha256": "abc123",
                  "relPath": "study_assets/ab/abc123.png",
                  "assetKind": "diagram",
                  "mimeType": "image/png",
                  "relation": "diagram",
                  "caption": "图 1 轨迹",
                  "humanLoc": "58 号卷选择第 3 题"
                }
              ],
              "qaLinks": []
            }
        """.trimIndent()
        val bundle = json.decodeFromString<StudyPackBundleDto>(raw)
        assertEquals("2026-12-12-stage-review", bundle.pack.id)
        assertEquals("conv-phy", bundle.pack.subjectConversations["物理"])
        assertEquals(1, bundle.nodes.size)
        assertEquals(1, bundle.blocks.size)
        assertEquals("diagram", bundle.blockAssets.first().relation)

        val encodedReq = json.encodeToString(
            StudyQaLinkCreateRequestDto(
                packId = bundle.pack.id,
                nodeId = "n-1",
                blockId = "b-1",
                conversationId = "conv-phy",
                messageId = "msg-1",
                bindDefaultConversation = true,
                subject = "物理",
            )
        )
        assertTrue(encodedReq.contains("\"bindDefaultConversation\":true"))
    }

    @Test
    fun promptContextFormatsAndTruncatesSafely() {
        val ctx = formatStudyPromptContext(
            titlePath = "12-12 阶段复习 · 物理",
            quoteText = "洛伦兹力提供向心力",
            blockTitle = "解题步骤",
            blockContent = "推导内容".repeat(1200),
            maxChars = 400,
        )
        assertTrue(ctx.contains("[资料中心引用上下文]"))
        assertTrue(ctx.length <= 400)
        assertTrue(ctx.endsWith("(内容已截断)"))
    }

    @Test
    fun askDraftPreservesIndependentSessionChoice() {
        val defaultDraft = StudyAskDraft(
            targetConversationId = "conv-default",
            packId = "p1",
            nodeId = "n1",
            blockId = "b1",
            titlePath = "物理",
            quoteText = "引用",
            subject = "物理",
        )
        val independentDraft = defaultDraft.copy(
            targetConversationId = "conv-new",
            bindDefaultConversation = false,
        )
        assertTrue(defaultDraft.bindDefaultConversation)
        assertTrue(!independentDraft.bindDefaultConversation)
    }
}
