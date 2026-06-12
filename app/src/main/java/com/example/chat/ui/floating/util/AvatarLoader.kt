package com.example.chat.ui.floating.util

import android.content.Context
import android.widget.ImageView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.core.role.BotRole
import java.io.File

/**
 * 头像加载工具类
 *
 * 统一悬浮窗模块中多处重复的头像加载逻辑
 */
object AvatarLoader {

    /**
     * 加载角色头像到 ImageView
     *
     * @param avatarView 目标 ImageView
     * @param role 角色信息
     * @param context 上下文（用于读取本地文件）
     */
    fun load(avatarView: ImageView?, role: BotRole?, context: Context) {
        if (role == null) {
            avatarView?.setImageResource(R.drawable.default_avatar)
            return
        }

        if (!role.avatar.isNullOrBlank()) {
            val avatarFile = File(context.filesDir, role.avatar)
            if (avatarFile.exists()) {
                avatarView?.load(avatarFile) {
                    transformations(CircleCropTransformation())
                    placeholder(R.drawable.default_avatar)
                    error(R.drawable.default_avatar)
                }
            } else {
                avatarView?.load(role.avatar) {
                    transformations(CircleCropTransformation())
                    placeholder(R.drawable.default_avatar)
                    error(R.drawable.default_avatar)
                }
            }
        } else {
            avatarView?.setImageResource(R.drawable.default_avatar)
        }
    }
}
