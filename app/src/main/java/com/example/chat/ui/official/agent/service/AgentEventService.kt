package com.example.chat.ui.official.agent.service

import android.util.Log
import com.example.chat.infra.cag.AgentType
import com.example.chat.infra.cag.CagJson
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
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "AgentEventService"

/**
 * Agent 公众号业务核心
 *
 * 职责：
 * - 维护会话/任务/消息块状态
 * - 把 EventEnvelope 分发到对应 session 的消息列表
 * - 发送 CreateTask / SendMessage / ReplyPermission
 * - 流式 is_delta 合并（核心算法）
 * - 权限请求队列
 * - 连接状态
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
    fun createSession(agentType: AgentType): AgentSession {
        val session = AgentSession(
            id = SessionId.new(),
            agentType = agentType,
        )
        store.upsertSession(session)
        _sessions.value = store.listSessions()
        setActiveSession(session.id)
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

    // ---------- 消息发送 ----------

    /**
     * 发送用户消息。
     * 已有交互 → SendMessage（带 sessionId resume）
     * 首次 → CreateTask
     *
     * @param text 用户输入
     * @param permissionMode 可选，覆盖 adapter 默认权限模式（"default" / "acceptEdits" / "plan" / "bypassPermissions"）
     * @param workingDir 可选，agent 进程工作目录（用于发现项目级 .claude/settings.json、CLAUDE.md）
     */
    suspend fun sendPrompt(
        text: String,
        permissionMode: String? = null,
        workingDir: String? = null,
    ) {
        val sessionId = _activeSession.value ?: run {
            // 无活跃会话：自动创建 Claude 会话
            val s = createSession(AgentType.Claude)
            s.id
        }
        val session = _sessions.value.find { it.id == sessionId } ?: return
        val hasConversation = sessionHasConversation(sessionId)

        // 1) 追加 user 消息
        appendUserMessage(sessionId, text)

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
                permissionMode = permissionMode,
                workingDir = workingDir,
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
     * 镜像 Rust 端 EventKind → 路由 + frontend EventDispatcher 的处理逻辑。
     */
    private fun dispatch(envelope: EventEnvelope) {
        val sessionId = envelope.sessionId ?: return
        // 忽略本设备发出的 echo（gateway 端 CommandReceived 事件会 echo 我们的命令）
        when (val payload = envelope.payload) {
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
                appendBlock(sessionId, MessageBlock.TaskStatus(state = TaskState.Created))
            }
            is EventPayload.TaskQueued -> {
                val taskId = envelope.taskId ?: return
                updateTaskState(taskId, TaskState.Queued)
            }
            is EventPayload.TaskStarted -> {
                val taskId = envelope.taskId ?: return
                updateTaskState(taskId, TaskState.Running)
            }
            is EventPayload.TaskThinking -> {
                appendStreamingText(
                    sessionId,
                    kind = StreamingKind.Thinking,
                    text = payload.message,
                    isDelta = payload.isDelta,
                )
            }
            is EventPayload.TaskOutput -> {
                appendStreamingText(
                    sessionId,
                    kind = StreamingKind.Output,
                    text = payload.content,
                    isDelta = payload.isDelta,
                )
            }
            is EventPayload.TaskProgress -> {
                appendBlock(sessionId, MessageBlock.Progress(payload.percent, payload.message))
            }
            is EventPayload.ToolCall -> {
                appendBlock(sessionId, MessageBlock.ToolCall(
                    toolName = payload.toolName,
                    toolInput = payload.toolInput,
                    callId = payload.callId,
                ))
            }
            is EventPayload.ToolResult -> {
                appendBlock(sessionId, MessageBlock.ToolResult(
                    toolName = payload.toolName,
                    result = payload.result,
                    callId = payload.callId,
                ))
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
                updateTaskState(taskId, TaskState.Completed)
                appendBlock(sessionId, MessageBlock.TaskStatus(state = TaskState.Completed))
            }
            is EventPayload.TaskFailed -> {
                val taskId = envelope.taskId ?: return
                updateTaskState(taskId, TaskState.Failed, error = payload.error)
                appendBlock(sessionId, MessageBlock.TaskStatus(state = TaskState.Failed, error = payload.error))
            }
            is EventPayload.TaskCancelled -> {
                val taskId = envelope.taskId ?: return
                updateTaskState(taskId, TaskState.Cancelled)
                appendBlock(sessionId, MessageBlock.TaskStatus(state = TaskState.Cancelled))
            }
            is EventPayload.TaskTimeout -> {
                val taskId = envelope.taskId ?: return
                updateTaskState(taskId, TaskState.Timeout)
                appendBlock(sessionId, MessageBlock.TaskStatus(state = TaskState.Timeout))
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
     * 流式文本追加（核心算法）。
     *
     * isDelta = true：追加到最后一个 streaming block（不存在则新建 streaming）
     * isDelta = false：关闭上一个 streaming block（若有），新建完整 block
     */
    private fun appendStreamingText(
        sessionId: SessionId,
        kind: StreamingKind,
        text: String,
        isDelta: Boolean,
    ) {
        val current = (_messages.value[sessionId] ?: emptyList()).toMutableList()
        val lastIdx = current.indexOfLast {
            when (kind) {
                StreamingKind.Thinking -> it is MessageBlock.Thinking
                StreamingKind.Output -> it is MessageBlock.Output
            }
        }
        when (kind) {
            StreamingKind.Thinking -> {
                val last = current.getOrNull(lastIdx) as? MessageBlock.Thinking
                if (last != null && last.isStreaming) {
                    if (isDelta) {
                        current[lastIdx] = last.copy(text = last.text + text)
                    } else {
                        current[lastIdx] = last.copy(isStreaming = false)
                        current.add(MessageBlock.Thinking(text = text, isStreaming = false))
                    }
                } else {
                    current.add(MessageBlock.Thinking(text = text, isStreaming = isDelta))
                }
            }
            StreamingKind.Output -> {
                val last = current.getOrNull(lastIdx) as? MessageBlock.Output
                if (last != null && last.isStreaming) {
                    if (isDelta) {
                        current[lastIdx] = last.copy(text = last.text + text)
                    } else {
                        current[lastIdx] = last.copy(isStreaming = false)
                        current.add(MessageBlock.Output(text = text, isStreaming = false))
                    }
                } else {
                    current.add(MessageBlock.Output(text = text, isStreaming = isDelta))
                }
            }
        }
        _messages.value = _messages.value.toMutableMap().also { it[sessionId] = current }
    }

    private enum class StreamingKind { Thinking, Output }

    private fun updateTaskState(taskId: TaskId, state: TaskState, error: String? = null) {
        _tasks.value = _tasks.value.toMutableMap().also { map ->
            val task = map[taskId] ?: return@also
            map[taskId] = task.copy(state = state, error = error ?: task.error)
        }
    }
}
