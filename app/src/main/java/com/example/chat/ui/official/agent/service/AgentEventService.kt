package com.example.chat.ui.official.agent.service

import android.util.Log
import com.example.chat.infra.cag.AgentType
import com.example.chat.infra.cag.CagRouter
import com.example.chat.infra.cag.Command
import com.example.chat.infra.cag.CommandMetadata
import com.example.chat.infra.cag.DeviceId
import com.example.chat.infra.cag.EventEnvelope
import com.example.chat.infra.cag.EventPayload
import com.example.chat.infra.cag.SessionId
import com.example.chat.infra.cag.TaskId
import com.example.chat.infra.cag.UserId
import com.example.chat.infra.mqtt.MqttConnectionState
import com.example.chat.infra.mqtt.MqttManager
import com.example.chat.ui.official.agent.model.AgentConnectionState
import com.example.chat.ui.official.agent.model.AgentSession
import com.example.chat.ui.official.agent.model.AgentSettings
import com.example.chat.ui.official.agent.model.AgentTask
import com.example.chat.ui.official.agent.model.MessageBlock
import com.example.chat.ui.official.agent.model.PermissionRequest
import com.example.chat.ui.official.agent.model.TaskState
import com.example.chat.ui.official.agent.storage.AgentStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "AgentEventService"

private const val DEFAULT_SESSION_TITLE = "新会话"
private const val TITLE_MAX_LEN = 20

/** 消息防抖落盘间隔（毫秒），流式 delta 期间合并写盘 */
private const val MESSAGES_SAVE_DEBOUNCE_MS = 500L

/**
 * Agent 公众号业务核心
 *
 * 职责：
 * - 维护会话/任务/消息块状态
 * - 把 EventEnvelope 分发到对应 session 的消息列表
 * - 发送 CreateTask / SendMessage / ReplyPermission
 * - 流式 is_delta 合并（按 taskId 聚合，避免串区与状态重复）
 * - 权限请求队列
 * - 连接状态
 * - Agent 设置（工作目录 / 权限模式）
 */
@Singleton
class AgentEventService @Inject constructor(
    private val router: CagRouter,
    private val mqttManager: MqttManager,
    private val store: AgentStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 内存状态
    private val _sessions = MutableStateFlow<List<AgentSession>>(emptyList())
    val sessions: StateFlow<List<AgentSession>> = _sessions.asStateFlow()

    private val _activeSession = MutableStateFlow<SessionId?>(null)
    val activeSession: StateFlow<SessionId?> = _activeSession.asStateFlow()

    private val _messages = MutableStateFlow<Map<SessionId, List<MessageBlock>>>(emptyMap())
    val messages: StateFlow<Map<SessionId, List<MessageBlock>>> = _messages.asStateFlow()

    private val _tasks = MutableStateFlow<Map<TaskId, AgentTask>>(emptyMap())
    val tasks: StateFlow<Map<TaskId, AgentTask>> = _tasks.asStateFlow()

    /**
     * 当前活跃 session 最近一次 TaskStarted 上报的模型名（用于 UI "已连接到 xxx"）。
     * 派生自 [_tasks] + [_activeSession]，无需手动维护。
     */
    val currentModel: StateFlow<String?> = kotlinx.coroutines.flow.combine(_tasks, _activeSession) { tasks, activeId ->
        if (activeId == null) return@combine null
        tasks.values
            .filter { it.sessionId == activeId && !it.model.isNullOrBlank() }
            .maxByOrNull { it.createdAt }
            ?.model
    }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)

    /**
     * 当前活跃 session 的工作目录（用于输入框显示）。
     */
    val currentWorkingDir: StateFlow<String> = combine(_sessions, _activeSession) { sessions, activeId ->
        if (activeId == null) return@combine ""
        sessions.find { it.id == activeId }?.workingDir.orEmpty()
    }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, "")

    /**
     * 更新活跃 session 的工作目录，并把该目录加入最近列表。
     */
    fun updateActiveSessionWorkingDir(dir: String) {
        val sid = _activeSession.value ?: return
        val session = _sessions.value.find { it.id == sid } ?: return
        if (dir.isBlank() || dir == session.workingDir) return
        val updated = session.copy(workingDir = dir)
        store.upsertSession(updated)
        _sessions.value = store.listSessions()
        val current = _settings.value
        val newRecent = buildList {
            add(dir)
            addAll(current.recentDirs.filter { it != dir })
        }.take(5)
        updateSettings(current.copy(recentDirs = newRecent))
    }

    private val _permissions = MutableStateFlow<List<PermissionRequest>>(emptyList())
    val permissions: StateFlow<List<PermissionRequest>> = _permissions.asStateFlow()

    private val _connection = MutableStateFlow(AgentConnectionState.Disconnected)
    val connection: StateFlow<AgentConnectionState> = _connection.asStateFlow()

    private val _settings = MutableStateFlow(AgentSettings())
    val settings: StateFlow<AgentSettings> = _settings.asStateFlow()

    @Volatile
    private var started: Boolean = false

    /**
     * 启动服务（幂等）。
     * 必须在 Activity onCreate 中调用。
     */
    @OptIn(FlowPreview::class)
    fun start() {
        if (started) return
        started = true

        // 加载持久化数据
        store.load()
        _sessions.value = store.listSessions()
        _activeSession.value = store.getActiveSession()
        _settings.value = store.getSettings()
        _messages.value = store.listMessages()

        // 消息变更防抖落盘：流式 delta 高频更新，停顿 500ms 后合并写一次盘，避免逐 delta 写盘
        scope.launch {
            _messages
                .debounce(MESSAGES_SAVE_DEBOUNCE_MS)
                .collect { snapshot -> store.saveMessages(snapshot) }
        }

        // 订阅事件流
        scope.launch {
            router.envelopes.collect { envelope ->
                dispatch(envelope)
            }
        }

        // 监听 MqttManager 连接状态
        scope.launch {
            mqttManager.connectionState.collect { state ->
                _connection.value = when (state) {
                    MqttConnectionState.CONNECTED -> AgentConnectionState.Connected
                    MqttConnectionState.CONNECTING -> AgentConnectionState.Reconnecting
                    MqttConnectionState.DISCONNECTED, MqttConnectionState.FAILED ->
                        AgentConnectionState.Disconnected
                }
            }
        }

        // 订阅本用户的所有 topic（幂等）
        scope.launch {
            try {
                router.ensureSubscribed()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to ensure subscribed: ${e.message}")
            }
        }
    }

    // ---------- 会话管理 ----------

    /**
     * 创建新会话。
     */
    fun createSession(agentType: AgentType, workingDir: String = ""): AgentSession {
        val session = AgentSession(
            id = SessionId.new(),
            agentType = agentType,
            workingDir = workingDir,
        )
        store.upsertSession(session)
        _sessions.value = store.listSessions()
        setActiveSession(session.id)
        // 将工作目录加入最近使用列表
        if (workingDir.isNotBlank()) {
            val current = _settings.value
            val newRecent = buildList {
                add(workingDir)
                addAll(current.recentDirs.filter { it != workingDir })
            }.take(5)
            updateSettings(current.copy(recentDirs = newRecent))
        }
        return session
    }

    fun setActiveSession(id: SessionId?) {
        _activeSession.value = id
        store.setActiveSession(id)
        store.touchSession(id ?: return)
    }

    fun deleteSession(id: SessionId) {
        store.removeSession(id)
        _sessions.value = store.listSessions()
        // 清理消息
        _messages.value = _messages.value.toMutableMap().also { it.remove(id) }
        if (_activeSession.value == id) {
            _activeSession.value = store.getActiveSession()
        }
    }

    /**
     * 判断会话是否已有过任何交互（决定 CreateTask vs SendMessage）。
     * 镜像 frontend PromptInput.hasExistingConversation 逻辑。
     */
    private fun sessionHasConversation(sessionId: SessionId): Boolean {
        val blocks = _messages.value[sessionId] ?: return false
        // 任何非 User 块说明 agent 已回复过
        return blocks.any { it !is MessageBlock.User }
    }

    // ---------- 设置 ----------

    /**
     * 更新 Agent 设置（最近目录）。
     * 持久化并刷新 StateFlow。
     */
    fun updateSettings(settings: AgentSettings) {
        store.saveSettings(settings)
        _settings.value = settings
    }

    // ---------- 消息发送 ----------

    /**
     * 发送用户消息。
     * 已有交互 → SendMessage（带 sessionId resume）
     * 首次 → CreateTask（读取当前 session 的 workingDir / 调用方传入的 permissionMode）
     */
    suspend fun sendPrompt(text: String, permissionMode: String = "default", workingDir: String = "") {
        val sessionId = _activeSession.value ?: run {
            // 无活跃会话：自动创建 Claude 会话
            val s = createSession(AgentType.Claude)
            s.id
        }
        val session = _sessions.value.find { it.id == sessionId } ?: return
        val hasConversation = sessionHasConversation(sessionId)

        // 决定本次发送使用的 working_dir：优先使用调用方传入的，
        // 否则沿用 session 的（首次发送时已通过 NewSessionSheet 设置）。
        val effectiveDir = workingDir.takeIf { it.isNotBlank() } ?: session.workingDir

        // 同步更新 session 上的 working_dir（让后续 SendMessage 继续使用）
        if (effectiveDir.isNotBlank() && effectiveDir != session.workingDir) {
            val updated = session.copy(workingDir = effectiveDir)
            store.upsertSession(updated)
            _sessions.value = store.listSessions()
        }

        // 1) 追加 user 消息
        appendUserMessage(sessionId, text)

        // 首次发送即用 prompt 摘要命名会话，避免侧栏全是"新会话"
        updateSessionTitleIfDefault(sessionId, text)

        // 2) 构造 metadata：始终使用 Android 端生成的 UUID 作为 sessionId，
        //    不把 SDK session ID 发到 MQTT wire 上（gateway 内部维护映射）。
        //    这样可以避免 gateway 重启后映射丢失导致的 session 错位。
        val metadata = CommandMetadata(
            taskId = TaskId.new(),
            sessionId = sessionId, // always use Android's own UUID
            userId = UserId(router.currentUserId()),
            deviceId = DeviceId(router.currentDeviceId()),
            timestamp = System.currentTimeMillis(),
        )

        // 3) 构造命令 — 每次都带 working_dir，让 SDK 在正确目录下运行
        val command: Command = if (hasConversation) {
            Command.SendMessage(
                prompt = text,
                workingDir = effectiveDir.takeIf { it.isNotBlank() },
            )
        } else {
            Command.CreateTask(
                agentType = session.agentType,
                prompt = text,
                priority = 0,
                permissionMode = permissionMode
                    .takeIf { it.isNotBlank() && it != "default" },
                workingDir = effectiveDir.takeIf { it.isNotBlank() },
            )
        }

        // 4) 占位 Task 记录（用于 UI 状态跟踪）
        val task = AgentTask(
            id = metadata.taskId,
            sessionId = sessionId,
            agentType = session.agentType,
            prompt = text,
            state = TaskState.Created,
        )
        _tasks.value += (task.id to task)

        // 5) 发送
        try {
            router.sendCommand(command, metadata)
            store.touchSession(sessionId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send command: ${e.message}", e)
            updateTaskState(task.id, TaskState.Failed, error = e.message)
        }
    }

    /**
     * 取消当前活跃 task
     */
    suspend fun cancelCurrentTask() {
        val activeSession = _activeSession.value ?: return
        val runningTask = _tasks.value.values
            .filter { it.sessionId == activeSession && it.state == TaskState.Running }
            .maxByOrNull { it.createdAt }
            ?: return
        val metadata = CommandMetadata(
            taskId = runningTask.id,
            sessionId = activeSession,
            userId = UserId(router.currentUserId()),
            deviceId = DeviceId(router.currentDeviceId()),
            timestamp = System.currentTimeMillis(),
        )
        router.sendCommand(
            Command.CancelTask(reason = "user cancelled"),
            metadata,
        )
    }

    // ---------- 权限回复 ----------

    fun replyPermission(permission: PermissionRequest, granted: Boolean) {
        val sessionId = _activeSession.value ?: return
        val taskId = permission.taskId
        val metadata = CommandMetadata(
            taskId = taskId ?: TaskId.new(),
            sessionId = sessionId,
            userId = UserId(router.currentUserId()),
            deviceId = DeviceId(router.currentDeviceId()),
            timestamp = System.currentTimeMillis(),
        )
        val command: Command = when (permission) {
            is PermissionRequest.Permission -> Command.ReplyPermission(
                permissionId = permission.id,
                granted = granted,
            )
            is PermissionRequest.Confirm -> Command.ReplyConfirm(
                confirmId = permission.id,
                confirmed = granted,
            )
        }
        scope.launch {
            try {
                router.sendCommand(command, metadata)
                // 移除已处理的权限请求
                _permissions.value = _permissions.value.filter { it.id != permission.id }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to reply permission: ${e.message}")
            }
        }
    }

    // ---------- 事件分发 ----------

    /**
     * 分发单个 EventEnvelope 到对应 session 的消息块。
     *
     * 策略化处理：按 [EventPayload] 类型分发，且 task 相关块通过 [envelope.taskId]
     * 聚合（upsert / 按 taskId 定位流式块），避免串区与状态重复。
     */
    private fun dispatch(envelope: EventEnvelope) {
        // PermissionRequest 可能来自 Claude Code 子进程的 HTTP hook（workflow 子 agent），
        // 事件信封中可能没有 gateway session_id（只有 SDK session_id 或无）。
        // 此时 fallback 到当前活跃会话，否则前端不弹权限窗 → 用户无法回复 → 60s 超时。
        var sessionId = envelope.sessionId
        if (sessionId == null && envelope.payload is EventPayload.PermissionRequest) {
            sessionId = _activeSession.value
        }
        sessionId = sessionId ?: return

        // 忽略本设备发出的 echo（gateway 端 CommandReceived 事件会 echo 我们的命令）
        when (envelope.payload) {
            is EventPayload.CommandReceived,
            is EventPayload.PermissionGranted,
            is EventPayload.PermissionDenied,
            is EventPayload.ConfirmYes,
            is EventPayload.ConfirmNo,
            is EventPayload.ProcessOutput,
            is EventPayload.ProcessExited -> {
                // 内部事件，不写入 UI
                return
            }
            is EventPayload.ChunkedEvent -> {
                // CagRouter 已重组，到这里不应再有 ChunkedEvent
                return
            }
            else -> {
                // 处理 UI 事件
            }
        }

        when (val payload = envelope.payload) {
            is EventPayload.SessionCreated -> {
                // 会话已在 gateway 创建，无需特别处理
            }
            is EventPayload.SessionClosed -> {
                // 会话关闭
            }
            is EventPayload.SessionRecovered -> {
                // 会话恢复
            }
            is EventPayload.TaskCreated -> {
                val taskId = envelope.taskId ?: return
                _tasks.value += (taskId to AgentTask(
                    id = taskId,
                    sessionId = sessionId,
                    agentType = payload.agentType,
                    prompt = payload.prompt,
                    state = TaskState.Created,
                ))
                upsertTaskStatus(sessionId, taskId, TaskState.Created)
                // gateway 回显的 prompt 用于兜底命名
                updateSessionTitleIfDefault(sessionId, payload.prompt)
            }
            is EventPayload.TaskQueued -> {
                val taskId = envelope.taskId ?: return
                updateTaskState(taskId, TaskState.Queued)
                upsertTaskStatus(sessionId, taskId, TaskState.Queued)
            }
            is EventPayload.TaskStarted -> {
                val taskId = envelope.taskId ?: return
                updateTaskState(taskId, TaskState.Running)
                upsertTaskStatus(sessionId, taskId, TaskState.Running)
                // Persist model so the UI can show "已连接到 <model>"
                _tasks.value = _tasks.value.toMutableMap().also { map ->
                    val existing = map[taskId]
                    if (existing != null) {
                        map[taskId] = existing.copy(
                            model = payload.model ?: existing.model,
                        )
                    }
                }
            }
            is EventPayload.TaskThinking -> {
                val taskId = envelope.taskId ?: return
                appendStreamingText(
                    sessionId = sessionId,
                    taskId = taskId,
                    kind = StreamingKind.Thinking,
                    text = payload.message,
                    isDelta = payload.isDelta,
                )
            }
            is EventPayload.TaskOutput -> {
                val taskId = envelope.taskId ?: return
                appendStreamingText(
                    sessionId = sessionId,
                    taskId = taskId,
                    kind = StreamingKind.Output,
                    text = payload.content,
                    isDelta = payload.isDelta,
                )
            }
            is EventPayload.TaskProgress -> {
                val taskId = envelope.taskId ?: return
                upsertProgress(sessionId, taskId, payload.percent, payload.message)
            }
            is EventPayload.ToolCall -> {
                upsertToolCall(
                    sessionId = sessionId,
                    taskId = envelope.taskId,
                    callId = payload.callId,
                    toolName = payload.toolName,
                    toolInput = payload.toolInput,
                )
            }
            is EventPayload.ToolResult -> {
                upsertToolResult(
                    sessionId = sessionId,
                    taskId = envelope.taskId,
                    callId = payload.callId,
                    toolName = payload.toolName,
                    result = payload.result,
                )
            }
            is EventPayload.PermissionRequest -> {
                _permissions.value += PermissionRequest.Permission(
                    id = payload.permissionId,
                    taskId = envelope.taskId,
                    toolName = payload.toolName,
                    description = payload.description,
                    riskLevel = payload.riskLevel,
                )
            }
            is EventPayload.ConfirmRequest -> {
                _permissions.value += PermissionRequest.Confirm(
                    id = payload.confirmId,
                    taskId = envelope.taskId,
                    toolName = "Confirm",
                    description = payload.message,
                )
            }
            is EventPayload.TaskCompleted -> {
                val taskId = envelope.taskId ?: return
                closeStreamingBlocks(sessionId, taskId)
                updateTaskState(taskId, TaskState.Completed)
                upsertTaskStatus(sessionId, taskId, TaskState.Completed)
            }
            is EventPayload.TaskFailed -> {
                val taskId = envelope.taskId ?: return
                closeStreamingBlocks(sessionId, taskId)
                updateTaskState(taskId, TaskState.Failed, error = payload.error)
                upsertTaskStatus(sessionId, taskId, TaskState.Failed, payload.error)
            }
            is EventPayload.TaskCancelled -> {
                val taskId = envelope.taskId ?: return
                closeStreamingBlocks(sessionId, taskId)
                updateTaskState(taskId, TaskState.Cancelled)
                upsertTaskStatus(sessionId, taskId, TaskState.Cancelled)
            }
            is EventPayload.TaskTimeout -> {
                val taskId = envelope.taskId ?: return
                closeStreamingBlocks(sessionId, taskId)
                updateTaskState(taskId, TaskState.Timeout)
                upsertTaskStatus(sessionId, taskId, TaskState.Timeout)
            }
            is EventPayload.Heartbeat -> {
                // 连接存活性指示
            }
            is EventPayload.Presence -> {
                // 在线状态
            }
            is EventPayload.RawEvent -> {
                // 未知事件，记录但不渲染
                Log.d(TAG, "RawEvent: ${payload.sourceFormat}")
            }
            else -> {
                // 忽略
            }
        }
    }

    // ---------- 块操作工具 ----------

    private fun appendBlock(sessionId: SessionId, block: MessageBlock) {
        _messages.value = _messages.value.toMutableMap().also { map ->
            val list = (map[sessionId] ?: emptyList()).toMutableList()
            list.add(block)
            map[sessionId] = list
        }
    }

    private fun appendUserMessage(sessionId: SessionId, text: String) {
        appendBlock(sessionId, MessageBlock.User(text))
    }

    /**
     * 工具调用按 callId upsert：同一 callId 的调用与结果合并到同一块，
     * 渲染为单一可折叠卡片（工具调用在上、结果在下）。
     * callId 为 null 时无法配对，直接新建独立块。
     */
    private fun upsertToolCall(
        sessionId: SessionId,
        taskId: TaskId?,
        callId: String?,
        toolName: String,
        toolInput: JsonElement?,
    ) {
        _messages.value = _messages.value.toMutableMap().also { map ->
            val list = (map[sessionId] ?: emptyList()).toMutableList()
            val idx = if (callId != null) {
                list.indexOfFirst { it is MessageBlock.ToolCall && it.callId == callId }
            } else -1
            if (idx >= 0) {
                val existing = list[idx] as MessageBlock.ToolCall
                list[idx] = existing.copy(
                    toolInput = toolInput ?: existing.toolInput,
                    taskId = taskId ?: existing.taskId,
                )
            } else {
                // 新工具调用出现 → 关闭当前 task 的 streaming Output 块，
                // 让后续文本 delta 新建 Output 块（而不是追加到旧块末尾），
                // 保证时间线排序：文本 → 工具调用 → 后续文本
                val streamingIdx = list.indexOfLast {
                    it is MessageBlock.Output && it.taskId == taskId && it.isStreaming
                }
                if (streamingIdx >= 0) {
                    val active = list[streamingIdx] as MessageBlock.Output
                    list[streamingIdx] = active.copy(isStreaming = false)
                }
                list.add(MessageBlock.ToolCall(
                    toolName = toolName,
                    toolInput = toolInput,
                    callId = callId,
                    taskId = taskId,
                ))
            }
            map[sessionId] = list
        }
    }

    /**
     * 工具结果按 callId 合并进对应 ToolCall 块；找不到（结果先到或 callId 缺失）
     * 则新建只含 result 的块。
     */
    private fun upsertToolResult(
        sessionId: SessionId,
        taskId: TaskId?,
        callId: String?,
        toolName: String,
        result: JsonElement,
    ) {
        _messages.value = _messages.value.toMutableMap().also { map ->
            val list = (map[sessionId] ?: emptyList()).toMutableList()
            val idx = if (callId != null) {
                list.indexOfFirst { it is MessageBlock.ToolCall && it.callId == callId }
            } else -1
            if (idx >= 0) {
                val existing = list[idx] as MessageBlock.ToolCall
                list[idx] = existing.copy(result = result)
            } else {
                list.add(MessageBlock.ToolCall(
                    toolName = toolName,
                    toolInput = null,
                    callId = callId,
                    taskId = taskId,
                    result = result,
                ))
            }
            map[sessionId] = list
        }
    }

    /**
     * 任务状态块按 taskId upsert：同一 task 只保留一个状态行，随生命周期更新。
     * 解决"已创建 / 已完成 重复出现多次"。
     */
    private fun upsertTaskStatus(
        sessionId: SessionId,
        taskId: TaskId,
        state: TaskState,
        error: String? = null,
    ) {
        _messages.value = _messages.value.toMutableMap().also { map ->
            val list = (map[sessionId] ?: emptyList()).toMutableList()
            val idx = list.indexOfFirst { it is MessageBlock.TaskStatus && it.taskId == taskId }
            if (idx >= 0) {
                val existing = list[idx] as MessageBlock.TaskStatus
                list[idx] = existing.copy(state = state, error = error)
            } else {
                list.add(MessageBlock.TaskStatus(state = state, error = error, taskId = taskId))
            }
            map[sessionId] = list
        }
    }

    /**
     * 进度块按 taskId upsert：同一 task 的进度更新同一块，不堆积。
     */
    private fun upsertProgress(
        sessionId: SessionId,
        taskId: TaskId,
        percent: Float,
        message: String?,
    ) {
        _messages.value = _messages.value.toMutableMap().also { map ->
            val list = (map[sessionId] ?: emptyList()).toMutableList()
            val idx = list.indexOfFirst { it is MessageBlock.Progress && it.taskId == taskId }
            if (idx >= 0) {
                list[idx] = (list[idx] as MessageBlock.Progress).copy(percent = percent, message = message)
            } else {
                list.add(MessageBlock.Progress(percent, message, taskId))
            }
            map[sessionId] = list
        }
    }

    /**
     * 流式文本追加（核心算法，按 taskId 聚合）。
     *
     * 关键修复：以前要求"列表末尾就是该 task 的 streaming 块"才追加，
     * 但中间插入 TaskStatus / ToolCall 等事件后会断开流，导致每个 delta
     * 都被建成独立的 Output 块，出现"回复内容重复 N 份"的 bug。
     *
     * 新策略：
     * - isDelta=true：找到该 task 的「最近一个 streaming Output 块」追加；
     *   没有则新建 streaming Output 块并 append 到列表末尾。
     * - isDelta=false：关闭该 task 上一个 streaming Output 块，新建完整块。
     *
     * 注意：只在 delta 流真正中断时才新建块（中间插入 ToolCall 是合理的分段）。
     */
    private fun appendStreamingText(
        sessionId: SessionId,
        taskId: TaskId,
        kind: StreamingKind,
        text: String,
        isDelta: Boolean,
    ) {
        val current = (_messages.value[sessionId] ?: emptyList()).toMutableList()
        when (kind) {
            StreamingKind.Thinking -> {
                val activeIdx = current.indexOfLast {
                    it is MessageBlock.Thinking && it.taskId == taskId && it.isStreaming
                }
                if (isDelta) {
                    if (activeIdx >= 0) {
                        val active = current[activeIdx] as MessageBlock.Thinking
                        // 去重 overlap：若新 text 包含旧末尾前缀，跳过重叠部分
                        val deduped = stripOverlap(active.text, text)
                        current[activeIdx] = active.copy(text = active.text + deduped)
                    } else {
                        current.add(MessageBlock.Thinking(text = text, isStreaming = true, taskId = taskId))
                    }
                } else {
                    // isDelta=false：关闭上一个 streaming 块（若有），再新建完整块
                    if (activeIdx >= 0) {
                        val active = current[activeIdx] as MessageBlock.Thinking
                        current[activeIdx] = active.copy(isStreaming = false)
                    }
                    current.add(MessageBlock.Thinking(text = text, isStreaming = false, taskId = taskId))
                }
            }
            StreamingKind.Output -> {
                val activeIdx = current.indexOfLast {
                    it is MessageBlock.Output && it.taskId == taskId && it.isStreaming
                }
                if (isDelta) {
                    if (activeIdx >= 0) {
                        val active = current[activeIdx] as MessageBlock.Output
                        // 去重 overlap：若新 text 包含旧末尾前缀，跳过重叠部分
                        val deduped = stripOverlap(active.text, text)
                        current[activeIdx] = active.copy(text = active.text + deduped)
                    } else {
                        current.add(MessageBlock.Output(text = text, isStreaming = true, taskId = taskId))
                    }
                } else {
                    // isDelta=false：关闭上一个 streaming 块（若有），再新建完整块
                    if (activeIdx >= 0) {
                        val active = current[activeIdx] as MessageBlock.Output
                        current[activeIdx] = active.copy(isStreaming = false)
                    }
                    current.add(MessageBlock.Output(text = text, isStreaming = false, taskId = taskId))
                }
            }
        }
        _messages.value = _messages.value.toMutableMap().also { it[sessionId] = current }
    }

    private enum class StreamingKind { Thinking, Output }

    /**
     * 流式去重：当 SDK 在新 turn 重发整段历史文本时，
     * 跳过新文本开头与当前已累积文本末尾的重叠部分。
     *
     * 例：existing="我当前所在的文件夹是：/c/Users/"，incoming="/c/Users/Admin..."
     *  → 返回 "/Admin..."（避免重复拼接）。
     *
     * 用边界字符长度上限（512）防止极端病态输入拖累 UI 线程。
     */
    private fun stripOverlap(existing: String, incoming: String): String {
        if (existing.isEmpty() || incoming.isEmpty()) return incoming
        // 检查 incoming 的某个前缀是否是 existing 的某个后缀
        val maxCheck = minOf(512, incoming.length, existing.length)
        for (overlap in maxCheck downTo 1) {
            val tail = existing.takeLast(overlap)
            val head = incoming.take(overlap)
            if (tail == head) {
                return incoming.substring(overlap)
            }
        }
        return incoming
    }

    /**
     * 关闭指定 taskId 的所有 streaming 块（将 isStreaming 置为 false）。
     * 在 TaskCompleted / TaskFailed / TaskCancelled / TaskTimeout 时调用，
     * 确保进度条不会在任务结束后仍然显示。
     */
    private fun closeStreamingBlocks(sessionId: SessionId, taskId: TaskId) {
        _messages.value = _messages.value.toMutableMap().also { map ->
            val list = (map[sessionId] ?: emptyList()).toMutableList()
            var changed = false
            for (i in list.indices) {
                val block = list[i]
                when {
                    block is MessageBlock.Thinking && block.taskId == taskId && block.isStreaming -> {
                        list[i] = block.copy(isStreaming = false)
                        changed = true
                    }
                    block is MessageBlock.Output && block.taskId == taskId && block.isStreaming -> {
                        list[i] = block.copy(isStreaming = false)
                        changed = true
                    }
                }
            }
            if (changed) map[sessionId] = list
        }
    }

    /**
     * 若会话标题仍是默认"新会话"，则用 prompt 摘要命名。
     * 已有自定义标题则不覆盖。
     */
    private fun updateSessionTitleIfDefault(sessionId: SessionId, prompt: String) {
        val title = prompt.replace("\n", " ").trim().take(TITLE_MAX_LEN)
        if (title.isEmpty()) return
        val session = _sessions.value.find { it.id == sessionId } ?: return
        if (session.title != DEFAULT_SESSION_TITLE) return
        val updated = session.copy(title = title)
        store.upsertSession(updated)
        _sessions.value = store.listSessions()
    }

    private fun updateTaskState(taskId: TaskId, state: TaskState, error: String? = null) {
        _tasks.value = _tasks.value.toMutableMap().also { map ->
            val task = map[taskId] ?: return@also
            map[taskId] = task.copy(state = state, error = error ?: task.error)
        }
    }
}
