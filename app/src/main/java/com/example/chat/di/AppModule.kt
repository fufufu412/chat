package com.example.chat.di

import android.content.Context
import androidx.room.Room
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.media.MediaManager
import com.example.chat.core.media.DefaultMediaManager
import com.example.chat.core.message.MessageManager
import com.example.chat.core.message.DefaultMessageManager
import com.example.chat.core.message.MessageContextBuilder
import com.example.chat.core.message.DefaultMessageContextBuilder
import com.example.chat.core.agent.tool.ToolCircuitBreaker
import com.example.chat.core.session.SessionManager
import com.example.chat.core.session.DefaultSessionManager
import com.example.chat.core.chat.MessagePreprocessor
import com.example.chat.core.emotion.analyzer.EmotionContextBuilder
import com.example.chat.core.emotion.manager.EmpathyConversationManager
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.behavior.BehaviorStateMachine
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.personality.PersonalityExamples
import com.example.chat.core.personality.PersonalityParser
import com.example.chat.core.personality.PersonalityPromptBuilder
import com.example.chat.core.personality.PersonalityProfileBuilder
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.memory.MemoryApiClient
import com.example.chat.core.role.PersistentRoleManager
import com.example.chat.core.role.RoleManager
import com.example.chat.core.role.SkillRouter
import com.example.chat.core.protocol.MCPManager
import com.example.chat.infra.asr.ASRService
import com.example.chat.infra.asr.DoubaoASRService
import com.example.chat.infra.cache.BitmapCache
import com.example.chat.infra.cache.FileDiskCache
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.cache.MemoryCache
import com.example.chat.infra.cache.ShortTermMemoryStorage
import com.example.chat.infra.image.DoubaoImageService
import com.example.chat.infra.image.ImageGenerationService
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.location.LocationManager
import com.example.chat.infra.llm.DefaultLLMConnector
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.core.error.AgentCircuitBreaker
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.error.RetryPolicy
import com.example.chat.core.llm.interceptor.LLMCallInterceptorChain
import com.example.chat.core.llm.interceptor.impl.ErrorCapturingInterceptor
import com.example.chat.core.llm.interceptor.impl.TokenTrackingInterceptor
import com.example.chat.core.llm.interceptor.impl.LLMCallLoggingInterceptor
import com.example.chat.core.llm.interceptor.impl.AgentTraceInterceptor
import com.example.chat.core.agent.infra.trace.AgentTracer
import com.example.chat.infra.logging.TraceLogConsumer
import com.example.chat.infra.storage.CalendarEventDao
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.ConversationExampleDao
import com.example.chat.infra.storage.KnowledgeEntityDao
import com.example.chat.infra.storage.KnowledgeEventDao
import com.example.chat.infra.storage.KnowledgeFactDao
import com.example.chat.infra.storage.KnowledgeRelationDao
import com.example.chat.infra.storage.EmbeddingDao
import com.example.chat.infra.storage.FactEmbeddingDao
import com.example.chat.infra.storage.KgSessionMetaDao
import com.example.chat.infra.storage.EntityAliasDao
import com.example.chat.infra.storage.EntityTagDao
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.RoleDao
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.TaskRuleDao
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.core.task.DefaultTaskRuleManager
import com.example.chat.core.task.TaskExecutor
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.TokenUsageDao
import com.example.chat.infra.tts.DoubaoTTSService
import com.example.chat.infra.tts.TTSService
import com.example.chat.infra.wakeword.WakeWordService
import com.example.chat.infra.wakeword.SherpaWakeWordService
import com.example.chat.infra.vad.VadService
import com.example.chat.infra.vad.SherpaVadService
import com.example.chat.infra.speaker.SpeakerService
import com.example.chat.infra.speaker.SherpaSpeakerService
import com.example.chat.infra.realtime.RealtimeVoiceService
import com.example.chat.infra.realtime.DoubaoRealtimeVoiceService
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideGson(): Gson = GsonBuilder()
        .setLenient()
        .disableHtmlEscaping()  // Preserve Chinese characters
        .create()

    @Provides
    @Singleton
    fun provideContext(@ApplicationContext context: Context): Context = context

    // Storage
    @Provides
    @Singleton
    fun provideSecureStorage(@ApplicationContext context: Context): SecureStorage =
        SecureStorage(context)

    @Provides
    @Singleton
    fun providePreferencesStorage(@ApplicationContext context: Context): PreferencesStorage =
        PreferencesStorage(context)

    @Provides
    @Singleton
    fun provideChatDatabase(@ApplicationContext context: Context): ChatDatabase =
        Room.databaseBuilder(
            context,
            ChatDatabase::class.java,
            "chat_database"
        )
            .fallbackToDestructiveMigration()
            .build()

    @Provides
    @Singleton
    fun provideCalendarEventDao(database: ChatDatabase): CalendarEventDao =
        database.calendarEventDao()

    @Provides
    @Singleton
    fun provideRoleDao(database: ChatDatabase): RoleDao =
        database.roleDao()

    @Provides
    @Singleton
    fun provideMessageDao(database: ChatDatabase): MessageDao =
        database.messageDao()

    @Provides
    @Singleton
    fun provideSessionDao(database: ChatDatabase): SessionDao =
        database.sessionDao()

    @Provides
    @Singleton
    fun provideTaskRuleDao(database: ChatDatabase): TaskRuleDao =
        database.taskRuleDao()

    @Provides
    @Singleton
    fun provideKnowledgeEntityDao(database: ChatDatabase): KnowledgeEntityDao =
        database.knowledgeEntityDao()

    @Provides
    @Singleton
    fun provideKnowledgeRelationDao(database: ChatDatabase): KnowledgeRelationDao =
        database.knowledgeRelationDao()

    @Provides
    @Singleton
    fun provideKnowledgeEventDao(database: ChatDatabase): KnowledgeEventDao =
        database.knowledgeEventDao()

    @Provides
    @Singleton
    fun provideKnowledgeFactDao(database: ChatDatabase): KnowledgeFactDao =
        database.knowledgeFactDao()

    @Provides
    @Singleton
    fun provideKgSessionMetaDao(database: ChatDatabase): KgSessionMetaDao =
        database.kgSessionMetaDao()

    @Provides
    @Singleton
    fun provideEmbeddingDao(database: ChatDatabase): EmbeddingDao =
        database.embeddingDao()

    @Provides
    @Singleton
    fun provideFactEmbeddingDao(database: ChatDatabase): FactEmbeddingDao =
        database.factEmbeddingDao()

    // V2 DAO Providers
    @Provides
    @Singleton
    fun provideEntityAliasDao(database: ChatDatabase): EntityAliasDao =
        database.entityAliasDao()

    @Provides
    @Singleton
    fun provideEntityTagDao(database: ChatDatabase): EntityTagDao =
        database.entityTagDao()

    @Provides
    @Singleton
    fun provideItineraryDao(database: ChatDatabase): com.example.chat.infra.scheduler.data.ItineraryDao =
        database.itineraryDao()

    @Provides
    @Singleton
    fun provideConversationExampleDao(database: ChatDatabase): ConversationExampleDao =
        database.conversationExampleDao()

    // Token 用量统计
    @Provides
    @Singleton
    fun provideTokenUsageDao(database: ChatDatabase): TokenUsageDao =
        database.tokenUsageDao()

    // 朋友圈帖子 DAO
    @Provides
    @Singleton
    fun provideMomentsPostDao(database: ChatDatabase): com.example.chat.infra.storage.MomentsPostDao =
        database.momentsPostDao()

    @Provides
    @Singleton
    fun provideTokenTrackingInterceptor(dao: TokenUsageDao): TokenTrackingInterceptor =
        TokenTrackingInterceptor(dao)

    @Provides
    @Singleton
    fun provideLLMCallLoggingInterceptor(chatLogger: ChatLogger): LLMCallLoggingInterceptor =
        LLMCallLoggingInterceptor(chatLogger)

    @Provides
    @Singleton
    fun provideAgentTraceInterceptor(tracer: AgentTracer): AgentTraceInterceptor =
        AgentTraceInterceptor(tracer)

    @Provides
    @Singleton
    fun provideErrorCapturingInterceptor(classifier: ErrorClassifier): ErrorCapturingInterceptor =
        ErrorCapturingInterceptor(classifier)

    @Provides
    @Singleton
    fun provideLLMCallInterceptorChain(
        traceInterceptor: AgentTraceInterceptor,
        tokenTrackingInterceptor: TokenTrackingInterceptor,
        loggingInterceptor: LLMCallLoggingInterceptor,
        errorCapturingInterceptor: ErrorCapturingInterceptor,
        traceLogConsumer: TraceLogConsumer  // eager 初始化：确保 TraceLogConsumer 在应用启动时开始监听 TraceEventBus
    ): LLMCallInterceptorChain {
        val chain = LLMCallInterceptorChain()
        chain.addInterceptor(traceInterceptor)                    // order=10
        chain.addInterceptor(loggingInterceptor)                  // order=50
        chain.addInterceptor(tokenTrackingInterceptor)           // order=100
        chain.addInterceptor(errorCapturingInterceptor)          // order=200
        return chain
    }

    // Core

    @Provides
    @Singleton
    fun provideEmotionContextBuilder(
        empathyManager: EmpathyConversationManager,
        gson: Gson
    ): EmotionContextBuilder = EmotionContextBuilder(empathyManager, gson)

    @Provides
    @Singleton
    fun provideUserEmotionHistory(): UserEmotionHistory = UserEmotionHistory()

    // BehaviorStateMachine - 行为状态机
    @Provides
    @Singleton
    fun provideBehaviorStateMachine(): BehaviorStateMachine = BehaviorStateMachine()

    // Personality
    @Provides
    @Singleton
    fun providePersonalityExamples(
        exampleDao: ConversationExampleDao
    ): PersonalityExamples = PersonalityExamples(exampleDao)

    @Provides
    @Singleton
    fun providePersonalityProfileBuilder(
        contextManager: ContextManager,
        preferencesStorage: PreferencesStorage
    ): PersonalityProfileBuilder = PersonalityProfileBuilder(contextManager, preferencesStorage)

    @Provides
    @Singleton
    fun providePersonalityParser(): PersonalityParser = PersonalityParser()

    @Provides
    @Singleton
    fun providePersonalityPromptBuilder(
        personalityExamples: PersonalityExamples,
        profileBuilder: PersonalityProfileBuilder,
        gson: Gson,
        promptRuntime: PromptRuntime,
        toolContextManager: com.example.chat.core.memory.ToolContextManager,
        slidingWindowMemory: com.example.chat.core.memory.SlidingWindowMemory,
        mcpManager: com.example.chat.core.protocol.MCPManager
    ): PersonalityPromptBuilder = PersonalityPromptBuilder(
        personalityExamples, profileBuilder, gson, promptRuntime,
        toolContextManager, slidingWindowMemory, mcpManager
    )

    @Provides
    @Singleton
    fun provideSlidingWindowMemory(storage: ShortTermMemoryStorage): SlidingWindowMemory =
        SlidingWindowMemory(storage)

    @Provides
    @Singleton
    fun provideShortTermMemoryStorage(
        @ApplicationContext context: Context,
        gson: Gson
    ): ShortTermMemoryStorage = ShortTermMemoryStorage(context, gson)

    @Provides
    @Singleton
    fun provideLocationCache(storage: ShortTermMemoryStorage): LocationCache =
        LocationCache(storage)

    @Provides
    @Singleton
    fun provideToolContextManager(): com.example.chat.core.memory.ToolContextManager =
        com.example.chat.core.memory.ToolContextManager()

    @Provides
    @Singleton
    fun provideContextManager(
        slidingWindowMemory: SlidingWindowMemory,
        preferencesStorage: PreferencesStorage,
        memoryApiClient: MemoryApiClient,
        toolContextManager: com.example.chat.core.memory.ToolContextManager
    ): ContextManager = ContextManager(slidingWindowMemory, preferencesStorage, memoryApiClient, toolContextManager)

    @Provides
    @Singleton
    fun provideMemoryApiClient(gson: Gson, preferencesStorage: PreferencesStorage): MemoryApiClient = MemoryApiClient(gson, preferencesStorage)

    @Provides
    @Singleton
    fun provideRoleManager(
        @ApplicationContext context: Context,
        database: ChatDatabase,
        gson: Gson,
        secureStorage: SecureStorage
    ): RoleManager = PersistentRoleManager(context, database, gson, secureStorage)

    @Provides
    @Singleton
    fun provideSkillRouter(roleManager: RoleManager): SkillRouter = SkillRouter(roleManager)

    @Provides
    @Singleton
    fun provideMCPManager(gson: Gson): MCPManager = MCPManager(gson)

    /**
     * MCP Apps 渲染器（全应用单例）
     *
     * 统一聊天界面与角色 Tab 的 WebView 管理，避免声明两套实例。
     * 使用应用级 CoroutineScope（生命周期与进程一致），替代原 viewModelScope/lifecycleScope。
     * fileChooserCallback 由当前前台界面在 onResume 中设置。
     */
    @Provides
    @Singleton
    fun provideMCPAppsRenderer(
        @ApplicationContext context: Context,
        mcpManager: MCPManager
    ): com.example.chat.core.protocol.mcpapps.MCPAppsRenderer =
        com.example.chat.core.protocol.mcpapps.MCPAppsRenderer(
            context = context,
            mcpManager = mcpManager,
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
            )
        )

    @Provides
    @Singleton
    fun provideChatLogger(database: ChatDatabase): ChatLogger = ChatLogger(database)

    @Provides
    @Singleton
    fun provideTaskExecutor(
        @ApplicationContext context: Context,
        roleManager: RoleManager,
        messageDao: MessageDao,
        sessionDao: SessionDao,
        mcpManager: MCPManager,
        preferencesStorage: PreferencesStorage,
        chatCoordinator: ChatCoordinator,
        gson: Gson
    ): TaskExecutor = TaskExecutor(
        context, roleManager, messageDao, sessionDao,
        mcpManager, preferencesStorage,
        chatCoordinator, gson
    )

    @Provides
    @Singleton
    fun provideTaskRuleManager(
        taskRuleDao: TaskRuleDao,
        roleManager: RoleManager,
        taskExecutor: TaskExecutor,
        gson: Gson
    ): TaskRuleManager = DefaultTaskRuleManager(taskRuleDao, roleManager, taskExecutor, gson)

    // Services
    @Provides
    @Singleton
    fun provideTTSService(
        @ApplicationContext context: Context,
        secureStorage: SecureStorage
    ): TTSService = DoubaoTTSService(context, secureStorage)

    @Provides
    @Singleton
    fun provideASRService(
        @ApplicationContext context: Context,
        secureStorage: SecureStorage
    ): ASRService {
        val doubaoService = DoubaoASRService(context)
        // Configure with stored credentials
        secureStorage.getDoubaoConfig()?.let { config ->
            doubaoService.configure(config.appId, config.token)
        }
        return doubaoService
    }

    // ==================== 语音唤醒服务 ====================

    @Provides
    @Singleton
    fun provideWakeWordService(
        @ApplicationContext context: Context,
        secureStorage: SecureStorage,
        speakerService: SherpaSpeakerService
    ): WakeWordService = SherpaWakeWordService(context, secureStorage, speakerService)

    // ==================== VAD 服务 ====================

    @Provides
    @Singleton
    fun provideVadService(
        @ApplicationContext context: Context
    ): VadService = SherpaVadService(context)

    // ==================== 说话人识别服务 ====================

    @Provides
    @Singleton
    fun provideSpeakerService(
        @ApplicationContext context: Context,
        secureStorage: SecureStorage
    ): SpeakerService = SherpaSpeakerService(context, secureStorage)

    // ==================== 实时语音服务 ====================

    @Provides
    @Singleton
    fun provideRealtimeVoiceService(
        @ApplicationContext context: Context,
        secureStorage: SecureStorage
    ): RealtimeVoiceService = DoubaoRealtimeVoiceService(context, secureStorage)

    // Cache
    @Provides
    @Singleton
    fun provideMemoryCache(): MemoryCache<Any, Any> = MemoryCache()

    @Provides
    @Singleton
    fun provideBitmapCache(): BitmapCache = BitmapCache()

    @Provides
    @Singleton
    fun provideDiskCache(@ApplicationContext context: Context): FileDiskCache =
        FileDiskCache(File(context.cacheDir, "image_cache"))

    // LLM
    @Provides
    @Singleton
    fun provideAgentCircuitBreaker(): AgentCircuitBreaker = AgentCircuitBreaker()

    @Provides
    @Singleton
    fun provideLLMConnector(
        gson: Gson,
        retryExecutor: RetryExecutor,
        circuitBreaker: AgentCircuitBreaker,
        errorClassifier: ErrorClassifier
    ): LLMConnector = DefaultLLMConnector(gson, retryExecutor, circuitBreaker, errorClassifier)

    // Error handling
    @Provides
    @Singleton
    fun provideRetryPolicy(): RetryPolicy = com.example.chat.core.error.ExponentialBackoff()

    // Image
    @Provides
    @Singleton
    fun provideImageService(
        @ApplicationContext context: Context,
        bitmapCache: BitmapCache,
        gson: Gson
    ): ImageGenerationService = DoubaoImageService(context, bitmapCache, gson)

    // Location
    @Provides
    @Singleton
    fun provideLocationManager(
        @ApplicationContext context: Context
    ): LocationManager = LocationManager(context)

    // 配置管理器（Nacos + 本地 yaml）
    @Provides
    @Singleton
    fun provideConfigManager(
        @ApplicationContext context: Context,
        nacosClient: com.example.chat.infra.config.NacosClient,
        remoteTextLoader: com.example.chat.infra.config.RemoteTextLoader,
    ): com.example.chat.infra.config.ConfigManager =
        com.example.chat.infra.config.ConfigManager(context, nacosClient, remoteTextLoader)

    // MinIO 对象存储服务
    @Provides
    @Singleton
    fun provideMinioService(
        configManager: com.example.chat.infra.config.ConfigManager
    ): com.example.chat.infra.minio.MinioService = com.example.chat.infra.minio.MinioService(configManager)

    // ==================== 新增 Manager Providers ====================

    // SessionManager - 会话管理
    @Provides
    @Singleton
    fun provideSessionManager(
        sessionDao: SessionDao,
        messageDao: MessageDao,
        roleManager: RoleManager,
        slidingWindowMemory: SlidingWindowMemory,
        contextManager: ContextManager,
        toolCircuitBreaker: ToolCircuitBreaker,
        gson: Gson
    ): SessionManager = DefaultSessionManager(
        sessionDao, messageDao, roleManager,
        slidingWindowMemory, contextManager, toolCircuitBreaker, gson
    )

    // MessageManager - 消息管理
    @Provides
    @Singleton
    fun provideMessageManager(
        messageDao: MessageDao,
        sessionDao: SessionDao,
        gson: Gson
    ): MessageManager = DefaultMessageManager(messageDao, sessionDao, gson)

    // MessageContextBuilder - 消息上下文构建器
    @Provides
    @Singleton
    fun provideMessageContextBuilder(
        @ApplicationContext context: Context
    ): MessageContextBuilder = DefaultMessageContextBuilder(context)

    // MediaManager - 媒体管理
    @Provides
    @Singleton
    fun provideMediaManager(
        @ApplicationContext context: Context,
        asrService: ASRService,
        ttsService: TTSService,
        preferencesStorage: PreferencesStorage
    ): MediaManager = DefaultMediaManager(context, asrService, ttsService, preferencesStorage)

    // ChatCoordinator - 聊天协调器（Orchestrator Agent 版本）
    @Provides
    @Singleton
    fun provideChatCoordinator(
        preprocessor: MessagePreprocessor,
        roleManager: RoleManager,
        mcpManager: MCPManager,
        preferencesStorage: PreferencesStorage,
        slidingWindowMemory: SlidingWindowMemory,
        chatLogger: ChatLogger,
        messageContextBuilder: MessageContextBuilder,
        locationCache: LocationCache,
        toolContextManager: com.example.chat.core.memory.ToolContextManager,
        promptRuntime: PromptRuntime,
        orchestratorAgent: com.example.chat.core.agent.orchestrator.OrchestratorAgent,
        rolePersonalizerResponse: com.example.chat.core.response.RolePersonalizerResponse,
        botMessageBuilder: com.example.chat.core.chat.BotMessageBuilder,
        toolResultSummarizer: com.example.chat.core.chat.ToolResultSummarizer,
        botResponseProcessor: com.example.chat.core.chat.BotResponseProcessor,
        tracer: AgentTracer
    ): ChatCoordinator = com.example.chat.core.chat.AgentChatCoordinator(
        preprocessor, roleManager, mcpManager,
        preferencesStorage, slidingWindowMemory, chatLogger,
        messageContextBuilder, locationCache, toolContextManager, promptRuntime,
        orchestratorAgent, rolePersonalizerResponse, botMessageBuilder,
        toolResultSummarizer, botResponseProcessor, tracer
    )

    // BotMessageBuilder - Bot 消息构造器（按句号 / Markdown 块拆气泡）
    // 分句符号配置由 ConfigManager 从 assets/config.yaml 加载（chat.sentence-split 节）。
    // ConfigManager 在 Splash 阶段 initialize() 之前，getAppConfig() 已能返回 assets 兜底值，
    // 因此在这里同步读取是安全的；后续 Nacos 拉到新值需重启生效（与 ConfigManager 设计一致）。
    @Provides
    @Singleton
    fun provideBotMessageBuilder(
        configManager: com.example.chat.infra.config.ConfigManager,
    ): com.example.chat.core.chat.BotMessageBuilder {
        val cfg = configManager.getAppConfig().chat.sentenceSplit
        val splitter = com.example.chat.core.chat.SentenceSplitter.fromConfig(
            terminators = cfg.terminators,
            closingPunct = cfg.closingPunct,
        )
        return com.example.chat.core.chat.BotMessageBuilder(splitter)
    }

    // ==================== 新架构组件 ====================

    // ChatOrchestrator - 业务编排层
    @Provides
    @Singleton
    fun provideChatOrchestrator(
        chatCoordinator: ChatCoordinator,
        messageManager: MessageManager,
        messageContextBuilder: MessageContextBuilder,
        sessionManager: SessionManager,
        botEmotionManager: com.example.chat.core.emotion.manager.BotEmotionManager,
        stickerSelector: com.example.chat.core.emotion.sticker.StickerSelector,
        slidingWindowMemory: com.example.chat.core.memory.SlidingWindowMemory,
        contactCache: com.example.chat.infra.cache.ContactCache,
        memoryAgent: com.example.chat.core.memory.file.MemoryAgent,
        roleManager: com.example.chat.core.role.RoleManager
    ): com.example.chat.core.chat.ChatOrchestrator = com.example.chat.core.chat.ChatOrchestrator(
        chatCoordinator = chatCoordinator,
        messageManager = messageManager,
        messageContextBuilder = messageContextBuilder,
        sessionManager = sessionManager,
        botEmotionManager = botEmotionManager,
        stickerSelector = stickerSelector,
        slidingWindowMemory = slidingWindowMemory,
        contactCache = contactCache,
        memoryAgent = memoryAgent,
        roleManager = roleManager
    )

    // McpController - MCP 状态管理
    @Provides
    @Singleton
    fun provideMcpController(
        mcpManager: MCPManager,
        secureStorage: SecureStorage
    ): com.example.chat.core.mcp.McpController = com.example.chat.core.mcp.McpController(mcpManager, secureStorage)

    // MediaController - 媒体状态管理
    @Provides
    @Singleton
    fun provideMediaController(
        mediaManager: MediaManager,
        preferencesStorage: PreferencesStorage
    ): com.example.chat.core.media.MediaController = com.example.chat.core.media.MediaController(mediaManager, preferencesStorage)
}
