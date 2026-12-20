package me.rerere.rikkahub.data.ai.tools

import android.net.Uri
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.data.db.entity.StudyPackEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.data.model.StudySearchResultDto
import java.io.File
import java.time.Instant

object StudyToolNames {
    const val LIST_PACKS = "study_list_packs"
    const val SEARCH = "study_search"
    const val READ_BLOCK = "study_read_block"
    const val GET_QA_HISTORY = "study_get_qa_history"
    const val GET_SOURCE = "study_get_source"
}

private const val STUDY_QUERY_MAX_LEN = 120
private const val STUDY_LIST_DEFAULT_LIMIT = 60
private const val STUDY_LIST_MAX_LIMIT = 120
private const val STUDY_SEARCH_DEFAULT_LIMIT = 10
private const val STUDY_SEARCH_MAX_LIMIT = 20
private const val STUDY_READ_DEFAULT_CHARS = 6000
private const val STUDY_READ_MAX_CHARS = 12000
private const val STUDY_QA_DEFAULT_LIMIT = 10
private const val STUDY_QA_MAX_LIMIT = 25
private const val STUDY_SOURCE_HARD_MAX_IMAGES = 2

data class StudyBlockToolSnapshot(
    val pack: StudyPackEntity,
    val node: StudyNodeEntity?,
    val titlePath: String,
    val block: StudyBlockEntity,
    val assets: List<StudyBlockAssetEntity>,
)

data class StudyNodeToolSnapshot(
    val pack: StudyPackEntity,
    val node: StudyNodeEntity,
    val titlePath: String,
    val blocks: List<StudyBlockEntity>,
    val assets: List<StudyBlockAssetEntity>,
)

/**
 * 学习模式资料中心只读检索接口，便于工具层解耦并支持纯 Robolectric 单元测试。
 */
interface StudyToolDataSource {
    suspend fun listAccessiblePacks(assistantId: String): List<StudyPackEntity>
    suspend fun getPackOutline(packId: String, assistantId: String): Pair<StudyPackEntity, List<StudyNodeEntity>>?
    suspend fun searchForTool(
        query: String,
        assistantId: String,
        packId: String?,
        subject: String?,
        limit: Int,
    ): List<StudySearchResultDto>

    suspend fun readBlockForTool(blockId: String, assistantId: String, packId: String? = null): StudyBlockToolSnapshot?
    suspend fun readNodeForTool(nodeId: String, assistantId: String, packId: String? = null): StudyNodeToolSnapshot?
    suspend fun getQaHistoryForTool(
        assistantId: String,
        packId: String?,
        nodeId: String?,
        blockId: String?,
        limit: Int,
    ): List<StudyQaLinkEntity>

    suspend fun getSourceAssetsForTool(
        assistantId: String,
        assetId: String?,
        blockId: String?,
        nodeId: String?,
        packId: String?,
        relation: String?,
    ): List<StudyBlockAssetEntity>

    suspend fun resolveAssetFileForTool(asset: StudyBlockAssetEntity): File?
}

/**
 * 为开启学习记忆模式的助手构建 5 个资料中心只读检索工具。
 * - 所有查询均在 dataSource 层强制按 assistantId 隔离（仅可见本助手与公共资料包）；
 * - `study_get_source` 默认只返回索引元数据，仅在显式 include_images=true 时拉取最多 2 张图片，保护手表内存与 Token。
 */
fun createStudyTools(
    dataSource: StudyToolDataSource,
    assistantId: String,
): List<Tool> = listOf(
    Tool(
        name = StudyToolNames.LIST_PACKS,
        description = "List study review packs accessible to this assistant, or inspect the outline tree (nodeId/title/subject/summary) of a specific pack via pack_id.",
        systemPrompt = { _, _ ->
            """
            <study_hub_tools>
            You have read-only tools for the student's weekly Study Hub (资料中心).
            Division of responsibility: memory files store long-term weaknesses and learning profile, while Study Hub tools retrieve concrete weekly review notes, problem walkthroughs, formulas, raw worksheet photos, and past QA links.
            Recommended flow: use study_list_packs when the student refers to a week/period or subject vaguely; use study_search to locate specific formulas or problems; use study_read_block to read full content and asset IDs (pass pack_id from study_search so uncached packs can sync on demand); use study_get_qa_history (optionally paired with conversation_read) to inspect past sticking points; only call study_get_source with include_images=true (max 2 images) when inspecting original photos or diagrams is necessary.
            </study_hub_tools>
            """.trimIndent()
        },
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("pack_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional pack ID to list its outline nodes; omit to list all accessible study packs")
                    })
                    put("subject", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional subject filter when listing a pack outline, e.g. 数学 / 物理 / 化学")
                    })
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put("description", "Maximum outline nodes to return (default: 60, max: 120)")
                    })
                }
            )
        },
        execute = { input ->
            val args = input as? JsonObject ?: return@Tool studyError("Expected a JSON object.")
            val packId = args.optString("pack_id")
            val subject = args.optString("subject")
            val limit = args.optInt("limit", STUDY_LIST_DEFAULT_LIMIT, 1, STUDY_LIST_MAX_LIMIT)
            if (packId == null) {
                val packs = dataSource.listAccessiblePacks(assistantId)
                studyJsonResult(
                    buildJsonObject {
                        put("count", packs.size)
                        put("packs", buildJsonArray {
                            packs.forEach { pack ->
                                add(buildJsonObject {
                                    put("packId", pack.id)
                                    put("title", pack.title)
                                    put("subtitle", pack.subtitle)
                                    put("periodStart", pack.periodStart)
                                    put("periodEnd", pack.periodEnd)
                                    put("subjectsJson", pack.subjectsJson)
                                    put("nodeCount", pack.nodeCount)
                                    put("qaCount", pack.qaCount)
                                    put("assetCount", pack.assetCount)
                                })
                            }
                        })
                    },
                )
            } else {
                val pair = dataSource.getPackOutline(packId, assistantId)
                    ?: return@Tool studyError("Study pack not found or not accessible: $packId")
                val (pack, rawNodes) = pair
                val filtered = if (subject == null) {
                    rawNodes
                } else {
                    rawNodes.filter {
                        it.subject.equals(subject, ignoreCase = true) ||
                            it.subject.contains(subject, ignoreCase = true)
                    }
                }
                val sliced = filtered.take(limit)
                studyJsonResult(
                    buildJsonObject {
                        put("packId", pack.id)
                        put("title", pack.title)
                        put("periodStart", pack.periodStart)
                        put("periodEnd", pack.periodEnd)
                        put("totalNodes", filtered.size)
                        put("truncated", filtered.size > sliced.size)
                        put("nodes", buildJsonArray {
                            sliced.forEach { node ->
                                add(buildJsonObject {
                                    put("nodeId", node.id)
                                    put("parentId", node.parentId)
                                    put("nodeType", node.nodeType)
                                    put("subject", node.subject)
                                    put("title", node.title)
                                    put("summary", node.summary.take(120))
                                    put("depth", node.depth)
                                })
                            }
                        })
                    },
                )
            }
        },
    ),
    Tool(
        name = StudyToolNames.SEARCH,
        description = "Search across accessible weekly Study Hub materials (formulas, problem statements, notes, explanations). Returns concise snippets and IDs for follow-up with study_read_block.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("query", buildJsonObject {
                        put("type", "string")
                        put("description", "Search keywords, e.g. 正方形磁场 / 洛伦兹力 / 双曲线")
                    })
                    put("subject", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional subject filter, e.g. 数学 / 物理 / 化学")
                    })
                    put("pack_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional study pack ID to restrict search scope")
                    })
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put("description", "Maximum search results to return (default: 10, max: 20)")
                    })
                },
                required = listOf("query"),
            )
        },
        execute = { input ->
            val args = input as? JsonObject ?: return@Tool studyError("Expected a JSON object.")
            val query = args.optString("query")?.take(STUDY_QUERY_MAX_LEN)
                ?: return@Tool studyError("Parameter 'query' is required.")
            val subject = args.optString("subject")
            val packId = args.optString("pack_id")
            val limit = args.optInt("limit", STUDY_SEARCH_DEFAULT_LIMIT, 1, STUDY_SEARCH_MAX_LIMIT)
            val hits = dataSource.searchForTool(query, assistantId, packId, subject, limit)
            studyJsonResult(
                buildJsonObject {
                    put("query", query)
                    put("count", hits.size)
                    put("results", buildJsonArray {
                        hits.forEach { hit ->
                            add(buildJsonObject {
                                put("packId", hit.packId)
                                put("packTitle", hit.packTitle)
                                put("nodeId", hit.nodeId)
                                put("nodeTitle", hit.nodeTitle)
                                put("blockId", hit.blockId)
                                put("subject", hit.subject)
                                put("title", hit.title)
                                put("snippet", hit.snippet)
                            })
                        }
                    })
                },
            )
        },
    ),
    Tool(
        name = StudyToolNames.READ_BLOCK,
        description = "Read the full Markdown/LaTeX content and linked image metadata of a specific Study Hub block (block_id) or all blocks in a node (node_id). Supports character pagination via offset and max_chars.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("block_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Specific block ID from study_search")
                    })
                    put("node_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Node/question ID from study_list_packs or study_search (used when block_id is omitted)")
                    })
                    put("pack_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional pack ID from study_search or study_list_packs; enables on-demand cloud sync when not cached locally")
                    })
                    put("offset", buildJsonObject {
                        put("type", "integer")
                        put("description", "Starting character offset for long content pagination (default: 0)")
                    })
                    put("max_chars", buildJsonObject {
                        put("type", "integer")
                        put("description", "Maximum characters to return per call (default: 6000, max: 12000)")
                    })
                }
            )
        },
        execute = { input ->
            val args = input as? JsonObject ?: return@Tool studyError("Expected a JSON object.")
            val blockId = args.optString("block_id")
            val nodeId = args.optString("node_id")
            val packId = args.optString("pack_id")
            if (blockId == null && nodeId == null) {
                return@Tool studyError("Either 'block_id' or 'node_id' is required.")
            }
            val offset = args.optInt("offset", 0, 0, Int.MAX_VALUE)
            val maxChars = args.optInt("max_chars", STUDY_READ_DEFAULT_CHARS, 200, STUDY_READ_MAX_CHARS)

            if (blockId != null) {
                val snap = dataSource.readBlockForTool(blockId, assistantId, packId)
                    ?: return@Tool studyError("Study block not found or not accessible: $blockId")
                val fullText = snap.block.contentMd.ifBlank { snap.block.plainText }
                val safeOffset = offset.coerceAtMost(fullText.length)
                val endIdx = (safeOffset + maxChars).coerceAtMost(fullText.length)
                val slice = fullText.substring(safeOffset, endIdx)
                val truncated = endIdx < fullText.length
                studyJsonResult(
                    buildJsonObject {
                        put("mode", "block")
                        put("packId", snap.pack.id)
                        put("nodeId", snap.block.nodeId)
                        put("blockId", snap.block.id)
                        put("blockType", snap.block.blockType)
                        put("title", snap.block.title)
                        put("titlePath", snap.titlePath)
                        put("totalChars", fullText.length)
                        put("offset", safeOffset)
                        put("truncated", truncated)
                        if (truncated) put("nextOffset", endIdx)
                        put("contentMd", slice)
                        put("assets", assetsToJsonArray(snap.assets))
                    },
                )
            } else {
                val snap = dataSource.readNodeForTool(nodeId!!, assistantId, packId)
                    ?: return@Tool studyError("Study node not found or not accessible: $nodeId")
                val combined = buildString {
                    snap.blocks.forEachIndexed { idx, blk ->
                        if (idx > 0) append("\n\n---\n\n")
                        append("[blockId=").append(blk.id).append(" | ").append(blk.blockType).append("] ")
                        if (blk.title.isNotBlank()) append(blk.title)
                        append('\n')
                        append(blk.contentMd.ifBlank { blk.plainText })
                    }
                }
                val safeOffset = offset.coerceAtMost(combined.length)
                val endIdx = (safeOffset + maxChars).coerceAtMost(combined.length)
                val slice = combined.substring(safeOffset, endIdx)
                val truncated = endIdx < combined.length
                studyJsonResult(
                    buildJsonObject {
                        put("mode", "node")
                        put("packId", snap.pack.id)
                        put("nodeId", snap.node.id)
                        put("subject", snap.node.subject)
                        put("title", snap.node.title)
                        put("summary", snap.node.summary)
                        put("titlePath", snap.titlePath)
                        put("blockCount", snap.blocks.size)
                        put("totalChars", combined.length)
                        put("offset", safeOffset)
                        put("truncated", truncated)
                        if (truncated) put("nextOffset", endIdx)
                        put("contentMd", slice)
                        put("assets", assetsToJsonArray(snap.assets))
                    },
                )
            }
        },
    ),
    Tool(
        name = StudyToolNames.GET_QA_HISTORY,
        description = "Retrieve past QA records linked to a Study Hub block, node, or pack (or recent QA across accessible packs when omitted). Returns conversationId/messageId so you can follow up with conversation_read if available.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("block_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional block ID to query QA records for")
                    })
                    put("node_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional node ID to query QA records for")
                    })
                    put("pack_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional pack ID to query QA records for")
                    })
                    put("limit", buildJsonObject {
                        put("type", "integer")
                        put("description", "Maximum QA records to return (default: 10, max: 25)")
                    })
                }
            )
        },
        execute = { input ->
            val args = input as? JsonObject ?: return@Tool studyError("Expected a JSON object.")
            val packId = args.optString("pack_id")
            val nodeId = args.optString("node_id")
            val blockId = args.optString("block_id")
            val limit = args.optInt("limit", STUDY_QA_DEFAULT_LIMIT, 1, STUDY_QA_MAX_LIMIT)
            val records = dataSource.getQaHistoryForTool(assistantId, packId, nodeId, blockId, limit)
            studyJsonResult(
                buildJsonObject {
                    put("count", records.size)
                    put("qaLinks", buildJsonArray {
                        records.forEach { link ->
                            add(buildJsonObject {
                                put("id", link.id)
                                put("packId", link.packId)
                                put("nodeId", link.nodeId)
                                put("blockId", link.blockId)
                                put("conversationId", link.conversationId)
                                put("messageId", link.messageId)
                                put("titlePath", link.titlePath)
                                put("quoteText", link.quoteText)
                                put("questionPreview", link.questionPreview)
                                put("createdAt", Instant.ofEpochMilli(link.createdAt).toString())
                            })
                        }
                    })
                },
            )
        },
    ),
    Tool(
        name = StudyToolNames.GET_SOURCE,
        description = "Fetch original worksheet photo or diagram metadata linked to a Study Hub asset/block/node/pack. Defaults to metadata only; pass include_images=true to attach at most 2 image files for visual inspection.",
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("asset_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Specific assetId returned by study_read_block")
                    })
                    put("block_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional block ID to list linked assets")
                    })
                    put("node_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional node ID to list linked assets")
                    })
                    put("pack_id", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional pack ID to list linked assets")
                    })
                    put("relation", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray {
                            add(JsonPrimitive("all"))
                            add(JsonPrimitive("raw_source"))
                            add(JsonPrimitive("diagram"))
                        })
                        put("description", "Filter asset relation: raw_source (original photo), diagram, or all (default)")
                    })
                    put("include_images", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Whether to download and attach actual image bytes for multimodal inspection (default: false)")
                    })
                    put("max_images", buildJsonObject {
                        put("type", "integer")
                        put("description", "Maximum images to attach when include_images=true (default: 2, hard max: 2)")
                    })
                }
            )
        },
        execute = { input ->
            val args = input as? JsonObject ?: return@Tool studyError("Expected a JSON object.")
            val assetId = args.optString("asset_id")
            val blockId = args.optString("block_id")
            val nodeId = args.optString("node_id")
            val packId = args.optString("pack_id")
            if (assetId == null && blockId == null && nodeId == null && packId == null) {
                return@Tool studyError("Provide at least one of 'asset_id', 'block_id', 'node_id', or 'pack_id'.")
            }
            val relationRaw = args.optString("relation")?.lowercase()
            val relationFilter = when (relationRaw) {
                null, "all" -> null
                "raw_source", "diagram" -> relationRaw
                else -> return@Tool studyError("Invalid 'relation': expected 'all', 'raw_source', or 'diagram'.")
            }
            val includeImages = (args["include_images"] as? JsonPrimitive)?.booleanOrNull ?: false
            val maxImages = args.optInt("max_images", STUDY_SOURCE_HARD_MAX_IMAGES, 1, STUDY_SOURCE_HARD_MAX_IMAGES)

            val assets = dataSource.getSourceAssetsForTool(
                assistantId = assistantId,
                assetId = assetId,
                blockId = blockId,
                nodeId = nodeId,
                packId = packId,
                relation = relationFilter,
            )
            val attachedParts = mutableListOf<UIMessagePart>()
            val attachedIds = mutableListOf<String>()
            val failedIds = mutableListOf<String>()
            if (includeImages && assets.isNotEmpty()) {
                for (asset in assets.take(maxImages)) {
                    val file = dataSource.resolveAssetFileForTool(asset)
                    if (file != null && file.isFile) {
                        // 统一用 Android Uri.fromFile 生成标准 file:// 前缀，确保所有 Provider 图片编码器可识别
                        attachedParts.add(UIMessagePart.Image(url = Uri.fromFile(file).toString()))
                        attachedIds.add(asset.assetId)
                    } else {
                        failedIds.add(asset.assetId)
                    }
                }
            }
            val payload = buildJsonObject {
                put("count", assets.size)
                put("includeImages", includeImages)
                put("attachedCount", attachedIds.size)
                if (attachedIds.isNotEmpty()) {
                    put("attachedAssetIds", buildJsonArray { attachedIds.forEach { add(JsonPrimitive(it)) } })
                }
                if (failedIds.isNotEmpty()) {
                    put("failedAssetIds", buildJsonArray { failedIds.forEach { add(JsonPrimitive(it)) } })
                }
                if (includeImages && assets.size > maxImages) {
                    put("note", "Hard-capped to $maxImages images per call to protect memory and token budget. Specify asset_id to fetch others.")
                }
                put("assets", assetsToJsonArray(assets))
            }
            buildList {
                add(UIMessagePart.Text(payload.toString()))
                addAll(attachedParts)
            }
        },
    ),
)

private fun assetsToJsonArray(assets: List<StudyBlockAssetEntity>): JsonArray = buildJsonArray {
    assets.forEach { asset ->
        add(buildJsonObject {
            put("assetId", asset.assetId)
            put("packId", asset.packId)
            put("nodeId", asset.nodeId)
            put("blockId", asset.blockId)
            put("relation", asset.relation)
            put("assetKind", asset.assetKind)
            put("humanLoc", asset.humanLoc)
            put("caption", asset.caption)
            put("mimeType", asset.mimeType)
            put("width", asset.width)
            put("height", asset.height)
        })
    }
}

private fun JsonObject.optString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.optInt(key: String, default: Int, min: Int, max: Int): Int =
    (this[key] as? JsonPrimitive)?.intOrNull?.coerceIn(min, max) ?: default

private fun studyJsonResult(obj: JsonObject): List<UIMessagePart> =
    listOf(UIMessagePart.Text(obj.toString()))

private fun studyError(message: String): List<UIMessagePart> =
    listOf(UIMessagePart.Text(buildJsonObject { put("error", message) }.toString()))
