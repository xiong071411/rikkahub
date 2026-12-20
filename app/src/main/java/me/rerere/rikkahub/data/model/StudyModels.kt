package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable

@Serializable
data class StudyPackDto(
    val id: String,
    val assistantId: String = "",
    val title: String,
    val subtitle: String = "",
    val periodStart: String = "",
    val periodEnd: String = "",
    val subjects: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val defaultConversationId: String = "",
    val subjectConversations: Map<String, String> = emptyMap(),
    val revision: Long = 1L,
    val nodeCount: Int = 0,
    val qaCount: Int = 0,
    val assetCount: Int = 0,
    val updatedAt: Long = 0L,
)

@Serializable
data class StudyNodeDto(
    val id: String,
    val packId: String,
    val parentId: String = "",
    val nodeType: String = "section",
    val subject: String = "",
    val title: String,
    val subtitle: String = "",
    val summary: String = "",
    val sortOrder: Int = 0,
    val depth: Int = 0,
    val meta: Map<String, String> = emptyMap(),
    val updatedAt: Long = 0L,
)

@Serializable
data class StudyBlockDto(
    val id: String,
    val packId: String,
    val nodeId: String,
    val blockType: String = "markdown",
    val title: String = "",
    val contentMd: String = "",
    val plainText: String = "",
    val sortOrder: Int = 0,
    val meta: Map<String, String> = emptyMap(),
    val updatedAt: Long = 0L,
)

@Serializable
data class StudyBlockAssetDto(
    val id: String,
    val packId: String,
    val nodeId: String = "",
    val blockId: String = "",
    val assetId: String,
    val sha256: String = "",
    val relPath: String = "",
    val assetKind: String = "raw_source",
    val mimeType: String = "image/jpeg",
    val width: Int = 0,
    val height: Int = 0,
    val relation: String = "raw_source",
    val caption: String = "",
    val humanLoc: String = "",
    val sortOrder: Int = 0,
)

@Serializable
data class StudyQaLinkDto(
    val id: String,
    val packId: String,
    val nodeId: String,
    val blockId: String = "",
    val conversationId: String,
    val messageId: String,
    val nodeMsgId: String = "",
    val quoteText: String = "",
    val titlePath: String = "",
    val questionPreview: String = "",
    val createdAt: Long = 0L,
)

@Serializable
data class StudyPacksResponseDto(
    val packs: List<StudyPackDto> = emptyList(),
)

@Serializable
data class StudyPackBundleDto(
    val pack: StudyPackDto,
    val nodes: List<StudyNodeDto> = emptyList(),
    val blocks: List<StudyBlockDto> = emptyList(),
    val blockAssets: List<StudyBlockAssetDto> = emptyList(),
    val qaLinks: List<StudyQaLinkDto> = emptyList(),
)

@Serializable
data class StudyQaLinksResponseDto(
    val links: List<StudyQaLinkDto> = emptyList(),
)

@Serializable
data class StudyQaLinkCreateRequestDto(
    val id: String? = null,
    val packId: String,
    val nodeId: String,
    val blockId: String = "",
    val conversationId: String,
    val messageId: String,
    val nodeMsgId: String = "",
    val quoteText: String = "",
    val titlePath: String = "",
    val questionPreview: String = "",
    val bindDefaultConversation: Boolean = true,
    val subject: String = "",
)

@Serializable
data class StudySearchResultDto(
    val packId: String,
    val packTitle: String = "",
    val nodeId: String,
    val nodeTitle: String = "",
    val blockId: String = "",
    val subject: String = "",
    val title: String = "",
    val snippet: String = "",
)

@Serializable
data class StudySearchResponseDto(
    val results: List<StudySearchResultDto> = emptyList(),
)

/**
 * 资料中心跳转至聊天页时携带的待提问引用草稿（仅内存传递，不改变消息同步结构）。
 */
data class StudyAskDraft(
    val targetConversationId: String,
    val packId: String,
    val nodeId: String,
    val blockId: String,
    val titlePath: String,
    val quoteText: String,
    val subject: String,
    val attachedAssetLocalPath: String? = null,
    /** 是否将目标会话绑定为本期/学科默认答疑会话；选择「新开独立会话」时为 false */
    val bindDefaultConversation: Boolean = true,
)

internal const val STUDY_CONTEXT_SINGLE_MAX_CHARS = 3500
internal const val STUDY_CONTEXT_COMPACT_MAX_CHARS = 800
internal const val STUDY_CONTEXT_TOTAL_BUDGET_CHARS = 12000
internal const val STUDY_CONTEXT_HARD_MAX_CHARS = 16000

/** 拼接发往上游 LLM 的隐式资料引用上下文（限长防撑爆上下文窗口）。 */
internal fun formatStudyPromptContext(
    titlePath: String,
    quoteText: String,
    blockTitle: String,
    blockContent: String,
    maxChars: Int = STUDY_CONTEXT_SINGLE_MAX_CHARS,
): String {
    val body = buildString {
        append("[资料中心引用上下文]\n")
        if (titlePath.isNotBlank()) {
            append("来源位置：").append(titlePath.trim()).append('\n')
        }
        if (quoteText.isNotBlank()) {
            append("学生选中/引用片段：").append(quoteText.trim()).append('\n')
        }
        if (blockTitle.isNotBlank()) {
            append("所在版块：").append(blockTitle.trim()).append('\n')
        }
        if (blockContent.isNotBlank()) {
            append("版块原文：\n").append(blockContent.trim())
        }
    }
    return truncateStudyContext(body, maxChars)
}

/** 重复引用同一资料块或超出单次请求总预算时使用的精简上下文，保持历史前缀稳定并节省 Token。 */
internal fun formatCompactStudyPromptContext(
    titlePath: String,
    quoteText: String,
    blockTitle: String,
    blockId: String,
    nodeId: String,
    note: String,
    fallbackPreview: String = "",
    maxChars: Int = STUDY_CONTEXT_COMPACT_MAX_CHARS,
): String {
    val body = buildString {
        append("[资料中心引用上下文（精简）]\n")
        if (titlePath.isNotBlank()) {
            append("来源位置：").append(titlePath.trim()).append('\n')
        }
        if (quoteText.isNotBlank()) {
            append("学生选中/引用片段：").append(quoteText.trim()).append('\n')
        }
        if (blockTitle.isNotBlank()) {
            append("所在版块：").append(blockTitle.trim()).append('\n')
        }
        if (blockId.isNotBlank() || nodeId.isNotBlank()) {
            val loc = buildList {
                if (nodeId.isNotBlank()) add("nodeId=$nodeId")
                if (blockId.isNotBlank()) add("blockId=$blockId")
            }.joinToString(", ")
            append("资料定位：").append(loc).append('\n')
        }
        if (fallbackPreview.isNotBlank()) {
            append("正文摘录：").append(fallbackPreview.trim()).append('\n')
        }
        append("说明：").append(note.trim())
    }
    return truncateStudyContext(body, maxChars)
}

private fun truncateStudyContext(body: String, maxChars: Int): String {
    val safeMax = maxChars.coerceAtLeast(1)
    if (body.length <= safeMax) return body
    val suffix = "\n...(内容已截断)"
    return if (safeMax <= suffix.length) {
        body.take(safeMax)
    } else {
        body.take(safeMax - suffix.length) + suffix
    }
}
