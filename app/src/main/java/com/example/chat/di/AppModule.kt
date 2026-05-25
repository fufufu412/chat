package com.example.chat.di

import android.content.Context
import androidx.room.Room
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.chat.DefaultChatCoordinator
import com.example.chat.core.chat.IntentProcessorFactory
import com.example.chat.core.chat.ChatIntentProcessor
import com.example.chat.core.chat.NonChatIntentProcessor
import com.example.chat.core.media.MediaManager
import com.example.chat.core.media.DefaultMediaManager
import com.example.chat.core.message.MessageManager
import com.example.chat.core.message.DefaultMessageManager
import com.example.chat.core.message.MessageContextBuilder
import com.example.chat.core.message.DefaultMessageContextBuilder
import com.example.chat.core.session.SessionManager
import com.example.chat.core.session.DefaultSessionManager
import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentRecognizer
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
import com.example.chat.core.response.DefaultResponseGenerator
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.PersistentRoleManager
import com.example.chat.core.role.RoleManager
import com.example.chat.core.role.SkillRouter
import com.example.chat.core.protocol.MCPManager
import com.example.chat.infra.asr.AndroidASRService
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
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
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

    // Core
    @Provides
    @Singleton
    fun provideIntentRecognizer(): IntentRecognizer = IntentRecognizer()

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
    fun provideResponseGenerator(
        @ApplicationContext context: Context,
        gson: Gson,
        secureStorage: SecureStorage,
        preferencesStorage: PreferencesStorage,
        chatLogger: ChatLogger,
        strategyFactory: com.example.chat.core.response.strategy.ResponseStrategyFactory,
        toolExecutionHandler: com.example.chat.core.response.ToolExecutionHandler
    ): ResponseGenerator = DefaultResponseGenerator(
        context, gson, secureStorage, preferencesStorage, chatLogger,
        strategyFactory, toolExecutionHandler
    )

    @Provides
    @Singleton
    fun provideRoleManager(
        database: ChatDatabase,
        gson: Gson,
        secureStorage: SecureStorage
    ): RoleManager = PersistentRoleManager(database, gson, secureStorage)

    @Provides
    @Singleton
    fun provideSkillRouter(roleManager: RoleManager): SkillRouter = SkillRouter(roleManager)

    @Provides
    @Singleton
    fun provideMCPManager(gson: Gson): MCPManager = MCPManager(gson)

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
        intentRecognizer: IntentRecognizer,
        intentLLMRecognizer: IntentLLMRecognizer,
        mcpManager: MCPManager,
        preferencesStorage: PreferencesStorage,
        responseGenerator: ResponseGenerator,
        chatCoordinator: ChatCoordinator,
        gson: Gson
    ): TaskExecutor = TaskExecutor(
        context, roleManager, messageDao, sessionDao,
        intentRecognizer, intentLLMRecognizer, mcpManager, preferencesStorage,
        responseGenerator, chatCoordinator, gson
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
    fun provideLLMConnector(gson: Gson): LLMConnector = DefaultLLMConnector(gson)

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
        gson: Gson
    ): SessionManager = DefaultSessionManager(
        sessionDao, messageDao, roleManager,
        slidingWindowMemory, contextManager, gson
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

    // ==================== 意图处理器（策略模式） ====================

    // ChatIntentProcessor - CHAT 意图处理器
    @Provides
    @Singleton
    fun provideChatIntentProcessor(
        emotionAnalyzer: com.example.chat.core.emotion.analyzer.EmotionAnalyzer,
        userEmotionHistory: UserEmotionHistory,
        botEmotionManager: com.example.chat.core.emotion.manager.BotEmotionManager,
        behaviorStateMachine: BehaviorStateMachine,
        contextManager: ContextManager,
        slidingWindowMemory: SlidingWindowMemory,
        preferencesStorage: PreferencesStorage,
        roleManager: RoleManager,
        personalityParser: PersonalityParser
    ): ChatIntentProcessor = ChatIntentProcessor(
        emotionAnalyzer, userEmotionHistory, botEmotionManager,
        behaviorStateMachine, contextManager, slidingWindowMemory,
        preferencesStorage, roleManager, personalityParser
    )

    // NonChatIntentProcessor - 非 CHAT 意图处理器
    @Provides
    @Singleton
    fun provideNonChatIntentProcessor(
        slidingWindowMemory: SlidingWindowMemory
    ): NonChatIntentProcessor = NonChatIntentProcessor(slidingWindowMemory)

    // IntentProcessorFactory - 意图处理器工厂
    @Provides
    @Singleton
    fun provideIntentProcessorFactory(
        chatIntentProcessor: ChatIntentProcessor,
        nonChatIntentProcessor: NonChatIntentProcessor
    ): IntentProcessorFactory = IntentProcessorFactory(chatIntentProcessor, nonChatIntentProcessor)

    // ChatCoordinator - 聊天协调器（Orchestrator Agent 版本）
    @Provides
    @Singleton
    fun provideChatCoordinator(
        responseGenerator: ResponseGenerator,
        intentRecognizer: IntentRecognizer,
        intentLLMRecognizer: IntentLLMRecognizer,
        intentProcessorFactory: IntentProcessorFactory,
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
        agentSummarizer: com.example.chat.core.agent.infra.AgentSummarizer
    ): ChatCoordinator = com.example.chat.core.chat.ReActChatCoordinator(
        responseGenerator, intentRecognizer, intentLLMRecognizer,
        intentProcessorFactory, roleManager, mcpManager,
        preferencesStorage, slidingWindowMemory, chatLogger,
        messageContextBuilder, locationCache, toolContextManager, promptRuntime,
        orchestratorAgent, agentSummarizer
    )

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
        stickerSelector: com.example.chat.core.emotion.sticker.StickerSelector
    ): com.example.chat.core.chat.ChatOrchestrator = com.example.chat.core.chat.ChatOrchestrator(
        chatCoordinator = chatCoordinator,
        messageManager = messageManager,
        messageContextBuilder = messageContextBuilder,
        sessionManager = sessionManager,
        botEmotionManager = botEmotionManager,
        stickerSelector = stickerSelector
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
