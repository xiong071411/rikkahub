package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.data.model.StudyAskDraft

/**
 * 内存级待提问引用暂存器：用于在「资料中心详情页 -> 聊天页」之间无痛传递引用块/划词信息，
 * 不依赖 Intent/SavedStateHandle 大小限制，也不破坏 Sync V2 消息结构。
 */
class StudyAskSessionStore {
    private val _pendingDraft = MutableStateFlow<StudyAskDraft?>(null)
    val pendingDraft: StateFlow<StudyAskDraft?> = _pendingDraft.asStateFlow()

    fun setDraft(draft: StudyAskDraft) {
        _pendingDraft.value = draft
    }

    fun getForConversation(conversationId: String): StudyAskDraft? {
        val current = _pendingDraft.value ?: return null
        return current.takeIf { it.targetConversationId == conversationId }
    }

    fun consumeForConversation(conversationId: String): StudyAskDraft? {
        val matched = getForConversation(conversationId) ?: return null
        _pendingDraft.value = null
        return matched
    }

    fun clearIfMatches(conversationId: String) {
        if (_pendingDraft.value?.targetConversationId == conversationId) {
            _pendingDraft.value = null
        }
    }

    fun clear() {
        _pendingDraft.value = null
    }
}
