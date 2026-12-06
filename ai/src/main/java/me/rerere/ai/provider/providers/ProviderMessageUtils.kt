package me.rerere.ai.provider.providers

import me.rerere.ai.ui.GoogleThoughtMetadata
import me.rerere.ai.ui.ToolStepMetadata
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.metadataAs

/**
 * 消息 parts 按工具边界分组的结果
 * - Content: 普通内容（Text、Image、Reasoning 等）
 * - Tools: 同一步骤内连续的已执行工具
 */
internal sealed class PartGroup {
    data class Content(val parts: List<UIMessagePart>) : PartGroup()
    data class Tools(val tools: List<UIMessagePart.Tool>) : PartGroup()
}

/**
 * 将消息 parts 按工具边界分组
 *
 * 例如 [Text1, Tool1, Tool2, Text2, Tool3] 会分组为:
 * - Content([Text1])
 * - Tools([Tool1, Tool2])
 * - Content([Text2])
 * - Tools([Tool3])
 *
 * 连续两步工具调用之间如果没有文本或思考块，依靠 [ToolStepMetadata.stepIndex] 切分步骤，
 * 避免把跨步骤的顺序工具调用合并成单次并行调用而破坏历史前缀缓存。
 * 对于尚未记录 stepIndex 的历史 Gemini 消息，按每轮首个 functionCall 携带 thoughtSignature 的规范兜底切分。
 */
internal fun groupPartsByToolBoundary(parts: List<UIMessagePart>): List<PartGroup> {
    val groups = mutableListOf<PartGroup>()
    val currentContent = mutableListOf<UIMessagePart>()
    val currentTools = mutableListOf<UIMessagePart.Tool>()
    var currentToolStep: Int? = null

    fun flushContent() {
        if (currentContent.isNotEmpty()) {
            groups.add(PartGroup.Content(currentContent.toList()))
            currentContent.clear()
        }
    }

    fun flushTools() {
        if (currentTools.isNotEmpty()) {
            groups.add(PartGroup.Tools(currentTools.toList()))
            currentTools.clear()
        }
        currentToolStep = null
    }

    for (part in parts) {
        if (part is UIMessagePart.Tool && part.isExecuted) {
            flushContent()
            val partStep = part.metadataAs<ToolStepMetadata>()?.stepIndex
            val startsNewBatch = currentTools.isNotEmpty() && (
                (currentToolStep != null && partStep != null && partStep != currentToolStep) ||
                    (currentToolStep != null && partStep == null) ||
                    (currentToolStep == null && partStep != null) ||
                    (
                        currentToolStep == null &&
                            partStep == null &&
                            !part.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature.isNullOrEmpty()
                        )
                )
            if (startsNewBatch) {
                flushTools()
            }
            if (currentTools.isEmpty()) {
                currentToolStep = partStep
            }
            currentTools.add(part)
        } else {
            flushTools()
            currentContent.add(part)
        }
    }

    flushContent()
    flushTools()
    return groups
}
