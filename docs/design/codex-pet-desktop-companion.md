# Codex Pet 桌宠设计文档

> **状态**: Draft
> **日期**: 2026-06-08
> **模块**: `core/pet/`, `ui/chat/pet/`

---

## 1. 问题陈述

当前 Agent 执行过程对用户来说是一个"黑箱"。虽然已有灵动岛（`FloatingLiveIslandManager`）展示任务进度卡片，但它偏向信息展示，缺乏情感连接。

Codex Pet 的目标是：用一个 Q 版桌宠角色，将 Agent 的内部状态（思考、执行、完成、出错）以拟人化的动画表现出来，让用户在等待 Agent 执行时有"陪伴感"。

**核心原则：桌宠是 Agent 的"观察者"，不控制 Agent。**

---

## 2. 设计理念

```
OrchestratorAgent（不改）
       │
       │ AgentCallback / ToolExecutionCallback（已有）
       ▼
   AgentEventBus（新增：事件过滤 + 映射）
       │
       ▼
   PetStateMachine（新增：状态转换 + 去抖）
       │
       ▼
   PetAvatarController（新增：精灵图 + 动画）
       │
       ▼
   PetOverlayView（新增：悬浮窗桌宠）
```

与灵动岛的关系：

| 组件 | 职责 | 位置 |
|------|------|------|
| 灵动岛 `FloatingLiveIslandManager` | 展示具体任务进度（哪个子 Agent 在跑、进度如何） | 顶部居中 |
| 桌宠 `PetOverlayManager` | 展示 Agent 整体"情绪状态" | 右下角可拖拽 |

两者互不干扰：灵动岛是"信息面板"，桌宠是"情感伙伴"。

---

## 3. 核心概念模型

### 3.1 PetEvent（事件）

从已有的 `AgentCallback` 和 `ToolExecutionCallback` 映射而来，不需要在 `OrchestratorAgent` 中新增任何 hook。

```kotlin
// core/pet/event/AgentEventBus.kt

sealed class PetEvent {
    // 从 AgentCallback 映射
    object UserMessageSent : PetEvent()           // 用户发消息
    object PlannerStarted : PetEvent()            // onThought → 规划开始
    data class ActionStarted(val actionName: String) : PetEvent()  // onActionStart
    data class ActionCompleted(val success: Boolean) : PetEvent()  // onObservation
    object SubAgentStarted : PetEvent()           // onSubAgentStart
    object SubAgentCompleted : PetEvent()         // onSubAgentResult
    object ParallelStarted : PetEvent()           // onParallelStart
    object ParallelCompleted : PetEvent()         // onParallelResult
    data class Finished(val success: Boolean) : PetEvent()  // onFinish
    object Cancelled : PetEvent()                 // 用户取消
    object Error : PetEvent()                     // 出错

    // 空闲超时
    object IdleTimeout : PetEvent()               // 长时间无操作（5 分钟）
}
```

### 3.2 PetState（状态）

```kotlin
// core/pet/state/PetState.kt

enum class PetState {
    IDLE,         // 待机：呼吸动画
    LISTENING,    // 倾听：用户发消息瞬间
    THINKING,     // 思考：Planner 规划中
    WORKING,      // 干活：执行工具/子 Agent
    CELEBRATING,  // 庆祝：任务完成
    ERROR,        // 出错：抖动 + 冒烟
    SLEEPING,     // 打盹：长时间空闲
    EXCITED       // 兴奋：并行任务全成功
}
```

### 3.3 状态转换表

| 当前状态 | 事件 | 目标状态 | 动画表现 |
|---------|------|---------|---------|
| IDLE / SLEEPING | UserMessageSent | LISTENING | 竖耳朵 |
| LISTENING | PlannerStarted | THINKING | 摸下巴 |
| THINKING | ActionStarted | WORKING | 举锤子 |
| WORKING | ActionCompleted(true) | WORKING | 擦汗→继续 |
| WORKING | ActionCompleted(false) | ERROR | 冒烟 |
| WORKING | Finished(true) | CELEBRATING | 撒花 |
| WORKING | Finished(false) | ERROR | 倒地 |
| ANY | Cancelled | IDLE | 发呆 |
| IDLE | IdleTimeout(5min) | SLEEPING | 打哈欠 |
| SLEEPING | UserMessageSent | LISTENING | 惊醒 |

---

## 4. 组件架构

```
┌─────────────────────────────────────────────────────────┐
│                    ChatViewModel                         │
│  （注入 AgentEventBus，在 toolCallback 中 emit 事件）    │
│                                                         │
│  toolCallback.onToolStart()  → eventBus.emit(ActionStarted)  │
│  toolCallback.onToolResult() → eventBus.emit(ActionCompleted)│
│  onComplete / onSuccess      → eventBus.emit(Finished)       │
└─────────────────────────────────────────────────────────┘
                           │ emit
                           ▼
┌─────────────────────────────────────────────────────────┐
│                    AgentEventBus                          │
│              （SharedFlow<PetEvent> 广播）                │
│                                                         │
│  - 事件去抖（连续 ActionCompleted 不重复触发）            │
│  - 空闲超时检测（5 分钟无事件 → IdleTimeout）            │
└─────────────────────────────────────────────────────────┘
                           │ collect
                           ▼
┌─────────────────────────────────────────────────────────┐
│                  PetStateMachine                          │
│          （StateFlow<PetState> 状态驱动）                 │
│                                                         │
│  - 状态转换表（见 §3.3）                                 │
│  - CELEBRATING / ERROR 自动回退 IDLE（3 秒后）           │
└─────────────────────────────────────────────────────────┘
                           │ collect
                           ▼
┌─────────────────────────────────────────────────────────┐
│                 PetAvatarController                       │
│           （精灵图加载 + 动画配置）                       │
│                                                         │
│  - 按 PetState 加载对应帧序列                            │
│  - 提供 AnimConfig（循环/帧时长）                        │
└─────────────────────────────────────────────────────────┘
                           │
                           ▼
┌─────────────────────────────────────────────────────────┐
│                  PetOverlayManager                        │
│    （悬浮窗管理，对标 FloatingLiveIslandManager）         │
│                                                         │
│  - WindowManager TYPE_APPLICATION_OVERLAY               │
│  - 可拖拽位置                                           │
│  - 截屏时 setVisible(false)                              │
│  - Activity 销毁时 dismiss()                             │
└─────────────────────────────────────────────────────────┘
                           │
                           ▼
┌─────────────────────────────────────────────────────────┐
│                  PetOverlayView                           │
│            （桌宠视图，帧动画 + 过渡动画）                │
│                                                         │
│  - ImageView + ValueAnimator 帧切换                      │
│  - 状态切换过渡动画（蹦跳/抖动/缩放）                    │
│  - Lottie 升级预留接口                                   │
└─────────────────────────────────────────────────────────┘
```

---

## 5. 各组件职责与实现

### 5.1 AgentEventBus

```kotlin
// core/pet/event/AgentEventBus.kt

@Singleton
class AgentEventBus @Inject constructor() {

    private val _events = MutableSharedFlow<PetEvent>(
        replay = 0,
        extraBufferCapacity = 16
    )
    val events: SharedFlow<PetEvent> = _events.asSharedFlow()

    private var lastEventTime = System.currentTimeMillis()
    private val idleTimeoutMs = 5 * 60 * 1000L
    private var idleCheckJob: Job? = null

    fun emit(event: PetEvent) {
        lastEventTime = System.currentTimeMillis()
        _events.tryEmit(event)
        resetIdleTimer()
    }

    private fun resetIdleTimer() {
        idleCheckJob?.cancel()
        idleCheckJob = CoroutineScope(Dispatchers.Default).launch {
            delay(idleTimeoutMs)
            if (System.currentTimeMillis() - lastEventTime >= idleTimeoutMs) {
                _events.tryEmit(PetEvent.IdleTimeout)
            }
        }
    }
}
```

### 5.2 PetStateMachine

```kotlin
// core/pet/state/PetStateMachine.kt

@Singleton
class PetStateMachine @Inject constructor(
    private val agentEventBus: AgentEventBus
) {
    private val _state = MutableStateFlow(PetState.IDLE)
    val state: StateFlow<PetState> = _state.asStateFlow()

    private var autoResetJob: Job? = null

    fun start() {
        CoroutineScope(Dispatchers.Default).launch {
            agentEventBus.events.collect { event ->
                onEvent(event)
            }
        }
    }

    private fun onEvent(event: PetEvent) {
        val next = transition(_state.value, event)
        if (next != _state.value) {
            _state.value = next
            scheduleAutoReset(next)
        }
    }

    private fun transition(current: PetState, event: PetEvent): PetState = when (event) {
        is PetEvent.UserMessageSent -> PetState.LISTENING
        is PetEvent.PlannerStarted -> PetState.THINKING
        is PetEvent.ActionStarted -> PetState.WORKING
        is PetEvent.SubAgentStarted -> PetState.WORKING
        is PetEvent.ParallelStarted -> PetState.WORKING
        is PetEvent.ParallelCompleted -> PetState.EXCITED
        is PetEvent.Finished -> if (event.success) PetState.CELEBRATING else PetState.ERROR
        is PetEvent.Error -> PetState.ERROR
        is PetEvent.Cancelled -> PetState.IDLE
        is PetEvent.IdleTimeout -> PetState.SLEEPING
        // ActionCompleted 不直接切状态，等 Finished 统一收尾
        else -> current
    }

    /**
     * CELEBRATING / ERROR / EXCITED 自动回退 IDLE（3 秒后）
     */
    private fun scheduleAutoReset(state: PetState) {
        autoResetJob?.cancel()
        if (state in setOf(PetState.CELEBRATING, PetState.ERROR, PetState.EXCITED)) {
            autoResetJob = CoroutineScope(Dispatchers.Default).launch {
                delay(3000)
                _state.value = PetState.IDLE
            }
        }
    }
}
```

### 5.3 PetAvatarController

```kotlin
// core/pet/avatar/PetAvatarController.kt

class PetAvatarController(private val context: Context) {

    private val spriteMap: Map<PetState, List<Bitmap>> by lazy { loadSprites() }

    fun getFrames(state: PetState): List<Bitmap> {
        return spriteMap[state] ?: spriteMap[PetState.IDLE]!!
    }

    fun getAnimationConfig(state: PetState): AnimConfig = when (state) {
        PetState.IDLE        -> AnimConfig(loop = true,  frameDurationMs = 300)
        PetState.LISTENING   -> AnimConfig(loop = false, frameDurationMs = 150)
        PetState.THINKING    -> AnimConfig(loop = true,  frameDurationMs = 250)
        PetState.WORKING     -> AnimConfig(loop = true,  frameDurationMs = 200)
        PetState.CELEBRATING -> AnimConfig(loop = false, frameDurationMs = 200)
        PetState.ERROR       -> AnimConfig(loop = false, frameDurationMs = 250)
        PetState.SLEEPING    -> AnimConfig(loop = true,  frameDurationMs = 500)
        PetState.EXCITED     -> AnimConfig(loop = true,  frameDurationMs = 150)
    }

    data class AnimConfig(val loop: Boolean, val frameDurationMs: Int)

    private fun loadSprites(): Map<PetState, List<Bitmap>> {
        val assetManager = context.assets
        return PetState.entries.associateWith { state ->
            val prefix = state.name.lowercase()
            val files = assetManager.list("pet/$prefix")?.sorted() ?: emptyList()
            files.mapNotNull { fileName ->
                assetManager.open("pet/$prefix/$fileName").use { inputStream ->
                    BitmapFactory.decodeStream(inputStream)
                }
            }
        }
    }
}
```

### 5.4 PetOverlayView

```kotlin
// ui/chat/pet/PetOverlayView.kt

class PetOverlayView(context: Context) : FrameLayout(context) {

    private val avatarView: ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    private var frameAnimator: ValueAnimator? = null
    private val controller = PetAvatarController(context)

    init {
        addView(avatarView, LayoutParams(
            (128 * context.resources.displayMetrics.density).toInt(),
            (128 * context.resources.displayMetrics.density).toInt()
        ))
    }

    fun bindState(state: PetState) {
        frameAnimator?.cancel()
        val frames = controller.getFrames(state)
        if (frames.isEmpty()) return

        val config = controller.getAnimationConfig(state)

        frameAnimator = ValueAnimator.ofInt(0, frames.size - 1).apply {
            duration = (config.frameDurationMs * frames.size).toLong()
            repeatCount = if (config.loop) ValueAnimator.INFINITE else 0
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val index = anim.animatedValue as Int
                if (index < frames.size) {
                    avatarView.setImageBitmap(frames[index])
                }
            }
            start()
        }

        startTransitionAnimation(state)
    }

    private fun startTransitionAnimation(state: PetState) {
        when (state) {
            PetState.CELEBRATING -> {
                animate().scaleY(1.2f).setDuration(150).withEndAction {
                    animate().scaleY(1f).setDuration(200).start()
                }.start()
            }
            PetState.ERROR -> {
                animate().rotation(-10f).setDuration(80).withEndAction {
                    animate().rotation(10f).setDuration(80).withEndAction {
                        animate().rotation(0f).setDuration(80).start()
                    }.start()
                }.start()
            }
            PetState.SLEEPING -> {
                animate().scaleX(0.9f).scaleY(0.9f).setDuration(800).start()
            }
            else -> {
                animate().scaleX(1f).scaleY(1f).rotation(0f).setDuration(200).start()
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        frameAnimator?.cancel()
    }
}
```

### 5.5 PetOverlayManager

```kotlin
// ui/chat/pet/PetOverlayManager.kt

@Singleton
class PetOverlayManager @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val petStateMachine: PetStateMachine
) {
    private var windowManager: WindowManager? = null
    private var petView: PetOverlayView? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        MainScope().launch {
            petStateMachine.state.collect { state ->
                mainHandler.post { applyState(state) }
            }
        }
    }

    fun show() {
        if (petView != null) return

        windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        petView = PetOverlayView(appContext)

        val density = appContext.resources.displayMetrics.density
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = (16 * density).toInt()
            y = (120 * density).toInt()
        }

        try {
            windowManager?.addView(petView, params)
        } catch (e: Exception) {
            Log.e("PetOverlay", "创建桌宠悬浮窗失败", e)
            petView = null
        }
    }

    fun hide() {
        petView?.let { view ->
            try { windowManager?.removeViewImmediate(view) }
            catch (e: Exception) { /* ignore */ }
        }
        petView = null
    }

    fun setVisible(visible: Boolean) {
        petView?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    private fun applyState(state: PetState) {
        if (petView == null && state != PetState.IDLE) show()
        petView?.bindState(state)
    }
}
```

---

## 6. 集成方案（最小修改）

### 6.1 ChatViewModel 注入

唯一需要修改的文件是 `ChatViewModel`，在 `sendMessage` 的 `toolCallback` 中注入事件发送：

```kotlin
// ChatViewModel 中新增注入
private val agentEventBus: AgentEventBus  // 构造参数

// sendMessage() 中的 toolCallback 里追加：
val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
    override fun onToolStart(toolName: String, arguments: String, serverId: String?) {
        // ... 现有灵动岛逻辑 ...
        agentEventBus.emit(PetEvent.ActionStarted(toolName))  // +1行
    }
    override fun onToolResult(toolName: String, result: String, isError: Boolean, ...) {
        // ... 现有灵动岛逻辑 ...
        agentEventBus.emit(PetEvent.ActionCompleted(!isError))  // +1行
    }
    // ... 其他回调同理 ...
}

// sendMessage() 入口处：
agentEventBus.emit(PetEvent.UserMessageSent)

// onComplete / onSuccess 处：
agentEventBus.emit(PetEvent.Finished(true))

// onFailure 处：
agentEventBus.emit(PetEvent.Finished(false))
```

### 6.2 改动影响评估

| 文件 | 改动 | 行数 |
|------|------|------|
| `ChatViewModel.kt` | 注入 `AgentEventBus`，在回调中 emit 事件 | +8 行 |
| `ChatOrchestrator.kt` | **无改动** | 0 |
| `OrchestratorAgent.kt` | **无改动** | 0 |
| `FloatingLiveIslandManager.kt` | **无改动**，共存 | 0 |
| DI Module | 新增 `PetModule` 提供单例 | +15 行 |

---

## 7. 新增文件清单

```
core/pet/
  ├── event/
  │   └── AgentEventBus.kt          # 事件总线（SharedFlow）
  ├── state/
  │   ├── PetState.kt               # 状态枚举
  │   └── PetStateMachine.kt        # 状态转换逻辑
  └── avatar/
      └── PetAvatarController.kt    # 精灵图加载 + 动画配置

ui/chat/pet/
  ├── PetOverlayView.kt             # 桌宠视图（帧动画 + 过渡动画）
  ├── PetOverlayManager.kt          # 悬浮窗管理（对标 FloatingLiveIslandManager）
  └── PetDragHelper.kt              # 拖拽手势处理

di/
  └── PetModule.kt                  # Hilt DI 模块

assets/pet/                         # 精灵图资源
  ├── idle/          idle_1.png ~ idle_4.png
  ├── listening/     listening_1.png ~ listening_3.png
  ├── thinking/      thinking_1.png ~ thinking_4.png
  ├── working/       working_1.png ~ working_6.png
  ├── celebrating/   celebrating_1.png ~ celebrating_4.png
  ├── error/         error_1.png ~ error_3.png
  ├── sleeping/      sleeping_1.png ~ sleeping_4.png
  └── excited/       excited_1.png ~ excited_4.png
```

---

## 8. 事件流全景图

```
用户发消息
  │
  ├─→ ChatViewModel.sendMessage()
  │     ├─→ eventBus.emit(UserMessageSent)   ──→ PetState: LISTENING 🐱竖耳朵
  │     ├─→ toolCallback.onToolStart()
  │     │     ├─→ floatingLiveIslandManager.setStateMulti()  (灵动岛照常)
  │     │     └─→ eventBus.emit(ActionStarted)  ──→ PetState: WORKING 🐱举锤子
  │     ├─→ toolCallback.onToolResult()
  │     │     └─→ eventBus.emit(ActionCompleted)  ──→ (保持 WORKING)
  │     └─→ onComplete / onSuccess
  │           └─→ eventBus.emit(Finished(true))  ──→ PetState: CELEBRATING 🐱撒花
  │
  ├─→ OrchestratorAgent（完全无感知桌宠的存在）
  │
  └─→ 5 分钟后无操作
        └─→ eventBus.emit(IdleTimeout)  ──→ PetState: SLEEPING 🐱打盹
```

---

## 9. Q 版人物生成建议

| 方案 | 工具 | 耗时 | 适用场景 |
|------|------|------|---------|
| AI 生成 | Midjourney / Stable Diffusion | 1天 | 快速出图，风格统一 |
| 设计师 | Figma / Procreate | 2-3天 | 精细可控 |
| 开源素材 | OpenGameArt / itch.io | 即时 | 原型验证 |

推荐 Prompt 模板：

```
chibi cat mascot, pixel art style, 128x128,
[状态]: idle / thinking / working / celebrating / error / sleeping,
white background, consistent character design, sprite sheet
```

---

## 10. 升级路径

| 阶段 | 技术 | 效果 | 工作量 |
|------|------|------|--------|
| Phase 1（当前） | PNG 精灵图 + 帧动画 | Codex Pet 70% 效果 | 3-4 天 |
| Phase 2 | Lottie JSON 动画 | 更流畅，文件更小 | 替换 PetAvatarController 内部实现 |
| Phase 3 | Rive 骨骼动画 / Live2D | 接近 Codex Pet 100% | 替换 PetOverlayView 渲染层 |

升级接口预留：

```kotlin
// PetAvatarController 内部实现可替换
interface PetRenderer {
    fun render(state: PetState, view: ImageView)
}

// Phase 1: PngSpritePetRenderer
// Phase 2: LottiePetRenderer
// Phase 3: RivePetRenderer
```

---

## 11. 工作量估算

| 任务 | 天数 |
|------|------|
| AgentEventBus + PetStateMachine | 0.5 天 |
| PetAvatarController + 精灵图加载 | 0.5 天 |
| PetOverlayView + 帧动画 | 0.5 天 |
| PetOverlayManager + 拖拽 | 0.5 天 |
| ChatViewModel 集成 + DI | 0.5 天 |
| AI 生成 Q 版精灵图（8 状态） | 0.5-1 天 |
| 调优动画节奏 + 测试 | 0.5 天 |
| **合计** | **3-4 天** |
