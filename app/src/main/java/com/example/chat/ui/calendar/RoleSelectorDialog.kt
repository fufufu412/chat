package com.example.chat.ui.calendar

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.core.role.BotRole
import java.io.File

/**
 * 现代化的角色选择器弹窗
 */
class RoleSelectorDialog(
    private val context: Context,
    private val roles: List<BotRole>,
    private val selectedRoleId: String?,
    private val onRoleSelected: (BotRole) -> Unit
) {

    private var dialog: Dialog? = null

    fun show() {
        dialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context).inflate(R.layout.dialog_role_selector, null)
            setContentView(view)

            // 设置弹窗宽度为 match_parent，底部显示
            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 角色列表
            val recyclerView = view.findViewById<RecyclerView>(R.id.recyclerRoles)
            recyclerView.layoutManager = LinearLayoutManager(context)
            recyclerView.adapter = RoleAdapter(roles, selectedRoleId) { role ->
                onRoleSelected(role)
                dismiss()
            }

            // 点击外部关闭
            setCanceledOnTouchOutside(true)

            show()
        }
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }

    /**
     * 角色列表适配器
     */
    private class RoleAdapter(
        private val roles: List<BotRole>,
        private val selectedRoleId: String?,
        private val onRoleClick: (BotRole) -> Unit
    ) : RecyclerView.Adapter<RoleAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val imageAvatar: ImageView = view.findViewById(R.id.imageAvatar)
            val textRoleName: TextView = view.findViewById(R.id.textRoleName)
            val textRoleDescription: TextView = view.findViewById(R.id.textRoleDescription)
            val iconSelected: ImageView = view.findViewById(R.id.iconSelected)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_role_selector, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val role = roles[position]
            val isSelected = role.id == selectedRoleId

            // 设置角色名称
            holder.textRoleName.text = role.name

            // 设置角色描述
            if (role.description.isNotBlank()) {
                holder.textRoleDescription.text = role.description
                holder.textRoleDescription.visibility = View.VISIBLE
            } else {
                holder.textRoleDescription.visibility = View.GONE
            }

            // 设置头像
            val avatarPath = role.avatar
            if (!avatarPath.isNullOrEmpty()) {
                holder.imageAvatar.load(File(avatarPath)) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                    transformations(CircleCropTransformation())
                }
            } else {
                holder.imageAvatar.setImageResource(R.drawable.icon)
            }

            // 设置选中状态
            holder.iconSelected.visibility = if (isSelected) View.VISIBLE else View.GONE

            // 选中时高亮角色名称
            holder.textRoleName.setTextColor(
                holder.itemView.context.getColor(
                    if (isSelected) R.color.miku_primary else R.color.miku_text
                )
            )

            // 点击事件
            holder.itemView.setOnClickListener {
                onRoleClick(role)
            }
        }

        override fun getItemCount(): Int = roles.size
    }
}
