package com.example.chat.ui.splash.initializer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import android.app.Activity
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.core.agent.skill.DynamicSkillStore
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.config.ConfigManager
import com.example.chat.infra.service.voice.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.chat.emoji.EmojiStickerLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 应用初始化协调器
 *
 * 统一管理应用启动时的所有初始化任务，支持：
 * - 并行执行独立任务
 * - 阻塞式权限请求
 * - 超时保护
 */
@Singleton
class AppInitializer @Inject constructor(
    private val configManager: ConfigManager,
    private val contactCache: ContactCache,
    private val initStateHub: InitStateHub,
    private val locationInitializer: LocationInitializer,
    private val mcpInitializer: MCPInitializer,
    private val memoryPreloader: MemoryPreloader,
    private val permissionHandler: PermissionHandler,
    private val promptRuntime: PromptRuntime,
    private val secureStorage: SecureStorage,
    private val termuxInitializer: TermuxInitializer,
    private val dynamicSkillStore: DynamicSkillStore,
    private val jsonlEventStorage: com.example.chat.infra.cache.JsonlEventStorage,
    private val mqttManager: com.example.chat.infra.mqtt.MqttManager,
) {
    companion object {
        private const val TAG = "AppInitializer"
        private const val MAX_WAIT_TIME_MS = 5000L // 最大等待时间5秒
        private const val MIN_DISPLAY_TIME_MS = 500L // 最小显示时间0.5秒
        private const val PERMISSION_WAIT_TIMEOUT_MS = 30000L // 权限授权等待时间30秒（多个权限）
    }

    /**
     * 初始化结果
     */
    data class InitResult(
        val success: Boolean,
        val durationMs: Long,
        val errors: List<String> = emptyList()
    )

    /**
     * 执行所有初始化任务
     * @param context Context
     * @param startTime 启动时间戳
     * @param activityHash Activity 的 hashCode，用于生命周期追踪
     * @param onLocationPermissionRequest 定位权限请求回调
     * @param activity 用于 Termux 预热时拉 Termux UI（可为 null，热启动场景下不拉）
     * @return 初始化结果
     */
    suspend fun initialize(
        context: Context,
        startTime: Long,
        activityHash: Int,
        onLocationPermissionRequest: () -> Unit,
        activity: Activity? = null,
    ): InitResult = coroutineScope {

        // === 幂等性检查 ===
        if (!initStateHub.shouldInitialize()) {
            Log.i(TAG, "App already initialized or initializing, skip")
            return@coroutineScope InitResult(
                success = true,
                durationMs = System.currentTimeMillis() - startTime,
                errors = emptyList()
            )
        }

        initStateHub.markInitializationStarted()
        val errors = mutableListOf<String>()

        try {
            // 权限检查（非阻塞，但缺失权限时等待3秒）
            val permissionJob = async(Dispatchers.Main) {
                checkAndRequestPermissionsAsync(context, activityHash, onLocationPermissionRequest)
            }

            // 并行执行所有初始化任务（不等待定位完成）
            val deferredTasks = mutableListOf<kotlinx.coroutines.Deferred<*>>()

            // 任务1：预加载联系人列表
            deferredTasks.add(async(Dispatchers.IO) {
                try {
                    contactCache.preloadContacts()
                } catch (e: Exception) {
                    Log.e(TAG, "预加载联系人失败: ${e.message}")
                    errors.add("联系人预加载失败")
                }
            })

            // 任务2：预加载表情贴纸
            deferredTasks.add(async(Dispatchers.IO) {
                try {
                    EmojiStickerLoader.preloadAllStickers(context)
                } catch (e: Exception) {
                    Log.e(TAG, "预加载表情贴纸失败: ${e.message}")
                    errors.add("表情贴纸预加载失败")
                }
            })

            // 任务3：预加载唤醒词模型（如果已开启）
            if (secureStorage.wakeWordEnabled) {
                Log.i(TAG, "语音唤醒已开启，预加载模型")
                deferredTasks.add(async(Dispatchers.IO) {
                    try {
                        VoiceAssistantService.preload(context)
                    } catch (e: Exception) {
                        Log.e(TAG, "预加载唤醒词模型失败: ${e.message}")
                        errors.add("唤醒词模型预加载失败")
                    }
                })
            }

            // 任务4：定位（完全后台，不阻塞启动）
            async(Dispatchers.IO) {
                try {
                    if (permissionHandler.hasLocationPermission(context)) {
                        locationInitializer.initialize(context)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "定位初始化失败: ${e.message}")
                }
            }

            // 任务5：预加载短期记忆到内存
            deferredTasks.add(async(Dispatchers.IO) {
                try {
                    val loadedCount = memoryPreloader.preloadAllSessions()
                    Log.i(TAG, "短期记忆预加载完成: $loadedCount 个会话")
                } catch (e: Exception) {
                    Log.e(TAG, "短期记忆预加载失败: ${e.message}")
                    errors.add("短期记忆预加载失败")
                }
            })

            // 任务6：初始化 Prompt Runtime
            deferredTasks.add(async(Dispatchers.IO) {
                try {
                    val result = promptRuntime.initialize()
                    if (result.isSuccess) {
                        Log.i(TAG, "Prompt Runtime 初始化成功: ${promptRuntime.getStats()}")
                    } else {
                        Log.e(TAG, "Prompt Runtime 初始化失败: ${result.exceptionOrNull()?.message}")
                        errors.add("Prompt Runtime 初始化失败")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Prompt Runtime 初始化异常: ${e.message}")
                    errors.add("Prompt Runtime 初始化异常")
                }
            })

            // 任务7：拉取 Nacos 远程配置（fire-and-forget，不阻塞导航）
            // - 同步阶段：assets + 本地缓存 yaml，毫秒级，启动期就能命中
            // - 异步阶段：Nacos 远端拉取 + 监听变更，超时 5s；不通时已有缓存兜底
            // 选择 fire-and-forget 而非 awaitAll，避免 Nacos gRPC 不通时把 Splash 卡 5 秒
            async(Dispatchers.IO) {
                try {
                    configManager.initialize()
                    // ConfigManager 完成后，重试 ModelContextWindowMap 走 Nacos 通道
                    // （ChatApplication.onCreate 阶段 RemoteTextLoader 还未注入 Nacos 配置，
                    //  现在 Nacos 连接信息就绪，可以拿到最新模型元数据）
                    ModelContextWindowMap.retryLoad()
                    // 同样 retry PromptRuntime：任务6 跑 tryLoadFromNacos 时 NacosConfig
                    // 也未注入，会回退 assets；现在 NacosConfig 就绪，重试可拿到最新 prompts
                    promptRuntime.retryLoadFromNacos()
                } catch (e: Exception) {
                    Log.e(TAG, "配置初始化异常: ${e.message}")
                    errors.add("配置初始化失败")
                }
            }

            // 等待核心任务完成（不含定位），设置超时保护
            kotlinx.coroutines.withTimeoutOrNull(MAX_WAIT_TIME_MS) {
                deferredTasks.awaitAll()
            }

            // 等待权限检查完成
            permissionJob.await()

            // 确保最小显示时间
            val elapsed = System.currentTimeMillis() - startTime
            if (elapsed < MIN_DISPLAY_TIME_MS) {
                delay(MIN_DISPLAY_TIME_MS - elapsed)
            }

            // 启动 MCP 连通性测试（后台运行，不阻塞）
            async(Dispatchers.IO) {
                try {
                    mcpInitializer.initialize(context)
                } catch (e: Exception) {
                    Log.e(TAG, "MCP 初始化失败: ${e.message}")
                }
            }

            // 预热 Termux（后台运行，不阻塞）。详见 TermuxInitializer。
            async(Dispatchers.IO) {
                try {
                    termuxInitializer.initialize(activity)
                } catch (e: Exception) {
                    Log.w(TAG, "Termux 预热失败（忽略）: ${e.message}")
                }
            }

            // MQTT 连接（后台运行，不阻塞；仅 auto-connect=true 时连接）
            async(Dispatchers.IO) {
                try {
                    if (mqttManager.shouldAutoConnect()) {
                        mqttManager.connect()
                        Log.i(TAG, "MQTT 自动连接成功")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "MQTT 连接失败（忽略）: ${e.message}")
                }
            }

            // 恢复动态 skill（后台运行，不阻塞）
            // 把之前 LLM 生成的 skill 从 filesDir 重新注册到内存，重启后仍可用
            async(Dispatchers.IO) {
                try {
                    val count = dynamicSkillStore.restoreOnBoot()
                    if (count > 0) Log.i(TAG, "动态 skill 恢复: $count 个")
                } catch (e: Exception) {
                    Log.w(TAG, "动态 skill 恢复失败（忽略）: ${e.message}")
                }
            }

            // 清理过期 JSONL session 文件（后台运行，不阻塞）
            // 默认清理 7 天未修改的 session 文件，防止 disk 持续增长
            async(Dispatchers.IO) {
                try {
                    val cleaned = jsonlEventStorage.cleanupExpiredSessions()
                    if (cleaned > 0) Log.i(TAG, "JSONL 清理: $cleaned 个过期 session")
                } catch (e: Exception) {
                    Log.w(TAG, "JSONL 清理失败（忽略）: ${e.message}")
                }
            }

            val durationMs = System.currentTimeMillis() - startTime

            // 标记初始化完成
            initStateHub.markInitializationComplete(errors.isEmpty(), errors)

            InitResult(
                success = errors.isEmpty(),
                durationMs = durationMs,
                errors = errors
            )
        } catch (e: Exception) {
            Log.e(TAG, "初始化任务异常: ${e.message}")

            // 标记初始化失败
            initStateHub.markInitializationComplete(false, listOf(e.message ?: "Unknown error"))

            InitResult(
                success = false,
                durationMs = System.currentTimeMillis() - startTime,
                errors = listOf("初始化异常: ${e.message}")
            )
        }
    }

    /**
     * 异步检查并请求权限（合并显示）
     * 缺失权限时等待用户授权（最多30秒）
     */
    private suspend fun checkAndRequestPermissionsAsync(
        context: Context,
        activityHash: Int,
        onLocationPermissionRequest: () -> Unit
    ) {
        // 使用合并的权限请求对话框
        withTimeoutOrNull(PERMISSION_WAIT_TIMEOUT_MS) {
            permissionHandler.showCombinedPermissionDialogBlocking(
                context = context,
                activityHash = activityHash,
                onLocationPermissionRequest = onLocationPermissionRequest
            )
        }
        Log.d(TAG, "权限请求流程完成")
    }
}