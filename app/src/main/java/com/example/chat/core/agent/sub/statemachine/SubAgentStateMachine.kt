package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.example.chat.core.protocol.APIMessage

/**
 * SubAgent 状态机引擎
 *
 * 管理状态转换、验证转换有效性、记录转换日志
 *
 * 使用方式：
 * ```kotlin
 * val machine = SubAgentStateMachine(context)
 * machine.onStateChange = { old, new, event -> ... }
 *
 * val newState = machine.transition(SubAgentEvent.Start)
 * val currentState = machine.currentState
 * ```
 */
class SubAgentStateMachine(
    initialContext: SubAgentContext
) {
    companion object {
        private const val TAG = "SubAgentStateMachine"

        /**
         * 状态转换表
         * 定义合法的状态转换路径
         */
        private val TRANSITION_TABLE: Map<SubAgentState, Set<SubAgentState>> = mapOf(
            SubAgentState.CREATED to setOf(
                SubAgentState.PLANNING,
                SubAgentState.TERMINATED  // 用户取消
            ),
            SubAgentState.PLANNING to setOf(
                SubAgentState.EXECUTING,
                SubAgentState.FAILED,
                SubAgentState.TERMINATED  // 超时
            ),
            SubAgentState.EXECUTING to setOf(
                SubAgentState.REVIEWING,
                SubAgentState.PLANNING,    // Continue (直接跳过 REVIEWING)
                SubAgentState.CHECKPOINTED, // Replan
                SubAgentState.FAILED,
                SubAgentState.TERMINATED  // 超时/取消/Finish
            ),
            SubAgentState.REVIEWING to setOf(
                SubAgentState.PLANNING,    // Continue
                SubAgentState.CHECKPOINTED, // Replan
                SubAgentState.FAILED,
                SubAgentState.TERMINATED   // Finish/Escalate/Timeout
            ),
            SubAgentState.CHECKPOINTED to setOf(
                SubAgentState.RECOVERING,
                SubAgentState.FAILED,
                SubAgentState.TERMINATED
            ),
            SubAgentState.RECOVERING to setOf(
                SubAgentState.PLANNING,
                SubAgentState.FAILED,
                SubAgentState.TERMINATED  // 超时/取消
            ),
            SubAgentState.WAITING_USER to setOf(
                SubAgentState.PLANNING,
                SubAgentState.TERMINATED
            ),
            SubAgentState.FAILED to setOf(
                SubAgentState.TERMINATED
            ),
            SubAgentState.TERMINATED to emptySet()  // 最终状态
        )
    }

    /** 当前上下文 */
    private var context: SubAgentContext = initialContext

    /** 当前状态 */
    val currentState: SubAgentState get() = context.currentState

    /** 状态变更回调 */
    var onStateChange: ((oldState: SubAgentState, newState: SubAgentState, event: SubAgentEvent) -> Unit)? = null

    /** 错误回调 */
    var onError: ((error: StateTransitionError) -> Unit)? = null

    /**
     * 执行状态转换
     *
     * @param event 触发事件
     * @return 新状态，如果转换失败则返回当前状态
     * @throws InvalidTransitionException 如果转换不合法
     */
    fun transition(event: SubAgentEvent): SubAgentState {
        val oldState = currentState

        // 验证当前状态可接受事件
        if (!oldState.canAcceptEvent()) {
            Log.w(TAG, "状态 $oldState 已终止，忽略事件 $event")
            return oldState
        }

        // 计算目标状态
        val newState = computeTargetState(oldState, event)

        // 验证转换合法性
        if (!isValidTransition(oldState, newState)) {
            val error = StateTransitionError(
                fromState = oldState,
                toState = newState,
                event = event,
                message = "非法转换: $oldState -> $newState (事件: $event)"
            )
            onError?.invoke(error)
            Log.e(TAG, error.message)
            throw InvalidTransitionException(error)
        }

        // 执行转换
        context = updateContext(context, newState, event)

        // 记录日志
        Log.i(TAG, "状态转换: $oldState -> $newState (事件: ${event::class.simpleName})")
        logTransition(oldState, newState, event)

        // 触发回调
        onStateChange?.invoke(oldState, newState, event)

        return newState
    }

    /**
     * 尝试执行状态转换（不抛出异常）
     *
     * @param event 触发事件
     * @return 转换结果
     */
    fun tryTransition(event: SubAgentEvent): TransitionResult {
        return try {
            val newState = transition(event)
            TransitionResult.Success(newState)
        } catch (e: InvalidTransitionException) {
            TransitionResult.Invalid(e.error)
        } catch (e: Exception) {
            TransitionResult.Failed(e)
        }
    }

    /**
     * 计算目标状态
     */
    private fun computeTargetState(currentState: SubAgentState, event: SubAgentEvent): SubAgentState {
        return when {
            // 生命周期事件
            currentState == SubAgentState.CREATED && event is SubAgentEvent.Start ->
                SubAgentState.PLANNING

            currentState == SubAgentState.CREATED && event is SubAgentEvent.Cancel ->
                SubAgentState.TERMINATED

            currentState == SubAgentState.WAITING_USER && event is SubAgentEvent.Cancel ->
                SubAgentState.TERMINATED

            currentState == SubAgentState.WAITING_USER && event is SubAgentEvent.UserResponse ->
                SubAgentState.PLANNING

            // LLM 调用事件
            currentState == SubAgentState.PLANNING && event is SubAgentEvent.LLMCallComplete ->
                SubAgentState.EXECUTING

            currentState == SubAgentState.PLANNING && event is SubAgentEvent.LLMCallFailed ->
                if (event.isRetryable) SubAgentState.PLANNING else SubAgentState.FAILED

            // 工具执行事件
            currentState == SubAgentState.EXECUTING && event is SubAgentEvent.ToolExecutionComplete ->
                SubAgentState.REVIEWING

            currentState == SubAgentState.EXECUTING && event is SubAgentEvent.ToolExecutionFailed ->
                SubAgentState.REVIEWING

            // 审阅事件（可在 EXECUTING 或 REVIEWING 状态触发）
            (currentState == SubAgentState.EXECUTING || currentState == SubAgentState.REVIEWING)
                && event is SubAgentEvent.ReviewComplete ->
                when (event.verdict) {
                    is ReviewDecision.Continue -> SubAgentState.PLANNING
                    is ReviewDecision.Replan -> SubAgentState.CHECKPOINTED
                    is ReviewDecision.Finish -> SubAgentState.TERMINATED
                    is ReviewDecision.Escalate -> SubAgentState.TERMINATED
                }

            // 检查点事件
            currentState == SubAgentState.CHECKPOINTED && event is SubAgentEvent.RestoreFromCheckpoint ->
                SubAgentState.RECOVERING

            currentState == SubAgentState.RECOVERING && event is SubAgentEvent.CheckpointRestored ->
                SubAgentState.PLANNING

            currentState == SubAgentState.RECOVERING && event is SubAgentEvent.RecoveryFailed ->
                SubAgentState.FAILED

            // 终止事件（任意状态）
            event is SubAgentEvent.Cancel -> SubAgentState.TERMINATED
            event is SubAgentEvent.MaxIterationsReached -> SubAgentState.TERMINATED
            event is SubAgentEvent.BudgetExhausted -> SubAgentState.TERMINATED
            event is SubAgentEvent.Timeout -> SubAgentState.TERMINATED
            event is SubAgentEvent.Fail -> SubAgentState.FAILED

            // 失败状态终止
            currentState == SubAgentState.FAILED -> SubAgentState.TERMINATED

            // 默认：保持当前状态
            else -> currentState
        }
    }

    /**
     * 验证转换合法性
     */
    private fun isValidTransition(from: SubAgentState, to: SubAgentState): Boolean {
        // 相同状态转换（如重试）是合法的
        if (from == to) return true

        // 查表验证
        val allowedTargets = TRANSITION_TABLE[from] ?: emptySet()
        return to in allowedTargets
    }

    /**
     * 更新上下文
     */
    private fun updateContext(
        ctx: SubAgentContext,
        newState: SubAgentState,
        event: SubAgentEvent
    ): SubAgentContext {
        return ctx.copy(
            currentState = newState,
            iteration = when {
                // 完成一轮迭代（Continue 回到 PLANNING）时增加计数
                event is SubAgentEvent.ReviewComplete && event.verdict is ReviewDecision.Continue -> ctx.iteration + 1
                // 从检查点恢复时使用检查点的 iteration
                event is SubAgentEvent.CheckpointRestored -> event.checkpoint.iteration
                // 其他情况保持不变
                else -> ctx.iteration
            },
            tokensUsed = when (event) {
                is SubAgentEvent.LLMCallComplete -> ctx.tokensUsed + event.tokensUsed
                is SubAgentEvent.CheckpointRestored -> event.checkpoint.tokensUsed
                else -> ctx.tokensUsed
            },
            errors = when (event) {
                is SubAgentEvent.LLMCallFailed -> ctx.errors + ExecutionError(
                    timestamp = System.currentTimeMillis(),
                    state = ctx.currentState,
                    message = event.error.message ?: "LLM调用失败",
                    isRecoverable = event.isRetryable
                )
                is SubAgentEvent.ToolExecutionFailed -> ctx.errors + ExecutionError(
                    timestamp = System.currentTimeMillis(),
                    state = ctx.currentState,
                    message = event.error.message ?: "工具执行失败",
                    isRecoverable = true
                )
                is SubAgentEvent.RecoveryFailed -> ctx.errors + ExecutionError(
                    timestamp = System.currentTimeMillis(),
                    state = ctx.currentState,
                    message = event.error.message ?: "恢复失败",
                    isRecoverable = false
                )
                else -> ctx.errors
            }
        )
    }

    /**
     * 记录转换日志
     */
    private fun logTransition(
        oldState: SubAgentState,
        newState: SubAgentState,
        event: SubAgentEvent
    ) {
        val logEntry = TransitionLog(
            timestamp = System.currentTimeMillis(),
            fromState = oldState,
            toState = newState,
            event = event::class.simpleName ?: "Unknown",
            iteration = context.iteration,
            tokensUsed = context.tokensUsed
        )
        // 可扩展：持久化日志或发送到监控系统
        Log.d(TAG, "转换日志: $logEntry")
    }

    /**
     * 获取当前上下文
     */
    fun getContext(): SubAgentContext = context

    /**
     * 检查是否应该终止
     */
    fun checkShouldTerminate(): TerminationReason? {
        return context.shouldTerminate()
    }

    /**
     * 动态扩展最大迭代数（预算弹性扩展用）
     */
    fun updateMaxIterations(newMax: Int) {
        context = context.copy(maxIterations = newMax)
        Log.i(TAG, "最大迭代数更新: $newMax")
    }

    /**
     * v4: 从暂停/恢复操作更新上下文（不触发状态转换）
     *
     * 用于 AskUser 等待用户输入时暂停/恢复超时计时
     */
    fun updateContextFromPause(newContext: SubAgentContext) {
        context = newContext
    }
}

/**
 * 状态转换错误
 */
data class StateTransitionError(
    val fromState: SubAgentState,
    val toState: SubAgentState,
    val event: SubAgentEvent,
    val message: String
)

/**
 * 转换结果
 */
sealed class TransitionResult {
    data class Success(val newState: SubAgentState) : TransitionResult()
    data class Invalid(val error: StateTransitionError) : TransitionResult()
    data class Failed(val exception: Exception) : TransitionResult()
}

/**
 * 转换日志条目
 */
data class TransitionLog(
    val timestamp: Long,
    val fromState: SubAgentState,
    val toState: SubAgentState,
    val event: String,
    val iteration: Int,
    val tokensUsed: Int
)

/**
 * 非法转换异常
 */
class InvalidTransitionException(val error: StateTransitionError) : Exception(error.message)

/**
 * 状态机构建器（未使用，已删除）
 */