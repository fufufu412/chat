package com.example.chat

import android.app.Application
import android.content.pm.PackageManager
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.mcpapps.MCPAppsWebViewPool
import com.example.chat.core.llm.PromptCacheController
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.core.role.RoleManager
import com.example.chat.core.task.TaskRuleManager
import com.example.chat.infra.cli.security.UITreeSecurityFilter
import com.example.chat.infra.config.RemoteTextLoader
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.scheduler.executor.AIAgentItineraryGenerator
import com.example.chat.infra.scheduler.trigger.DailyItineraryScheduler
import com.example.chat.infra.service.ServiceManager
import com.example.chat.infra.worker.AIAgentItineraryHolder
import com.example.chat.infra.worker.TaskManagerHolder
import dagger.hilt.android.HiltAndroidApp
import rikka.shizuku.Shizuku
import javax.inject.Inject

@HiltAndroidApp
class ChatApplication : Application(), TaskManagerHolder, AIAgentItineraryHolder {

    @Inject
    lateinit var _taskRuleManager: TaskRuleManager

    @Inject
    lateinit var _serviceManager: ServiceManager

    @Inject
    lateinit var _aiAgentItineraryGenerator: AIAgentItineraryGenerator

    @Inject
    lateinit var _roleManager: RoleManager

    // A-01: 注入 MCPManager，使用 ProcessLifecycleOwner 监听生命周期
    @Inject
    lateinit var mcpManager: MCPManager

    // 进程内 MCP Server：让本地工具复用 MCP App 渲染管线
    @Inject
    lateinit var localMCPServer: com.example.chat.core.protocol.local.LocalMCPServer

    // 远程文本加载器（Nacos + assets 兜底通道）
    @Inject
    lateinit var remoteTextLoader: RemoteTextLoader

    // 配置管理器
    @Inject
    lateinit var configManager: com.example.chat.infra.config.ConfigManager

    // P1 协议化重构:产物清理工(启动时清理过期产物)
    @Inject
    lateinit var artifactJanitor: com.example.chat.core.agent.artifact.ArtifactJanitor

    // 迭代 2 可观测性:Prompt cache 控制器,启动时打印 cache 策略
    @Inject
    lateinit var promptCacheController: PromptCacheController

    override val taskRuleManager: TaskRuleManager
        get() = _taskRuleManager

    override val aiAgentItineraryGenerator: AIAgentItineraryGenerator
        get() = _aiAgentItineraryGenerator

    override val roleManager: RoleManager
        get() = _roleManager

    /**
     * TODO: 移除静态 appContext 反模式
     * 应该使用 @ApplicationContext 注入 Context，而不是静态可变单例
     * 目前仅在 ChatViewModel 中使用，后续重构时移除
     */
    companion object {
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 1002

        @Deprecated("Use @ApplicationContext injection instead", ReplaceWith("@ApplicationContext context: Context"))
        lateinit var appContext: Application
            private set

        /**
         * 获取 TaskRuleManager 实例
         * 仅在无法使用 Hilt 注入时使用（如反射调用）
         */
        fun getTaskRuleManager(): TaskRuleManager? {
            return try {
                (appContext as? ChatApplication)?._taskRuleManager
            } catch (e: Exception) {
                null
            }
        }

        /**
         * 获取 RoleManager 实例
         * 仅在无法使用 Hilt 注入时使用（如反射调用）
         */
        fun getRoleManager(): RoleManager? {
            return try {
                (appContext as? ChatApplication)?._roleManager
            } catch (e: Exception) {
                null
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        appContext = this

        // [早期] 引导 NacosConfig：从 assets/config.yaml 读取连接信息，注入到 RemoteTextLoader
        // 让后续的 ModelContextWindowMap.init 第一次加载就能走 Nacos，避免 fallback 噪音日志
        // （毫秒级，仅本地 IO，不阻塞启动）
        configManager.bootstrapNacosConfig()

        // 加载模型上下文窗口配置（Nacos 优先 → cache → assets 三级 fallback）
        // 此时 NacosConfig 已就绪，第一次加载可直接走 Nacos
        ModelContextWindowMap.init(this, remoteTextLoader)

        UITreeSecurityFilter.init(this)

        // 初始化危险操作授权存储（"今天内不再询问"功能）
        com.example.chat.infra.cli.security.AuthorizationGrantStore.init(this)

        // 预热 WebView 池，减少首次加载延迟
        MCPAppsWebViewPool.warmUp(this)

        // 注册进程内 MCP Server（必须在 MCPManager 任何调用之前完成）
        mcpManager.registerLocalMCPServer(localMCPServer)

        // Create notification channels
        NotificationHelper.createNotificationChannels(this)
        // P1 协议化重构:启动时清理过期产物
        runCatching { artifactJanitor.cleanup() }
            .onFailure { android.util.Log.w("ChatApplication", "artifact janitor cleanup 失败: ${it.message}") }

        // 迭代 2 可观测性:启动时打印 prompt cache 策略
        // 用户切换 provider 后可在 logcat 中确认 cache_control 是否生效
        runCatching {
            val currentProvider = com.example.chat.infra.storage.PreferencesStorage(this).currentProvider
            promptCacheController.logConfig(currentProvider)
        }.onFailure { android.util.Log.w("ChatApplication", "log cache config 失败: ${it.message}") }
        // Start background service for persistent operation
        _serviceManager.startService()
        // Start fitness notification service
        _serviceManager.startFitnessService()
        // Schedule all pending tasks
        _serviceManager.scheduleAllTasks()
        // Schedule daily AI itinerary generation at 6:00 AM only if enabled
        val prefs = getSharedPreferences("chat_prefs", MODE_PRIVATE)
        val aiDailyItineraryEnabled = prefs.getBoolean("ai_daily_itinerary_enabled", false)
        if (aiDailyItineraryEnabled) {
            DailyItineraryScheduler.schedule(this)
        }

        // Shizuku：应用启动时注册 binder 监听，自动请求权限
        initShizuku()

        // A-01: 监听应用生命周期
        // 注意：ON_STOP 时只断开连接，不取消 scope，否则切回应用后无法重连
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                when (event) {
                    Lifecycle.Event.ON_STOP -> {
                        // 应用进入后台，断开 MCP 连接释放资源，但不取消 scope
                        // 这样切回应用后可以正常重连
                        mcpManager.disconnectAll()
                    }
                    else -> {}
                }
            }
        })
    }

    private fun initShizuku() {
        Shizuku.addBinderReceivedListenerSticky {
            Log.i("Shizuku", "Binder 已连接")
            if (!Shizuku.isPreV11()
                && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
                && !Shizuku.shouldShowRequestPermissionRationale()
            ) {
                Log.i("Shizuku", "自动请求权限")
                Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            }
        }
        Shizuku.addBinderDeadListener {
            Log.w("Shizuku", "Binder 已断开")
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        // 清理已卸载插件的方法缓存
        com.example.chat.infra.cli.core.cache.MethodCacheRegistry.cleanupOrphanedEntries()
    }
}
