package me.rerere.rikkahub.ui.pages.study

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyBlockEntity
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.data.db.entity.StudyPackEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.data.files.StudyReadingProgress
import me.rerere.rikkahub.data.files.StudyReadingProgressStore
import me.rerere.rikkahub.data.model.StudyAskDraft
import me.rerere.rikkahub.data.repository.StudyAskSessionStore
import me.rerere.rikkahub.data.repository.StudyRepository
import java.io.File

data class StudyDetailUiState(
    val pack: StudyPackEntity? = null,
    val node: StudyNodeEntity? = null,
    val breadcrumbs: List<StudyNodeEntity> = emptyList(),
    val children: List<StudyNodeEntity> = emptyList(),
    val blocks: List<StudyBlockEntity> = emptyList(),
    val blockDiagrams: Map<String, List<StudyBlockAssetEntity>> = emptyMap(),
    val blockRawAssets: Map<String, List<StudyBlockAssetEntity>> = emptyMap(),
    val nodeRawAssets: List<StudyBlockAssetEntity> = emptyList(),
    val nodeDiagrams: List<StudyBlockAssetEntity> = emptyList(),
    val qaLinksByBlock: Map<String, List<StudyQaLinkEntity>> = emptyMap(),
    val nodeQaLinks: List<StudyQaLinkEntity> = emptyList(),
    val loading: Boolean = true,
    val errorMessage: String? = null,
)

class StudyDetailVM(
    val packId: String,
    val nodeId: String,
    private val studyRepository: StudyRepository,
    private val studyAskSessionStore: StudyAskSessionStore,
    private val readingProgressStore: StudyReadingProgressStore? = null,
) : ViewModel() {
    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _errorMessage = MutableStateFlow<String?>(null)

    private data class SyncStatus(
        val syncing: Boolean,
        val error: String?,
    )

    private data class ContentBundle(
        val pack: StudyPackEntity?,
        val allNodes: List<StudyNodeEntity>,
        val blocks: List<StudyBlockEntity>,
        val assets: List<StudyBlockAssetEntity>,
        val qaLinks: List<StudyQaLinkEntity>,
    )

    private val contentFlow = combine(
        studyRepository.observePack(packId),
        studyRepository.observeNodesByPack(packId),
        studyRepository.observeBlocksByNode(nodeId),
        studyRepository.observeAssetsByNode(nodeId),
        studyRepository.observeQaLinksByNode(nodeId),
    ) { pack, allNodes, blocks, assets, qaLinks ->
        ContentBundle(pack, allNodes, blocks, assets, qaLinks)
    }

    private val syncStatusFlow = combine(_loading, _errorMessage) { syncing, err ->
        SyncStatus(syncing, err)
    }

    val uiState: StateFlow<StudyDetailUiState> = combine(
        contentFlow,
        syncStatusFlow,
    ) { content, syncStatus ->
        val byId = content.allNodes.associateBy { it.id }
        val node = byId[nodeId]
        val breadcrumbs = buildList {
            var cur = node
            val guard = HashSet<String>()
            while (cur != null && guard.add(cur.id)) {
                add(cur)
                cur = cur.parentId.takeIf { it.isNotBlank() }?.let { byId[it] }
            }
        }.reversed()
        val children = content.allNodes.filter { it.parentId == nodeId }

        val diagrams = content.assets.filter { it.relation == "diagram" }
        val raws = content.assets.filter { it.relation == "raw_source" }

        StudyDetailUiState(
            pack = content.pack,
            node = node,
            breadcrumbs = breadcrumbs,
            children = children,
            blocks = content.blocks,
            blockDiagrams = diagrams.filter { it.blockId.isNotBlank() }.groupBy { it.blockId },
            blockRawAssets = raws.filter { it.blockId.isNotBlank() }.groupBy { it.blockId },
            nodeRawAssets = raws,
            nodeDiagrams = diagrams.filter { it.blockId.isBlank() },
            qaLinksByBlock = content.qaLinks.filter { it.blockId.isNotBlank() }.groupBy { it.blockId },
            nodeQaLinks = content.qaLinks,
            // 仅当本地尚无该节点且仍在远端同步时显示加载态；同步结束仍无节点则展示错误与重试入口
            loading = syncStatus.syncing && node == null,
            errorMessage = if (node == null) syncStatus.error else null,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StudyDetailUiState())

    init {
        retry(force = false)
    }

    fun retry(force: Boolean = true) {
        viewModelScope.launch {
            _loading.value = true
            _errorMessage.value = null
            studyRepository.syncPackBundle(packId, force = force)
                .onFailure { err ->
                    _errorMessage.value = err.message ?: "加载资料详情失败，请检查网络后重试"
                }
            _loading.value = false
        }
    }

    suspend fun loadReadingProgress(): StudyReadingProgress? =
        readingProgressStore?.load(packId, nodeId)

    fun saveReadingProgress(firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) {
        val store = readingProgressStore ?: return
        viewModelScope.launch {
            store.save(
                StudyReadingProgress(
                    packId = packId,
                    nodeId = nodeId,
                    firstVisibleItemIndex = firstVisibleItemIndex.coerceAtLeast(0),
                    firstVisibleItemScrollOffset = firstVisibleItemScrollOffset.coerceAtLeast(0),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    fun clearReadingProgress() {
        val store = readingProgressStore ?: return
        viewModelScope.launch {
            store.clear(packId, nodeId)
        }
    }

    suspend fun ensureAssetLocalFile(asset: StudyBlockAssetEntity): File? =
        studyRepository.ensureAssetLocalFile(asset)

    suspend fun conversationExists(conversationId: String): Boolean =
        studyRepository.conversationExists(conversationId)

    fun cleanupDeadConversation(conversationId: String) {
        viewModelScope.launch {
            studyRepository.cleanupForDeletedConversation(conversationId, pushRemote = true)
        }
    }

    /** 准备一步直达问 AI 的目标会话 ID 与引用草稿（默认复用本期/学科专属会话）。 */
    suspend fun prepareAskAi(
        blockId: String,
        quoteText: String,
        createNewSession: Boolean = false,
        attachedAsset: StudyBlockAssetEntity? = null,
    ): Pair<String, String?> {
        val state = uiState.value
        val subject = state.node?.subject?.trim()?.takeIf { it.isNotEmpty() }
            ?: state.breadcrumbs.asReversed().firstNotNullOfOrNull { it.subject.trim().takeIf(String::isNotEmpty) }
            ?: ""
        val (convId, _) = studyRepository.resolveQaConversationId(
            packId = packId,
            subject = subject,
            createNew = createNewSession,
        )
        val localAssetPath = attachedAsset?.let { studyRepository.ensureAssetLocalFile(it)?.absolutePath }
        val titlePath = buildString {
            state.pack?.title?.takeIf { it.isNotBlank() }?.let { append(it) }
            state.breadcrumbs.forEach { crumb ->
                if (isNotEmpty()) append(" · ")
                append(crumb.title)
            }
        }
        studyAskSessionStore.setDraft(
            StudyAskDraft(
                targetConversationId = convId,
                packId = packId,
                nodeId = nodeId,
                blockId = blockId,
                titlePath = titlePath.take(240),
                quoteText = quoteText.trim().take(600),
                subject = subject,
                attachedAssetLocalPath = localAssetPath,
                // 选择「新开独立会话」时不覆盖本期/学科默认答疑会话绑定
                bindDefaultConversation = !createNewSession,
            )
        )
        val assistantId = state.pack?.assistantId?.takeIf { it.isNotBlank() }
        return convId to assistantId
    }
}
