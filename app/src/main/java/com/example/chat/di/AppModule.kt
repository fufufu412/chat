package com.example.chat.di

import android.content.Context
import androidx.room.Room
import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentRecognizer
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.memory.KnowledgeGraphMemory
import com.example.chat.core.memory.KnowledgeGraphExtractor
import com.example.chat.core.memory.EmbeddingService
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
import com.example.chat.infra.cache.MemoryCache
import com.example.chat.infra.image.DoubaoImageService
import com.example.chat.infra.image.ImageGenerationService
import com.example.chat.core.memory.DoubaoEmbeddingService
import com.example.chat.infra.location.LocationManager
import com.example.chat.infra.llm.DefaultLLMConnector
import com.example.chat.infra.storage.CalendarEventDao
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.KnowledgeEntityDao
import com.example.chat.infra.storage.KnowledgeEventDao
import com.example.chat.infra.storage.KnowledgeFactDao
import com.example.chat.infra.storage.KnowledgeRelationDao
import com.example.chat.infra.storage.EmbeddingDao
import com.example.chat.infra.storage.FactEmbeddingDao
import com.example.chat.infra.storage.KgSessionMetaDao
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.MessageLogDao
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
    fun provideMessageLogDao(database: ChatDatabase): MessageLogDao =
        database.messageLogDao()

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

    // Core
    @Provides
    @Singleton
    fun provideIntentRecognizer(): IntentRecognizer = IntentRecognizer()

    @Provides
    @Singleton
    fun provideSlidingWindowMemory(): SlidingWindowMemory = SlidingWindowMemory()

    @Provides
    @Singleton
    fun provideKnowledgeGraphExtractor(
        entityDao: KnowledgeEntityDao,
        relationDao: KnowledgeRelationDao,
        factDao: KnowledgeFactDao,
        eventDao: KnowledgeEventDao,
        metaDao: KgSessionMetaDao,
        preferencesStorage: PreferencesStorage,
        secureStorage: SecureStorage
    ): KnowledgeGraphExtractor = KnowledgeGraphExtractor(
        entityDao, relationDao, factDao, eventDao, metaDao, preferencesStorage, secureStorage
    )

    @Provides
    @Singleton
    fun provideKnowledgeGraphMemory(
        slidingWindowMemory: SlidingWindowMemory,
        extractor: KnowledgeGraphExtractor,
        entityDao: KnowledgeEntityDao,
        relationDao: KnowledgeRelationDao,
        factDao: KnowledgeFactDao,
        eventDao: KnowledgeEventDao,
        embeddingDao: EmbeddingDao,
        factEmbeddingDao: FactEmbeddingDao,
        embeddingService: EmbeddingService,
        secureStorage: SecureStorage,
        gson: Gson
    ): KnowledgeGraphMemory = KnowledgeGraphMemory(
        slidingWindowMemory, extractor, entityDao, relationDao, factDao, eventDao,
        embeddingDao, factEmbeddingDao, embeddingService, secureStorage, gson
    )

    @Provides
    @Singleton
    fun provideContextManager(
        slidingWindowMemory: SlidingWindowMemory,
        knowledgeGraphMemory: KnowledgeGraphMemory,
        preferencesStorage: PreferencesStorage
    ): ContextManager = ContextManager(slidingWindowMemory, knowledgeGraphMemory, preferencesStorage)

    @Provides
    @Singleton
    fun provideResponseGenerator(
        @ApplicationContext context: Context,
        gson: Gson,
        secureStorage: SecureStorage,
        preferencesStorage: PreferencesStorage,
        imageService: DoubaoImageService,
        database: ChatDatabase,
        mcpManager: MCPManager
    ): ResponseGenerator = DefaultResponseGenerator(context, gson, secureStorage, preferencesStorage, imageService, database, mcpManager)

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
        gson: Gson
    ): TaskExecutor = TaskExecutor(
        context, roleManager, messageDao, sessionDao,
        intentRecognizer, intentLLMRecognizer, mcpManager, preferencesStorage,
        responseGenerator, gson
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
    fun provideLLMConnector(gson: Gson): DefaultLLMConnector = DefaultLLMConnector(gson)

    // Image
    @Provides
    @Singleton
    fun provideImageService(
        @ApplicationContext context: Context,
        bitmapCache: BitmapCache,
        gson: Gson
    ): ImageGenerationService = DoubaoImageService(context, bitmapCache, gson)

    // Embedding
    @Provides
    @Singleton
    fun provideEmbeddingService(secureStorage: SecureStorage): EmbeddingService =
        DoubaoEmbeddingService(secureStorage)

    // Location
    @Provides
    @Singleton
    fun provideLocationManager(
        @ApplicationContext context: Context
    ): LocationManager = LocationManager(context)
}
