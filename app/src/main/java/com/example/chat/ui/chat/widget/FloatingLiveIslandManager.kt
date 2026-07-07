package com.example.chat.ui.chat.widget

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 灵动岛悬浮窗管理器
 *
 * 以 TYPE_APPLICATION_OVERLAY 悬浮窗方式显示工具执行状态卡片，
 * 保证在设备控制等操作时始终可见。
 * 提供 setVisible 控制截屏时临时隐藏。
 */
@Singleton
class FloatingLiveIslandManager @Inject constructor(
    @ApplicationContext private val appContext: Context
) {
    companion object {
        private const val TAG = "FloatingLiveIsland"
    }

    /**
     * 灵动岛状态变化监听器
     *
     * 前台时通过此接口将状态同步到内嵌视图（typing 区域右侧）
     */
    interface OnIslandStateListener {
        fun onIslandStateChanged(tasks: List<TaskStateManager.TaskState>)
    }

    private var windowManager: WindowManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    // === 内嵌模式 ===
    private var isEmbeddedMode = false
    private val listeners = mutableListOf<OnIslandStateListener>()
    /** 模态层计数：>0 时强制内嵌模式，避免弹窗/对话框遮挡时悬浮窗闪现 */
    private var modalCount = 0

    // === 工具状态卡片 ===
    private val taskStateManager = TaskStateManager()
    private var taskStackContainer: TaskStackContainer? = null
    private var taskLayoutParams: WindowManager.LayoutParams? = null

    /**
     * 设置内嵌模式
     *
     * 前台时 (embedded=true)：隐藏悬浮窗，状态仅通过 listener 通知
     * 后台时 (embedded=false)：显示悬浮窗，恢复现有行为
     *
     * 模态层（弹窗/对话框）显示时，setEmbeddedMode(false) 不会真正切换为悬浮窗模式，
     * 避免悬浮窗在弹窗上闪现。
     */
    fun setEmbeddedMode(embedded: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setEmbeddedMode(embedded) }
            return
        }
        isEmbeddedMode = embedded
        applyEmbeddedMode()
        Log.d(TAG, "内嵌模式切换: embedded=$embedded modalCount=$modalCount")
    }

    /**
     * 通知模态层显示/关闭
     */
    fun incModalCount() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { incModalCount() }
            return
        }
        modalCount++
        applyEmbeddedMode()
    }

    fun decModalCount() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { decModalCount() }
            return
        }
        modalCount = (modalCount - 1).coerceAtLeast(0)
        applyEmbeddedMode()
    }

    /** 有效内嵌模式：内嵌开启 或 有模态层时，悬浮窗都应隐藏 */
    private fun isEffectiveEmbedded(): Boolean = isEmbeddedMode || modalCount > 0

    private fun applyEmbeddedMode() {
        val effective = isEffectiveEmbedded()
        if (effective) {
            taskStackContainer?.visibility = View.INVISIBLE
            notifyListeners()
        } else {
            val tasks = taskStateManager.getDisplayTasks()
            taskStackContainer?.visibility = if (tasks.isEmpty()) View.INVISIBLE else View.VISIBLE
            updateTaskContainer()
        }
    }

    fun addListener(listener: OnIslandStateListener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: OnIslandStateListener) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        val tasks = taskStateManager.getDisplayTasks()
        listeners.forEach { it.onIslandStateChanged(tasks) }
    }

    fun isEmbeddedMode(): Boolean = isEmbeddedMode

    fun getCurrentTasks(): List<TaskStateManager.TaskState> = taskStateManager.getDisplayTasks()

    // === 工具状态卡片 ===

    /**
     * 通知工具开始执行
     *
     * @param toolName 工具名称
     * @param arguments JSON 参数
     * @param sessionId 当前会话 ID
     */
    fun onToolStart(toolName: String, arguments: String, sessionId: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { onToolStart(toolName, arguments, sessionId) }
            return
        }
        if (sessionId.isEmpty()) return

        taskStateManager.onNewSession(sessionId)

        val renderer = ToolCardRenderer.get()
        val rendered = renderer.render(toolName, arguments)

        val taskId = TaskStateManager.TaskId(sessionId, toolName)
        taskStateManager.updateTask(
            TaskStateManager.TaskState.Loading(
                taskId = taskId,
                title = rendered.title,
                toolContext = arguments,
                paramLines = rendered.paramLines
            )
        )
        updateTaskContainer()
    }

    /**
     * 通知工具执行完成
     *
     * @param toolName 工具名称
     * @param result 执行结果文本
     * @param isError 是否错误
     * @param sessionId 当前会话 ID
     */
    fun onToolResult(toolName: String, result: String, isError: Boolean, sessionId: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { onToolResult(toolName, result, isError, sessionId) }
            return
        }
        if (sessionId.isEmpty()) return

        val taskId = TaskStateManager.TaskId(sessionId, toolName)
        val existing = findTask(taskId)
        val title = existing?.title ?: ToolDisplayInfo.getTitle(toolName)

        val state = if (isError) {
            TaskStateManager.TaskState.Error(taskId, title, result.takeIf { it.isNotEmpty() } ?: "执行失败")
        } else {
            TaskStateManager.TaskState.Success(taskId, title, result.takeIf { it.isNotEmpty() } ?: "完成")
        }
        taskStateManager.updateTask(state)
        updateTaskContainer()
    }

    /**
     * 隐藏并清空所有任务（生成结束/失败时调用）
     */
    fun hideAll() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { hideAll() }
            return
        }
        taskStateManager.clear()
        updateTaskContainer()
    }

    private fun findTask(taskId: TaskStateManager.TaskId): TaskStateManager.TaskState? =
        taskStateManager.getDisplayTasks().firstOrNull { it.taskId == taskId }

    private fun updateTaskContainer() {
        val tasks = taskStateManager.getDisplayTasks()

        if (isEffectiveEmbedded()) {
            notifyListeners()
            return
        }

        if (tasks.isEmpty()) {
            removeTaskContainer()
        } else {
            ensureTaskContainer()
            taskStackContainer?.updateTasks(tasks)
        }
    }

    private fun ensureTaskContainer() {
        if (taskStackContainer != null) return

        if (windowManager == null) {
            windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        }

        val density = appContext.resources.displayMetrics.density
        val marginTop = (56 * density).toInt()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = marginTop
        }
        taskLayoutParams = params

        val container = TaskStackContainer(appContext)
        taskStackContainer = container
        try {
            windowManager?.addView(container, params)
            Log.i(TAG, "TaskStackContainer 已创建")
        } catch (e: Exception) {
            Log.e(TAG, "创建 TaskStackContainer 失败", e)
            taskStackContainer = null
            taskLayoutParams = null
        }
    }

    private fun removeTaskContainer() {
        taskStackContainer?.let { view ->
            try {
                windowManager?.removeViewImmediate(view)
                Log.i(TAG, "TaskStackContainer 已移除")
            } catch (e: Exception) {
                Log.e(TAG, "移除 TaskStackContainer 失败", e)
            }
        }
        taskStackContainer = null
        taskLayoutParams = null
    }

    /**
     * 销毁悬浮窗，释放资源
     */
    fun dismiss() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { dismiss() }
            return
        }
        mainHandler.removeCallbacksAndMessages(null)
        taskStateManager.clear()
        removeTaskContainer()
    }

    /**
     * 控制悬浮窗可见性（不移除窗口）
     * 用于截屏时临时隐藏
     */
    fun setVisible(visible: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setVisible(visible) }
            return
        }
        taskStackContainer?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun isShowing(): Boolean =
        taskStackContainer != null && taskStackContainer?.visibility == View.VISIBLE
}
