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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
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
     * 更新 Agent 设置（工作目录 / 权限模式 / 最近目录）。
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
     * 首次 → CreateTask（读取当前 settings 的 workingDir / permissionMode）
     */
    suspend fun sendPrompt(text: String) {
        val sessionId = _activeSession.value ?: run {
            // 无活跃会话：自动创建 Claude 会话
            val s = createSession(AgentType.Claude)
            s.id
        }
        val session = _sessions.value.find { it.id == sessionId } ?: return
        val hasConversation = sessionHasConversation(sessionId)
        val settings = _settings.value

        // 1) 追加 user 消息
        appendUserMessage(sessionId, text)

        // 首次发送即用 prompt 摘要命名会话，避免侧栏全是"新会话"
        updateSessionTitleIfDefault(sessionId, text)

        // 2) 构造 metadata（复用当前会话的 sessionId 以便 resume）
        val metadata = CommandMetadata(
            taskId = TaskId.new(),
            sessionId = sessionId,
            userId = UserId(router.currentUserId()),
            deviceId = DeviceId(router.currentDeviceId()),
            timestamp = System.currentTimeMillis(),
        )

        // 3) 构造命令
        val command: Command = if (hasConversation) {
            Command.SendMessage(prompt = text)
        } else {
            Command.CreateTask(
                agentType = session.agentType,
                prompt = text,
                priority = 0,
                permissionMode = settings.permissionMode
                    .takeIf { it.isNotBlank() && it != "default" },
                workingDir = session.workingDir
                    .takeIf { it.isNotBlank() },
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
        val sessionId = envelope.sessionId ?: return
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
     * 仅在「该 taskId 下最后一个同类型 streaming 块」上操作，避免不同 task 的
     * 流式输出相互串区。
     *
     * isDelta = true：追加到该 task 的 streaming block（不存在则新建 streaming）
     * isDelta = false：关闭该 task 上一个 streaming block（若有），新建完整 block
     */
    private fun appendStreamingText(
        sessionId: SessionId,
        taskId: TaskId,
        kind: StreamingKind,
        text: String,
        isDelta: Boolean,
    ) {
        val current = (_messages.value[sessionId] ?: emptyList()).toMutableList()
        // 只在「列表最后一个块」就是该 task 仍在 streaming 的同类型块时追加，
        // 这样中间插入 ToolCall / ToolResult / Thinking 等其他块后会断开流式、
        // 新建独立块，保证输出按真实时序分段，工具调用不会被后续回复"吸"回上方。
        val lastIdx = current.lastIndex
        val lastBlock = current.getOrNull(lastIdx)
        val canAppend = when (kind) {
            StreamingKind.Thinking ->
                lastBlock is MessageBlock.Thinking && lastBlock.isStreaming && lastBlock.taskId == taskId
            StreamingKind.Output ->
                lastBlock is MessageBlock.Output && lastBlock.isStreaming && lastBlock.taskId == taskId
        }
        when (kind) {
            StreamingKind.Thinking -> {
                val last = current.getOrNull(lastIdx) as? MessageBlock.Thinking
                if (canAppend && last != null) {
                    if (isDelta) {
                        current[lastIdx] = last.copy(text = last.text + text)
                    } else {
                        current[lastIdx] = last.copy(isStreaming = false)
                        current.add(MessageBlock.Thinking(text = text, isStreaming = false, taskId = taskId))
                    }
                } else {
                    // 若上一个块仍是本 task 的 streaming 思考块（但非列表末尾），先关闭它再新建
                    val staleIdx = current.indexOfLast {
                        it is MessageBlock.Thinking && it.taskId == taskId && it.isStreaming
                    }
                    if (staleIdx >= 0) {
                        current[staleIdx] = (current[staleIdx] as MessageBlock.Thinking).copy(isStreaming = false)
                    }
                    current.add(MessageBlock.Thinking(text = text, isStreaming = isDelta, taskId = taskId))
                }
            }
            StreamingKind.Output -> {
                val last = current.getOrNull(lastIdx) as? MessageBlock.Output
                if (canAppend && last != null) {
                    if (isDelta) {
                        current[lastIdx] = last.copy(text = last.text + text)
                    } else {
                        current[lastIdx] = last.copy(isStreaming = false)
                        current.add(MessageBlock.Output(text = text, isStreaming = false, taskId = taskId))
                    }
                } else {
                    // 若上一个块仍是本 task 的 streaming 输出块（但非列表末尾），先关闭它再新建
                    val staleIdx = current.indexOfLast {
                        it is MessageBlock.Output && it.taskId == taskId && it.isStreaming
                    }
                    if (staleIdx >= 0) {
                        current[staleIdx] = (current[staleIdx] as MessageBlock.Output).copy(isStreaming = false)
                    }
                    current.add(MessageBlock.Output(text = text, isStreaming = isDelta, taskId = taskId))
                }
            }
        }
        _messages.value = _messages.value.toMutableMap().also { it[sessionId] = current }
    }

    private enum class StreamingKind { Thinking, Output }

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
