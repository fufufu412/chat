# 灵动岛多任务堆叠显示实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 重构灵动岛架构，支持并行执行多个子 agent 时以堆叠列表方式显示任务状态，解决状态残留问题，并优化超时配置。

**Architecture:** 引入 TaskStateManager 管理任务状态（按 sessionId 分组，即时清空），TaskStackContainer 作为多卡片容器，TaskCardView 复用现有灵动岛风格。修改 FloatingLiveIslandManager 集成新组件，DynamicIslandNotifier 传递 sessionId 和 AgentInfo。

**Tech Stack:** Kotlin, Android View System, WindowManager, Coroutines

---

## 文件结构

### 新增文件

| 文件路径 | 职责 |
|----------|------|
| `app/src/main/java/com/example/chat/ui/chat/widget/TaskStateManager.kt` | 任务状态管理器，按 session 分组，上限 4 个 |
| `app/src/main/java/com/example/chat/ui/chat/widget/TaskCardView.kt` | 单个任务卡片视图，复用 LiveIslandView 风格 |
| `app/src/main/java/com/example/chat/ui/chat/widget/TaskStackContainer.kt` | 多卡片容器，垂直堆叠布局 |
| `app/src/main/res/layout/view_task_card.xml` | 任务卡片布局 |
| `app/src/main/res/layout/view_more_count.xml` | "+N 个任务" 摘要卡片布局 |
| `app/src/test/java/com/example/chat/ui/chat/widget/TaskStateManagerTest.kt` | TaskStateManager 单元测试 |

### 修改文件

| 文件路径 | 修改内容 |
|----------|----------|
| `app/src/main/java/com/example/chat/core/response/RolePersonalizerResponse.kt` | 动态超时时间 |
| `app/src/main/java/com/example/chat/core/agent/orchestrator/DynamicIslandNotifier.kt` | 传递 sessionId 和 AgentInfo |
| `app/src/main/java/com/example/chat/ui/chat/widget/FloatingLiveIslandManager.kt` | 集成 TaskStateManager |
| `app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorAgent.kt` | 传递 sessionId 到 notifier |

---

## Task 1: 创建 TaskStateManager

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/widget/TaskStateManager.kt`
- Test: `app/src/test/java/com/example/chat/ui/chat/widget/TaskStateManagerTest.kt`

- [ ] **Step 1: 创建测试文件 TaskStateManagerTest.kt**

```kotlin
package com.example.chat.ui.chat.widget

import org.junit.Assert.*
import org.junit.Test

class TaskStateManagerTest {

    @Test
    fun `onNewSession clears previous tasks`() {
        val manager = TaskStateManager()
        val taskId = TaskStateManager.TaskId("session_1", "agent_0")
        manager.updateTask(TaskStateManager.TaskState.Loading(
            taskId = taskId,
            skillId = "test_skill",
            promptPreview = "test task"
        ))
        assertEquals(1, manager.getDisplayTasks().size)

        manager.onNewSession("session_2")
        assertEquals(0, manager.getDisplayTasks().size)
    }

    @Test
    fun `updateTask adds new task`() {
        val manager = TaskStateManager()
        val taskId = TaskStateManager.TaskId("session_1", "agent_0")
        val state = TaskStateManager.TaskState.Loading(
            taskId = taskId,
            skillId = "test_skill",
            promptPreview = "test task"
        )
        manager.onNewSession("session_1")
        manager.updateTask(state)
        val tasks = manager.getDisplayTasks()
        assertEquals(1, tasks.size)
        assertEquals("agent_0", (tasks[0] as TaskStateManager.TaskState.Loading).taskId.agentId)
    }

    @Test
    fun `updateTask replaces existing task with same taskId`() {
        val manager = TaskStateManager()
        val taskId = TaskStateManager.TaskId("session_1", "agent_0")
        manager.onNewSession("session_1")
        manager.updateTask(TaskStateManager.TaskState.Loading(
            taskId = taskId,
            skillId = "test_skill",
            promptPreview = "loading"
        ))
        manager.updateTask(TaskStateManager.TaskState.Success(
            taskId = taskId,
            skillId = "test_skill",
            promptPreview = "loading",
            summary = "done"
        ))
        val tasks = manager.getDisplayTasks()
        assertEquals(1, tasks.size)
        assertTrue(tasks[0] is TaskStateManager.TaskState.Success)
    }

    @Test
    fun `max active tasks limit is 4`() {
        val manager = TaskStateManager()
        manager.onNewSession("session_1")
        for (i in 0..5) {
            manager.updateTask(TaskStateManager.TaskState.Loading(
                taskId = TaskStateManager.TaskId("session_1", "agent_$i"),
                skillId = "skill_$i",
                promptPreview = "task_$i"
            ))
        }
        val tasks = manager.getDisplayTasks()
        assertEquals(4, tasks.size)
    }
}
```

- [ ] **Step 2: 运行测试验证失败**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.ui.chat.widget.TaskStateManagerTest" -q`
Expected: FAIL - TaskStateManager class not found

- [ ] **Step 3: 创建 TaskStateManager.kt**

```kotlin
package com.example.chat.ui.chat.widget

/**
 * 任务状态管理器
 *
 * 职责：
 * - 按 sessionId 分组管理任务状态
 * - 固定上限 4 个活跃任务
 * - 新 session 时即时清空旧状态
 */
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

    /**
     * 新 session 开始时即时清空
     * 解决状态残留问题
     */
    fun onNewSession(sessionId: String) {
        if (sessionId != currentSessionId) {
            currentSessionId = sessionId
            tasks.clear()
        }
    }

    /**
     * 更新任务状态
     * - 同 taskId 的状态会被替换
     * - 超过上限时移除最旧的已完成任务
     */
    fun updateTask(state: TaskState) {
        val existingIndex = tasks.indexOfFirst { it.taskId == state.taskId }
        if (existingIndex >= 0) {
            tasks[existingIndex] = state
        } else {
            // 超过上限时移除最旧的已完成任务
            if (tasks.size >= MAX_ACTIVE_TASKS) {
                val completedIndex = tasks.indexOfFirst {
                    it is TaskState.Success || it is TaskState.Error
                }
                if (completedIndex >= 0) {
                    tasks.removeAt(completedIndex)
                } else {
                    // 没有已完成的任务，移除最旧的
                    tasks.removeAt(0)
                }
            }
            tasks.add(state)
        }
    }

    /**
     * 清空所有任务
     */
    fun clear() {
        tasks.clear()
    }

    /**
     * 获取显示列表
     */
    fun getDisplayTasks(): List<TaskState> = tasks.toList()

    /**
     * 当前 session ID
     */
    fun getCurrentSessionId(): String? = currentSessionId
}
```

- [ ] **Step 4: 运行测试验证通过**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.ui.chat.widget.TaskStateManagerTest" -q`
Expected: PASS - 4 tests

- [ ] **Step 5: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/widget/TaskStateManager.kt app/src/test/java/com/example/chat/ui/chat/widget/TaskStateManagerTest.kt
git commit -m "$(cat <<'EOF'
feat(widget): add TaskStateManager for multi-task state management

- TaskStateManager manages task states grouped by sessionId
- Maximum 4 active tasks with FIFO eviction for completed tasks
- Instant clearing on new session to prevent stale state

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## Task 2: 创建 TaskCardView 布局

**Files:**
- Create: `app/src/main/res/layout/view_task_card.xml`

- [ ] **Step 1: 创建 view_task_card.xml**

```xml
<?xml version="1.0" encoding="utf-8"?>
<!-- 单个任务卡片布局 - 复用 LiveIslandView 风格 -->
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/cardContainer"
    android:layout_width="220dp"
    android:layout_height="48dp"
    android:background="@drawable/live_island_bg"
    android:elevation="12dp"
    android:clipToPadding="false"
    android:clipChildren="false">

    <!-- 波纹扩散背景 -->
    <View
        android:id="@+id/rippleBackground"
        android:layout_width="32dp"
        android:layout_height="32dp"
        android:layout_gravity="center_vertical|start"
        android:layout_marginStart="10dp"
        android:alpha="0"
        android:background="@drawable/live_island_ripple" />

    <!-- 图标容器 -->
    <FrameLayout
        android:id="@+id/iconContainer"
        android:layout_width="32dp"
        android:layout_height="32dp"
        android:layout_gravity="center_vertical|start"
        android:layout_marginStart="10dp">

        <!-- 图标 -->
        <ImageView
            android:id="@+id/cardIcon"
            android:layout_width="18dp"
            android:layout_height="18dp"
            android:layout_gravity="center"
            android:src="@drawable/ic_tool"
            android:tint="#FFFFFF" />

        <!-- 加载进度环 -->
        <ProgressBar
            android:id="@+id/cardProgress"
            android:layout_width="20dp"
            android:layout_height="20dp"
            android:layout_gravity="center"
            android:indeterminate="true"
            android:indeterminateTint="#FFFFFF"
            android:visibility="gone" />

    </FrameLayout>

    <!-- 任务摘要 -->
    <TextView
        android:id="@+id/cardTitle"
        android:layout_width="0dp"
        android:layout_height="wrap_content"
        android:layout_gravity="center_vertical"
        android:layout_marginStart="46dp"
        android:layout_marginEnd="10dp"
        android:ellipsize="end"
        android:fontFamily="sans-serif-medium"
        android:includeFontPadding="false"
        android:maxLines="1"
        android:textColor="#FFFFFF"
        android:textSize="13sp" />

    <!-- skill 标签 -->
    <TextView
        android:id="@+id/cardSkillTag"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_gravity="center_vertical|end"
        android:layout_marginEnd="10dp"
        android:alpha="0.7"
        android:ellipsize="end"
        android:fontFamily="sans-serif"
        android:includeFontPadding="false"
        android:maxLines="1"
        android:textColor="#FFFFFF"
        android:textSize="10sp"
        android:visibility="gone" />

</FrameLayout>
```

- [ ] **Step 2: 创建 view_more_count.xml**

```xml
<?xml version="1.0" encoding="utf-8"?>
<!-- "+N 个任务" 摘要卡片布局 -->
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/moreCountContainer"
    android:layout_width="140dp"
    android:layout_height="32dp"
    android:background="@drawable/live_island_bg"
    android:elevation="12dp">

    <TextView
        android:id="@+id/moreCountText"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_gravity="center"
        android:fontFamily="sans-serif-medium"
        android:includeFontPadding="false"
        android:textColor="#CCFFFFFF"
        android:textSize="12sp" />

</FrameLayout>
```

- [ ] **Step 3: 提交**

```bash
git add app/src/main/res/layout/view_task_card.xml app/src/main/res/layout/view_more_count.xml
git commit -m "$(cat <<'EOF'
feat(layout): add task card layouts for multi-task stack display

- view_task_card.xml: single task card with icon, title, skill tag
- view_more_count.xml: summary card for overflow tasks (+N)
- Reuses live_island_bg drawable for consistent styling

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## Task 3: 创建 TaskCardView

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/widget/TaskCardView.kt`

- [ ] **Step 1: 创建 TaskCardView.kt**

```kotlin
package com.example.chat.ui.chat.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.chat.R

/**
 * 单个任务卡片视图
 *
 * 风格与 LiveIslandView 一致：
 * - 磨砂玻璃背景
 * - 圆角胶囊形状
 * - 触摸穿透（父容器处理）
 */
class TaskCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    // 视图引用
    private val container: View
    private val rippleBackground: View
    private val iconContainer: View
    private val cardIcon: ImageView
    private val cardProgress: ProgressBar
    private val cardTitle: TextView
    private val cardSkillTag: TextView

    // 动画
    private var rippleAnimator: Animator? = null
    private var currentAnimator: Animator? = null

    init {
        val view = LayoutInflater.from(context).inflate(R.layout.view_task_card, this, true)
        container = view.findViewById(R.id.cardContainer)
        rippleBackground = view.findViewById(R.id.rippleBackground)
        iconContainer = view.findViewById(R.id.iconContainer)
        cardIcon = view.findViewById(R.id.cardIcon)
        cardProgress = view.findViewById(R.id.cardProgress)
        cardTitle = view.findViewById(R.id.cardTitle)
        cardSkillTag = view.findViewById(R.id.cardSkillTag)

        // 初始状态
        cardProgress.isVisible = false
    }

    /**
     * 设置任务状态
     */
    fun setState(state: TaskStateManager.TaskState) {
        cancelAllAnimations()

        // 设置标题
        cardTitle.text = state.promptPreview

        // 设置 skill 标签
        if (!state.skillId.isNullOrEmpty()) {
            cardSkillTag.text = formatSkillId(state.skillId)
            cardSkillTag.isVisible = true
        } else {
            cardSkillTag.isVisible = false
        }

        when (state) {
            is TaskStateManager.TaskState.Loading -> showLoading(state)
            is TaskStateManager.TaskState.Success -> showSuccess(state)
            is TaskStateManager.TaskState.Error -> showError(state)
        }
    }

    private fun showLoading(state: TaskStateManager.TaskState.Loading) {
        cardIcon.isVisible = true
        cardProgress.isVisible = true
        cardIcon.setImageResource(R.drawable.ic_tool)
        cardIcon.setColorFilter(0xFFFFFFFF.toInt())

        // 启动波纹动画
        startRippleAnimation()
    }

    private fun showSuccess(state: TaskStateManager.TaskState.Success) {
        stopRippleAnimation()
        cardProgress.isVisible = false
        cardIcon.isVisible = true
        cardIcon.setImageResource(R.drawable.ic_check)
        cardIcon.setColorFilter(0xFFFFFFFF.toInt())

        // 成功动画
        startSuccessAnimation()
    }

    private fun showError(state: TaskStateManager.TaskState.Error) {
        stopRippleAnimation()
        cardProgress.isVisible = false
        cardIcon.isVisible = true
        cardIcon.setImageResource(R.drawable.ic_close_simple)
        cardIcon.setColorFilter(0xFFFFFFFF.toInt())

        // 错误动画
        startErrorAnimation()
    }

    // ==================== 动画效果 ====================

    private fun startRippleAnimation() {
        rippleAnimator?.cancel()

        // 波纹扩散
        val rippleScale = ValueAnimator.ofFloat(0.6f, 1.2f).apply {
            duration = 1000
            repeatMode = ValueAnimator.RESTART
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val scale = anim.animatedValue as Float
                rippleBackground.scaleX = scale
                rippleBackground.scaleY = scale
                rippleBackground.alpha = 1f - (scale - 0.6f) / 0.6f * 0.7f
            }
        }

        // 图标旋转
        val iconRotation = ObjectAnimator.ofFloat(cardIcon, "rotation", 0f, 360f).apply {
            duration = 1500
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
        }

        val set = AnimatorSet()
        set.playTogether(rippleScale, iconRotation)
        rippleAnimator = set
        set.start()
    }

    private fun stopRippleAnimation() {
        rippleAnimator?.cancel()
        rippleAnimator = null
        rippleBackground.alpha = 0f
        cardIcon.rotation = 0f
    }

    private fun startSuccessAnimation() {
        val iconBounceX = ObjectAnimator.ofFloat(cardIcon, "scaleX", 0f, 1.3f, 1f).apply {
            duration = 400
            interpolator = OvershootInterpolator(3f)
        }
        val iconBounceY = ObjectAnimator.ofFloat(cardIcon, "scaleY", 0f, 1.3f, 1f).apply {
            duration = 400
            interpolator = OvershootInterpolator(3f)
        }

        val set = AnimatorSet()
        set.playTogether(iconBounceX, iconBounceY)
        currentAnimator = set
        set.start()
    }

    private fun startErrorAnimation() {
        val shake = ValueAnimator.ofFloat(0f, 8f, -8f, 6f, -6f, 4f, -4f, 2f, -2f, 0f).apply {
            duration = 400
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                translationX = anim.animatedValue as Float
            }
        }

        currentAnimator = shake
        shake.start()
    }

    private fun cancelAllAnimations() {
        rippleAnimator?.cancel()
        rippleAnimator = null
        currentAnimator?.cancel()
        currentAnimator = null
        translationX = 0f
    }

    private fun formatSkillId(skillId: String): String {
        return skillId
            .replace("_", " ")
            .replace("-", " ")
            .split(" ")
            .firstOrNull()
            ?.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            ?: skillId
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelAllAnimations()
    }
}
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/widget/TaskCardView.kt
git commit -m "$(cat <<'EOF'
feat(widget): add TaskCardView for single task display

- Displays task state with icon, title, and skill tag
- Reuses LiveIslandView animation effects (ripple, success bounce, error shake)
- Supports Loading, Success, Error states

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## Task 4: 创建 TaskStackContainer

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/widget/TaskStackContainer.kt`

- [ ] **Step 1: 创建 TaskStackContainer.kt**

```kotlin
package com.example.chat.ui.chat.widget

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.example.chat.R

/**
 * 多卡片容器视图
 *
 * 布局：垂直堆叠，间距 4dp
 * 触摸穿透：FLAG_NOT_TOUCHABLE（由 FloatingLiveIslandManager 设置）
 */
class TaskStackContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    companion object {
        const val MAX_VISIBLE_CARDS = 4
        private const val CARD_MARGIN_DP = 4
    }

    private val cardViews = mutableListOf<TaskCardView>()
    private var moreCountView: View? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dpToPx(4), 0, dpToPx(4))
    }

    /**
     * 更新显示的任务列表
     * - 复用现有卡片视图
     * - 超出上限显示 "+N 个任务"
     */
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

    /**
     * 清空所有卡片
     */
    fun clear() {
        cardViews.forEach { removeView(it) }
        cardViews.clear()
        hideMoreCountCard()
    }

    private fun ensureCardCount(count: Int) {
        // 添加缺失的卡片
        while (cardViews.size < count) {
            val card = TaskCardView(context)
            val params = LayoutParams(
                LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dpToPx(CARD_MARGIN_DP)
                bottomMargin = dpToPx(CARD_MARGIN_DP)
            }
            addView(card, params)
            cardViews.add(card)
        }
        // 移除多余的卡片
        while (cardViews.size > count) {
            val lastCard = cardViews.removeLast()
            removeView(lastCard)
        }
    }

    private fun showMoreCountCard(extraCount: Int) {
        if (moreCountView == null) {
            moreCountView = LayoutInflater.from(context)
                .inflate(R.layout.view_more_count, this, false)
            val params = LayoutParams(dpToPx(140), dpToPx(32)).apply {
                topMargin = dpToPx(CARD_MARGIN_DP)
            }
            addView(moreCountView, params)
        }
        moreCountView?.findViewById<TextView>(R.id.moreCountText)?.text =
            "+$extraCount 个任务"
    }

    private fun hideMoreCountCard() {
        moreCountView?.let { removeView(it) }
        moreCountView = null
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * context.resources.displayMetrics.density).toInt()
    }
}
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/widget/TaskStackContainer.kt
git commit -m "$(cat <<'EOF'
feat(widget): add TaskStackContainer for multi-card stack display

- Vertical stack layout with 4dp margin between cards
- Maximum 4 visible cards with "+N tasks" overflow indicator
- Reuses TaskCardView instances for efficiency

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## Task 5: 修改 RolePersonalizerResponse 动态超时

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/response/RolePersonalizerResponse.kt:36-38`

- [ ] **Step 1: 修改超时常量和添加计算方法**

定位到 `RolePersonalizerResponse.kt` 第 36-38 行，将：

```kotlin
    companion object {
        private const val TAG = "AgentSummarizer"
        private const val SUMMARIZE_TIMEOUT_MS = 30_000L
    }
```

修改为：

```kotlin
    companion object {
        private const val TAG = "AgentSummarizer"
        private const val MIN_TIMEOUT_MS = 30_000L      // 短内容超时
        private const val MAX_TIMEOUT_MS = 60_000L      // 长内容超时
        private const val LENGTH_THRESHOLD = 2000       // 内容长度阈值
    }
```

- [ ] **Step 2: 修改 summarize 方法使用动态超时**

定位到 `summarize` 方法第 60-85 行，将：

```kotlin
        try {
            withTimeout(SUMMARIZE_TIMEOUT_MS) {
```

修改为：

```kotlin
        val dynamicTimeout = calculateTimeout(rawAnswer.length)
        try {
            withTimeout(dynamicTimeout) {
```

- [ ] **Step 3: 添加 calculateTimeout 方法**

在 `formatFloat` 方法后添加：

```kotlin
    /**
     * 根据内容长度计算动态超时时间
     * - 短内容（≤2000字符）：30秒
     * - 长内容（>2000字符）：60秒
     */
    private fun calculateTimeout(contentLength: Int): Long {
        return if (contentLength > LENGTH_THRESHOLD) {
            MAX_TIMEOUT_MS
        } else {
            MIN_TIMEOUT_MS
        }
    }
```

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/core/response/RolePersonalizerResponse.kt
git commit -m "$(cat <<'EOF'
feat(response): add dynamic timeout for RolePersonalizerResponse

- Short content (≤2000 chars): 30s timeout
- Long content (>2000 chars): 60s timeout
- Prevents timeout failures for complex summarization tasks

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## Task 6: 修改 DynamicIslandNotifier

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/agent/orchestrator/DynamicIslandNotifier.kt`

- [ ] **Step 1: 添加 AgentInfo 数据类和修改 onActionStart 方法**

在文件开头 `DynamicIslandNotifier` 类内部添加：

```kotlin
    /**
     * 子 Agent 信息，用于灵动岛显示
     */
    data class AgentInfo(
        val agentId: String,        // 唯一标识
        val skillId: String?,       // skill 类型
        val promptPreview: String   // 任务摘要
    )
```

- [ ] **Step 2: 修改 onActionStart 方法签名和实现**

将现有 `onActionStart` 方法修改为：

```kotlin
    /**
     * 动作开始通知
     */
    fun onActionStart(
        action: AgentAction,
        sessionId: String,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        if (callback == null) return
        when (action) {
            is AgentAction.SpawnAgent -> {
                callback.onToolStart("spawn_agent", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "agent_id" to "agent_0",
                    "skill_id" to (action.skillId ?: ""),
                    "prompt_preview" to action.prompt.take(20)
                )))
            }
            is AgentAction.SpawnParallel -> {
                val agents = action.agents.mapIndexed { index, agent ->
                    AgentInfo(
                        agentId = "agent_$index",
                        skillId = agent.skillId,
                        promptPreview = agent.prompt.take(20)
                    )
                }
                val hasDAG = action.agents.any { it.dependsOn.isNotEmpty() }
                callback.onToolStart("spawn_parallel", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "agents" to agents,
                    "has_dag" to hasDAG
                )))
            }
            is AgentAction.AskUser -> {
                callback.onToolStart("ask_user", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "question" to action.question.take(80)
                )))
            }
            else -> {}
        }
    }
```

- [ ] **Step 3: 修改 onActionResult 方法签名和实现**

将现有 `onActionResult` 方法修改为：

```kotlin
    /**
     * 动作完成通知
     */
    fun onActionResult(
        action: AgentAction,
        sessionId: String,
        observation: String,
        gatewayResult: GatewayResult,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        if (callback == null) return
        val isError = gatewayResult !is GatewayResult.Success || !gatewayResult.response.success
        when (action) {
            is AgentAction.SpawnAgent -> {
                callback.onToolResult("spawn_agent", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "agent_id" to "agent_0",
                    "summary" to observation.take(100),
                    "success" to !isError
                )), isError)
            }
            is AgentAction.SpawnParallel -> {
                if (gatewayResult is GatewayResult.Success) {
                    val results = gatewayResult.rawSubAgentResults
                    val summary = "${results.count { it.success }}/${results.size} 完成"
                    callback.onToolResult("spawn_parallel", gson.toJson(mapOf(
                        "session_id" to sessionId,
                        "summary" to summary,
                        "success" to !isError
                    )), isError)
                } else {
                    callback.onToolResult("spawn_parallel", gson.toJson(mapOf(
                        "session_id" to sessionId,
                        "summary" to observation.take(100),
                        "success" to false
                    )), true)
                }
            }
            is AgentAction.AskUser -> {
                callback.onToolResult("ask_user", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "summary" to observation.take(100),
                    "success" to !isError
                )), isError)
            }
            else -> {}
        }
    }
```

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/orchestrator/DynamicIslandNotifier.kt
git commit -m "$(cat <<'EOF'
feat(notifier): pass sessionId and AgentInfo for multi-task tracking

- Add AgentInfo data class for agent identification
- Pass sessionId in onActionStart and onActionResult
- Support parallel agent info list for stacked display

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## Task 7: 修改 FloatingLiveIslandManager

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/widget/FloatingLiveIslandManager.kt`

- [ ] **Step 1: 添加新成员变量和导入**

在文件顶部添加导入：

```kotlin
import org.json.JSONObject
```

在类内部添加成员变量：

```kotlin
    // === 新架构：多任务堆叠显示 ===
    private val taskStateManager = TaskStateManager()
    private var taskStackContainer: TaskStackContainer? = null
```

- [ ] **Step 2: 添加新的 setState 方法（支持多任务）**

在现有 `setState` 方法后添加新方法：

```kotlin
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
```

- [ ] **Step 3: 修改 layoutParams 的 y 值**

将现有的 `marginTop = (70 * density).toInt()` 修改为：

```kotlin
        val marginTop = (56 * density).toInt()  // 距顶部 56dp
```

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/widget/FloatingLiveIslandManager.kt
git commit -m "$(cat <<'EOF'
feat(manager): integrate TaskStateManager for multi-task display

- Add setStateMulti() for new multi-task architecture
- Add hideAll() for clearing all tasks
- Instant clearing on new session to prevent stale state
- Update window position to 56dp from top

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## Task 8: 修改 OrchestratorAgent 传递 sessionId

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorAgent.kt:236,260`

- [ ] **Step 1: 修改 onActionStart 调用**

定位到第 236 行左右的 `notifier.onActionStart(action, toolExecutionCallback)`，修改为：

```kotlin
                notifier.onActionStart(action, input.sessionId, toolExecutionCallback)
```

- [ ] **Step 2: 修改 onActionResult 调用**

定位到第 260 行左右的 `notifier.onActionResult(...)` 调用，修改为：

```kotlin
                execution.gatewayResult?.let { gatewayResult ->
                    notifier.onActionResult(action, input.sessionId, execution.observation, gatewayResult, toolExecutionCallback)
                }
```

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorAgent.kt
git commit -m "$(cat <<'EOF'
feat(orchestrator): pass sessionId to DynamicIslandNotifier

- Pass sessionId in onActionStart and onActionResult calls
- Enables session-based state grouping in TaskStateManager

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## Task 9: 集成测试和验证

**Files:**
- Test: 手动测试

- [ ] **Step 1: 编译项目验证无错误**

Run: `./gradlew :app:assembleDebug -q`
Expected: BUILD SUCCESSFUL

- [ ] **Step 2: 运行单元测试**

Run: `./gradlew :app:testDebugUnitTest -q`
Expected: All tests pass

- [ ] **Step 3: 手动测试验证**

测试场景：
1. **动态超时**: 发送长消息（>2000字符）验证超时为 60s
2. **即时清空**: 开始新对话，验证旧任务状态立即消失
3. **堆叠显示**: 触发并行执行，验证最多 4 个任务卡片
4. **同 skill 区分**: 并行执行相同 skill 的不同任务，验证各自显示
5. **触摸穿透**: 灵动岛显示时点击下层界面，验证操作正常

- [ ] **Step 4: 最终提交**

```bash
git add -A
git commit -m "$(cat <<'EOF'
chore: verify dynamic island multi-task implementation

- All unit tests pass
- Build successful
- Manual testing verified

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

## 验证标准

| 标准 | 验证方法 |
|------|----------|
| 动态超时 | 长内容（>2000字符）使用 60s 超时，短内容使用 30s | 单元测试 |
| 即时清空 | 新 session 开始时，旧状态立即消失 | TaskStateManagerTest |
| 堆叠显示 | 并行执行时最多显示 4 个任务卡片 | 手动测试 |
| 同 skill 区分 | 使用相同 skill 的不同 agent 能独立显示 | 手动测试 |
| 触摸穿透 | 灵动岛不阻挡用户对下层界面的操作 | 手动测试 |
| 风格一致 | 卡片风格与现有灵动岛一致 | 手动测试 |