package com.example.chat.ui.chat.adapter

import android.view.View
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.RoundedCornersTransformation
import com.example.chat.R
import com.example.chat.databinding.ItemMessageVoiceCallBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.VoiceCallMetadata
import com.example.chat.ui.chat.VoiceCallStatus
import java.io.File

/**
 * 语音通话记录 ViewHolder
 */
class VoiceCallMessageViewHolder(
    private val binding: ItemMessageVoiceCallBinding,
    private val isUser: Boolean
) : RecyclerView.ViewHolder(binding.root) {

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, userAvatarPath: String?, botAvatarPath: String?) {
        val metadata = message.voiceCallMetadata ?: return

        // 显示/隐藏对应的卡片
        if (isUser) {
            binding.callCardUser.visibility = View.VISIBLE
            binding.callCardBot.visibility = View.GONE
            bindUserCard(metadata, userAvatarPath)
        } else {
            binding.callCardUser.visibility = View.GONE
            binding.callCardBot.visibility = View.VISIBLE
            bindBotCard(metadata, botAvatarPath)
        }

        // 时间戳
        binding.textTime.isVisible = showTimestamp
        if (showTimestamp) {
            binding.textTime.text = formatTimestampStatic(message.timestamp)
        }
    }

    private fun bindUserCard(metadata: VoiceCallMetadata, userAvatarPath: String?) {
        // 加载用户头像 - 参考 UserMessageViewHolder 的逻辑
        if (!userAvatarPath.isNullOrEmpty()) {
            val avatarFile = File(userAvatarPath)
            if (avatarFile.exists()) {
                binding.imageUserAvatar.load(avatarFile) {
                    crossfade(true)
                    transformations(RoundedCornersTransformation(8f))
                    placeholder(R.drawable.default_avatar)
                    error(R.drawable.default_avatar)
                }
                binding.imageUserAvatar.visibility = View.VISIBLE
            } else {
                binding.imageUserAvatar.visibility = View.GONE
            }
        } else {
            binding.imageUserAvatar.visibility = View.GONE
        }

        // 通话时长格式化
        val duration = metadata.durationSeconds
        val minutes = duration / 60
        val seconds = duration % 60

        // 状态图标和文字
        when (metadata.status) {
            VoiceCallStatus.COMPLETED -> {
                // 通话成功：只显示时长
                binding.imageCallIcon.setImageResource(R.drawable.ic_phone_completed)
                binding.textCallDuration.text = String.format("%02d:%02d", minutes, seconds)
                binding.textCallDuration.visibility = View.VISIBLE
                binding.textCallStatus.visibility = View.GONE
            }
            VoiceCallStatus.CANCELLED -> {
                // 已取消：只显示状态
                binding.imageCallIcon.setImageResource(R.drawable.ic_phone_cancelled)
                binding.textCallDuration.visibility = View.GONE
                binding.textCallStatus.text = "已取消"
                binding.textCallStatus.visibility = View.VISIBLE
            }
            VoiceCallStatus.MISSED -> {
                // 未接听：只显示状态
                binding.imageCallIcon.setImageResource(R.drawable.ic_phone_missed)
                binding.textCallDuration.visibility = View.GONE
                binding.textCallStatus.text = "未接听"
                binding.textCallStatus.visibility = View.VISIBLE
            }
        }
    }

    private fun bindBotCard(metadata: VoiceCallMetadata, botAvatarPath: String?) {
        // 加载Bot头像 - 参考 BotMessageViewHolder 的逻辑
        if (!botAvatarPath.isNullOrEmpty()) {
            val avatarFile = File(botAvatarPath)
            if (avatarFile.exists()) {
                binding.imageBotAvatar.load(avatarFile) {
                    crossfade(true)
                    transformations(RoundedCornersTransformation(8f))
                    placeholder(R.drawable.ic_bot_avatar)
                    error(R.drawable.ic_bot_avatar)
                }
                binding.imageBotAvatar.visibility = View.VISIBLE
            } else {
                binding.imageBotAvatar.visibility = View.GONE
            }
        } else {
            binding.imageBotAvatar.visibility = View.GONE
        }

        // 通话时长格式化
        val duration = metadata.durationSeconds
        val minutes = duration / 60
        val seconds = duration % 60

        // 状态图标和文字
        when (metadata.status) {
            VoiceCallStatus.COMPLETED -> {
                // 通话成功：只显示时长
                binding.imageCallIconBot.setImageResource(R.drawable.ic_phone_completed)
                binding.textCallDurationBot.text = String.format("%02d:%02d", minutes, seconds)
                binding.textCallDurationBot.visibility = View.VISIBLE
                binding.textCallStatusBot.visibility = View.GONE
            }
            VoiceCallStatus.CANCELLED -> {
                // 已取消：只显示状态
                binding.imageCallIconBot.setImageResource(R.drawable.ic_phone_cancelled)
                binding.textCallDurationBot.visibility = View.GONE
                binding.textCallStatusBot.text = "已取消"
                binding.textCallStatusBot.visibility = View.VISIBLE
            }
            VoiceCallStatus.MISSED -> {
                // 未接听：只显示状态
                binding.imageCallIconBot.setImageResource(R.drawable.ic_phone_missed)
                binding.textCallDurationBot.visibility = View.GONE
                binding.textCallStatusBot.text = "未接听"
                binding.textCallStatusBot.visibility = View.VISIBLE
            }
        }
    }
}
