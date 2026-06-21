package com.example.chat.ui.chat.files

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import coil.load
import com.example.chat.R
import com.example.chat.core.role.RoleManager
import com.example.chat.databinding.BottomSheetForwardBinding
import com.example.chat.databinding.ItemForwardContactBinding
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.ui.chat.adapter.AvatarClipHelper
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject

/**
 * 文件转发面板
 *
 * 类似微信的转发联系人选择器，展示非公众号的大模型角色列表。
 * 点击角色后：将文件复制到目标角色目录，跳转到 ChatActivity 自动发送。
 */
@AndroidEntryPoint
class ForwardBottomSheet : BottomSheetDialogFragment() {

    companion object {
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_FILE_NAME = "file_name"

        fun newInstance(filePath: String, fileName: String): ForwardBottomSheet {
            return ForwardBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(EXTRA_FILE_PATH, filePath)
                    putString(EXTRA_FILE_NAME, fileName)
                }
            }
        }
    }

    @Inject
    lateinit var roleManager: RoleManager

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

        val filePath = arguments?.getString(EXTRA_FILE_PATH).orEmpty()
        val fileName = arguments?.getString(EXTRA_FILE_NAME).orEmpty()

        binding.textFileName.text = fileName

        // 获取非公众号角色列表
        val roles = roleManager.listRoles().filter { !it.isOfficialAccount }

        if (roles.isEmpty()) {
            binding.recyclerRoles.visibility = View.GONE
            binding.textEmptyState.visibility = View.VISIBLE
            return
        }

        binding.recyclerRoles.visibility = View.VISIBLE
        binding.textEmptyState.visibility = View.GONE

        binding.recyclerRoles.adapter = ForwardContactAdapter(roles) { role ->
            forwardToRole(role.id, role.name, filePath, fileName)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun forwardToRole(roleId: String, roleName: String, filePath: String, fileName: String) {
        val context = context ?: return

        // 设置目标角色为活跃角色
        roleManager.setActiveRole(roleId)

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
        private val roles: List<com.example.chat.core.role.BotRole>,
        private val onClick: (com.example.chat.core.role.BotRole) -> Unit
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

            fun bind(role: com.example.chat.core.role.BotRole) {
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
