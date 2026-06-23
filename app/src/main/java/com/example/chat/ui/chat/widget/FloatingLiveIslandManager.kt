package com.example.chat.ui.chat.widget

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.example.chat.core.agent.skill.AgentSkillLoader
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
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
    @ApplicationContext private val appContext: Context,
    private val skillLoader: AgentSkillLoader? = null
) {
    companion object {
        private const val TAG = "FloatingLiveIsland"
        /** 每个状态最小展示时间 */
        private const val MIN_DISPLAY_TIME_MS = 1200L
        /** 状态队列最大长度 */
        private const val MAX_QUEUE_SIZE = 6
    }

    init {
        // 同步 skillLoader 到 ToolCardRenderer，保证 spawn_agent 等渲染器能拿到 skill 中文名
        ToolCardRenderer.get().skillLoader = skillLoader
    }

    /**
     * 灵动岛状态变化监听器
     *
     * 前台时通过此接口将状态同步到内嵌视图（typing 视频右侧）
     */
    interface OnIslandStateListener {
        fun onIslandStateChanged(tasks: List<TaskStateManager.TaskState>)
    }

    private var windowManager: WindowManager? = null
    private var liveIslandView: LiveIslandView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentState: LiveIslandView.State = LiveIslandView.State.Hidden

    // === 内嵌模式 ===
    private var isEmbeddedMode = false
    private val listeners = mutableListOf<OnIslandStateListener>()
    /** 模态层计数：>0 时强制内嵌模式，避免弹窗/对话框遮挡时悬浮窗闪现 */
    private var modalCount = 0

    // === 状态队列 ===
    private val stateQueue = mutableListOf<QueuedState>()
    private var isProcessingQueue = false

    // === 新架构：多任务堆叠显示 ===
    private val taskStateManager = TaskStateManager()
    private var taskStackContainer: TaskStackContainer? = null
    private var taskLayoutParams: WindowManager.LayoutParams? = null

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
     *
     * 弹窗/对话框/BottomSheet 显示时调用 incModalCount()，
     * 关闭时调用 decModalCount()。
     * 当 modalCount > 0 时强制保持内嵌模式，
     * 避免弹窗遮挡时悬浮窗在弹窗上闪现。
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

    /**
     * 根据 isEmbeddedMode 和 modalCount 实际应用模式
     */
    private fun applyEmbeddedMode() {
        val effective = isEffectiveEmbedded()
        if (effective) {
            // 强制内嵌：隐藏悬浮窗
            liveIslandView?.visibility = View.INVISIBLE
            taskStackContainer?.visibility = View.INVISIBLE
            notifyListeners()
        } else {
            // 后台悬浮窗模式
            val tasks = taskStateManager.getDisplayTasks()
            if (tasks.isEmpty()) {
                liveIslandView?.visibility = View.INVISIBLE
                taskStackContainer?.visibility = View.INVISIBLE
            } else {
                liveIslandView?.visibility = View.VISIBLE
                taskStackContainer?.visibility = View.VISIBLE
            }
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
        listeners.forEach { listener ->
            listener.onIslandStateChanged(tasks)
        }
    }

    fun isEmbeddedMode(): Boolean = isEmbeddedMode

    /**
     * 获取当前展示的任务列表（供外部查询使用）
     */
    fun getCurrentTasks(): List<TaskStateManager.TaskState> {
        return taskStateManager.getDisplayTasks()
    }

    // === 新架构：多任务堆叠显示 ===

    /**
     * 设置任务状态（新架构：多任务堆叠显示）
     *
     * 这是唯一的灵动岛显示入口，取代旧的 setState 单卡片驱动。
     *
     * @param toolName 工具名称
     * @param arguments JSON 参数（start 为入参，result 为结果）
     * @param isError 是否错误（仅 result 阶段有效）
     * @param sessionId 当前会话 ID，由 ViewModel 提供，用于分组与即时清空
     * @param isResult 是否为结果回调（false=开始, true=结果）
     */
    fun setStateMulti(
        toolName: String,
        arguments: String,
        isError: Boolean,
        sessionId: String,
        isResult: Boolean
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setStateMulti(toolName, arguments, isError, sessionId, isResult) }
            return
        }
        if (sessionId.isEmpty()) return

        val data = parseArgumentsToJson(arguments)
        // ReAct 架构：所有工具调用均由 ReactRunner 统一发出，
        // 不再区分"编排层"与"子 Agent 层"。直接使用传入的 sessionId 参数。
        // 旧架构的 session_id 字段过滤已移除。

        // 新 session 即时清空旧状态，解决状态残留
        taskStateManager.onNewSession(sessionId)

        when {
            // 并行任务开始：展开多个 Loading 卡片（每个子 agent 一个）
            !isResult && data.has("agents") -> {
                val agents: JSONArray? = data.optJSONArray("agents")
                if (agents != null) {
                    for (i in 0 until agents.length()) {
                        val agent = agents.optJSONObject(i) ?: continue
                        // AgentInfo 经 Gson 序列化为驼峰字段
                        val agentId = agent.optString("agentId", "agent_$i")
                        val skillId = agent.optString("skillId").takeIf { it.isNotEmpty() }
                        val preview = agent.optString("promptPreview").takeIf { it.isNotEmpty() }
                            ?: "子任务"
                        val paramLines = mutableListOf<ToolCardRenderer.ParamLine>()
                        agent.optString("skillId").takeIf { it.isNotEmpty() }
                            ?.let { paramLines.add(ToolCardRenderer.ParamLine("技能", it)) }
                        agent.optString("prompt").takeIf { it.isNotEmpty() }
                            ?.let { paramLines.add(ToolCardRenderer.ParamLine("任务", truncate(it, 30))) }

                        Log.d(TAG, "[DIAG] create Loading card key=${sessionId.take(8)}/$agentId preview=$preview")
                        taskStateManager.updateTask(
                            TaskStateManager.TaskState.Loading(
                                taskId = TaskStateManager.TaskId(sessionId, agentId),
                                skillId = skillId,
                                promptPreview = preview,
                                paramLines = paramLines
                            )
                        )
                    }
                }
            }
            // 并行任务结果：按 agent_id 更新对应卡片
            isResult && data.has("agent_results") -> {
                val results: JSONArray? = data.optJSONArray("agent_results")
                if (results != null) {
                    for (i in 0 until results.length()) {
                        val r = results.optJSONObject(i) ?: continue
                        val agentId = r.optString("agent_id", "agent_$i")
                        val taskId = TaskStateManager.TaskId(sessionId, agentId)
                        val existing = findTask(taskId)
                        val success = r.optBoolean("success", true)
                        val summary = r.optString("summary").takeIf { it.isNotEmpty() }
                            ?: if (success) "完成" else "失败"
                        val skillId = existing?.skillId
                        val preview = existing?.promptPreview ?: "子任务"
                        val state = if (success) {
                            TaskStateManager.TaskState.Success(taskId, skillId, preview, summary)
                        } else {
                            TaskStateManager.TaskState.Error(taskId, skillId, preview, summary)
                        }
                        taskStateManager.updateTask(state)
                    }
                }
            }
            // 单任务：普通工具 / spawn_agent / ask_user 等
            else -> {
                // spawn_parallel 不应走此分支（应由 agents 批量协议处理）；
                // 若仍落到这里（如旧版数据），跳过以免创建多余的 "并行执行任务" 卡片
                if (toolName == "spawn_parallel") {
                    Log.w(TAG, "spawn_parallel fell through to else branch, skipping (isResult=$isResult)")
                    updateTaskContainer()
                    return
                }

                val agentId = data.optString("agent_id").takeIf { it.isNotEmpty() } ?: toolName
                val taskId = TaskStateManager.TaskId(sessionId, agentId)
                val skillId = data.optString("skill_id").takeIf { it.isNotEmpty() }
                    ?: findTask(taskId)?.skillId

                // 使用 ToolCardRenderer 统一渲染标题和参数
                val renderer = ToolCardRenderer.get()
                val rendered = renderer.render(toolName, arguments)

                // 标题优先级：外部传入的 prompt_preview > 渲染器结果
                val preview = data.optString("prompt_preview").takeIf { it.isNotEmpty() }
                    ?: findTask(taskId)?.promptPreview
                    ?: rendered.title

                val state = when {
                    isResult && isError -> TaskStateManager.TaskState.Error(
                        taskId, skillId, preview, data.optString("summary", "执行失败")
                    )
                    isResult -> TaskStateManager.TaskState.Success(
                        taskId, skillId, preview, data.optString("summary", "完成")
                    )
                    else -> TaskStateManager.TaskState.Loading(
                        taskId = taskId,
                        skillId = skillId,
                        promptPreview = preview,
                        toolName = toolName,
                        toolContext = arguments,
                        paramLines = rendered.paramLines
                    )
                }
                taskStateManager.updateTask(state)
            }
        }

        updateTaskContainer()
    }

    /**
     * 更新子 Agent 当前正在执行的内部工具
     *
     * 仅当对应卡片处于 Loading 状态时更新其 toolName，
     * 使灵动岛卡片副标题反映 agent 内部正在调用的具体工具。
     */
    fun updateSubAgentTool(sessionId: String, agentId: String, toolName: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { updateSubAgentTool(sessionId, agentId, toolName) }
            return
        }
        val taskId = TaskStateManager.TaskId(sessionId, agentId)
        val existing = findTask(taskId)
        // [DIAG] 诊断副标题不显示：记录入参 taskId、命中卡片及其状态类型、当前所有卡片 key
        val allKeys = taskStateManager.getDisplayTasks().joinToString {
            "${it.taskId.sessionId.take(8)}/${it.taskId.agentId}=${it.javaClass.simpleName}"
        }
        Log.d(TAG, "[DIAG] updateSubAgentTool in=${sessionId.take(8)}/$agentId tool=$toolName " +
            "found=${existing?.javaClass?.simpleName ?: "null"} | cards=[$allKeys]")
        if (existing is TaskStateManager.TaskState.Loading) {
            taskStateManager.updateTask(existing.copy(toolName = toolName))
            updateTaskContainer()
        }
    }

    /**
     * 单个子 Agent 完成时实时更新对应卡片（无需等待所有并行 agent 结束）
     */
    fun completeSubAgent(sessionId: String, agentId: String, success: Boolean, summary: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { completeSubAgent(sessionId, agentId, success, summary) }
            return
        }
        val taskId = TaskStateManager.TaskId(sessionId, agentId)
        val existing = findTask(taskId)
        Log.d(TAG, "[DIAG] completeSubAgent in=${sessionId.take(8)}/$agentId success=$success " +
            "found=${existing?.javaClass?.simpleName ?: "null"}")
        if (existing is TaskStateManager.TaskState.Loading) {
            val displaySummary = summary.takeIf { it.isNotEmpty() } ?: if (success) "完成" else "失败"
            val state = if (success) {
                TaskStateManager.TaskState.Success(taskId, existing.skillId, existing.promptPreview, displaySummary)
            } else {
                TaskStateManager.TaskState.Error(taskId, existing.skillId, existing.promptPreview, displaySummary)
            }
            taskStateManager.updateTask(state)
            updateTaskContainer()
        }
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

    private fun parseArgumentsToJson(arguments: String): JSONObject {
        return try {
            JSONObject(arguments)
        } catch (e: Exception) {
            JSONObject()
        }
    }

    /**
     * 截断文本
     */
    private fun truncate(text: String, maxLen: Int): String {
        return if (text.length > maxLen) text.take(maxLen) + "…" else text
    }

    private fun updateTaskContainer() {
        val tasks = taskStateManager.getDisplayTasks()

        // 前台内嵌模式（含模态层遮挡）：不操作悬浮窗，仅通知 listener
        if (isEffectiveEmbedded()) {
            notifyListeners()
            return
        }

        // 后台悬浮窗模式：正常管理悬浮窗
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
        val marginTop = (56 * density).toInt()  // 距顶部 56dp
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
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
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

        // 同时清空多任务堆叠容器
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
        val v = if (visible) View.VISIBLE else View.INVISIBLE
        liveIslandView?.visibility = v
        taskStackContainer?.visibility = v
    }

    fun isShowing(): Boolean =
        (liveIslandView != null && liveIslandView?.visibility == View.VISIBLE) ||
            (taskStackContainer != null && taskStackContainer?.visibility == View.VISIBLE)
}
