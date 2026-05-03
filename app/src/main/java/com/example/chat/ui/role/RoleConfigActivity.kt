package com.example.chat.ui.role

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.core.personality.model.Personality
import com.example.chat.core.personality.model.PersonalityTrait
import com.example.chat.core.role.*
import com.example.chat.databinding.ActivityRoleConfigBinding
import com.example.chat.databinding.ItemContactBinding
import com.example.chat.databinding.ItemContactSectionHeaderBinding
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.ContactItem
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.ui.moments.MomentsAdapter
import com.example.chat.ui.moments.MomentsItem
import com.example.chat.ui.official.OfficialAccountChatActivity
import com.example.chat.ui.settings.ProviderAdapter
import com.example.chat.ui.settings.SettingsActivity
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import androidx.core.view.isEmpty

// 通讯录混合列表项
sealed class ContactListItem {
    data class SectionHeader(val letter: String) : ContactListItem()
    data class Contact(val contactItem: ContactItem, val showMessageInfo: Boolean = true) : ContactListItem()
    data class OfficialAccount(val name: String, val avatar: String?, val roleId: String, val showPreview: Boolean = true) : ContactListItem()
}

@AndroidEntryPoint
class RoleConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRoleConfigBinding

    // 标记是否正在刷新，避免重复触发
    private var isRefreshing = false

    // 缓存的公众号列表，避免重复创建
    private var cachedOfficialAccounts: List<ContactListItem.OfficialAccount>? = null

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var secureStorage: SecureStorage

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
                        loadContactsForMessage()
                        Toast.makeText(this@RoleConfigActivity, "头像已更新", Toast.LENGTH_SHORT).show()
                    }
                }
                pendingAvatarRoleId = null
                pendingAvatarImageView = null
            }
        }
    }

    // 朋友圈背景图选择器
    private val backgroundPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { selectedUri ->
            lifecycleScope.launch {
                val backgroundPath = copyBackgroundToInternalStorage(selectedUri)
                if (backgroundPath != null) {
                    secureStorage.momentsBackgroundImage = backgroundPath
                    // 背景图现在由 RecyclerView Header 管理，下次切换到朋友圈 Tab 时会自动更新
                }
            }
        }
    }

    private suspend fun copyBackgroundToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val backgroundDir = File(filesDir, "moments")
            if (!backgroundDir.exists()) {
                backgroundDir.mkdirs()
            }
            val backgroundFile = File(backgroundDir, "${UUID.randomUUID()}.jpg")
            backgroundFile.outputStream().use { outputStream ->
                inputStream.use { inputStream2 ->
                    inputStream2.copyTo(outputStream)
                }
            }
            backgroundFile.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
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

        setupUI()
        loadContactsForMessage()
    }

    private fun setupUI() {
        binding.btnAdd.setOnClickListener {
            createNewRole()
        }

        // 相机按钮 - 发布朋友圈
        binding.iconCamera.setOnClickListener {
            val intent = Intent(this, com.example.chat.ui.moments.PublishMomentsActivity::class.java)
            startActivity(intent)
        }

        binding.recyclerContacts.layoutManager = LinearLayoutManager(this)

        // RecyclerView 触摸监听 - 点击空白区域关闭展开项
        binding.recyclerContacts.addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
                // 当手指按下时，检查是否点击在列表项之外
                if (e.action == android.view.MotionEvent.ACTION_DOWN) {
                    val childView = rv.findChildViewUnder(e.x, e.y)
                    if (childView == null) {
                        // 点击了空白区域，关闭展开项
                        (rv.adapter as? ContactsAdapter)?.closeCurrentSwiped()
                    }
                }
                return false
            }

            override fun onTouchEvent(rv: RecyclerView, e: android.view.MotionEvent) {}

            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
        })

        // 初始化侧边栏
        setupSidebar()

        // 底部导航栏点击事件
        setupBottomNavigation()
    }

    private fun setupSidebar() {
        // 直接使用 binding
        val sidebarContainer = binding.sidebarContainer ?: run {
            android.util.Log.e("RoleConfigActivity", "sidebarContainer not found")
            return
        }

        // 清空容器
        sidebarContainer.removeAllViews()

        val letters = listOf("A", "B", "C", "D", "E", "F", "G", "H", "I",
                            "J", "K", "L", "M", "N", "O", "P", "Q", "R",
                            "S", "T", "U", "V", "W", "X", "Y", "Z", "#")

        for (letter in letters) {
            val textView = TextView(this).apply {
                this.text = letter
                textSize = 12f
                setTextColor(getColor(R.color.miku_text))
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    0,
                    1f
                )
            }
            sidebarContainer.addView(textView)
        }

        // 在容器上设置触摸监听器
        sidebarContainer.setOnTouchListener { _, event ->
            handleSidebarTouch(event.y, event.action)
            true
        }
    }

    private fun handleSidebarTouch(y: Float, action: Int) {
        val sidebarContainer = binding.sidebarContainer ?: return
        if (action == android.view.MotionEvent.ACTION_DOWN || action == android.view.MotionEvent.ACTION_MOVE || action == android.view.MotionEvent.ACTION_HOVER_MOVE) {
            if (sidebarContainer.isEmpty()) return
            val itemHeight = sidebarContainer.height.toFloat() / sidebarContainer.childCount
            if (itemHeight <= 0) return
            val index = (y / itemHeight).toInt().coerceIn(0, sidebarContainer.childCount - 1)
            val letter = (sidebarContainer.getChildAt(index) as? TextView)?.text?.toString() ?: return

            // 滚动到对应字母的位置
            scrollToLetter(letter)

            // 高亮当前字母
            for (i in 0 until sidebarContainer.childCount) {
                (sidebarContainer.getChildAt(i) as? TextView)?.setTextColor(
                    if (i == index) getColor(R.color.miku_primary) else getColor(R.color.miku_text_secondary)
                )
            }
        }
    }

    private fun scrollToLetter(letter: String) {
        val adapter = binding.recyclerContacts.adapter as? ContactsAdapter ?: return
        val position = adapter.getPositionForLetter(letter)
        if (position >= 0) {
            (binding.recyclerContacts.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(position, 0)
        }
    }

    private fun setupMeContent() {
        val meBinding = binding.meContent

        // 加载用户头像
        val userAvatarPath = preferencesStorage.userAvatarPath
        if (!userAvatarPath.isNullOrEmpty()) {
            meBinding.imageUserAvatar.load(java.io.File(userAvatarPath)) {
                crossfade(true)
                placeholder(R.drawable.icon)
                error(R.drawable.icon)
            }
        }

        // 加载用户昵称
        meBinding.textUserName.text = preferencesStorage.userNickname ?: "用户"

        // 用户信息区域点击，跳转到个人信息配置
        meBinding.userInfoContainer.setOnClickListener {
            startActivity(Intent(this, com.example.chat.ui.user.UserProfileActivity::class.java))
        }

        // 日历
        meBinding.menuCalendar.setOnClickListener {
            startActivity(Intent(this, com.example.chat.ui.calendar.CalendarActivity::class.java))
        }

        // 定时任务
        meBinding.menuTimer.setOnClickListener {
            startActivity(Intent(this, com.example.chat.ui.task.TaskRuleListActivity::class.java))
        }

        // 行程管理
        meBinding.menuItinerary.setOnClickListener {
            startActivity(Intent(this, com.example.chat.ui.calendar.ItineraryActivity::class.java))
        }

        // AI今日行程
        meBinding.menuAIDailyItinerary.setOnClickListener {
            startActivity(Intent(this, com.example.chat.ui.calendar.AIDailyItineraryActivity::class.java))
        }

        // 设置
        meBinding.menuSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun setupMomentsContent() {
        val momentsBinding = binding.momentsContent
        val recyclerMoments = momentsBinding.recyclerMoments

        // 获取用户信息
        val userNickname = preferencesStorage.userNickname ?: "我"
        val userAvatar = preferencesStorage.userAvatarPath
        val backgroundImage = secureStorage.momentsBackgroundImage

        recyclerMoments.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)

        // 加载朋友圈数据（包含 Header，Header 会随内容滚动）
        val items = buildMomentsData(userNickname, userAvatar, backgroundImage)
        recyclerMoments.adapter = MomentsAdapter(
            items,
            onHeaderBackgroundClick = { backgroundPickerLauncher.launch("image/*") },
            onLikeClick = { post -> Toast.makeText(this, "点赞功能待实现", Toast.LENGTH_SHORT).show() },
            onCommentClick = { post -> Toast.makeText(this, "评论功能待实现", Toast.LENGTH_SHORT).show() }
        )
    }

    private fun buildMomentsData(nickname: String, avatar: String?, backgroundImage: String?): List<MomentsItem> {
        val items = mutableListOf<MomentsItem>()

        // 添加头部（随内容滚动）
        items.add(MomentsItem.Header(
            backgroundImage = backgroundImage,
            avatar = avatar,
            nickname = nickname
        ))

        // 模拟朋友圈帖子数据
        items.add(MomentsItem.Post(
            id = "1",
            userId = "user1",
            userName = "张三",
            userAvatar = null,
            content = "今天天气真好！出门散散步，感受春天的气息。",
            images = listOf(
                "https://picsum.photos/200/200?random=1",
                "https://picsum.photos/200/200?random=2",
                "https://picsum.photos/200/200?random=3"
            ),
            timestamp = System.currentTimeMillis() - 300000,
            likes = listOf("李四", "王五"),
            comments = listOf(
                MomentsItem.Comment("c1", "user2", "李四", "天气确实不错！", 0),
                MomentsItem.Comment("c2", "user3", "王五", "春天来了", 0)
            )
        ))

        items.add(MomentsItem.Post(
            id = "2",
            userId = "user2",
            userName = "李四",
            userAvatar = null,
            content = "分享一组美食图片，看着都饿了！",
            images = listOf(
                "https://picsum.photos/200/200?random=4",
                "https://picsum.photos/200/200?random=5"
            ),
            timestamp = System.currentTimeMillis() - 3600000,
            likes = listOf("张三"),
            comments = listOf(
                MomentsItem.Comment("c3", "user1", "张三", "看着好想吃啊", 0)
            )
        ))

        items.add(MomentsItem.Post(
            id = "3",
            userId = "user3",
            userName = "王五",
            userAvatar = null,
            content = "周末愉快！看了场电影，很不错推荐给大家。",
            images = emptyList(),
            video = "https://example.com/video.mp4",
            videoThumbnail = "https://picsum.photos/200/150?random=6",
            timestamp = System.currentTimeMillis() - 86400000,
            likes = emptyList(),
            comments = emptyList()
        ))

        return items
    }

    private fun showClearChatDialog() {
        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("清除聊天")
            .setMessage("确定要清除所有聊天记录吗？此操作不可恢复。")
            .setPositiveButton("清除") { _, _ ->
                Toast.makeText(this, "功能待实现", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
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

        // 朋友圈 Tab
        bottomNav.tabMoments.setOnClickListener {
            switchTab(Tab.MOMENTS)
        }

        // 我 Tab
        bottomNav.tabMe.setOnClickListener {
            switchTab(Tab.ME)
        }

        // 默认选中信息 Tab
        switchTab(Tab.MESSAGE)
    }

    private enum class Tab {
        MESSAGE, CONTACTS, MOMENTS, ME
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
        bottomNav.iconMoments.setColorFilter(if (tab == Tab.MOMENTS) mikuPrimary else mikuTextSecondary)
        bottomNav.textMoments.setTextColor(if (tab == Tab.MOMENTS) mikuPrimary else mikuTextSecondary)
        bottomNav.iconMe.setColorFilter(if (tab == Tab.ME) mikuPrimary else mikuTextSecondary)
        bottomNav.textMe.setTextColor(if (tab == Tab.ME) mikuPrimary else mikuTextSecondary)

        when (tab) {
            Tab.MESSAGE -> {
                binding.textTitle.text = "信息"
                binding.recyclerContacts.visibility = android.view.View.VISIBLE
                binding.btnAdd.visibility = android.view.View.VISIBLE
                binding.iconCamera.visibility = android.view.View.GONE
                binding.sidebarContainer.visibility = android.view.View.GONE
                binding.meContent.root.visibility = android.view.View.GONE
                binding.momentsContent.root.visibility = android.view.View.GONE
                loadContactsForMessage()
            }
            Tab.CONTACTS -> {
                binding.textTitle.text = "通讯录"
                binding.recyclerContacts.visibility = android.view.View.VISIBLE
                binding.btnAdd.visibility = android.view.View.GONE
                binding.iconCamera.visibility = android.view.View.GONE
                binding.sidebarContainer.visibility = android.view.View.VISIBLE
                binding.meContent.root.visibility = android.view.View.GONE
                binding.momentsContent.root.visibility = android.view.View.GONE
                setupSidebar() // 确保侧边栏正确初始化
                loadContactsForContacts()
            }
            Tab.MOMENTS -> {
                binding.textTitle.text = "朋友圈"
                binding.recyclerContacts.visibility = android.view.View.GONE
                binding.btnAdd.visibility = android.view.View.GONE
                binding.iconCamera.visibility = android.view.View.VISIBLE
                binding.sidebarContainer.visibility = android.view.View.GONE
                binding.meContent.root.visibility = android.view.View.GONE
                binding.momentsContent.root.visibility = android.view.View.VISIBLE
                setupMomentsContent()
            }
            Tab.ME -> {
                binding.textTitle.text = "我"
                binding.recyclerContacts.visibility = android.view.View.GONE
                binding.btnAdd.visibility = android.view.View.GONE
                binding.iconCamera.visibility = android.view.View.GONE
                binding.sidebarContainer.visibility = android.view.View.GONE
                binding.meContent.root.visibility = android.view.View.VISIBLE
                binding.momentsContent.root.visibility = android.view.View.GONE
                setupMeContent()
            }
        }
    }

    // 信息界面 - 不排序，每次从数据库读取最新数据
    private fun loadContactsForMessage() {
        lifecycleScope.launch {
            // 获取公众号
            val officialAccounts = getOfficialAccounts()

            // 普通角色 = 所有角色 - 公众号角色
            val officialIds = officialAccounts.map { it.roleId }.toSet()
            val normalRoles = roleManager.listRoles().filter { it.id !in officialIds }

            // 每次从数据库读取最新数据，不使用缓存
            val contactItems = withContext(Dispatchers.IO) {
                normalRoles.map { role ->
                    val session = sessionDao.getSessionByRole(role.id)
                    val latestMsg = try {
                        if (session != null) {
                            val messages = messageDao.getRecentMessages(session.id, 50)
                            messages.maxByOrNull { it.timestamp }
                        } else null
                    } catch (e: Exception) {
                        null
                    }
                    // 获取草稿
                    val draftText = try {
                        if (session != null) {
                            sessionDao.getDraft(session.id)
                        } else null
                    } catch (e: Exception) {
                        null
                    }
                    ContactItem(role, latestMsg?.content, latestMsg?.timestamp, latestMsg?.type, draftText)
                }
            }
            val sortedList = buildMessageContactList(contactItems, officialAccounts)
            binding.recyclerContacts.adapter = ContactsAdapter(sortedList)
        }
    }

    private fun buildMessageContactList(contacts: List<ContactItem>, officialAccounts: List<ContactListItem.OfficialAccount>): List<ContactListItem> {
        val result = mutableListOf<ContactListItem>()
        // 添加公众号在最前面
        result.addAll(officialAccounts)
        // 普通联系人按最新消息时间降序排列（最新的在最上面）
        val sortedContacts = contacts.sortedByDescending { it.latestMessageTime ?: 0L }
        result.addAll(sortedContacts.map { ContactListItem.Contact(it) })
        return result
    }

    // 通讯录界面 - 按首字母排序，显示A-Z分类
    private fun loadContactsForContacts() {
        lifecycleScope.launch {
            // 获取或创建公众号（通讯录不显示预览）
            val officialAccounts = getOfficialAccounts().map { it.copy(showPreview = false) }

            // 使缓存失效，确保过滤掉旧的公众号数据
            contactCache.invalidate()

            if (contactCache.isCacheValid()) {
                contactCache.getContacts()?.let {
                    // 从缓存中过滤掉公众号，通讯录不显示消息信息
                    val filteredContacts = it.filter { contact ->
                        !contact.role.isOfficialAccount
                    }.map { contact ->
                        ContactListItem.Contact(ContactItem(contact.role, null, null), showMessageInfo = false)
                    }
                    val sortedList = buildSortedContactList(filteredContacts, officialAccounts)
                    binding.recyclerContacts.adapter = ContactsAdapter(sortedList)
                    return@launch
                }
            }

            // 普通角色 = 所有角色 - 公众号角色
            val officialIds = officialAccounts.map { it.roleId }.toSet()
            val normalRoles = roleManager.listRoles().filter { it.id !in officialIds }

            // 通讯录不显示最新消息和时间
            val contactItems = normalRoles.map { role ->
                ContactListItem.Contact(ContactItem(role, null, null), showMessageInfo = false)
            }
            val sortedList = buildSortedContactList(contactItems, officialAccounts)
            binding.recyclerContacts.adapter = ContactsAdapter(sortedList)
        }
    }

    // 获取或创建公众号
    private suspend fun getOfficialAccounts(): List<ContactListItem.OfficialAccount> {
        // 返回缓存的公众号列表
        cachedOfficialAccounts?.let { return it }

        val officialAccounts = mutableListOf<ContactListItem.OfficialAccount>()

        // 新闻公众号
        var newsRole = roleManager.listRoles().find { it.name == "新闻" && it.isOfficialAccount }

        // 如果存在同名角色但不是公众号，先删除
        val existingNonOfficial = roleManager.listRoles().find { it.name == "新闻" && !it.isOfficialAccount }
        if (existingNonOfficial != null) {
            roleManager.deleteRole(existingNonOfficial.id)
        }

        if (newsRole == null) {
            // 创建新闻公众号
            newsRole = roleManager.createRole(
                RoleConfig(
                    name = "新闻",
                    description = "新闻资讯公众号",
                    personality = Personality(
                        traits = listOf(PersonalityTrait.ANALYTICAL),
                        speakingStyle = SpeakingStyle.FORMAL,
                        responseLength = ResponseLength.MEDIUM
                    ),
                    promptTemplate = "你是一个专业的新闻资讯公众号，提供最新的新闻资讯。",
                    isOfficialAccount = true
                )
            )
        }
        officialAccounts.add(ContactListItem.OfficialAccount("新闻", newsRole.avatar, newsRole.id))

        // 缓存公众号列表
        cachedOfficialAccounts = officialAccounts
        return officialAccounts
    }

    private fun buildSortedContactList(contacts: List<ContactListItem.Contact>, officialAccounts: List<ContactListItem.OfficialAccount> = emptyList()): List<ContactListItem> {
        val result = mutableListOf<ContactListItem>()

        // 添加公众号分类（显示在最顶部）
        if (officialAccounts.isNotEmpty()) {
            result.add(ContactListItem.SectionHeader("公众号"))
            result.addAll(officialAccounts)
        }

        // 按首字母排序
        val sorted = contacts.sortedBy { contact ->
            val firstChar = contact.contactItem.role.name.firstOrNull()?.uppercaseChar() ?: '#'
            if (firstChar.isLetter()) firstChar.toString() else "#"
        }

        var currentLetter: String? = null

        for (contact in sorted) {
            val firstChar = contact.contactItem.role.name.firstOrNull()?.uppercaseChar() ?: '#'
            val letter = if (firstChar.isLetter()) firstChar.toString() else "#"

            if (letter != currentLetter) {
                result.add(ContactListItem.SectionHeader(letter))
                currentLetter = letter
            }
            result.add(contact)
        }

        return result
    }

    private fun createNewRole() {
        // 跳转到新的结构化配置界面创建角色
        val intent = Intent(this, RolePersonalityConfigActivity::class.java)
        startActivity(intent)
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
        // 跳转到新的结构化配置界面
        val intent = Intent(this, RolePersonalityConfigActivity::class.java)
        intent.putExtra("role_id", role.id)
        startActivity(intent)
    }

    private fun showDeleteRoleDialog(role: BotRole) {
        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("删除角色")
            .setMessage("确定要删除角色 \"${role.name}\" 吗？")
            .setPositiveButton("删除") { _, _ ->
                if (roleManager.deleteRole(role.id)) {
                    contactCache.invalidate()
                    loadContactsForMessage()
                    Toast.makeText(this, "角色已删除", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // 当前展开的 ViewHolder，用于在滑动其他项时关闭
    private var currentSwipedHolder: ContactsAdapter.ContactViewHolder? = null

    inner class ContactsAdapter(
        private val items: List<ContactListItem>
    ) : androidx.recyclerview.widget.RecyclerView.Adapter<RecyclerView.ViewHolder>() {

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

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                viewTypeHeader -> {
                    val binding = ItemContactSectionHeaderBinding.inflate(layoutInflater, parent, false)
                    HeaderViewHolder(binding)
                }
                viewTypeOfficialAccount -> {
                    val binding = ItemContactBinding.inflate(layoutInflater, parent, false)
                    OfficialAccountViewHolder(binding)
                }
                else -> {
                    val binding = ItemContactBinding.inflate(layoutInflater, parent, false)
                    ContactViewHolder(binding)
                }
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is ContactListItem.SectionHeader -> (holder as HeaderViewHolder).bind(item)
                is ContactListItem.Contact -> (holder as ContactViewHolder).bind(item.contactItem, item.showMessageInfo)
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
            private val swipeThreshold: Float  // 滑动阈值（编辑+删除各80dp）
            private var isSwipedOpen = false
            private var currentRole: BotRole? = null

            init {
                // 将 160dp 转换为像素
                val density = itemView.context.resources.displayMetrics.density
                swipeThreshold = 160f * density
            }

            fun bind(item: ContactItem, showMessageInfo: Boolean = true) {
                val role = item.role
                currentRole = role
                binding.textContactName.text = role.name

                if (showMessageInfo) {
                    // 优先显示草稿，类似微信的行为
                    val draftText = item.draftText
                    if (!draftText.isNullOrBlank()) {
                        // 有草稿时显示草稿预览（带"草稿"前缀）
                        binding.textLatestMessage.text = "[草稿] $draftText"
                        binding.textLatestMessage.setTextColor(binding.root.context.getColor(R.color.miku_primary))
                    } else {
                        // 无草稿时显示最新消息
                        val previewText = when (item.latestMessageType) {
                            "EMOJI" -> "[表情] ${item.latestMessage ?: ""}"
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

                // 重置滑动状态
                resetSwipeInternal()

                // 设置滑动监听
                setupSwipeGesture()

                // 编辑按钮点击
                binding.btnEdit.setOnClickListener {
                    resetSwipe()
                    showEditRoleDialog(role)
                }

                // 删除按钮点击
                binding.btnDelete.setOnClickListener {
                    resetSwipe()
                    showDeleteRoleDialog(role)
                }
            }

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

                            if (Math.abs(deltaX) > 5) {
                                isDragging = true
                            }

                            // 计算新的位置
                            val currentTranslation = binding.foregroundContent.translationX
                            val newTranslation = Math.max(-swipeThreshold, Math.min(0f, currentTranslation + deltaX))

                            binding.foregroundContent.translationX = newTranslation
                            true
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            val currentTranslation = binding.foregroundContent.translationX

                            // 根据最终位置决定状态
                            when {
                                // 向左滑超过一半阈值，展开
                                currentTranslation < -swipeThreshold / 2 -> {
                                    binding.foregroundContent.animate()
                                        .translationX(-swipeThreshold)
                                        .setDuration(150)
                                        .start()
                                    isSwipedOpen = true
                                    // 通知 Adapter 当前项展开
                                    val recyclerView = itemView.parent as? RecyclerView
                                    (recyclerView?.adapter as? ContactsAdapter)?.setSwipedHolder(this)
                                }
                                // 向右滑或位置不够，收起
                                else -> {
                                    resetSwipe()
                                }
                            }

                            // 如果没有拖动，处理点击事件
                            if (!isDragging) {
                                if (isSwipedOpen) {
                                    resetSwipe()
                                } else {
                                    // 进入聊天
                                    currentRole?.let { role ->
                                        roleManager.setActiveRole(role.id)
                                        val intent = Intent(this@RoleConfigActivity, ChatActivity::class.java)
                                        startActivity(intent)
                                        overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
                                        binding.root.postDelayed({
                                            finish()
                                        }, 100)
                                    }
                                }
                            }
                            true
                        }
                        android.view.MotionEvent.ACTION_CANCEL -> {
                            // 取消时，根据当前位置决定状态
                            if (binding.foregroundContent.translationX < -swipeThreshold / 2) {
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

            // 内部重置方法，不通知 Adapter
            private fun resetSwipeInternal() {
                binding.foregroundContent.translationX = 0f
                isSwipedOpen = false
            }

            // 公开的重置方法，供 Adapter 调用
            fun resetSwipe() {
                binding.foregroundContent.animate()
                    .translationX(0f)
                    .setDuration(150)
                    .start()
                isSwipedOpen = false
                // 通过 parent 获取 RecyclerView 的 adapter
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

                // 仅在信息界面显示最新新闻预览
                if (item.showPreview) {
                    val preview = preferencesStorage.latestNewsPreview
                    binding.textLatestMessage.text = preview ?: "点击查看详情"
                } else {
                    binding.textLatestMessage.text = ""
                }

                // 使用折角纸片图标
                binding.imageAvatar.setImageResource(R.drawable.ic_news_paper)

                // 隐藏操作按钮（公众号不可编辑删除）
                binding.backgroundActions.visibility = android.view.View.GONE
                binding.foregroundContent.translationX = 0f

                // Click to open official account chat
                binding.foregroundContent.setOnClickListener {
                    val intent = Intent(this@RoleConfigActivity, OfficialAccountChatActivity::class.java)
                    intent.putExtra("role_id", item.roleId)
                    intent.putExtra("role_name", item.name)
                    startActivity(intent)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (isRefreshing) return
        isRefreshing = true

        // 强制重新加载当前 Tab 的数据
        if (binding.recyclerContacts.visibility == android.view.View.VISIBLE) {
            if (binding.sidebarContainer.visibility == android.view.View.VISIBLE) {
                loadContactsForContacts()
            } else {
                loadContactsForMessage()
            }
        }
        // 如果是"我"界面，返回时刷新用户信息
        if (binding.meContent.root.visibility == android.view.View.VISIBLE) {
            setupMeContent()
        }

        // 重置标志
        binding.root.postDelayed({ isRefreshing = false }, 500)
    }
}