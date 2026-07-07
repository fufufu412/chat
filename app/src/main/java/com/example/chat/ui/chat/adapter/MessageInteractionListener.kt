package com.example.chat.ui.chat.adapter

import android.view.View
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage

/**
 * 消息交互回调接口。
 *
 * 单一职责：定义消息列表中所有用户交互的回调契约。
 * 替代 ChatMessageAdapter 原来的 10 个分散 lambda 回调参数。
 *
 * 使用方式：
 * - Activity 实现此接口
 * - 将实现传入 ChatMessageAdapter 构造函数
 * - Adapter 内部 ViewHolder 通过 listener 调用回调
 */
interface MessageInteractionListener {

    /** 点击用户消息图片 */
    fun onImageClick(imageUri: String)

    /** 点击消息中的图片资源列表 */
    fun onImageResourcesClick(imageUris: List<String>, initialIndex: Int) {
        imageUris.getOrNull(initialIndex)?.let(::onImageClick)
    }

    /** 点击 Bot 消息图片（下载到相册） */
    fun onBotImageClick(imageUrl: String)

    /** 双击 Bot 头像（显示消息日志） */
    fun onBotMessageDoubleClick(messageId: String)

    /** 长按消息（显示上下文菜单） */
    fun onMessageLongClick(message: ChatUiMessage, bubbleView: View)

    /** 点击引用预览（显示引用消息详情） */
    fun onQuoteClick(quotedMessage: QuotedMessage)

    /** MCP App 重新加载 */
    fun onMCPAppReload(serverId: String, uiUri: String, messageId: String)

    /** MCP App TTL 续期 */
    fun onMCPAppTtlRenew(messageId: String)

    /** 文件点击（显示文件预览） */
    fun onFileClick(filePath: String, fileName: String, fileType: String)

    /** 文件长按（分享文件） */
    fun onFileLongPress(filePath: String, fileName: String, fileType: String)

    /**
     * 技能文件长按（打开 SkillManagerActivity）
     *
     * 当文件来自 SkillGeneratorTool 时携带 skillId，FileMessageViewHolder 长按时
     * 优先调用此回调，而非普通的分享文件。
     */
    fun onSkillFileLongPress(skillId: String, filePath: String, fileName: String, fileType: String) {
        // 默认降级为普通文件长按：保持向后兼容，新实现应 override 跳转 SkillManagerActivity
        onFileLongPress(filePath, fileName, fileType)
    }

    /** 文件消息长按（显示上下文菜单） */
    fun onFileMessageLongClick(message: ChatUiMessage, bubbleView: View)

    /** 语音消息长按（显示上下文菜单） */
    fun onVoiceMessageLongClick(message: ChatUiMessage, bubbleView: View)
}
