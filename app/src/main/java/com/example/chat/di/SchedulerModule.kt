package com.example.chat.di

import android.content.Context
import com.example.chat.infra.scheduler.engine.EventBus
import com.example.chat.infra.scheduler.engine.TriggerDispatcher
import com.example.chat.infra.scheduler.executor.PhotoPromptBuilder
import com.example.chat.infra.scheduler.parser.IcsParser
import com.example.chat.infra.scheduler.parser.ScheduleValidator
import com.example.chat.infra.scheduler.trigger.LocationTriggerHandler
import com.example.chat.infra.scheduler.trigger.TimeTriggerHandler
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

    // ItineraryParser 现在使用 @Inject 构造函数注入
    // Hilt 会自动处理依赖注入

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

    // ItineraryTaskExecutor 现在使用 @Inject 构造函数注入
    // Hilt 会自动处理依赖注入
}
