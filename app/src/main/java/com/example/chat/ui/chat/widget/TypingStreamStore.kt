package com.example.chat.ui.chat.widget

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 跨 Activity 持有当前 typing 终端内容（行缓冲）。
 *
 * 目的：
 * - 解决"Activity 退出再进入 / 授权弹窗阻塞 + 工具执行间隙"等场景下，终端显示陈旧或空数据的跳变问题。
 * - 进程级生命周期：跨 ChatActivity 重建（back 后重进 / 配置变化）仍存活，
 *   但 typing 真正结束（isTyping=false）时由 [ChatViewModel] / [TypingMessageViewHolder.clearTerminal] 清空。
 *
 * 设计取舍：
 * - 单条 key 即可：当前 typing 指示器对应的 messageId 是固定的 `"typing_indicator"`，没有多 typing 并发场景。
 *   保留 messageId 形参是为了语义化、避免日后扩展时再改 API。
 * - 不持久化到磁盘：进程被回收属于冷启动，typing 本来就已结束，重建时清空 store 即可；不引入 Room/SharedPreferences 依赖。
 * - 不做线程同步：所有调用都发生在主线程（Hilt 注入、ViewHolder bind/clear、ChatViewModel state update 都是主线程），
 *   无并发问题。
 *
 * 与 [ThinkingStreamLog] 的关系：
 * - [ThinkingStreamLog] 是数据模型（行缓冲），[TypingStreamStore] 是数据归属（哪个 messageId 的）。
 * - [TypingMessageViewHolder] 只负责渲染，不再持有 streamLog 字段——所有读写都通过 store。
 */
@Singleton
class TypingStreamStore @Inject constructor() {

    /** 当前 typing 会话对应的 streamLog（key = messageId） */
    private var currentStreamLog: ThinkingStreamLog? = null
    private var currentMessageId: String? = null

    /**
     * 获取或创建指定 messageId 的 streamLog。
     *
     * - 同 messageId 已有 streamLog：直接返回（保持已有内容，跨 Activity 重建可恢复）
     * - 不同 messageId 或没有：创建新 streamLog（隐式丢弃旧的，typing 会话切换时安全）
     */
    fun acquire(messageId: String): ThinkingStreamLog {
        if (currentMessageId != messageId || currentStreamLog == null) {
            currentStreamLog = ThinkingStreamLog()
            currentMessageId = messageId
        }
        return currentStreamLog!!
    }

    /**
     * 清空指定 messageId 的 streamLog。
     *
     * 由 [TypingMessageViewHolder.clearTerminal] 与 [ChatViewModel] 在 typing 真正结束时调用，
     * 防止下次进入 chat 时还残留上一次 typing 的内容。
     *
     * 关键：先 `currentStreamLog?.clear()` 再置 null，让所有持有 streamLog 引用的
     * [TypingMessageViewHolder] 也能在下一次访问时看到空内容，避免"isTyping=false 触发
     * store.clear 后，ViewHolder 还指向旧 streamLog 对象"导致下一轮 bind 显示陈旧内容。
     */
    fun clear(messageId: String) {
        if (currentMessageId == messageId) {
            currentStreamLog?.clear()
            currentStreamLog = null
            currentMessageId = null
        }
    }

    /** 当前是否持有 streamLog（用于调试） */
    fun hasStream(messageId: String): Boolean =
        currentMessageId == messageId && currentStreamLog != null
}
