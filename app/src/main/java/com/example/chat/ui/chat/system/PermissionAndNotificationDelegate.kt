package com.example.chat.ui.chat.system

import android.content.Context
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.service.ChatBackgroundService

/**
 * 通知与前台/后台状态切换委托。
 *
 * 单一职责：
 * - 处理 onResume 时的"前台通知隐藏 + 任务通知清理"
 * - 处理 onPause 时的"后台通知显示 + 草稿保存信号"
 *
 * 注意：此委托只负责"通知 + 前台/后台"这一类副作用，不持有任何业务状态。
 * 草稿文本本身仍由 Activity 从 EditText 中读取（通过 [pauseAsBackground] 传入）。
 */
class PermissionAndNotificationDelegate(
    private val context: Context
) {

    /**
     * Activity 进入前台时调用：
     * 1. 隐藏 ChatBackgroundService 的前台通知
     * 2. 清除该角色的任务通知（无论是通过通知点击还是手动进入）
     */
    fun resumeAsForeground(roleId: String?) {
        ChatBackgroundService.hideNotification(context)
        roleId?.let {
            NotificationHelper.cancelRecentTaskNotifications(context, it)
        }
    }

    /**
     * Activity 进入后台时调用：显示 ChatBackgroundService 的前台通知。
     *
     * @param roleName 角色名（用于通知标题，null/空时回退到 "AI助手"）
     * @param roleAvatar 角色头像路径（用于通知图标，null 时不显示）
     */
    fun pauseAsBackground(roleName: String?, roleAvatar: String?) {
        ChatBackgroundService.showNotification(
            context = context,
            roleName = roleName ?: "AI助手",
            roleAvatar = roleAvatar
        )
    }
}
