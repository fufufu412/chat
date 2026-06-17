package com.example.chat.ui.settings.security

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.security.AuthorizationGrantStore
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 已授权工具管理页（全局，不绑角色）。
 *
 * 列出所有未过期的"今天内不再询问"授权，支持单项撤销与一键清空。
 */
class AuthorizationManageActivity : AppCompatActivity() {

    private lateinit var toolbar: MaterialToolbar
    private lateinit var recycler: RecyclerView
    private lateinit var textEmpty: TextView
    private val adapter = Adapter(
        onRevoke = { grant -> AuthorizationGrantStore.revoke(grant.operation, grant.targetPackage) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_authorization_manage)

        toolbar = findViewById(R.id.toolbar)
        recycler = findViewById(R.id.recycler)
        textEmpty = findViewById(R.id.textEmpty)

        toolbar.setNavigationIcon(android.R.drawable.ic_menu_revert)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_clear_all) {
                AuthorizationGrantStore.revokeAll()
                true
            } else false
        }

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        // 观察变更（包括初始值）
        lifecycleScope.launch {
            AuthorizationGrantStore.observe().collectLatest { grants ->
                adapter.submit(grants)
                textEmpty.visibility = if (grants.isEmpty()) View.VISIBLE else View.GONE
                recycler.visibility = if (grants.isEmpty()) View.GONE else View.VISIBLE
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_authorization_manage, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu?): Boolean {
        menu?.findItem(R.id.action_clear_all)?.isVisible = adapter.itemCount > 0
        return super.onPrepareOptionsMenu(menu)
    }

    // ========== Adapter ==========

    private class Adapter(
        private val onRevoke: (AuthorizationGrantStore.Grant) -> Unit
    ) : RecyclerView.Adapter<Adapter.VH>() {

        private val items = mutableListOf<AuthorizationGrantStore.Grant>()
        private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

        fun submit(list: List<AuthorizationGrantStore.Grant>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_authorization_grant, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position], timeFormat, onRevoke)
        }

        override fun getItemCount(): Int = items.size

        class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val image: ImageView = itemView.findViewById(R.id.imageIcon)
            private val title: TextView = itemView.findViewById(R.id.textTitle)
            private val subtitle: TextView = itemView.findViewById(R.id.textSubtitle)
            private val revoke: TextView = itemView.findViewById(R.id.btnRevoke)

            fun bind(
                grant: AuthorizationGrantStore.Grant,
                timeFormat: SimpleDateFormat,
                onRevoke: (AuthorizationGrantStore.Grant) -> Unit
            ) {
                title.text = getOperationTitle(grant.operation)
                val pkgPart = grant.targetPackage?.let { "$it  ·  " } ?: "全部应用  ·  "
                val timeText = "今日 " + timeFormat.format(Date(grant.grantedAt)) + " 授权"
                subtitle.text = pkgPart + timeText
                image.setImageResource(getOperationIcon(grant.operation))
                revoke.setOnClickListener { onRevoke(grant) }
            }

            private fun getOperationTitle(op: DangerousOperation): String = when (op) {
                DangerousOperation.UNINSTALL_APP -> "卸载应用"
                DangerousOperation.LAUNCH_APP -> "启动应用"
                DangerousOperation.OPEN_APP_SETTINGS -> "打开应用设置"
                DangerousOperation.INSTALL_APP -> "安装应用"
                DangerousOperation.QUERY_APP_INFO -> "查询应用信息"
                DangerousOperation.EXECUTE_SHELL -> "执行 Shell 命令"
                DangerousOperation.ACCESS_UI_TREE -> "访问 UI 树"
                DangerousOperation.EXECUTE_TERMUX -> "执行 Bash 命令"
            }

            private fun getOperationIcon(op: DangerousOperation): Int = when (op) {
                DangerousOperation.UNINSTALL_APP -> R.drawable.ic_delete
                DangerousOperation.LAUNCH_APP -> R.drawable.ic_launch
                DangerousOperation.OPEN_APP_SETTINGS -> R.drawable.ic_settings
                DangerousOperation.INSTALL_APP -> R.drawable.ic_install
                DangerousOperation.QUERY_APP_INFO -> R.drawable.ic_info
                DangerousOperation.EXECUTE_SHELL -> R.drawable.ic_info
                DangerousOperation.ACCESS_UI_TREE -> R.drawable.ic_info
                DangerousOperation.EXECUTE_TERMUX -> R.drawable.ic_info
            }
        }
    }
}
