package me.rerere.rikkahub.ui.pages.study

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.db.entity.StudyBlockAssetEntity
import me.rerere.rikkahub.data.db.entity.StudyNodeEntity
import me.rerere.rikkahub.data.db.entity.StudyPackEntity
import me.rerere.rikkahub.data.db.entity.StudyQaLinkEntity
import me.rerere.rikkahub.data.model.StudySearchResultDto
import me.rerere.rikkahub.data.repository.StudyRepository

data class StudyHubUiState(
    val packs: List<StudyPackEntity> = emptyList(),
    val selectedPackId: String? = null,
    val selectedSubject: String = "",
    val nodes: List<StudyNodeEntity> = emptyList(),
    val nodeQaCounts: Map<String, Int> = emptyMap(),
    val nodeRawCounts: Map<String, Int> = emptyMap(),
    val subjects: List<String> = emptyList(),
    val isRefreshing: Boolean = false,
    val isSearching: Boolean = false,
    val searchResults: List<StudySearchResultDto> = emptyList(),
    val errorMessage: String? = null,
    val syncConfigured: Boolean = true,
)

class StudyHubVM(
    private val assistantId: String?,
    private val initialPackId: String? = null,
    private val studyRepository: StudyRepository,
    private val json: Json,
) : ViewModel() {
    private val _selectedPackId = MutableStateFlow<String?>(initialPackId)
    private val _selectedSubject = MutableStateFlow("")
    private val _isRefreshing = MutableStateFlow(false)
    private val _isSearching = MutableStateFlow(false)
    private val _searchResults = MutableStateFlow<List<StudySearchResultDto>>(emptyList())
    private val _errorMessage = MutableStateFlow<String?>(null)
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val packs: StateFlow<List<StudyPackEntity>> = studyRepository
        .observePacks(assistantId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val activePackId: StateFlow<String?> = combine(packs, _selectedPackId) { list, explicit ->
        when {
            explicit != null && list.any { it.id == explicit } -> explicit
            else -> list.firstOrNull()?.id
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val activeNodes: StateFlow<List<StudyNodeEntity>> = activePackId
        .flatMapLatest { pid ->
            if (pid == null) flowOf(emptyList()) else studyRepository.observeNodesByPack(pid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val activeAssets: StateFlow<List<StudyBlockAssetEntity>> = activePackId
        .flatMapLatest { pid ->
            if (pid == null) flowOf(emptyList()) else studyRepository.observeAssetsByPack(pid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val activeQaLinks: StateFlow<List<StudyQaLinkEntity>> = activePackId
        .flatMapLatest { pid ->
            if (pid == null) flowOf(emptyList()) else studyRepository.observeQaLinksByPack(pid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val uiState: StateFlow<StudyHubUiState> = combine(
        combine(packs, activePackId, _selectedSubject) { p, pid, subj -> Triple(p, pid, subj) },
        combine(activeNodes, activeAssets, activeQaLinks) { n, a, q -> Triple(n, a, q) },
        combine(_isRefreshing, _isSearching, _searchResults, _errorMessage) { r, s, res, err ->
            StatusTuple(r, s, res, err)
        },
    ) { (packList, packId, subject), (nodeList, assetList, qaList), status ->
        val currentPack = packList.firstOrNull { it.id == packId }
        val packSubjects = currentPack?.let { p ->
            runCatching { json.decodeFromString<List<String>>(p.subjectsJson) }.getOrDefault(emptyList())
        }.orEmpty()
        val nodeSubjects = nodeList.map { it.subject }.filter { it.isNotBlank() }.distinct()
        val subjects = (packSubjects + nodeSubjects).distinct()
        val effectiveSubject = subject.takeIf { it in subjects }.orEmpty()

        val qaCounts = qaList.groupingBy { it.nodeId }.eachCount()
        val rawCounts = assetList
            .filter { it.relation == "raw_source" }
            .groupingBy { it.nodeId }
            .eachCount()

        val filteredNodes = if (effectiveSubject.isEmpty()) {
            nodeList
        } else {
            val matchedIds = nodeList.filter { it.subject == effectiveSubject }.mapTo(HashSet()) { it.id }
            val byId = nodeList.associateBy { it.id }
            val keep = HashSet<String>(matchedIds)
            matchedIds.forEach { id ->
                var cur = byId[id]?.parentId.orEmpty()
                while (cur.isNotBlank() && cur !in keep) {
                    keep.add(cur)
                    cur = byId[cur]?.parentId.orEmpty()
                }
            }
            nodeList.filter { it.id in keep }
        }

        StudyHubUiState(
            packs = packList,
            selectedPackId = packId,
            selectedSubject = effectiveSubject,
            nodes = filteredNodes,
            nodeQaCounts = qaCounts,
            nodeRawCounts = rawCounts,
            subjects = subjects,
            isRefreshing = status.refreshing,
            isSearching = status.searching,
            searchResults = status.results,
            errorMessage = status.error,
            syncConfigured = studyRepository.isSyncConfigured(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StudyHubUiState())

    private data class StatusTuple(
        val refreshing: Boolean,
        val searching: Boolean,
        val results: List<StudySearchResultDto>,
        val error: String?,
    )

    init {
        refresh(forceBundle = false)
        viewModelScope.launch {
            activePackId.distinctUntilChanged().collect { pid ->
                if (pid != null) {
                    // StudyRepository 内部按 packId 加锁去重，避免切换或并发刷新重复下载整包
                    studyRepository.syncPackBundle(pid, force = false)
                }
            }
        }
    }

    fun selectPack(packId: String) {
        _selectedPackId.value = packId
        _selectedSubject.value = ""
    }

    fun selectSubject(subject: String) {
        _selectedSubject.value = subject
    }

    fun refresh(forceBundle: Boolean = true) {
        viewModelScope.launch {
            _isRefreshing.value = true
            _errorMessage.value = null
            val res = studyRepository.refreshPacks(assistantId)
            res.onFailure { _errorMessage.value = it.message ?: "刷新资料列表失败" }
            val targetPack = activePackId.value ?: res.getOrNull()?.firstOrNull()?.id
            if (targetPack != null) {
                studyRepository.syncPackBundle(targetPack, force = forceBundle)
                    .onFailure { if (_errorMessage.value == null) _errorMessage.value = it.message ?: "拉取资料详情失败" }
            }
            _isRefreshing.value = false
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
        if (query.isBlank()) {
            _searchResults.value = emptyList()
        }
    }

    fun runSearch() {
        val kw = _searchQuery.value.trim()
        if (kw.isEmpty()) {
            _searchResults.value = emptyList()
            return
        }
        viewModelScope.launch {
            _isSearching.value = true
            _errorMessage.value = null
            _searchResults.value = studyRepository.searchStudy(
                query = kw,
                assistantId = assistantId,
                packId = null,
            )
            _isSearching.value = false
        }
    }
}
