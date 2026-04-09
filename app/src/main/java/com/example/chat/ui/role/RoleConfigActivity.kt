package com.example.chat.ui.role

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.core.role.*
import com.example.chat.databinding.ActivityRoleConfigBinding
import com.example.chat.databinding.ItemContactBinding
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.ContactItem
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.ui.settings.ProviderAdapter
import com.example.chat.ui.settings.SettingsActivity
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class RoleConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRoleConfigBinding

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var sessionDao: SessionDao

    @Inject
    lateinit var messageDao: MessageDao

    @Inject
    lateinit var contactCache: ContactCache

    // Avatar picker launcher
    private var pendingAvatarRoleId: String? = null
    private var pendingAvatarPath: String? = null
    private var pendingAvatarImageView: android.widget.ImageView? = null
    private val avatarPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { selectedUri ->
            lifecycleScope.launch {
                val roleId = pendingAvatarRoleId ?: return@launch
                val avatarPath = copyAvatarToInternalStorage(selectedUri)
                if (avatarPath != null) {
                    pendingAvatarPath = avatarPath
                    // Update the dialog's avatar image immediately
                    pendingAvatarImageView?.let { imageView ->
                        imageView.post {
                            imageView.load(java.io.File(avatarPath)) {
                                crossfade(true)
                                placeholder(R.drawable.icon)
                                error(R.drawable.icon)
                            }
                        }
                    }
                    // Update the role's avatar
                    val role = roleManager.getRole(roleId)
                    role?.let {
                        val updatedConfig = RoleConfig(
                            id = it.id,
                            name = it.name,
                            description = it.description,
                            personality = it.personality,
                            promptTemplate = it.promptTemplate,
                            defaultModel = it.defaultModel,
                            avatar = avatarPath,
                            skills = it.skills,
                            mcpServers = it.mcpServers
                        )
                        roleManager.updateRole(roleId, updatedConfig)
                        contactCache.invalidate()
                        loadContacts()
                        Toast.makeText(this@RoleConfigActivity, "头像已更新", Toast.LENGTH_SHORT).show()
                    }
                }
                pendingAvatarRoleId = null
                pendingAvatarImageView = null
            }
        }
    }

    private suspend fun copyAvatarToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val avatarDir = File(filesDir, "avatars")
            if (!avatarDir.exists()) {
                avatarDir.mkdirs()
            }
            val avatarFile = File(avatarDir, "${UUID.randomUUID()}.jpg")
            avatarFile.outputStream().use { outputStream ->
                inputStream.use { inputStream2 ->
                    inputStream2.copyTo(outputStream)
                }
            }
            avatarFile.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRoleConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Show system status bar with dark color
        window.statusBarColor = android.graphics.Color.parseColor("#1a1a1a")
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility and
            android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()

        setupUI()
        loadContacts()
    }

    private fun setupUI() {
        binding.btnAdd.setOnClickListener {
            createNewRole()
        }

        binding.recyclerContacts.layoutManager = LinearLayoutManager(this)

        // 底部导航栏点击事件
        setupBottomNavigation()
    }

    private fun setupBottomNavigation() {
        val bottomNav = binding.bottomNav

        // 信息 Tab
        bottomNav.tabMessage.setOnClickListener {
            switchTab(Tab.MESSAGE)
        }

        // 通讯录 Tab
        bottomNav.tabContacts.setOnClickListener {
            switchTab(Tab.CONTACTS)
        }

        // 我 Tab
        bottomNav.tabMe.setOnClickListener {
            switchTab(Tab.ME)
        }

        // 默认选中信息 Tab
        switchTab(Tab.MESSAGE)
    }

    private enum class Tab {
        MESSAGE, CONTACTS, ME
    }

    private fun switchTab(tab: Tab) {
        val bottomNav = binding.bottomNav
        val mikuPrimary = getColor(R.color.miku_primary)
        val mikuTextSecondary = getColor(R.color.miku_text_secondary)

        // 重置所有 Tab 状态
        bottomNav.iconMessage.setColorFilter(if (tab == Tab.MESSAGE) mikuPrimary else mikuTextSecondary)
        bottomNav.textMessage.setTextColor(if (tab == Tab.MESSAGE) mikuPrimary else mikuTextSecondary)
        bottomNav.iconContacts.setColorFilter(if (tab == Tab.CONTACTS) mikuPrimary else mikuTextSecondary)
        bottomNav.textContacts.setTextColor(if (tab == Tab.CONTACTS) mikuPrimary else mikuTextSecondary)
        bottomNav.iconMe.setColorFilter(if (tab == Tab.ME) mikuPrimary else mikuTextSecondary)
        bottomNav.textMe.setTextColor(if (tab == Tab.ME) mikuPrimary else mikuTextSecondary)

        when (tab) {
            Tab.MESSAGE -> {
                binding.textTitle.text = "信息"
                binding.recyclerContacts.visibility = android.view.View.VISIBLE
                binding.btnAdd.visibility = android.view.View.VISIBLE
            }
            Tab.CONTACTS -> {
                binding.textTitle.text = "通讯录"
                binding.recyclerContacts.visibility = android.view.View.VISIBLE
                binding.btnAdd.visibility = android.view.View.GONE
            }
            Tab.ME -> {
                binding.textTitle.text = "我"
                binding.recyclerContacts.visibility = android.view.View.GONE
                binding.btnAdd.visibility = android.view.View.GONE
                // 跳转到设置页面
                startActivity(Intent(this, SettingsActivity::class.java))
                // 切换回信息 Tab，这样返回时显示信息列表
                switchTab(Tab.MESSAGE)
            }
        }
    }

    private fun loadContacts() {
        // Try to use cached contacts first
        if (contactCache.isCacheValid()) {
            contactCache.getContacts()?.let {
                binding.recyclerContacts.adapter = ContactAdapter(it)
                return
            }
        }

        // Fallback: load from database
        lifecycleScope.launch {
            val roles = roleManager.listRoles()
            val contactItems = roles.map { role ->
                val latestMessage = try {
                    val session = sessionDao.getSessionByRole(role.id)
                    if (session != null) {
                        val messages = messageDao.getRecentMessages(session.id, 50)
                        if (messages.isNotEmpty()) messages.last().content else null
                    } else null
                } catch (e: Exception) {
                    null
                }
                ContactItem(role, latestMessage)
            }
            binding.recyclerContacts.adapter = ContactAdapter(contactItems)
        }
    }

    private fun createNewRole() {
        val newRole = roleManager.createRole(
            RoleConfig(
                name = "新角色",
                description = "",
                personality = Personality(
                    traits = listOf(PersonalityTrait.EMPATHETIC),
                    speakingStyle = SpeakingStyle.FRIENDLY,
                    responseLength = ResponseLength.MEDIUM
                ),
                promptTemplate = "你是一个友好、活泼的AI助手。可以用可爱的方式与用户交流。"
            )
        )
        contactCache.invalidate()
        loadContacts()
        Toast.makeText(this, "已创建新角色: ${newRole.name}", Toast.LENGTH_SHORT).show()
    }

    private fun showRoleOptionsMenu(view: View, role: BotRole) {
        val popup = PopupMenu(this, view)
        popup.menu.add(0, 1, 0, "编辑")
        popup.menu.add(0, 2, 1, "删除")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    showEditRoleDialog(role)
                    true
                }
                2 -> {
                    showDeleteRoleDialog(role)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun showEditRoleDialog(role: BotRole) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_role, null)
        val editName = dialogView.findViewById<TextInputEditText>(R.id.editRoleName)
        val editDescription = dialogView.findViewById<TextInputEditText>(R.id.editRoleDescription)
        val editPromptTemplate = dialogView.findViewById<TextInputEditText>(R.id.editPromptTemplate)
        val imageAvatar = dialogView.findViewById<android.widget.ImageView>(R.id.imageRoleAvatar)
        val btnSelectAvatar = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSelectAvatar)

        editName.setText(role.name)
        editDescription.setText(role.description)
        editPromptTemplate.setText(role.promptTemplate)

        // Load current avatar
        val avatarPath = role.avatar
        if (!avatarPath.isNullOrEmpty()) {
            imageAvatar.load(java.io.File(avatarPath)) {
                crossfade(true)
                placeholder(R.drawable.icon)
                error(R.drawable.icon)
            }
        }

        // Avatar selection button click
        btnSelectAvatar.setOnClickListener {
            pendingAvatarRoleId = role.id
            pendingAvatarImageView = imageAvatar
            avatarPickerLauncher.launch("image/*")
        }

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("编辑角色")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val updatedConfig = RoleConfig(
                    id = role.id,
                    name = editName.text.toString(),
                    description = editDescription.text.toString(),
                    personality = role.personality,
                    promptTemplate = editPromptTemplate.text.toString(),
                    defaultModel = role.defaultModel,
                    avatar = pendingAvatarPath ?: role.avatar,
                    skills = role.skills,
                    mcpServers = role.mcpServers
                )
                roleManager.updateRole(role.id, updatedConfig)
                contactCache.invalidate()
                loadContacts()
                Toast.makeText(this, "角色已保存", Toast.LENGTH_SHORT).show()
                pendingAvatarPath = null
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDeleteRoleDialog(role: BotRole) {
        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("删除角色")
            .setMessage("确定要删除角色 \"${role.name}\" 吗？")
            .setPositiveButton("删除") { _, _ ->
                if (roleManager.deleteRole(role.id)) {
                    contactCache.invalidate()
                    loadContacts()
                    Toast.makeText(this, "角色已删除", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    inner class ContactAdapter(
        private val items: List<ContactItem>
    ) : androidx.recyclerview.widget.RecyclerView.Adapter<ContactAdapter.ViewHolder>() {

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemContactBinding.inflate(layoutInflater, parent, false)
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class ViewHolder(
            private val binding: ItemContactBinding
        ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(binding.root) {

            fun bind(item: ContactItem) {
                val role = item.role
                binding.textContactName.text = role.name
                binding.textLatestMessage.text = item.latestMessage ?: "暂无消息"

                // Load avatar if available, no border/circle transformation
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

                // Click to start chat
                binding.root.setOnClickListener {
                    // Save current role and start chat
                    this@RoleConfigActivity.preferencesStorage.currentRoleId = role.id
                    val intent = Intent(this@RoleConfigActivity, ChatActivity::class.java)
                    startActivity(intent)
                    overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
                    finish() // Finish RoleConfigActivity for smoother transition
                }

                // Long press to show options
                binding.root.setOnLongClickListener {
                    showRoleOptionsMenu(it, role)
                    true
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadContacts()
    }
}