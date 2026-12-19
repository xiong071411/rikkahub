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
)

class StudyDetailVM(
    val packId: String,
    val nodeId: String,
    private val studyRepository: StudyRepository,
    private val studyAskSessionStore: StudyAskSessionStore,
) : ViewModel() {
    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    val uiState: StateFlow<StudyDetailUiState> = combine(
        studyRepository.observePack(packId),
        studyRepository.observeNodesByPack(packId),
        studyRepository.observeBlocksByNode(nodeId),
        studyRepository.observeAssetsByNode(nodeId),
        studyRepository.observeQaLinksByNode(nodeId),
    ) { pack, allNodes, blocks, assets, qaLinks ->
        val byId = allNodes.associateBy { it.id }
        val node = byId[nodeId]
        val breadcrumbs = buildList {
            var cur = node
            val guard = HashSet<String>()
            while (cur != null && guard.add(cur.id)) {
                add(cur)
                cur = cur.parentId.takeIf { it.isNotBlank() }?.let { byId[it] }
            }
        }.reversed()
        val children = allNodes.filter { it.parentId == nodeId }

        val diagrams = assets.filter { it.relation == "diagram" }
        val raws = assets.filter { it.relation == "raw_source" }

        StudyDetailUiState(
            pack = pack,
            node = node,
            breadcrumbs = breadcrumbs,
            children = children,
            blocks = blocks,
            blockDiagrams = diagrams.filter { it.blockId.isNotBlank() }.groupBy { it.blockId },
            blockRawAssets = raws.filter { it.blockId.isNotBlank() }.groupBy { it.blockId },
            nodeRawAssets = raws,
            nodeDiagrams = diagrams.filter { it.blockId.isBlank() },
            qaLinksByBlock = qaLinks.filter { it.blockId.isNotBlank() }.groupBy { it.blockId },
            nodeQaLinks = qaLinks,
            loading = false,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StudyDetailUiState())

    init {
        viewModelScope.launch {
            _loading.value = true
            studyRepository.syncPackBundle(packId, force = false)
            _loading.value = false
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
        val subject = state.node?.subject.orEmpty()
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
            )
        )
        val assistantId = state.pack?.assistantId?.takeIf { it.isNotBlank() }
        return convId to assistantId
    }
}
