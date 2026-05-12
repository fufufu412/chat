package com.example.chat.ui.splash.initializer

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.service.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.chat.emoji.EmojiStickerLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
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
    private val contactCache: ContactCache,
    private val locationInitializer: LocationInitializer,
    private val mcpInitializer: MCPInitializer,
    private val memoryPreloader: MemoryPreloader,
    private val permissionHandler: PermissionHandler,
    private val promptRuntime: PromptRuntime,
    private val secureStorage: SecureStorage
) {
    companion object {
        private const val TAG = "AppInitializer"
        private const val MAX_WAIT_TIME_MS = 8000L // 最大等待时间8秒
        private const val MIN_DISPLAY_TIME_MS = 1500L // 最小显示时间1.5秒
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
     * @return 初始化结果
     */
    suspend fun initialize(
        context: Context,
        startTime: Long,
        onLocationPermissionRequest: () -> Unit
    ): InitResult = coroutineScope {
        val errors = mutableListOf<String>()

        try {
            // 先检查并请求特殊权限（阻塞式）
            checkAndRequestSpecialPermissionsBlocking(context, onLocationPermissionRequest)

            // 并行执行所有初始化任务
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

            // 任务4：定位（如果有权限且缓存无效）
            val hasLocationPermission = permissionHandler.hasLocationPermission(context)
            if (hasLocationPermission) {
                deferredTasks.add(async(Dispatchers.IO) {
                    try {
                        locationInitializer.initialize(context)
                    } catch (e: Exception) {
                        Log.e(TAG, "定位初始化失败: ${e.message}")
                        errors.add("定位初始化失败")
                    }
                })
            }

            // 任务5：预加载短期记忆到内存（避免后续频繁IO）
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

            // 等待所有任务完成，设置超时保护
            kotlinx.coroutines.withTimeoutOrNull(MAX_WAIT_TIME_MS) {
                deferredTasks.awaitAll()
            }

            // 确保动画至少显示最小时间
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

            val durationMs = System.currentTimeMillis() - startTime
            InitResult(
                success = errors.isEmpty(),
                durationMs = durationMs,
                errors = errors
            )
        } catch (e: Exception) {
            Log.e(TAG, "初始化任务异常: ${e.message}")
            InitResult(
                success = false,
                durationMs = System.currentTimeMillis() - startTime,
                errors = listOf("初始化异常: ${e.message}")
            )
        }
    }

    /**
     * 检查并请求特殊权限（阻塞式）
     */
    private suspend fun checkAndRequestSpecialPermissionsBlocking(
        context: Context,
        onLocationPermissionRequest: () -> Unit
    ) {
        // 等待 Activity 完全显示
        delay(500)

        // 检查健身运动权限 (Android 10+) - 阻塞式
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (!permissionHandler.hasActivityRecognitionPermission(context)) {
                Log.w(TAG, "健身运动权限未授权，显示请求对话框")
                val granted = permissionHandler.showActivityRecognitionPermissionDialogBlocking(
                    context = context,
                    onRequestPermission = {
                        // 权限请求由 Activity 处理
                    }
                )
                Log.d(TAG, "健身运动权限请求结果: $granted")
            }
        }

        // 检查精确闹钟权限 (Android 12+) - 非阻塞
        if (!permissionHandler.hasExactAlarmPermission(context)) {
            Log.w(TAG, "精确闹钟权限未授权")
        }

        // 检查悬浮窗权限 - 非阻塞
        if (!permissionHandler.hasOverlayPermission(context)) {
            Log.w(TAG, "悬浮窗权限未授权")
        }

        // 检查定位权限
        if (!permissionHandler.hasLocationPermission(context)) {
            Log.w(TAG, "定位权限未授权，请求权限")
            onLocationPermissionRequest()
        }
    }
}