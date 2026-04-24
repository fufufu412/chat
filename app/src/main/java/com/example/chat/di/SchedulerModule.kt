package com.example.chat.di

import android.content.Context
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.scheduler.*
import com.example.chat.infra.scheduler.model.ScheduleItem
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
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
        llmConnector: LLMConnector,
        scheduleValidator: ScheduleValidator,
        secureStorage: SecureStorage,
        preferencesStorage: PreferencesStorage,
        gson: Gson
    ): ItineraryParser {
        return ItineraryParser(llmConnector, scheduleValidator, secureStorage, preferencesStorage, gson)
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
}
