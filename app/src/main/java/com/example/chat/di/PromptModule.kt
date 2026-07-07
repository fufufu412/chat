package com.example.chat.di

import android.content.Context
import com.example.chat.core.llm.PromptCacheController
import com.example.chat.core.llm.PromptCacheStrategy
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

    /**
     * P0 修复：注入 Prompt cache 控制器,负责在 Anthropic 路径打 cache_control 标记。
     * 默认策略 SYSTEM_TOOLS_AND_2 (1 system + 2 tail),TTL 5 分钟(Anthropic 推荐)。
     */
    @Provides
    @Singleton
    fun providePromptCacheController(): PromptCacheController {
        return PromptCacheController(
            strategy = PromptCacheStrategy.SYSTEM_TOOLS_AND_2,
            cacheTtlMinutes = 5
        )
    }
}
