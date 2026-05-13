# 启动幂等性与生命周期安全修复方案

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 修复"后台服务运行中 + 手动打开 App 导致 Splash 卡死"的问题，实现初始化幂等性和权限请求生命周期安全。

**Architecture:**
1. 引入全局初始化状态管理器 `InitStateHub`，确保所有初始化操作幂等
2. 重构 `PermissionHandler` 为 Activity 生命周期安全的设计，使用 Activity-scoped 状态而非 Singleton 状态
3. 区分冷启动/热启动模式，热启动跳过重复初始化

**Tech Stack:** Kotlin, Hilt DI, Coroutines, Mutex, Activity Lifecycle

---

## 问题根因

```
场景：后台服务运行中 + 用户手动打开 App

1. BootReceiver 启动 ChatBackgroundService
2. Application.onCreate() 执行
3. 用户点击图标 → SplashActivity 启动
4. AppInitializer.initialize() 执行（无幂等检查）
5. PermissionHandler.showCombinedPermissionDialogBlocking() 创建 CompletableDeferred
6. ⚠️ Activity 被销毁（旋转屏幕/内存不足/系统回收）
7. 新 Activity 实例创建，但 Singleton 中的 Deferred 永远不会完成
8. 💀 卡死 - 等待一个永远不会完成的 Deferred
```

---

## 文件结构

### 新建文件
- `app/src/main/java/com/example/chat/ui/splash/initializer/InitStateHub.kt` - 全局初始化状态中心

### 修改文件
- `app/src/main/java/com/example/chat/ui/splash/initializer/AppInitializer.kt` - 添加幂等性保护
- `app/src/main/java/com/example/chat/ui/splash/initializer/PermissionHandler.kt` - 重构为生命周期安全
- `app/src/main/java/com/example/chat/ui/splash/SplashActivity.kt` - 区分冷/热启动，处理 Activity 重建

---

## Task 1: 创建全局初始化状态中心 InitStateHub

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/splash/initializer/InitStateHub.kt`

- [ ] **Step 1: 创建 InitStateHub.kt**

```kotlin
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
```

- [ ] **Step 2: 验证文件创建成功**

Run: `ls -la app/src/main/java/com/example/chat/ui/splash/initializer/InitStateHub.kt`
Expected: 文件存在

---

## Task 2: 重构 PermissionHandler 为生命周期安全

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/splash/initializer/PermissionHandler.kt`

**问题分析：**
当前 `PermissionHandler` 是 `@Singleton`，其中的 `CompletableDeferred` 会跨 Activity 生命周期持久化。如果 Activity 被销毁，这些 Deferred 永远不会被完成，导致卡死。

**解决方案：**
1. 将 Deferred 状态移到 Activity 级别（通过参数传递）
2. 添加超时保护
3. 添加 Activity 生命周期感知

- [ ] **Step 1: 修改 PermissionHandler 类定义和成员变量**

找到第 58-80 行，替换为：

```kotlin
/**
 * 权限处理器
 *
 * 负责应用启动时的权限检查和请求，支持：
 * - 健身运动权限（Android 10+）
 * - 精确闹钟权限（Android 12+）
 * - 悬浮窗权限
 * - 定位权限
 *
 * 注意：此类是 Singleton，但权限请求状态通过 Activity-scoped 参数传递，
 * 确保 Activity 销毁时不会遗留未完成的 Deferred。
 */
@Singleton
class PermissionHandler @Inject constructor() {
    companion object {
        private const val TAG = "PermissionHandler"
        const val LOCATION_PERMISSION_REQUEST_CODE = 1001
        const val EXACT_ALARM_PERMISSION_REQUEST_CODE = 1002
        const val ACTIVITY_RECOGNITION_REQUEST_CODE = 1003

        // 默认超时时间
        private const val DEFAULT_PERMISSION_TIMEOUT_MS = 30000L
    }

    // 注意：不再使用 Singleton 级别的 Deferred
    // 所有 Deferred 通过 Activity-scoped PermissionSession 管理
```

- [ ] **Step 2: 添加 PermissionSession 数据类**

在 companion object 之后添加：

```kotlin
/**
 * 权限请求会话
 *
 * 与 Activity 生命周期绑定，Activity 销毁时会话自动失效
 */
data class PermissionSession(
    val deferred: CompletableDeferred<Boolean>,
    val createdAt: Long = System.currentTimeMillis(),
    val activityHash: Int,
    var isCompleted: Boolean = false
) {
    fun isExpired(timeoutMs: Long = DEFAULT_PERMISSION_TIMEOUT_MS): Boolean {
        return System.currentTimeMillis() - createdAt > timeoutMs
    }
}

// 当前活跃的权限请求会话（Activity-scoped）
private var currentSession: PermissionSession? = null

/**
 * 获取或创建当前会话
 * 如果会话已过期或不属于当前 Activity，创建新会话
 */
private fun getOrCreateSession(activityHash: Int): PermissionSession {
    val existing = currentSession
    if (existing != null && !existing.isCompleted && !existing.isExpired() && existing.activityHash == activityHash) {
        return existing
    }
    // 创建新会话
    return PermissionSession(
        deferred = CompletableDeferred(),
        activityHash = activityHash
    ).also { currentSession = it }
}

/**
 * 完成当前会话
 */
private fun completeSession(result: Boolean) {
    currentSession?.let { session ->
        session.isCompleted = true
        session.deferred.complete(result)
    }
    currentSession = null
}

/**
 * 取消当前会话（Activity 销毁时调用）
 */
fun cancelCurrentSession() {
    currentSession?.let { session ->
        if (!session.isCompleted) {
            Log.d(TAG, "Cancelling permission session for activity ${session.activityHash}")
            session.deferred.complete(false)
            session.isCompleted = true
        }
    }
    currentSession = null
}
```

- [ ] **Step 3: 修改 showCombinedPermissionDialogBlocking 方法**

找到 `showCombinedPermissionDialogBlocking` 方法（约第 463 行），替换为：

```kotlin
/**
 * 显示合并权限请求对话框（阻塞式，生命周期安全）
 *
 * @param context Context
 * @param activityHash Activity 的 hashCode，用于检测 Activity 重建
 * @param onLocationPermissionRequest 定位权限请求回调
 * @param timeoutMs 超时时间，默认 30 秒
 * @return 是否所有权限都已授权
 */
suspend fun showCombinedPermissionDialogBlocking(
    context: Context,
    activityHash: Int,
    onLocationPermissionRequest: () -> Unit,
    timeoutMs: Long = DEFAULT_PERMISSION_TIMEOUT_MS
): Boolean {
    val missingPermissions = getMissingPermissions(context).filter { !it.isGranted }

    if (missingPermissions.isEmpty()) {
        Log.d(TAG, "所有权限已授权")
        return true
    }

    Log.d(TAG, "缺失权限: ${missingPermissions.map { it.name }}")

    // 获取或创建会话（Activity-scoped）
    val session = getOrCreateSession(activityHash)

    // 检查会话是否已过期
    if (session.isExpired(timeoutMs)) {
        Log.w(TAG, "Permission session expired, creating new one")
        completeSession(false)
        return getOrCreateSession(activityHash).let { newSession ->
            showPermissionDialogInternal(context, missingPermissions, onLocationPermissionRequest, newSession)
            withTimeoutOrNull(timeoutMs) { newSession.deferred.await() } ?: false
        }
    }

    // 如果会话已开始，等待结果
    if (session.deferred.isCompleted) {
        return session.deferred.getCompleted()
    }

    withContext(Dispatchers.Main) {
        showPermissionDialog(context, missingPermissions, onLocationPermissionRequest, session.deferred)
    }

    return withTimeoutOrNull(timeoutMs) {
        session.deferred.await()
    } ?: run {
        Log.w(TAG, "Permission request timed out")
        false
    }
}

/**
 * 内部方法：显示权限对话框
 */
private suspend fun showPermissionDialogInternal(
    context: Context,
    permissions: List<PermissionItem>,
    onLocationPermissionRequest: () -> Unit,
    session: PermissionSession
) {
    withContext(Dispatchers.Main) {
        showPermissionDialog(context, permissions, onLocationPermissionRequest, session.deferred)
    }
}
```

- [ ] **Step 4: 修改 startPermissionRequests 方法**

找到 `startPermissionRequests` 方法（约第 551 行），修改参数：

```kotlin
/**
 * 开始依次请求权限
 */
private fun startPermissionRequests(
    context: Context,
    permissions: List<PermissionItem>,
    onLocationPermissionRequest: () -> Unit,
    deferred: CompletableDeferred<Boolean>,
    dialog: Dialog
) {
    // 按优先级排序：运行时权限优先（健身运动、定位），然后是设置页权限（精确闹钟、悬浮窗）
    val sortedPermissions = permissions.sortedBy { permission ->
        when (permission.type) {
            PermissionType.ACTIVITY_RECOGNITION -> 0
            PermissionType.LOCATION -> 1
            PermissionType.EXACT_ALARM -> 2
            PermissionType.OVERLAY -> 3
        }
    }

    // 先关闭对话框
    dialog.dismiss()

    // 记录需要请求的权限
    pendingPermissionRequests = sortedPermissions
    pendingOnLocationPermissionRequest = onLocationPermissionRequest
    pendingDeferred = deferred  // 使用传入的 deferred
    currentPermissionIndex = 0

    // 开始请求第一个权限
    requestNextPermission(context)
}
```

- [ ] **Step 5: 添加超时保护到 cleanup 方法**

找到 `cleanup` 方法（约第 392 行），替换为：

```kotlin
/**
 * 清理资源（Activity 销毁时调用）
 */
fun cleanup() {
    // 取消当前会话
    cancelCurrentSession()

    // 清理旧的 Deferred（向后兼容）
    permissionsDeferred?.complete(false)
    permissionsDeferred = null
    activityRecognitionDeferred?.complete(false)
    activityRecognitionDeferred = null
    exactAlarmDeferred?.complete(false)
    exactAlarmDeferred = null
    overlayDeferred?.complete(false)
    overlayDeferred = null
    locationDeferred?.complete(false)
    locationDeferred = null

    // 清理待处理的请求
    clearPendingRequests()
}
```

---

## Task 3: 修改 AppInitializer 添加幂等性保护

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/splash/initializer/AppInitializer.kt`

- [ ] **Step 1: 添加 InitStateHub 依赖**

找到构造函数（约第 34 行），添加 `InitStateHub`：

```kotlin
@Singleton
class AppInitializer @Inject constructor(
    private val contactCache: ContactCache,
    private val initStateHub: InitStateHub,  // 新增
    private val locationInitializer: LocationInitializer,
    private val mcpInitializer: MCPInitializer,
    private val memoryPreloader: MemoryPreloader,
    private val permissionHandler: PermissionHandler,
    private val promptRuntime: PromptRuntime,
    private val secureStorage: SecureStorage
) {
```

- [ ] **Step 2: 修改 initialize 方法添加幂等检查**

找到 `initialize` 方法（约第 63 行），在开头添加幂等检查：

```kotlin
/**
 * 执行所有初始化任务
 * @return 初始化结果
 */
suspend fun initialize(
    context: Context,
    startTime: Long,
    onLocationPermissionRequest: () -> Unit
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
        // ... 原有初始化逻辑保持不变 ...
```

- [ ] **Step 3: 在 initialize 方法末尾标记完成**

找到 `initialize` 方法的返回语句（约第 173-178 行），在返回前标记完成：

```kotlin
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
```

---

## Task 4: 修改 SplashActivity 区分冷/热启动

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/splash/SplashActivity.kt`

- [ ] **Step 1: 添加 InitStateHub 依赖**

找到类定义（约第 28 行），添加 `InitStateHub` 注入：

```kotlin
@AndroidEntryPoint
class SplashActivity : AppCompatActivity() {

    @Inject
    lateinit var appInitializer: AppInitializer

    @Inject
    lateinit var initStateHub: InitStateHub  // 新增

    @Inject
    lateinit var permissionHandler: PermissionHandler
```

- [ ] **Step 2: 添加 Activity 重建检测**

在 `companion object` 中添加：

```kotlin
    companion object {
        private const val TAG = "SplashActivity"
        private const val KEY_ACTIVITY_ID = "activity_id"
    }
```

- [ ] **Step 3: 修改 onCreate 方法添加启动模式检测**

找到 `onCreate` 方法（约第 46 行），修改为：

```kotlin
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 检测 Activity 重建
        val isActivityRecreated = savedInstanceState != null
        val activityHash = this.hashCode()

        Log.d(TAG, "onCreate: activityHash=$activityHash, isRecreated=$isActivityRecreated")

        // 检测启动模式
        val launchMode = if (initStateHub.isAppInitialized()) {
            InitStateHub.LaunchMode.HOT_START
        } else {
            InitStateHub.LaunchMode.COLD_START
        }
        initStateHub.setLaunchMode(launchMode)
        Log.i(TAG, "Launch mode: $launchMode")

        // 设置状态栏为透明背景 + 白色图标
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT

        setContentView(R.layout.activity_splash)

        // 确保状态栏图标为白色（深色状态栏）
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            )
        } else {
            @Suppress("DEPRECATION")
            val flags = window.decorView.systemUiVisibility
            window.decorView.systemUiVisibility = flags and android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }

        // 记录开始时间
        val startTime = System.currentTimeMillis()

        // 启动初始化任务
        lifecycleScope.launch {
            try {
                // 热启动时跳过大部分初始化
                val result = if (launchMode == InitStateHub.LaunchMode.HOT_START) {
                    Log.i(TAG, "Hot start, skipping heavy initialization")
                    appInitializer.initialize(
                        context = this@SplashActivity,
                        startTime = startTime,
                        onLocationPermissionRequest = {
                            requestLocationPermission()
                        }
                    )
                } else {
                    appInitializer.initialize(
                        context = this@SplashActivity,
                        startTime = startTime,
                        onLocationPermissionRequest = {
                            requestLocationPermission()
                        }
                    )
                }

                if (!result.success) {
                    Log.w(TAG, "初始化部分失败: ${result.errors}")
                }

                // 所有任务完成，导航到下一页
                navigateIfNotYet()
            } catch (e: Exception) {
                Log.e(TAG, "初始化任务异常: ${e.message}")
                // 即使出错也要导航，避免卡死
                navigateIfNotYet()
            }
        }
    }
```

- [ ] **Step 4: 修改 onDestroy 确保清理权限会话**

找到 `onDestroy` 方法（约第 156 行），确保调用 `cancelCurrentSession`：

```kotlin
    override fun onDestroy() {
        super.onDestroy()
        dismissPermissionDialog()

        // 取消当前权限请求会话，防止 Activity 销毁后 Deferred 永不完成
        permissionHandler.cancelCurrentSession()
        permissionHandler.cleanup()
    }
```

---

## Task 5: 修改 AppInitializer 的权限请求调用

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/splash/initializer/AppInitializer.kt`

- [ ] **Step 1: 修改 checkAndRequestPermissionsAsync 方法**

找到 `checkAndRequestPermissionsAsync` 方法（约第 193 行），添加 activityHash 参数：

```kotlin
    /**
     * 异步检查并请求权限（合并显示，生命周期安全）
     */
    private suspend fun checkAndRequestPermissionsAsync(
        context: Context,
        activityHash: Int,  // 新增参数
        onLocationPermissionRequest: () -> Unit
    ) {
        // 使用合并的权限请求对话框（带超时保护）
        withTimeoutOrNull(PERMISSION_WAIT_TIMEOUT_MS) {
            permissionHandler.showCombinedPermissionDialogBlocking(
                context = context,
                activityHash = activityHash,  // 传递 activityHash
                onLocationPermissionRequest = onLocationPermissionRequest
            )
        }
        Log.d(TAG, "权限请求流程完成")
    }
```

- [ ] **Step 2: 修改 initialize 方法中的权限请求调用**

找到权限请求调用（约第 72-74 行），传递 activityHash：

```kotlin
            // 权限检查（非阻塞，但缺失权限时等待）
            val permissionJob = async(Dispatchers.Main) {
                checkAndRequestPermissionsAsync(
                    context,
                    activityHash,  // 需要从调用方传入
                    onLocationPermissionRequest
                )
            }
```

- [ ] **Step 3: 修改 initialize 方法签名添加 activityHash 参数**

找到 `initialize` 方法签名（约第 63 行），添加参数：

```kotlin
    /**
     * 执行所有初始化任务
     * @param context Context
     * @param startTime 启动开始时间
     * @param activityHash Activity 的 hashCode，用于权限请求的生命周期管理
     * @param onLocationPermissionRequest 定位权限请求回调
     * @return 初始化结果
     */
    suspend fun initialize(
        context: Context,
        startTime: Long,
        activityHash: Int,  // 新增参数
        onLocationPermissionRequest: () -> Unit
    ): InitResult = coroutineScope {
```

---

## Task 6: 更新 SplashActivity 调用 AppInitializer

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/splash/SplashActivity.kt`

- [ ] **Step 1: 更新 initialize 调用**

找到 `appInitializer.initialize` 调用（约第 73-79 行），添加 activityHash 参数：

```kotlin
                val result = if (launchMode == InitStateHub.LaunchMode.HOT_START) {
                    Log.i(TAG, "Hot start, skipping heavy initialization")
                    appInitializer.initialize(
                        context = this@SplashActivity,
                        startTime = startTime,
                        activityHash = this@SplashActivity.hashCode(),  // 新增
                        onLocationPermissionRequest = {
                            requestLocationPermission()
                        }
                    )
                } else {
                    appInitializer.initialize(
                        context = this@SplashActivity,
                        startTime = startTime,
                        activityHash = this@SplashActivity.hashCode(),  // 新增
                        onLocationPermissionRequest = {
                            requestLocationPermission()
                        }
                    )
                }
```

---

## Task 7: 添加编译验证

- [ ] **Step 1: 编译项目验证无语法错误**

Run: `cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | head -100`
Expected: BUILD SUCCESSFUL 或显示具体编译错误

- [ ] **Step 2: 如果编译失败，修复错误**

根据编译输出修复问题。

---

## Task 8: 提交更改

- [ ] **Step 1: 查看更改**

Run: `cd D:/APP/chat && git status`

- [ ] **Step 2: 添加文件到暂存区**

```bash
cd D:/APP/chat && git add app/src/main/java/com/example/chat/ui/splash/initializer/InitStateHub.kt app/src/main/java/com/example/chat/ui/splash/initializer/AppInitializer.kt app/src/main/java/com/example/chat/ui/splash/initializer/PermissionHandler.kt app/src/main/java/com/example/chat/ui/splash/SplashActivity.kt
```

- [ ] **Step 3: 提交更改**

```bash
cd D:/APP/chat && git commit -m "$(cat <<'EOF'
fix: prevent Splash freeze on hot start with background service

Root cause: Singleton PermissionHandler uses CompletableDeferred that
persists across Activity lifecycle. When Activity is destroyed, the
Deferred is never completed, causing infinite wait.

Changes:
- Add InitStateHub for idempotent initialization tracking
- Refactor PermissionHandler to use Activity-scoped sessions
- Add timeout protection for permission requests
- Detect cold/hot start mode in SplashActivity
- Cancel permission sessions on Activity destroy

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## 验证清单

- [ ] 冷启动：首次打开 App，Splash 正常显示后跳转
- [ ] 热启动：后台服务运行中，手动打开 App，Splash 快速跳转
- [ ] Activity 重建：旋转屏幕后，权限请求不会卡死
- [ ] 超时保护：权限请求 30 秒超时后自动跳转

---

## 风险与注意事项

1. **向后兼容**：保留旧的 Deferred 清理逻辑，确保平滑过渡
2. **测试覆盖**：需要在真机上测试冷启动/热启动场景
3. **日志监控**：添加详细日志，便于排查问题
