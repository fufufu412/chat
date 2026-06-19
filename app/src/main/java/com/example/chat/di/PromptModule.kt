package com.example.chat.di

import android.content.Context
import com.example.chat.core.prompt.PromptRenderCache
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.prompt.PromptTemplateEngine
import com.example.chat.core.prompt.PromptTemplateLoader
import com.example.chat.core.prompt.PromptVariableResolver
import com.google.gson.Gson
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Prompt Runtime 依赖注入模块
 */
@Module
@InstallIn(SingletonComponent::class)
object PromptModule {

    @Provides
    @Singleton
    fun providePromptTemplateLoader(
        @ApplicationContext context: Context,
        gson: Gson,
        remoteTextLoader: com.example.chat.infra.config.RemoteTextLoader,
    ): PromptTemplateLoader {
        return PromptTemplateLoader(context, gson, remoteTextLoader)
    }

    @Provides
    @Singleton
    fun providePromptTemplateEngine(): PromptTemplateEngine {
        return PromptTemplateEngine()
    }

    @Provides
    @Singleton
    fun providePromptVariableResolver(): PromptVariableResolver {
        return PromptVariableResolver()
    }

    @Provides
    @Singleton
    fun providePromptRenderCache(): PromptRenderCache {
        return PromptRenderCache()
    }

    @Provides
    @Singleton
    fun providePromptRuntime(
        templateLoader: PromptTemplateLoader,
        templateEngine: PromptTemplateEngine,
        variableResolver: PromptVariableResolver,
        renderCache: PromptRenderCache
    ): PromptRuntime {
        return PromptRuntime(templateLoader, templateEngine, variableResolver, renderCache)
    }
}
