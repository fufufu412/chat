package com.example.chat.ui.chat.files

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import coil.load
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.databinding.BottomSheetForwardBinding
import com.example.chat.databinding.ItemForwardContactBinding
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.ui.chat.adapter.AvatarClipHelper
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import java.io.File

/**
 * 文件转发面板
 *
 * 类似微信的转发联系人选择器，展示非公众号的大模型角色列表。
 * 点击角色后：跳转到 ChatActivity 并携带转发文件信息，自动发送文件消息。
 */
class ForwardBottomSheet : BottomSheetDialogFragment() {

    companion object {
        private const val ARG_FILE_PATH = "file_path"
        private const val ARG_FILE_NAME = "file_name"

        fun newInstance(filePath: String, fileName: String): ForwardBottomSheet {
            return ForwardBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_FILE_PATH, filePath)
                    putString(ARG_FILE_NAME, fileName)
                }
            }
        }
    }

    /** 角色列表由调用方注入 */
    var roles: List<BotRole> = emptyList()

    private var _binding: BottomSheetForwardBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetForwardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val filePath = arguments?.getString(ARG_FILE_PATH).orEmpty()
        val fileName = arguments?.getString(ARG_FILE_NAME).orEmpty()

        binding.textFileName.text = fileName

        if (roles.isEmpty()) {
            binding.recyclerRoles.visibility = View.GONE
            binding.textEmptyState.visibility = View.VISIBLE
            return
        }

        binding.recyclerRoles.visibility = View.VISIBLE
        binding.textEmptyState.visibility = View.GONE

        binding.recyclerRoles.adapter = ForwardContactAdapter(roles) { role ->
            forwardToRole(role.id, filePath, fileName)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun forwardToRole(roleId: String, filePath: String, fileName: String) {
        val context = context ?: return

        // 跳转到 ChatActivity 并携带转发文件信息
        val intent = Intent(context, ChatActivity::class.java).apply {
            putExtra(ChatActivity.EXTRA_ROLE_ID, roleId)
            putExtra(ChatActivity.EXTRA_FORWARD_FILE_PATH, filePath)
            putExtra(ChatActivity.EXTRA_FORWARD_FILE_NAME, fileName)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)

        dismiss()
    }

    /**
     * 转发联系人列表适配器
     */
    private class ForwardContactAdapter(
        private val roles: List<BotRole>,
        private val onClick: (BotRole) -> Unit
    ) : androidx.recyclerview.widget.RecyclerView.Adapter<ForwardContactAdapter.ViewHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemForwardContactBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(roles[position])
        }

        override fun getItemCount() = roles.size

        inner class ViewHolder(
            private val binding: ItemForwardContactBinding
        ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(binding.root) {

            init {
                AvatarClipHelper.applyRoundedRectClip(binding.imageAvatar)
            }

            fun bind(role: BotRole) {
                binding.textRoleName.text = role.name

                val avatarPath = role.avatar
                if (!avatarPath.isNullOrEmpty()) {
                    binding.imageAvatar.load(File(avatarPath)) {
                        crossfade(true)
                        placeholder(R.drawable.icon)
                        error(R.drawable.icon)
                    }
                } else {
                    binding.imageAvatar.setImageResource(R.drawable.icon)
                }

                binding.root.setOnClickListener { onClick(role) }
            }
        }
    }
}
