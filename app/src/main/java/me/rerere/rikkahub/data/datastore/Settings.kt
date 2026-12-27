package me.rerere.rikkahub.data.datastore

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.ChatGPTRegistration
import me.rerere.ai.provider.ProviderSetting
import me.rerere.asr.ASRProviderSetting
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_OCR_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_SUGGESTION_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TITLE_PROMPT
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_TRANSLATION_PROMPT
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.data.sync.s3.S3Config
import me.rerere.rikkahub.ui.theme.CustomTheme
import me.rerere.rikkahub.ui.theme.PresetThemes
import me.rerere.search.SearchCommonOptions
import me.rerere.search.SearchServiceOptions
import me.rerere.tts.provider.TTSProviderSetting
import kotlin.uuid.Uuid

@Serializable
data class Settings(
    @Transient
    val init: Boolean = false,
    val dynamicColor: Boolean = true,
    val themeId: String = PresetThemes[0].id,
    val customThemes: List<CustomTheme> = emptyList(),
    val developerMode: Boolean = false,
    val displaySetting: DisplaySetting = DisplaySetting(),
    val networkSetting: NetworkSetting = NetworkSetting(),
    val favoriteModels: List<Uuid> = emptyList(),
    val chatModelId: Uuid = Uuid.random(),
    val fastModelId: Uuid = Uuid.random(),
    val fastModelReasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
    // 记忆整理用的模型，没设置时用快速模型
    val memoryModelId: Uuid? = null,
    val memoryMergeModelId: Uuid? = null,
    val memoryMergeFallbackModelId: Uuid? = null,
    val learningMemorySearch: Boolean = true,
    val memoryModelReasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
    // 开启自动云同步时，由自建服务端统一单点整理记忆，避免多端并发改写记忆冲突
    val serverMemoryConsolidation: Boolean = true,
    val imageGenerationModelId: Uuid = Uuid.random(),
    val enableAutoTitle: Boolean = true,
    val titlePrompt: String = DEFAULT_TITLE_PROMPT,
    val enableTitleDatePrefix: Boolean = false,
    val translateModeId: Uuid = Uuid.random(),
    val translatePrompt: String = DEFAULT_TRANSLATION_PROMPT,
    val translateThinkingBudget: Int = 0,
    // 翻译页的目标语言，存 BCP 47 语言标签
    val translateTargetLanguage: String = "zh-CN",
    val enableSuggestion: Boolean = true,
    val suggestionPrompt: String = DEFAULT_SUGGESTION_PROMPT,
    // 回复结束后上下文占用达到聊天模型上下文窗口的 autoCompressThreshold 时自动压缩历史
    val enableAutoCompress: Boolean = true,
    val autoCompressThreshold: Float = 0.8f,
    val ocrModelId: Uuid = Uuid.random(),
    val ocrPrompt: String = DEFAULT_OCR_PROMPT,
    val assistantId: Uuid = DEFAULT_ASSISTANT_ID,
    val providers: List<ProviderSetting> = DEFAULT_PROVIDERS,
    // 这台设备用过的 ChatGPT 客户端注册，最近用的在最后。不跟着提供商删除，否则重新添加后又要注册一个
    val chatGPTRegistrations: List<ChatGPTRegistration> = emptyList(),
    val assistants: List<Assistant> = DEFAULT_ASSISTANTS,
    val assistantTags: List<Tag> = emptyList(),
    val searchServices: List<SearchServiceOptions> = listOf(SearchServiceOptions.DEFAULT),
    val searchCommonOptions: SearchCommonOptions = SearchCommonOptions(),
    val searchServiceSelected: Int = 0,
    val mcpServers: List<McpServerConfig> = emptyList(),
    val webDavConfig: WebDavConfig = WebDavConfig(),
    val s3Config: S3Config = S3Config(),
    // RemoteFileStore 上传临时素材用的桶，和备份的 s3Config 互不影响；items 字段在这里不使用
    val uploadS3Config: S3Config = S3Config(),
    val mediaGenerationProviders: List<MediaGenerationProviderSetting> = emptyList(),
    val ttsProviders: List<TTSProviderSetting> = DEFAULT_TTS_PROVIDERS,
    val selectedTTSProviderId: Uuid = DEFAULT_SYSTEM_TTS_ID,
    val defaultTTSPlaybackSpeed: Float = 1.0f,
    val asrProviders: List<ASRProviderSetting> = emptyList(),
    val selectedASRProviderId: Uuid? = null,
    val modeInjections: List<PromptInjection.ModeInjection> = DEFAULT_MODE_INJECTIONS,
    val lorebooks: List<Lorebook> = emptyList(),
    val quickMessages: List<QuickMessage> = emptyList(),
    val webServerEnabled: Boolean = false,
    val webServerPort: Int = 8080,
    val webServerJwtEnabled: Boolean = false,
    val webServerAccessPassword: String = "",
    val webServerLocalhostOnly: Boolean = false,
    val backupReminderConfig: BackupReminderConfig = BackupReminderConfig(),
    val syncServerConfig: SyncServerConfig = SyncServerConfig(),
    val sponsorAlertDismissedAt: Int = 0,
) {
    companion object {
        // 构造一个用于初始化的settings, 但它不能用于保存，防止使用初始值存储
        fun dummy() = Settings(init = true)
    }
}

@Serializable
data class NetworkSetting(
    val userAgent: String = "",
    val proxyUrl: String = "",
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    val enableAutoRetry: Boolean = true,
)

@Serializable
enum class ChatFontFamily {
    @SerialName("default")
    DEFAULT,

    @SerialName("serif")
    SERIF,

    @SerialName("monospace")
    MONOSPACE,

    @SerialName("custom")
    CUSTOM,
}

// 发送消息后聊天列表怎么滚
@Serializable
enum class ChatScrollMode {
    // 用户消息停在顶部，回复在下方展开
    @SerialName("pin_message")
    PIN_MESSAGE,

    // 滚到底部并跟随回复输出
    @SerialName("follow_reply")
    FOLLOW_REPLY,
}

@Serializable
enum class BackgroundEffectType {
    @SerialName("blur")
    BLUR,

    @SerialName("glass")
    GLASS,
}

@Serializable
enum class ConversationSortOrder {
    @SerialName("update_time")
    UPDATE_TIME,

    @SerialName("create_time")
    CREATE_TIME,
}

@Serializable
enum class ChainOfThoughtStyle {
    // 卡片包裹，步骤之间用时间线串起来
    @SerialName("card")
    CARD,

    // 无容器，步骤以图标 + 文字平铺在消息流里
    @SerialName("text")
    TEXT,
}

@Serializable
data class DisplaySetting(
    val userAvatar: Avatar = Avatar.Dummy,
    val userNickname: String = "",
    val showUserAvatar: Boolean = true,
    val showAssistantBubble: Boolean = false,
    val splitAssistantBubbleByParagraph: Boolean = false,
    val bubbleOpacity: Float = 1.0f,
    val showModelIcon: Boolean = false,
    val showModelName: Boolean = false,
    val showDateTimeInMessage: Boolean = false,
    val showTokenUsage: Boolean = true,
    val showThinkingContent: Boolean = true,
    val autoCloseThinking: Boolean = true,
    val chainOfThoughtStyle: ChainOfThoughtStyle = ChainOfThoughtStyle.CARD,
    val updateCheckDisabledUntilEpochMillis: Long = 0L,
    val showMessageJumper: Boolean = true,
    val messageJumperOnLeft: Boolean = false,
    val fontSizeRatio: Float = 1.0f,
    val messageBlockTitleFontSizeRatio: Float = 1.0f,
    val compactConversationMap: Boolean = false,
    val autoHideStudyTopBar: Boolean = false,
    val disableAutoShowIme: Boolean = false,
    val enableMessageGenerationHapticEffect: Boolean = false,
    val skipCropImage: Boolean = true,
    val enableNotificationOnMessageGeneration: Boolean = false,
    val enableLiveUpdateNotification: Boolean = false,
    val enableFloatingChatWindow: Boolean = false,
    val codeBlockAutoWrap: Boolean = false,
    val codeBlockAutoCollapse: Boolean = false,
    val showLineNumbers: Boolean = false,
    val ttsOnlyReadQuoted: Boolean = false,
    val ttsOnlyReadOutsideBrackets: Boolean = false,
    val autoPlayTTSAfterGeneration: Boolean = false,
    val voiceModeListenWhileReplying: Boolean = true,
    val pasteLongTextAsFile: Boolean = false,
    val pasteLongTextThreshold: Int = 1000,
    val sendOnEnter: Boolean = false,
    val chatScrollMode: ChatScrollMode = ChatScrollMode.FOLLOW_REPLY,
    val swipeToConversationMap: Boolean = true,
    val enableReadingResume: Boolean = true,
    val enableLatexRendering: Boolean = true,
    val enableFunctionPlotRendering: Boolean = true,
    val enableChemicalStructureRendering: Boolean = true,
    val enableQuoteHighlight: Boolean = false,
    val enableBlurEffect: Boolean = false,
    val backgroundEffectType: BackgroundEffectType = BackgroundEffectType.BLUR,
    val chatFontFamily: ChatFontFamily = ChatFontFamily.DEFAULT,
    val chatCustomFontPath: String = "",
    val chatCustomFontName: String = "",
    val enableVolumeKeyScroll: Boolean = false,
    val volumeKeyScrollRatio: Float = 1.0f,
    val conversationSortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
)

@Serializable
data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val path: String = "rikkahub_backups",
    val items: List<BackupItem> = listOf(
        BackupItem.DATABASE,
        BackupItem.FILES
    ),
) {
    @Serializable
    enum class BackupItem {
        DATABASE,
        FILES,
    }
}

@Serializable
data class BackupReminderConfig(
    val enabled: Boolean = false,
    val intervalDays: Int = 7,
    val lastBackupTime: Long = 0L,
)

@Serializable
enum class AttachmentDownloadPolicy {
    /** 同步时自动下载全部缺失的云端附件（默认） */
    ALL,
    /** 仅自动下载 7 天内附件；超过 7 天不自动拉取，进入会话时按需拉取 */
    RECENT_7D,
    /** 同步时不自动下载会话大附件（头像/字体/技能仍自动同步），进入会话时按需拉取 */
    ON_DEMAND,
}

@Serializable
data class SyncServerConfig(
    val serverUrl: String = "https://sync.qingningplayer.top",
    // 安全加固：默认不内置任何硬编码令牌，必须由用户填入服务端生成的独立 RIKKA_SYNC_TOKEN
    val authToken: String = "",
    val syncFiles: Boolean = true,
    // 所有网络环境下自动推送与前台实时拉取（填入有效 Token 后默认开启）
    val autoSyncEnabled: Boolean = true,
    // 兼容旧版 DataStore 字段：升级前若为 true 且尚未写入 attachmentDownloadPolicy，则自动映射为 RECENT_7D
    val onlySyncRecentAttachments7d: Boolean = false,
    // 本机附件下载策略（仅影响当前设备下载，不影响本机新附件上传与云端备份；null 时按旧布尔字段平滑迁移）
    val attachmentDownloadPolicy: AttachmentDownloadPolicy? = null,
    // 最近一次与当前同步服务端握手确认的云端记忆整理能力（null=尚未确认，true=支持，false=明确不支持并降级本机整理）
    val serverSupportsMemoryConsolidation: Boolean? = null,
    val lastSyncTime: Long = 0L,
    val deviceName: String = "",
) {
    /** 当前生效的本机附件下载策略（平滑兼容旧版布尔配置）。 */
    val effectiveAttachmentDownloadPolicy: AttachmentDownloadPolicy
        get() = attachmentDownloadPolicy
            ?: if (onlySyncRecentAttachments7d) AttachmentDownloadPolicy.RECENT_7D else AttachmentDownloadPolicy.ALL

    /** 是否已配置可用的同步服务器地址与访问令牌。 */
    val isSyncEndpointConfigured: Boolean
        get() = serverUrl.trim().startsWith("http") && authToken.isNotBlank()

    /**
     * 综合运行时探测与持久化缓存，判断当前同步服务端是否确认支持云端记忆整理：
     * - 明确返回 true -> 支持；
     * - 明确返回 false -> 不支持（自动降级回本机整理）；
     * - 尚未探测（null）-> 仅对曾成功同步过的旧配置平滑宽限至首次握手，新配置默认等待握手确认。
     */
    fun isServerMemoryConsolidationSupported(runtimeCapability: Boolean?): Boolean {
        val effective = runtimeCapability ?: serverSupportsMemoryConsolidation
        return when (effective) {
            true -> true
            false -> false
            null -> lastSyncTime > 0L
        }
    }
}
