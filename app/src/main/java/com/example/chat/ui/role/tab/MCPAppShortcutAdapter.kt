package com.example.chat.ui.role.tab

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import java.io.File

class MCPAppShortcutAdapter(
    private val shortcuts: List<MCPAppShortcut>,
    private val onShortcutClick: (MCPAppShortcut) -> Unit,
    private val onShortcutLongClick: (MCPAppShortcut) -> Boolean
) : RecyclerView.Adapter<MCPAppShortcutAdapter.ViewHolder>() {

    companion object {
        // 🎨 莫兰迪高级低饱和度色系数组
        val COLORS = arrayOf(
            "#A2B5CD", "#BCB1A7", "#9CA89E", "#D5C2B9",
            "#BAC7BE", "#C2B2B4", "#B5ABB5", "#BDC0BA",
            "#C7C1AD", "#A8B4B4", "#C4B7A6", "#B0A496"
        )
    }

    /** 当前正在启动的 shortcut id，用于显示加载状态 */
    var launchingId: String? = null

    override fun getItemCount() = shortcuts.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val density = parent.context.resources.displayMetrics.density
        val context = parent.context

        val iconSize = (52 * density).toInt()

        // 整体条目改为垂直布局：上面图标，下面文字
        val itemView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(
                (4 * density).toInt(),
                (12 * density).toInt(),
                (4 * density).toInt(),
                (12 * density).toInt()
            )
        }

        // 图标层容器（用来重叠 ImageView 和首字母 TextView）
        val iconContainer = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (8 * density).toInt()
            }
        }

        val iconView = ImageView(context).also { icon ->
            icon.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            icon.scaleType = ImageView.ScaleType.CENTER_CROP
            icon.id = View.generateViewId()
        }
        iconContainer.addView(iconView)

        // 图标内部的"首字母"
        val avatarTextView = TextView(context).also { tv ->
            tv.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            tv.gravity = Gravity.CENTER
            tv.setTextColor(Color.WHITE)
            tv.textSize = 18f
            tv.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            tv.id = View.generateViewId()
        }
        iconContainer.addView(avatarTextView)

        itemView.addView(iconContainer)

        // 图标下方的小程序完整名称标签
        val nameTextView = TextView(context).also { tv ->
            tv.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            tv.gravity = Gravity.CENTER
            tv.setTextColor("#42464D".toColorInt())
            tv.textSize = 12f
            tv.maxLines = 1
            tv.ellipsize = android.text.TextUtils.TruncateAt.END
            tv.setPadding((4 * density).toInt(), 0, (4 * density).toInt(), 0)
            tv.id = View.generateViewId()
        }
        itemView.addView(nameTextView)

        return ViewHolder(itemView, iconContainer, iconView, avatarTextView, nameTextView)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val shortcut = shortcuts[position]

        if (shortcut.iconUri != null) {
            // 有自定义图片图标
            holder.icon.background = null
            Glide.with(holder.icon)
                .load(File(shortcut.iconUri))
                .circleCrop()
                .into(holder.icon)
            holder.avatarText.visibility = View.GONE
        } else {
            // 默认彩色圆形 + 首字母
            val circleDrawable = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(shortcut.iconColor)
            }
            holder.icon.setImageDrawable(null)
            holder.icon.background = circleDrawable

            holder.avatarText.visibility = View.VISIBLE
            holder.avatarText.text = shortcut.name.take(1).uppercase()
        }

        // 设置下方完整的名称
        holder.nameText.text = shortcut.name

        // 点击事件 - 带过渡动画
        holder.itemView.setOnClickListener {
            if (shortcut.id == launchingId) return@setOnClickListener
            // 点击回弹动画
            holder.iconContainer.animate()
                .scaleX(0.82f).scaleY(0.82f).setDuration(80)
                .withEndAction {
                    holder.iconContainer.animate()
                        .scaleX(1f).scaleY(1f).setDuration(80).start()
                }.start()
            onShortcutClick(shortcut)
        }
        holder.itemView.setOnLongClickListener { onShortcutLongClick(shortcut) }
    }

    class ViewHolder(
        view: View,
        val iconContainer: View,
        val icon: ImageView,
        val avatarText: TextView,
        val nameText: TextView
    ) : RecyclerView.ViewHolder(view)
}

// 扩展函数方便内部解析颜色
private fun String.toColorInt(): Int = Color.parseColor(this)
