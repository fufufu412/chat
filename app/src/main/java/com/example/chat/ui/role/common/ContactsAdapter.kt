package com.example.chat.ui.role.common

import android.app.Dialog
import android.graphics.Outline
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.databinding.ItemContactBinding
import com.example.chat.databinding.ItemContactSectionHeaderBinding
import com.example.chat.infra.cache.ContactItem
import com.example.chat.ui.components.ModernDialogHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ContactsAdapter(
    private val items: List<ContactListItem>,
    private val newsPreview: String? = null,
    private val fitnessPreview: String? = null,
    private val onEditRole: (BotRole) -> Unit,
    private val onDeleteRole: (BotRole) -> Unit,
    private val onRoleClick: (BotRole) -> Unit,
    private val onOfficialAccountClick: (ContactListItem.OfficialAccount) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        // 头像圆角半径（dp）
        private const val AVATAR_CORNER_RADIUS_DP = 8

        // 给 ImageView 应用圆角矩形轮廓（兼容 Coil.load / setImageResource 加载的图）
        private fun applyRoundedRectOutline(view: View) {
            view.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    val radius = AVATAR_CORNER_RADIUS_DP * v.resources.displayMetrics.density
                    outline.setRoundRect(0, 0, v.width, v.height, radius)
                }
            }
            view.clipToOutline = true
        }
    }

    private val viewTypeHeader = 0
    private val viewTypeContact = 1
    private val viewTypeOfficialAccount = 2

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is ContactListItem.SectionHeader -> viewTypeHeader
            is ContactListItem.Contact -> viewTypeContact
            is ContactListItem.OfficialAccount -> viewTypeOfficialAccount
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            viewTypeHeader -> {
                val binding = ItemContactSectionHeaderBinding.inflate(
                    android.view.LayoutInflater.from(parent.context), parent, false
                )
                HeaderViewHolder(binding)
            }
            viewTypeOfficialAccount -> {
                val binding = ItemContactBinding.inflate(
                    android.view.LayoutInflater.from(parent.context), parent, false
                )
                OfficialAccountViewHolder(binding)
            }
            else -> {
                val binding = ItemContactBinding.inflate(
                    android.view.LayoutInflater.from(parent.context), parent, false
                )
                ContactViewHolder(binding)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is ContactListItem.SectionHeader -> (holder as HeaderViewHolder).bind(item)
            is ContactListItem.Contact -> (holder as ContactViewHolder).bind(
                item.contactItem, item.showMessageInfo
            )
            is ContactListItem.OfficialAccount -> (holder as OfficialAccountViewHolder).bind(item)
        }
    }

    override fun getItemCount(): Int = items.size

    fun getPositionForLetter(letter: String): Int {
        return items.indexOfFirst { item ->
            item is ContactListItem.SectionHeader && item.letter == letter
        }
    }

    inner class HeaderViewHolder(
        private val binding: ItemContactSectionHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(header: ContactListItem.SectionHeader) {
            binding.textSectionHeader.text = header.letter
        }
    }

    inner class ContactViewHolder(
        private val binding: ItemContactBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            // 头像显示为圆角矩形
            applyRoundedRectOutline(binding.imageAvatar)
        }

        private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        private var currentRole: BotRole? = null

        fun bind(item: ContactItem, showMessageInfo: Boolean = true) {
            val role = item.role
            currentRole = role
            binding.textContactName.text = role.name

            if (showMessageInfo) {
                val draftText = item.draftText
                if (!draftText.isNullOrBlank()) {
                    binding.textLatestMessage.text = "[草稿] $draftText"
                    binding.textLatestMessage.setTextColor(binding.root.context.getColor(R.color.miku_primary))
                } else if (item.isLatestMessageRevoked) {
                    // 撤回消息显示
                    // Sender 枚举存储为字符串 "USER" 或 "BOT"
                    val revokeText = if (item.latestMessageSender == "USER") {
                        "你撤回了一条消息"
                    } else {
                        "${role.name}撤回了一条消息"
                    }
                    android.util.Log.d("ContactsAdapter", "Revoked message: sender=${item.latestMessageSender}, revokeText=$revokeText")
                    binding.textLatestMessage.text = revokeText
                    binding.textLatestMessage.setTextColor(binding.root.context.getColor(R.color.miku_text_secondary))
                } else {
                    val previewText = when (item.latestMessageType) {
                        "EMOJI" -> "[表情] ${item.latestMessage ?: ""}"
                        "TTS_AUDIO", "TTS_AUDIO_LOADING" -> {
                            val duration = item.latestMessageDuration ?: 0
                            val minutes = duration / 60
                            val seconds = duration % 60
                            "[语音] ${String.format("%02d:%02d", minutes, seconds)}"
                        }
                        else -> item.latestMessage ?: "暂无消息"
                    }
                    binding.textLatestMessage.text = previewText
                    binding.textLatestMessage.setTextColor(binding.root.context.getColor(R.color.miku_text_secondary))
                }
                item.latestMessageTime?.let { timestamp ->
                    binding.textTime.text = formatTime(timestamp)
                } ?: run {
                    binding.textTime.text = ""
                }
            } else {
                binding.textLatestMessage.text = ""
                binding.textTime.text = ""
            }

            val avatarPath = role.avatar
            if (!avatarPath.isNullOrEmpty()) {
                binding.imageAvatar.load(java.io.File(avatarPath)) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
            } else {
                binding.imageAvatar.setImageResource(R.drawable.icon)
            }

            // 隐藏背景操作按钮层（不再使用左滑）
            binding.backgroundActions.visibility = android.view.View.GONE
            binding.foregroundContent.translationX = 0f

            // 点击进入聊天
            binding.foregroundContent.setOnClickListener {
                currentRole?.let { role ->
                    onRoleClick(role)
                }
            }

            // 长按显示操作弹窗
            binding.foregroundContent.setOnLongClickListener {
                currentRole?.let { role ->
                    showRoleActionDialog(role)
                }
                true
            }
        }

        /**
         * 显示角色操作底部弹窗
         */
        private fun showRoleActionDialog(role: BotRole) {
            ModernDialogHelper.showListDialog(
                context = itemView.context,
                title = role.name,
                items = arrayOf("编辑角色", "删除角色"),
                selectedIndex = -1
            ) { position ->
                when (position) {
                    0 -> onEditRole(role)
                    1 -> onDeleteRole(role)
                }
            }
        }

        private fun formatTime(timestamp: Long): String {
            val now = System.currentTimeMillis()
            val diff = now - timestamp
            return when {
                diff < 60000 -> "刚刚"
                diff < 3600000 -> "${diff / 60000}分钟前"
                diff < 86400000 -> timeFormat.format(Date(timestamp))
                else -> SimpleDateFormat("MM/dd", Locale.getDefault()).format(Date(timestamp))
            }
        }
    }

    inner class OfficialAccountViewHolder(
        private val binding: ItemContactBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            // 头像显示为圆角矩形
            applyRoundedRectOutline(binding.imageAvatar)
        }

        fun bind(item: ContactListItem.OfficialAccount) {
            binding.textContactName.text = item.name

            // 根据公众号类型显示不同预览和图标
            when (item.accountType) {
                ContactListItem.AccountType.NEWS -> {
                    if (item.showPreview) {
                        binding.textLatestMessage.text = newsPreview ?: "点击查看详情"
                    } else {
                        binding.textLatestMessage.text = ""
                    }
                    binding.imageAvatar.setImageResource(R.drawable.ic_news_paper)
                }
                ContactListItem.AccountType.FITNESS -> {
                    if (item.showPreview) {
                        binding.textLatestMessage.text = fitnessPreview ?: "点击查看运动数据"
                    } else {
                        binding.textLatestMessage.text = ""
                    }
                    binding.imageAvatar.setImageResource(R.drawable.ic_directions_run)
                }
                ContactListItem.AccountType.AGENT -> {
                    if (item.showPreview) {
                        binding.textLatestMessage.text = "AI Agent 智能体"
                    } else {
                        binding.textLatestMessage.text = ""
                    }
                    binding.imageAvatar.setImageResource(R.drawable.ic_agent)
                }
            }

            binding.backgroundActions.visibility = android.view.View.GONE
            binding.foregroundContent.translationX = 0f

            binding.foregroundContent.setOnClickListener {
                onOfficialAccountClick(item)
            }
        }
    }
}
