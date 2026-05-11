package com.example.chat.ui.role.common

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.databinding.ItemContactBinding
import com.example.chat.databinding.ItemContactSectionHeaderBinding
import com.example.chat.infra.cache.ContactItem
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

    // 当前展开的 ViewHolder，用于在滑动其他项时关闭
    var currentSwipedHolder: ContactViewHolder? = null

    private val viewTypeHeader = 0
    private val viewTypeContact = 1
    private val viewTypeOfficialAccount = 2

    // 关闭当前展开的项
    fun closeCurrentSwiped() {
        currentSwipedHolder?.resetSwipe()
        currentSwipedHolder = null
    }

    // 设置当前展开的项
    fun setSwipedHolder(holder: ContactViewHolder) {
        if (currentSwipedHolder != null && currentSwipedHolder != holder) {
            currentSwipedHolder?.resetSwipe()
        }
        currentSwipedHolder = holder
    }

    // 清除展开状态
    fun clearSwipedHolder() {
        currentSwipedHolder = null
    }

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

        private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        private val swipeThreshold: Float
        private var isSwipedOpen = false
        private var currentRole: BotRole? = null

        init {
            val density = itemView.context.resources.displayMetrics.density
            swipeThreshold = 160f * density
        }

        fun bind(item: ContactItem, showMessageInfo: Boolean = true) {
            val role = item.role
            currentRole = role
            binding.textContactName.text = role.name

            if (showMessageInfo) {
                val draftText = item.draftText
                if (!draftText.isNullOrBlank()) {
                    binding.textLatestMessage.text = "[草稿] $draftText"
                    binding.textLatestMessage.setTextColor(binding.root.context.getColor(R.color.miku_primary))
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

            resetSwipeInternal()
            setupSwipeGesture()

            binding.btnEdit.setOnClickListener {
                resetSwipe()
                onEditRole(role)
            }

            binding.btnDelete.setOnClickListener {
                resetSwipe()
                onDeleteRole(role)
            }
        }

        // 检查是否处于展开状态
        fun isSwipedOpen(): Boolean = isSwipedOpen

        private fun setupSwipeGesture() {
            var startX = 0f
            var lastX = 0f
            var isDragging = false

            binding.foregroundContent.setOnTouchListener { view, event ->
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        lastX = event.rawX
                        isDragging = false
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val deltaX = event.rawX - lastX
                        lastX = event.rawX

                        if (Math.abs(deltaX) > 3) {
                            isDragging = true
                        }

                        val currentTranslation = binding.foregroundContent.translationX
                        val newTranslation = Math.max(-swipeThreshold, Math.min(0f, currentTranslation + deltaX))
                        binding.foregroundContent.translationX = newTranslation
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        val currentTranslation = binding.foregroundContent.translationX

                        // 降低触发阈值：从 1/2 改为 1/4，更容易触发
                        when {
                            currentTranslation < -swipeThreshold / 4 -> {
                                binding.foregroundContent.animate()
                                    .translationX(-swipeThreshold)
                                    .setDuration(150)
                                    .start()
                                isSwipedOpen = true
                                val recyclerView = itemView.parent as? RecyclerView
                                (recyclerView?.adapter as? ContactsAdapter)?.setSwipedHolder(this)
                            }
                            else -> {
                                resetSwipe()
                            }
                        }

                        if (!isDragging) {
                            if (isSwipedOpen) {
                                resetSwipe()
                            } else {
                                currentRole?.let { role ->
                                    onRoleClick(role)
                                }
                            }
                            view.performClick()
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        // 降低触发阈值
                        if (binding.foregroundContent.translationX < -swipeThreshold / 4) {
                            binding.foregroundContent.animate()
                                .translationX(-swipeThreshold)
                                .setDuration(150)
                                .start()
                            isSwipedOpen = true
                            val recyclerView = itemView.parent as? RecyclerView
                            (recyclerView?.adapter as? ContactsAdapter)?.setSwipedHolder(this)
                        } else {
                            resetSwipe()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        private fun resetSwipeInternal() {
            binding.foregroundContent.translationX = 0f
            isSwipedOpen = false
        }

        fun resetSwipe() {
            binding.foregroundContent.animate()
                .translationX(0f)
                .setDuration(150)
                .start()
            isSwipedOpen = false
            val recyclerView = itemView.parent as? RecyclerView
            (recyclerView?.adapter as? ContactsAdapter)?.clearSwipedHolder()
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
            }

            binding.backgroundActions.visibility = android.view.View.GONE
            binding.foregroundContent.translationX = 0f

            binding.foregroundContent.setOnClickListener {
                onOfficialAccountClick(item)
            }
        }
    }
}
