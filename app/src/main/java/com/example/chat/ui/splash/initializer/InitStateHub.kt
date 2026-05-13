package com.example.chat.ui.splash.initializer

import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 全局初始化状态中心
 *
 * 用于跟踪和管理应用初始化状态，确保：
 * 1. 初始化操作幂等（多次调用只执行一次）
 * 2. 区分冷启动和热启动
 * 3. 线程安全的状态访问
 */
@Singleton
class InitStateHub @Inject constructor() {

    companion object {
        private const val TAG = "InitStateHub"
    }

    /**
     * 启动模式
     */
    enum class LaunchMode {
        COLD_START,    // 进程首次启动
        HOT_START      // 进程已存在，Activity 重新创建
    }

    // 初始化状态标志
    private var isInitialized = false
    private var isInitializing = false

    // 各组件初始化状态
    private val componentStates = mutableMapOf<String, ComponentState>()

    // 初始化互斥锁
    private val initMutex = Mutex()

    // 当前启动模式
    private var currentLaunchMode: LaunchMode? = null

    /**
     * 组件初始化状态
     */
    data class ComponentState(
        val initialized: Boolean = false,
        val timestamp: Long = 0,
        val error: String? = null
    )

    /**
     * 检查是否需要初始化
     * 如果已初始化或正在初始化，返回 false
     */
    suspend fun shouldInitialize(): Boolean {
        return initMutex.withLock {
            if (isInitialized) {
                Log.d(TAG, "Already initialized, skip")
                false
            } else if (isInitializing) {
                Log.d(TAG, "Initialization in progress, skip")
                false
            } else {
                isInitializing = true
                true
            }
        }
    }

    /**
     * 标记初始化开始
     */
    fun markInitializationStarted() {
        Log.i(TAG, "Initialization started")
    }

    /**
     * 标记初始化完成
     */
    suspend fun markInitializationComplete(success: Boolean, errors: List<String> = emptyList()) {
        initMutex.withLock {
            isInitializing = false
            isInitialized = success
            if (errors.isNotEmpty()) {
                Log.w(TAG, "Initialization completed with errors: $errors")
            } else {
                Log.i(TAG, "Initialization completed successfully")
            }
        }
    }

    /**
     * 检查是否已初始化
     */
    fun isAppInitialized(): Boolean = isInitialized

    /**
     * 检查是否正在初始化
     */
    fun isAppInitializing(): Boolean = isInitializing

    /**
     * 设置启动模式
     */
    fun setLaunchMode(mode: LaunchMode) {
        currentLaunchMode = mode
        Log.d(TAG, "Launch mode set to: $mode")
    }

    /**
     * 获取启动模式
     */
    fun getLaunchMode(): LaunchMode? = currentLaunchMode

    /**
     * 标记组件初始化状态
     */
    fun markComponentInitialized(componentName: String, success: Boolean, error: String? = null) {
        componentStates[componentName] = ComponentState(
            initialized = success,
            timestamp = System.currentTimeMillis(),
            error = error
        )
        Log.d(TAG, "Component '$componentName' initialized: $success")
    }

    /**
     * 检查组件是否已初始化
     */
    fun isComponentInitialized(componentName: String): Boolean {
        return componentStates[componentName]?.initialized ?: false
    }

    /**
     * 获取所有组件状态
     */
    fun getComponentStates(): Map<String, ComponentState> = componentStates.toMap()

    /**
     * 重置状态（仅用于测试）
     */
    suspend fun reset() {
        initMutex.withLock {
            isInitialized = false
            isInitializing = false
            componentStates.clear()
            currentLaunchMode = null
            Log.d(TAG, "State reset")
        }
    }
}
