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
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 灵动岛悬浮窗管理器
 *
 * 将 LiveIslandView 以 TYPE_APPLICATION_OVERLAY 悬浮窗方式显示，
 * 保证在设备控制等操作时始终可见。
 * 提供 setVisible 控制截屏时临时隐藏。
 *
 * 状态队列策略（替代原直接覆盖）：
 * - 每个状态保证最小展示时间，避免 DAG 并行工具快速完成时 UI 被吞掉
 * - Hidden 状态立即执行并清空队列
 * - 相邻同类型 Loading 状态合并，队列满时压缩中间 Success 状态
 */
@Singleton
class FloatingLiveIslandManager @Inject constructor(
    @ApplicationContext private val appContext: Context
) {
    companion object {
        private const val TAG = "FloatingLiveIsland"
        /** 每个状态最小展示时间 */
        private const val MIN_DISPLAY_TIME_MS = 1200L
        /** 状态队列最大长度 */
        private const val MAX_QUEUE_SIZE = 6
    }

    private var windowManager: WindowManager? = null
    private var liveIslandView: LiveIslandView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentState: LiveIslandView.State = LiveIslandView.State.Hidden

    // === 状态队列 ===
    private val stateQueue = mutableListOf<QueuedState>()
    private var isProcessingQueue = false

    // === 新架构：多任务堆叠显示 ===
    private val taskStateManager = TaskStateManager()
    private var taskStackContainer: TaskStackContainer? = null

    /** 队列中的状态项 */
    private data class QueuedState(
        val state: LiveIslandView.State,
        val enqueueTime: Long
    )

    /**
     * 设置灵动岛状态（队列模式）
     * - Hidden 状态立即执行并清空队列
     * - 其他状态入队，保证最小展示时间
     */
    fun setState(state: LiveIslandView.State) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setState(state) }
            return
        }

        // Hidden 状态立即执行，清空队列
        if (state is LiveIslandView.State.Hidden) {
            stateQueue.clear()
            isProcessingQueue = false
            mainHandler.removeCallbacks(processQueueRunnable)
            applyState(state)
            Log.d(TAG, "Hidden 状态立即执行，队列已清空")
            return
        }

        // 入队前尝试压缩或合并
        synchronized(stateQueue) {
            // 队列满时压缩：移除中间的 Success 状态
            if (stateQueue.size >= MAX_QUEUE_SIZE) {
                val toRemove = stateQueue.mapIndexedNotNull { index, queued ->
                    if (index > 0 && index < stateQueue.lastIndex &&
                        queued.state is LiveIslandView.State.Success) index else null
                }
                toRemove.reversed().forEach { stateQueue.removeAt(it) }
                Log.d(TAG, "队列压缩: 移除 ${toRemove.size} 个中间 Success 状态")
            }

            // 尝试与队尾合并（同类型 Loading）
            val last = stateQueue.lastOrNull()
            if (last?.state is LiveIslandView.State.Loading &&
                state is LiveIslandView.State.Loading &&
                last.state.title == state.title) {
                stateQueue[stateQueue.lastIndex] = QueuedState(state, System.currentTimeMillis())
                Log.d(TAG, "合并 Loading 状态: ${state.title}")
            } else {
                stateQueue.add(QueuedState(state, System.currentTimeMillis()))
                Log.d(TAG, "状态入队: ${state.javaClass.simpleName}, 队列长度=${stateQueue.size}")
            }
        }

        // 启动队列处理
        if (!isProcessingQueue) {
            processQueue()
        }
    }

    /** 队列处理 Runnable */
    private val processQueueRunnable = object : Runnable {
        override fun run() {
            val next: QueuedState?
            synchronized(stateQueue) {
                next = stateQueue.firstOrNull()
            }

            if (next == null) {
                isProcessingQueue = false
                Log.d(TAG, "队列处理完成")
                return
            }

            // 应用状态
            applyState(next.state)

            // 从队列移除
            synchronized(stateQueue) {
                if (stateQueue.isNotEmpty()) stateQueue.removeAt(0)
            }

            // 等待最小展示时间后处理下一个
            mainHandler.postDelayed(this, MIN_DISPLAY_TIME_MS)
        }
    }

    /**
     * 启动队列处理
     */
    private fun processQueue() {
        if (isProcessingQueue) return
        isProcessingQueue = true
        Log.d(TAG, "开始处理状态队列")
        mainHandler.post(processQueueRunnable)
    }

    /**
     * 应用状态到视图
     */
    private fun applyState(state: LiveIslandView.State) {
        currentState = state
        if (state !is LiveIslandView.State.Hidden && liveIslandView == null) {
            createWindow()
        }
        liveIslandView?.setState(state)
    }

    fun getState(): LiveIslandView.State = currentState

    // === 新架构：多任务堆叠显示 ===

    /**
     * 设置任务状态（新架构：多任务堆叠显示）
     *
     * @param toolName 工具名称
     * @param arguments JSON 参数，包含 session_id 和 agent 信息
     * @param isError 是否错误
     */
    fun setStateMulti(toolName: String, arguments: String, isError: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setStateMulti(toolName, arguments, isError) }
            return
        }

        try {
            val data = parseArgumentsToJson(arguments)
            val sessionId = data.optString("session_id")
            if (sessionId.isEmpty()) {
                // 降级到旧模式
                setState(LiveIslandView.State.Hidden)
                return
            }

            // 新 session 即时清空
            if (sessionId != taskStateManager.getCurrentSessionId()) {
                taskStateManager.onNewSession(sessionId)
            }

            // 构建任务状态
            val taskState = buildTaskStateFromJson(toolName, data, isError)
            if (taskState != null) {
                taskStateManager.updateTask(taskState)
            }

            // 更新容器
            updateTaskContainer()
        } catch (e: Exception) {
            Log.e(TAG, "setStateMulti error", e)
        }
    }

    /**
     * 隐藏所有任务
     */
    fun hideAll() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { hideAll() }
            return
        }
        taskStateManager.clear()
        updateTaskContainer()
    }

    private fun parseArgumentsToJson(arguments: String): JSONObject {
        return try {
            JSONObject(arguments)
        } catch (e: Exception) {
            JSONObject()
        }
    }

    private fun buildTaskStateFromJson(
        toolName: String,
        data: JSONObject,
        isError: Boolean
    ): TaskStateManager.TaskState? {
        val sessionId = data.optString("session_id")
        val agentId = data.optString("agent_id", "agent_0")
        val taskId = TaskStateManager.TaskId(sessionId, agentId)
        val skillId = data.optString("skill_id").takeIf { it.isNotEmpty() }
        val promptPreview = data.optString("prompt_preview", toolName)

        return when {
            isError -> TaskStateManager.TaskState.Error(
                taskId = taskId,
                skillId = skillId,
                promptPreview = promptPreview,
                error = data.optString("summary", "执行失败")
            )
            data.has("agents") -> {
                // 并行任务：创建多个 Loading 状态
                // 这里返回第一个作为代表，实际会创建多个
                TaskStateManager.TaskState.Loading(
                    taskId = taskId,
                    skillId = skillId,
                    promptPreview = promptPreview
                )
            }
            data.optBoolean("success", true) -> TaskStateManager.TaskState.Success(
                taskId = taskId,
                skillId = skillId,
                promptPreview = promptPreview,
                summary = data.optString("summary", "完成")
            )
            else -> TaskStateManager.TaskState.Loading(
                taskId = taskId,
                skillId = skillId,
                promptPreview = promptPreview
            )
        }
    }

    private fun updateTaskContainer() {
        val tasks = taskStateManager.getDisplayTasks()
        if (tasks.isEmpty()) {
            dismiss()
        } else {
            ensureTaskContainer()
            taskStackContainer?.updateTasks(tasks)
        }
    }

    private fun ensureTaskContainer() {
        if (taskStackContainer != null) return

        createWindowIfNeeded()
        taskStackContainer = TaskStackContainer(appContext)
        try {
            windowManager?.addView(taskStackContainer, layoutParams)
            Log.i(TAG, "TaskStackContainer 已创建")
        } catch (e: Exception) {
            Log.e(TAG, "创建 TaskStackContainer 失败", e)
            taskStackContainer = null
        }
    }

    private fun createWindowIfNeeded() {
        if (windowManager == null) {
            windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        }
    }

    private fun createWindow() {
        if (liveIslandView != null) return

        windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        liveIslandView = LiveIslandView(appContext)

        val density = appContext.resources.displayMetrics.density
        val marginTop = (56 * density).toInt()  // 距顶部 56dp

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = marginTop
        }

        try {
            windowManager?.addView(liveIslandView, layoutParams)
            Log.i(TAG, "悬浮窗已创建")
        } catch (e: Exception) {
            Log.e(TAG, "创建悬浮窗失败", e)
            liveIslandView = null
        }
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
        stateQueue.clear()
        isProcessingQueue = false
        liveIslandView?.let { view ->
            try {
                windowManager?.removeViewImmediate(view)
                Log.i(TAG, "悬浮窗已销毁")
            } catch (e: Exception) {
                Log.e(TAG, "销毁悬浮窗失败", e)
            }
        }
        liveIslandView = null
        currentState = LiveIslandView.State.Hidden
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
        liveIslandView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun isShowing(): Boolean =
        liveIslandView != null && liveIslandView?.visibility == View.VISIBLE
}
