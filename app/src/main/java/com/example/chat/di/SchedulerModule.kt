package com.example.chat.di

import android.content.Context
import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentRecognizer
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.scheduler.data.ItineraryDao
import com.example.chat.infra.scheduler.engine.EventBus
import com.example.chat.infra.scheduler.engine.TriggerDispatcher
import com.example.chat.infra.scheduler.executor.ItineraryTaskExecutor
import com.example.chat.infra.scheduler.executor.PhotoPromptBuilder
import com.example.chat.infra.scheduler.parser.IcsParser
import com.example.chat.infra.scheduler.parser.ItineraryParser
import com.example.chat.infra.scheduler.parser.ScheduleValidator
import com.example.chat.infra.scheduler.trigger.LocationTriggerHandler
import com.example.chat.infra.scheduler.trigger.TimeTriggerHandler
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.SessionDao
import com.google.gson.Gson
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Scheduler模块 - 提供事件驱动引擎相关的依赖注入
 */
@Module
@InstallIn(SingletonComponent::class)
object SchedulerModule {

    @Provides
    @Singleton
    fun provideEventBus(): EventBus {
        return EventBus()
    }

    @Provides
    @Singleton
    fun provideScheduleValidator(gson: Gson): ScheduleValidator {
        return ScheduleValidator(gson)
    }

    @Provides
    @Singleton
    fun provideItineraryParser(
        secureStorage: SecureStorage,
        scheduleValidator: ScheduleValidator,
        roleManager: RoleManager,
        preferencesStorage: PreferencesStorage,
        gson: Gson
    ): ItineraryParser {
        return ItineraryParser(secureStorage, scheduleValidator, roleManager, preferencesStorage, gson)
    }

    @Provides
    @Singleton
    fun providePhotoPromptBuilder(): PhotoPromptBuilder {
        return PhotoPromptBuilder()
    }

    @Provides
    @Singleton
    fun provideTriggerDispatcher(
        timeTriggerHandler: TimeTriggerHandler,
        locationTriggerHandler: LocationTriggerHandler
    ): TriggerDispatcher {
        return TriggerDispatcher(timeTriggerHandler, locationTriggerHandler)
    }

    @Provides
    @Singleton
    fun provideTimeTriggerHandler(
        @ApplicationContext context: Context
    ): TimeTriggerHandler {
        return TimeTriggerHandler(context)
    }

    @Provides
    @Singleton
    fun provideLocationTriggerHandler(
        @ApplicationContext context: Context
    ): LocationTriggerHandler {
        return LocationTriggerHandler(context)
    }

    @Provides
    @Singleton
    fun provideIcsParser(): IcsParser {
        return IcsParser()
    }

    @Provides
    @Singleton
    fun provideItineraryTaskExecutor(
        itineraryDao: ItineraryDao,
        roleManager: RoleManager,
        responseGenerator: ResponseGenerator,
        intentRecognizer: IntentRecognizer,
        intentLLMRecognizer: IntentLLMRecognizer,
        mcpManager: MCPManager,
        preferencesStorage: PreferencesStorage,
        messageDao: MessageDao,
        sessionDao: SessionDao,
        gson: Gson,
        imageService: com.example.chat.infra.image.DoubaoImageService,
        secureStorage: SecureStorage
    ): ItineraryTaskExecutor {
        return ItineraryTaskExecutor(
            itineraryDao, roleManager, responseGenerator,
            intentRecognizer, intentLLMRecognizer, mcpManager,
            preferencesStorage, messageDao, sessionDao, gson,
            imageService, secureStorage
        )
    }
}
