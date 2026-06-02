# 灵动岛多任务堆叠显示设计

**日期**: 2026-06-02
**状态**: 待实现
**作者**: Claude

---

## 概述

重构灵动岛架构，支持并行执行多个子 agent 时以堆叠列表方式显示任务状态，解决状态残留问题，并优化超时配置。

---

## 问题分析

### 1. 超时时间不足

`RolePersonalizerResponse.kt` 中 `SUMMARIZE_TIMEOUT_MS = 30_000L`（30秒），对于长内容生成场景不够充足。

### 2. 状态残留

并行执行时，上一个 agent 的工具执行结果残留在显示区域，已经进入下一个子 agent 但状态未及时更新。

**根本原因**: `FloatingLiveIslandManager` 的状态队列机制（`MIN_DISPLAY_TIME_MS = 1200L`）延迟了状态切换。

### 3. 并行显示不友好

当前灵动岛只能显示单一状态，并行执行多个子 agent 时：
- 无法区分同 skill 的不同 agent
- 用户无法感知各任务的独立进度

---

## 设计目标

1. **动态超时**: 根据输入内容长度动态调整超时时间
2. **即时清空**: 新 agent/session 开始时即时清空残留状态
3. **堆叠显示**: 支持最多 4 个任务卡片堆叠显示
4. **风格一致**: 保持现有灵动岛的磨砂玻璃风格
5. **触摸穿透**: 灵动岛不阻挡用户操作

---

## 架构设计

### 组件结构

```
┌─────────────────────────────────────────────────────────┐
│                  FloatingLiveIslandManager               │
│  (窗口管理 - 保持现有职责)                                │
│                                                          │
│  ┌────────────────────────────────────────────────────┐ │
│  │              TaskStackContainer                     │ │
│  │  (新增：多卡片容器，触摸穿透)                         │ │
│  │                                                     │ │
│  │  ┌─────────┐ ┌─────────┐ ┌─────────┐ ┌──────────┐ │ │
│  │  │TaskCard │ │TaskCard │ │TaskCard │ │MoreCount │ │ │
│  │  │  (1)    │ │  (2)    │ │  (3)    │ │  +N      │ │ │
│  │  └─────────┘ └─────────┘ └─────────┘ └──────────┘ │ │
│  │                                                     │ │
│  └────────────────────────────────────────────────────┘ │
│                                                          │
│  ┌────────────────────────────────────────────────────┐ │
│  │              TaskStateManager                       │ │
│  │  (新增：状态管理器)                                  │ │
│  │  - 按 sessionId 分组管理                            │ │
│  │  - 固定上限 4 个活跃任务                             │ │
│  │  - 新 session 时清空旧状态                          │ │
│  └────────────────────────────────────────────────────┘ │
└─────────────────────────────────────────────────────────┘
```

---

## 新增组件

### 1. TaskStateManager

**职责**: 任务状态管理，按 session 分组，上限控制

```kotlin
class TaskStateManager {

    /** 任务唯一标识 */
    data class TaskId(val sessionId: String, val agentId: String)

    /** 任务状态 */
    sealed class TaskState {
        abstract val taskId: TaskId
        abstract val skillId: String?
        abstract val promptPreview: String

        data class Loading(
            override val taskId: TaskId,
            override val skillId: String?,
            override val promptPreview: String,
            val toolName: String? = null,
            val toolContext: String? = null
        ) : TaskState()

        data class Success(
            override val taskId: TaskId,
            override val skillId: String?,
            override val promptPreview: String,
            val summary: String
        ) : TaskState()

        data class Error(
            override val taskId: TaskId,
            override val skillId: String?,
            override val promptPreview: String,
            val error: String
        ) : TaskState()
    }

    companion object {
        const val MAX_ACTIVE_TASKS = 4
    }

    private val tasks = mutableListOf<TaskState>()
    private var currentSessionId: String? = null

    /** 新 session 开始时即时清空 */
    fun onNewSession(sessionId: String) {
        if (sessionId != currentSessionId) {
            currentSessionId = sessionId
            tasks.clear()
        }
    }

    /** 更新任务状态 */
    fun updateTask(state: TaskState) {
        val existingIndex = tasks.indexOfFirst { it.taskId == state.taskId }
        if (existingIndex >= 0) {
            tasks[existingIndex] = state
        } else {
            if (tasks.size >= MAX_ACTIVE_TASKS) {
                // 移除最旧的已完成任务
                tasks.removeFirstOrNull { it is TaskState.Success || it is TaskState.Error }
            }
            tasks.add(state)
        }
    }

    /** 获取显示列表 */
    fun getDisplayTasks(): List<TaskState> = tasks.toList()
}
```

---

### 2. TaskStackContainer

**职责**: 多卡片容器视图，堆叠布局，触摸穿透

```kotlin
class TaskStackContainer(context: Context) : LinearLayout(context) {

    companion object {
        const val MAX_VISIBLE_CARDS = 4
        const val CARD_MARGIN_DP = 4
    }

    private val cardViews = mutableListOf<TaskCardView>()
    private var moreCountView: View? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, 4.dpToPx(), 0, 4.dpToPx())
    }

    fun updateTasks(tasks: List<TaskStateManager.TaskState>) {
        val visibleCount = minOf(tasks.size, MAX_VISIBLE_CARDS)

        // 确保卡片数量匹配
        ensureCardCount(visibleCount)

        // 更新各卡片状态
        tasks.take(MAX_VISIBLE_CARDS).forEachIndexed { index, state ->
            cardViews[index].setState(state)
        }

        // 处理超出部分
        if (tasks.size > MAX_VISIBLE_CARDS) {
            showMoreCountCard(tasks.size - MAX_VISIBLE_CARDS)
        } else {
            hideMoreCountCard()
        }
    }

    private fun ensureCardCount(count: Int) {
        while (cardViews.size < count) {
            val card = TaskCardView(context)
            val params = LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT
            )
            params.topMargin = CARD_MARGIN_DP.dpToPx()
            params.bottomMargin = CARD_MARGIN_DP.dpToPx()
            addView(card, params)
            cardViews.add(card)
        }
        while (cardViews.size > count) {
            removeView(cardViews.last())
            cardViews.removeLast()
        }
    }

    private fun showMoreCountCard(extraCount: Int) {
        if (moreCountView == null) {
            moreCountView = createMoreCountView()
            val params = LayoutParams(160.dpToPx(), 36.dpToPx())
            params.topMargin = CARD_MARGIN_DP.dpToPx()
            addView(moreCountView, params)
        }
        moreCountView?.findViewById<TextView>(R.id.moreCountText)?.text =
            "+$extraCount 个任务"
    }

    private fun hideMoreCountCard() {
        moreCountView?.let { removeView(it) }
        moreCountView = null
    }
}
```

---

### 3. TaskCardView

**职责**: 单个任务卡片视图，复用现有 LiveIslandView 风格

**布局**: `view_task_card.xml`

```xml
<FrameLayout
    android:id="@+id/cardContainer"
    android:layout_width="220dp"
    android:layout_height="48dp"
    android:background="@drawable/bg_live_island">

    <!-- 磨砂玻璃背景 -->
    <View android:id="@+id/rippleBackground"
        android:background="@drawable/bg_island_ripple" />

    <!-- 图标容器 -->
    <FrameLayout android:id="@+id/iconContainer"
        android:layout_width="32dp"
        android:layout_height="32dp"
        android:layout_gravity="center_vertical|start"
        android:layout_marginStart="12dp">

        <ImageView android:id="@+id/cardIcon"
            android:layout_width="20dp"
            android:layout_height="20dp" />

        <ProgressBar android:id="@+id/cardProgress"
            android:layout_width="16dp"
            android:layout_height="16dp"
            android:indeterminate="true" />
    </FrameLayout>

    <!-- 任务摘要 -->
    <TextView android:id="@+id/cardTitle"
        android:layout_width="0dp"
        android:layout_height="wrap_content"
        android:layout_gravity="center_vertical"
        android:layout_marginStart="48dp"
        android:layout_marginEnd="12dp"
        android:textSize="13sp"
        android:textColor="#FFFFFF"
        android:maxLines="1"
        android:ellipsize="end" />

    <!-- skill 标签 -->
    <TextView android:id="@+id/cardSkillTag"
        android:layout_gravity="center_vertical|end"
        android:layout_marginEnd="12dp"
        android:textSize="10sp"
        android:textColor="#FFFFFF"
        android:alpha="0.7" />

    <!-- 状态指示点 -->
    <View android:id="@+id/statusDot"
        android:layout_width="6dp"
        android:layout_height="6dp"
        android:layout_gravity="bottom|end"
        android:layout_marginEnd="8dp"
        android:layout_marginBottom="6dp" />

</FrameLayout>
```

**动画效果**: 复用 `LiveIslandView` 的动画实现
- Loading: 波纹扩散 + 图标旋转 + 呼吸缩放
- Success: 弹跳缩放 + 图标弹出
- Error: 抖动效果

---

## 修改组件

### 1. DynamicIslandNotifier

**修改**: 传递 sessionId 和独立 agent 信息

```kotlin
class DynamicIslandNotifier(private val gson: Gson) {

    data class AgentInfo(
        val agentId: String,
        val skillId: String?,
        val promptPreview: String
    )

    fun onActionStart(
        action: AgentAction,
        sessionId: String,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        when (action) {
            is AgentAction.SpawnParallel -> {
                val agents = action.agents.mapIndexed { index, agent ->
                    AgentInfo(
                        agentId = "agent_$index",
                        skillId = agent.skillId,
                        promptPreview = agent.prompt.take(20)
                    )
                }
                callback?.onToolStart("spawn_parallel", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "agents" to agents,
                    "has_dag" to action.agents.any { it.dependsOn.isNotEmpty() }
                )))
            }
            is AgentAction.SpawnAgent -> {
                callback?.onToolStart("spawn_agent", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "agent_id" to "agent_0",
                    "skill_id" to action.skillId,
                    "prompt_preview" to action.prompt.take(20)
                )))
            }
            else -> {}
        }
    }

    fun onActionResult(
        action: AgentAction,
        sessionId: String,
        agentId: String,
        observation: String,
        gatewayResult: GatewayResult,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        val isError = gatewayResult !is GatewayResult.Success
        val summary = observation.take(50)

        callback?.onToolResult(
            toolName = when (action) {
                is AgentAction.SpawnParallel -> "spawn_parallel"
                is AgentAction.SpawnAgent -> "spawn_agent"
                else -> "unknown"
            },
            result = gson.toJson(mapOf(
                "session_id" to sessionId,
                "agent_id" to agentId,
                "summary" to summary,
                "success" to !isError
            )),
            isError = isError
        )
    }
}
```

---

### 2. FloatingLiveIslandManager

**修改**: 集成 TaskStateManager 和 TaskStackContainer

```kotlin
@Singleton
class FloatingLiveIslandManager @Inject constructor(
    @ApplicationContext private val appContext: Context
) {
    private val taskStateManager = TaskStateManager()
    private var taskStackContainer: TaskStackContainer? = null
    private var currentSessionId: String? = null

    fun setState(toolName: String, arguments: String, isError: Boolean = false) {
        val data = parseArguments(arguments)
        val sessionId = data["session_id"] as? String ?: return

        // 新 session 即时清空
        if (sessionId != currentSessionId) {
            currentSessionId = sessionId
            taskStateManager.onNewSession(sessionId)
        }

        // 构建并更新任务状态
        val taskState = buildTaskState(toolName, data, isError)
        taskStateManager.updateTask(taskState)
        updateContainer()
    }

    fun hide() {
        taskStateManager.clear()
        updateContainer()
    }

    private fun updateContainer() {
        val tasks = taskStateManager.getDisplayTasks()
        if (tasks.isEmpty()) {
            dismissWindow()
        } else {
            ensureWindow()
            taskStackContainer?.updateTasks(tasks)
        }
    }

    private fun ensureWindow() {
        if (taskStackContainer != null) return

        taskStackContainer = TaskStackContainer(appContext)
        windowManager?.addView(taskStackContainer, layoutParams)
    }

    // 窗口位置：距顶部 56dp
    private val layoutParams = WindowManager.LayoutParams(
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
        y = (56 * density).toInt()
    }
}
```

---

### 3. RolePersonalizerResponse

**修改**: 动态超时时间

```kotlin
companion object {
    private const val MIN_TIMEOUT_MS = 30_000L
    private const val MAX_TIMEOUT_MS = 60_000L
    private const val LENGTH_THRESHOLD = 2000
}

suspend fun summarize(context: SummaryContext): String = withContext(Dispatchers.IO) {
    val rawAnswer = context.rawAnswer
    val dynamicTimeout = calculateTimeout(rawAnswer.length)

    try {
        withTimeout(dynamicTimeout) {
            // 现有逻辑...
        }
    } catch (e: Exception) {
        Log.w(TAG, "Summarize failed, using raw answer: ${e.message}")
        rawAnswer
    }
}

private fun calculateTimeout(contentLength: Int): Long {
    return if (contentLength > LENGTH_THRESHOLD) {
        MAX_TIMEOUT_MS
    } else {
        MIN_TIMEOUT_MS
    }
}
```

---

## 数据流

```
OrchestratorAgent
    ↓
DynamicIslandNotifier.onActionStart(action, sessionId, callback)
    ↓
解析 action → 构建 AgentInfo 列表
    ↓
callback.onToolStart(toolName, agentInfoList)
    ↓
FloatingLiveIslandManager.setState()
    ↓
taskStateManager.onNewSession(sessionId)  // 即时清空
    ↓
taskStateManager.updateTask(taskState)
    ↓
taskStackContainer.updateTasks(tasks)
    ↓
各 TaskCardView 显示状态
```

---

## 文件清单

### 新增文件

| 文件路径 | 职责 |
|----------|------|
| `ui/chat/widget/TaskStateManager.kt` | 任务状态管理 |
| `ui/chat/widget/TaskStackContainer.kt` | 多卡片容器 |
| `ui/chat/widget/TaskCardView.kt` | 单个任务卡片 |
| `res/layout/view_task_card.xml` | 卡片布局 |
| `res/layout/view_more_count.xml` | "+N" 摘要布局 |

### 修改文件

| 文件路径 | 修改内容 |
|----------|----------|
| `core/agent/orchestrator/DynamicIslandNotifier.kt` | 传递 sessionId 和 AgentInfo |
| `ui/chat/widget/FloatingLiveIslandManager.kt` | 集成 TaskStateManager |
| `core/response/RolePersonalizerResponse.kt` | 动态超时时间 |
| `core/agent/orchestrator/OrchestratorAgent.kt` | 传递 sessionId 到 notifier |

---

## 触摸穿透配置

```kotlin
WindowManager.LayoutParams(
    ...
    FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN,
    ...
)
```

**关键标志**:
- `FLAG_NOT_TOUCHABLE`: 窗口不接收触摸事件
- `FLAG_NOT_FOCUSABLE`: 窗口不获取焦点
- `FLAG_LAYOUT_IN_SCREEN`: 允许绘制到系统栏区域

---

## 窗口位置

- 屏幕顶部居中
- 距顶部 **56dp**（调整为更紧凑）

---

## 实现顺序

1. 创建 `TaskStateManager.kt`
2. 创建 `TaskCardView.kt` 及布局文件
3. 创建 `TaskStackContainer.kt`
4. 修改 `DynamicIslandNotifier.kt`
5. 修改 `FloatingLiveIslandManager.kt`
6. 修改 `RolePersonalizerResponse.kt`
7. 修改 `OrchestratorAgent.kt` 传递 sessionId
8. 测试验证

---

## 验证标准

1. **动态超时**: 长内容（>2000字符）使用 60s 超时，短内容使用 30s
2. **即时清空**: 新 session 开始时，旧状态立即消失
3. **堆叠显示**: 并行执行时最多显示 4 个任务卡片
4. **同 skill 区分**: 使用相同 skill 的不同 agent 能独立显示各自的任务摘要
5. **触摸穿透**: 灵动岛不阻挡用户对下层界面的操作
6. **风格一致**: 卡片风格与现有灵动岛一致（磨砂玻璃、圆角胶囊）