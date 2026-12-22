package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import me.rerere.rikkahub.data.repository.memoryId
import java.time.Instant

object MemoryToolNames {
    const val SEARCH_LEARNING = "search_learning_memory"
    const val READ = "memory_read"
    const val WRITE = "memory_write"
    const val STR_REPLACE = "memory_str_replace"
    const val APPEND = "memory_append"
    const val DELETE = "memory_delete"
    const val LIST = "memory_list"

    /** 会改动记忆库的工具 */
    val WRITES = setOf(WRITE, STR_REPLACE, APPEND, DELETE)
}

internal fun learningMemoryTool(repository: MemoryRepository, owner: String) = Tool(
    name = MemoryToolNames.SEARCH_LEARNING,
    description = "Read complete matching learning chapters for one focused question. " +
        "Returns full files when uncertain. For exams, review or edits use memory_read directly.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                for (key in listOf("path", "topics")) {
                    put(key, buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                        put("minItems", 1)
                        if (key == "path") put("maxItems", MAX_READ_PATHS)
                        put("description", if (key == "path") "Relevant /areas/learning/ paths from memory_listing"
                        else "All relevant concepts, including prerequisites, in the notes' language")
                    })
                }
            },
            required = listOf("path", "topics"),
        )
    },
    execute = { args ->
        fun values(key: String): List<String> = when (val input = args.jsonObject[key]) {
            is JsonArray -> input.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOfNotNull(input.contentOrNull)
            else -> emptyList()
        }
        val paths = values("path")
        require(paths.size in 1..MAX_READ_PATHS) { "Provide 1–20 learning paths from memory_listing." }
        val files = repository.getFiles(owner)
        withContext(Dispatchers.Default) {
            val result = searchLearningMemory(files, paths, values("topics"))
            listOf(UIMessagePart.Text(result.toString()))
        }
    },
)

private const val MAX_READ_PATHS = 20
private const val MAX_CROSS_LIST_RESULTS = 100
private const val MEMORY_SNIPPET_LENGTH = 200
private val MEMORY_QUERY_SPACE = Regex("\\s+")

private const val IF_VERSION_DESCRIPTION =
    "The version returned by the most recent read or write of this file"

/** 跨助手记忆只读检索上下文；写入工具始终只操作当前助手自身的记忆库 */
data class CrossAssistantMemoryScope(
    val assistants: List<Assistant>,
)

/**
 * 记忆库的读写工具，[assistantId] 决定当前助手默认读写的记忆库（助手自己的或全局的）。
 * 当 [crossAssistantScope] 非空时，[MemoryToolNames.LIST] 和 [MemoryToolNames.READ] 支持跨助手检索与读取；
 * [readOnly] 为 true 时仅暴露只读检索工具，不暴露写入与删除工具。
 *
 * 何时读、何时写由 system prompt 里的记忆片段约束，这里只描述每个工具本身。
 */
fun buildMemoryTools(
    repository: MemoryRepository,
    assistantId: String,
    crossAssistantScope: CrossAssistantMemoryScope? = null,
    readOnly: Boolean = false,
): List<Tool> {
    val crossAssistant = crossAssistantScope != null
    val readTool = Tool(
        name = MemoryToolNames.READ,
        description = if (crossAssistant) {
            "Read one or more memory files from the current assistant or another assistant (via assistant_id from memory_list). Returns each file's content and version."
        } else {
            "Read one or more memory files. Returns each file's content and version."
        },
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path", buildJsonObject {
                        put("type", "array")
                        put("items", buildJsonObject { put("type", "string") })
                        put("maxItems", MAX_READ_PATHS)
                        put("description", "Paths of the files to read, e.g. [\"/topics/food.md\"]")
                    })
                    if (crossAssistant) {
                        put(
                            "assistant_id",
                            stringSchema(
                                "Optional assistant ID or \"${MemoryRepository.GLOBAL_MEMORY_ID}\" from memory_list; omit to read from the current assistant's memory"
                            ),
                        )
                    }
                },
                required = listOf("path")
            )
        },
        execute = { args ->
            // 有些模型只读一个文件时会直接传字符串
            val paths = when (val path = args.jsonObject["path"]) {
                is JsonArray -> path.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> listOfNotNull(path.contentOrNull)
                else -> emptyList()
            }.take(MAX_READ_PATHS)
            if (paths.isEmpty()) error("path is required")

            val requestedAssistantId = (args.jsonObject["assistant_id"] as? JsonPrimitive)?.contentOrNull?.trim()
            val targetStoreId = if (crossAssistantScope != null && !requestedAssistantId.isNullOrEmpty()) {
                resolveMemoryStoreId(requestedAssistantId, assistantId, crossAssistantScope)
            } else {
                assistantId
            }
            val targetStoreName = crossAssistantScope?.let { memoryStoreDisplayName(targetStoreId, it.assistants) }

            val files = paths.associateWith { repository.getFile(targetStoreId, it) }
            toolOutput {
                put("files", buildJsonArray {
                    files.values.filterNotNull().forEach { file ->
                        add(buildJsonObject {
                            if (targetStoreName != null) {
                                put("assistant_id", targetStoreId)
                                put("assistant_name", targetStoreName)
                            }
                            put("path", file.path)
                            put("version", file.version)
                            put("content", file.content)
                        })
                    }
                })
                val notFound = files.filterValues { it == null }.keys
                if (notFound.isNotEmpty()) {
                    put("not_found", buildJsonArray { notFound.forEach { add(it) } })
                }
            }
        }
    )

    val listTool = Tool(
        name = MemoryToolNames.LIST,
        description = if (crossAssistant) {
            "List or keyword-search memory files across all assistants (including global memory), optionally filtered by assistant_id, path_prefix, or query."
        } else {
            "List memory files (path, size, update time), optionally filtered by path prefix."
        },
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("path_prefix", stringSchema("Only list files whose path starts with this, e.g. /people/"))
                    if (crossAssistant) {
                        put(
                            "assistant_id",
                            stringSchema(
                                "Optional assistant ID or \"${MemoryRepository.GLOBAL_MEMORY_ID}\" to filter by; omit or pass \"all\" to search across all assistants"
                            ),
                        )
                        put(
                            "query",
                            stringSchema("Optional keyword(s) to search across paths, titles, descriptions, aliases, and file contents"),
                        )
                    }
                }
            )
        },
        execute = { args ->
            val prefix = (args.jsonObject["path_prefix"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (crossAssistantScope == null) {
                val files = repository.getFiles(assistantId).filter { it.path.startsWith(prefix) }
                toolOutput {
                    put("files", buildJsonArray {
                        files.forEach { file ->
                            add(buildJsonObject {
                                put("path", file.path)
                                put("size", file.content.toByteArray().size)
                                put("updated_at", Instant.ofEpochMilli(file.updatedAt).toString())
                            })
                        }
                    })
                }
            } else {
                val requestedAssistantId = (args.jsonObject["assistant_id"] as? JsonPrimitive)?.contentOrNull?.trim()
                val filterStoreId = when {
                    requestedAssistantId.isNullOrEmpty() || requestedAssistantId.equals("all", ignoreCase = true) -> null
                    else -> resolveMemoryStoreId(requestedAssistantId, assistantId, crossAssistantScope)
                }
                val query = (args.jsonObject["query"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val terms = if (query.isEmpty()) emptyList() else query.split(MEMORY_QUERY_SPACE).filter { it.isNotEmpty() }

                val candidates = if (filterStoreId != null) {
                    repository.getFiles(filterStoreId).map { filterStoreId to it }
                } else {
                    repository.getAllFiles().map { entity ->
                        entity.assistantId to MemoryFile(
                            path = entity.path,
                            content = entity.content,
                            updatedAt = entity.updatedAt,
                        )
                    }
                }.filter { (_, file) ->
                    file.path.startsWith(prefix) && (terms.isEmpty() || file.matchesMemoryTerms(terms))
                }

                val limited = candidates.take(MAX_CROSS_LIST_RESULTS)
                toolOutput {
                    put("files", buildJsonArray {
                        limited.forEach { (storeId, file) ->
                            add(buildJsonObject {
                                put("assistant_id", storeId)
                                put("assistant_name", memoryStoreDisplayName(storeId, crossAssistantScope.assistants))
                                put("path", file.path)
                                if (file.title.isNotEmpty()) put("title", file.title)
                                if (file.description.isNotEmpty()) put("description", file.description)
                                if (file.aliases.isNotEmpty()) {
                                    put("aliases", buildJsonArray { file.aliases.forEach { add(it) } })
                                }
                                put("size", file.content.toByteArray().size)
                                put("updated_at", Instant.ofEpochMilli(file.updatedAt).toString())
                                if (terms.isNotEmpty()) {
                                    extractMemorySnippet(file.content, terms)?.let { put("snippet", it) }
                                }
                            })
                        }
                    })
                    if (candidates.size > limited.size) {
                        put("truncated", true)
                        put("total", candidates.size)
                    }
                }
            }
        }
    )

    if (readOnly) {
        return listOf(readTool, listTool)
    }

    return listOf(
        readTool,
        Tool(
            name = MemoryToolNames.WRITE,
            description = """
                Create a memory file or overwrite it entirely. content is the complete file; lines not included are removed.
                if_version: pass "new" for a new file, or the version returned by the most recent read or write of an existing file.
            """.trimIndent(),
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject {
                        put("path", stringSchema("Path of the file, e.g. /topics/food.md"))
                        put("content", stringSchema("The complete file content"))
                        put("if_version", stringSchema("\"new\" for a new file, otherwise the file's current version"))
                    },
                    required = listOf("path", "content", "if_version")
                )
            },
            execute = { args ->
                val path = args.string("path")
                val content = args.string("content")
                guarded(content) {
                    repository.writeFile(assistantId, path, content, args.string("if_version"))
                }.toToolOutput(path)
            }
        ),
        Tool(
            name = MemoryToolNames.STR_REPLACE,
            description = """
                Replace the single occurrence of old_str in a memory file with new_str. An empty new_str deletes it.
                Rejected when old_str matches zero or several places.
            """.trimIndent(),
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject {
                        put("path", stringSchema("Path of the file"))
                        put("old_str", stringSchema("Text to replace; must match exactly one place"))
                        put("new_str", stringSchema("Replacement text; empty to delete"))
                        put("if_version", stringSchema(IF_VERSION_DESCRIPTION))
                    },
                    required = listOf("path", "old_str", "new_str", "if_version")
                )
            },
            execute = { args ->
                val path = args.string("path")
                val newStr = args.string("new_str")
                guarded(newStr) {
                    repository.replaceInFile(assistantId, path, args.string("old_str"), newStr, args.string("if_version"))
                }.toToolOutput(path)
            }
        ),
        Tool(
            name = MemoryToolNames.APPEND,
            description = "Append one line to the end of a memory file.",
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject {
                        put("path", stringSchema("Path of the file"))
                        put("content", stringSchema("The line to append"))
                        put("if_version", stringSchema(IF_VERSION_DESCRIPTION))
                    },
                    required = listOf("path", "content", "if_version")
                )
            },
            execute = { args ->
                val path = args.string("path")
                val content = args.string("content")
                if (content.isBlank()) error("content must not be blank")
                guarded(content) {
                    repository.appendToFile(assistantId, path, content, args.string("if_version"))
                }.toToolOutput(path)
            }
        ),
        Tool(
            name = MemoryToolNames.DELETE,
            description = "Delete an entire memory file. Only use when the user explicitly asks to forget a whole topic.",
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject {
                        put("path", stringSchema("Path of the file"))
                        put("if_version", stringSchema(IF_VERSION_DESCRIPTION))
                    },
                    required = listOf("path", "if_version")
                )
            },
            execute = { args ->
                val path = args.string("path")
                repository.deleteFile(assistantId, path, args.string("if_version")).toToolOutput(path)
            }
        ),
        listTool,
    )
}

internal fun resolveMemoryStoreId(
    requested: String,
    currentStoreId: String,
    scope: CrossAssistantMemoryScope,
): String = when {
    requested.equals("current", ignoreCase = true) -> currentStoreId
    requested == MemoryRepository.GLOBAL_MEMORY_ID -> MemoryRepository.GLOBAL_MEMORY_ID
    else -> scope.assistants.find { it.id.toString() == requested }?.memoryId ?: requested
}

internal fun memoryStoreDisplayName(storeId: String, assistants: List<Assistant>): String {
    if (storeId == MemoryRepository.GLOBAL_MEMORY_ID) {
        val sharedNames = assistants.filter { it.useGlobalMemory }
            .map { it.name.ifBlank { it.id.toString() } }
        return if (sharedNames.isEmpty()) "Global Memory" else "Global Memory (${sharedNames.joinToString(", ")})"
    }
    return assistants.find { it.id.toString() == storeId }?.name?.takeIf { it.isNotBlank() } ?: storeId
}

private fun MemoryFile.matchesMemoryTerms(terms: List<String>): Boolean = terms.all { term ->
    path.contains(term, ignoreCase = true) ||
        title.contains(term, ignoreCase = true) ||
        description.contains(term, ignoreCase = true) ||
        aliases.any { it.contains(term, ignoreCase = true) } ||
        content.contains(term, ignoreCase = true)
}

private fun extractMemorySnippet(
    content: String,
    terms: List<String>,
    maxChars: Int = MEMORY_SNIPPET_LENGTH,
): String? {
    val hitIndex = terms.mapNotNull { term ->
        content.indexOf(term, ignoreCase = true).takeIf { it >= 0 }
    }.minOrNull() ?: return null
    val start = (hitIndex - 60).coerceAtLeast(0)
    val end = (start + maxChars).coerceAtMost(content.length)
    val raw = content.substring(start, end).replace(MEMORY_QUERY_SPACE, " ").trim()
    if (raw.isEmpty()) return null
    val prefix = if (start > 0) "..." else ""
    val suffix = if (end < content.length) "..." else ""
    return "$prefix$raw$suffix"
}

/** 这次工具调用成功改动的记忆文件路径；不是写工具、还没执行或写入被拒绝时返回 null */
fun UIMessagePart.Tool.memoryWritePath(): String? {
    if (toolName !in MemoryToolNames.WRITES || !isExecuted) return null
    val result = runCatching {
        Json.parseToJsonElement(output.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
    }.getOrNull() as? JsonObject ?: return null
    if ("error" in result) return null
    return (result["path"] as? JsonPrimitive)?.contentOrNull
}

private fun stringSchema(description: String) = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun JsonElement.string(key: String): String =
    (jsonObject[key] as? JsonPrimitive)?.contentOrNull ?: error("$key is required")

private fun toolOutput(builder: JsonObjectBuilder.() -> Unit): List<UIMessagePart> =
    listOf(UIMessagePart.Text(buildJsonObject(builder).toString()))

private inline fun guarded(content: String, write: () -> MemoryWriteResult): MemoryWriteResult {
    val forbidden = findForbiddenMemoryContent(content) ?: return write()
    return MemoryWriteResult.Rejected(
        "Refused: the content looks like it contains $forbidden, which is never stored in memory. " +
            "Leave it out, and tell the user in one sentence that it cannot be saved."
    )
}

// 冲突时带上最新内容和版本，模型可以在同一轮里合并后重试
private fun MemoryWriteResult.toToolOutput(path: String): List<UIMessagePart> = toolOutput {
    when (val result = this@toToolOutput) {
        is MemoryWriteResult.Success -> {
            val file = result.file
            put("path", file?.path ?: path)
            if (file != null) put("version", file.version) else put("deleted", true)
        }

        is MemoryWriteResult.Conflict -> putConflict(path, result.current)
        is MemoryWriteResult.Rejected -> put("error", result.reason)
    }
}

private fun JsonObjectBuilder.putConflict(path: String, current: MemoryFile?) {
    if (current == null) {
        put(
            "error",
            "$path does not exist. Create it with ${MemoryToolNames.WRITE} and " +
                "if_version=\"${MemoryRepository.NEW_FILE_VERSION}\"."
        )
        return
    }
    put(
        "error",
        "Version conflict: $path already exists or has changed since you read it. " +
            "Merge your change into current_content and retry with current_version."
    )
    put("current_version", current.version)
    put("current_content", current.content)
}
