package com.example.chat.core.agent.model

import android.util.Log

/**
 * Agent 抽象基类
 *
 * 所有 Agent（工具执行Agent、ReAct推理Agent等）的公共基类。
 * 提供统一的标识属性、日志工具和生命周期管理。
 */
abstract class BaseAgent {

    /** 唯一标识，如 "local_agent"、"react_agent" */
    abstract val id: String

    /** 显示名称，如 "本地工具Agent" */
    abstract val name: String

    /** 能力描述，用于 prompt 或 UI 展示 */
    abstract val description: String

    /** 日志 TAG，默认使用类名 */
    protected open val tag: String get() = this::class.java.simpleName

    // ---- 生命周期 ----

    /** Agent 初始化时调用（如预加载资源） */
    open fun initialize() {}

    /** Agent 销毁时调用（如释放资源） */
    open fun destroy() {}

    // ---- 日志工具 ----

    protected fun logD(msg: String) = Log.d(tag, msg)
    protected fun logI(msg: String) = Log.i(tag, msg)
    protected fun logW(msg: String, e: Throwable? = null) = Log.w(tag, msg, e)
    protected fun logE(msg: String, e: Throwable? = null) = Log.e(tag, msg, e)

    override fun toString(): String = "$id($name)"
}
