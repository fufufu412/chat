package com.example.chat.ui.role.tab

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.toColorInt
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.example.chat.R
import com.example.chat.core.personality.model.Personality
import com.example.chat.core.personality.model.PersonalityTrait
import com.example.chat.core.role.*
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.ContactItem
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.utils.NewsUtils
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.ui.official.fitness.FitnessAccountChatActivity
import com.example.chat.ui.official.fitness.FitnessService
import com.example.chat.ui.official.news.OfficialAccountChatActivity
import com.example.chat.ui.role.common.ContactListItem
import com.example.chat.ui.role.common.ContactsAdapter
import com.example.chat.ui.role.config.RolePersonalityConfigActivity
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class MessageListFragment : Fragment() {

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var sessionDao: SessionDao

    @Inject
    lateinit var messageDao: MessageDao

    @Inject
    lateinit var contactCache: ContactCache

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var fitnessService: FitnessService

    @Inject
    lateinit var gson: Gson

    private lateinit var swipeRefreshLayout: SwipeRefreshLayout
    private lateinit var recyclerView: RecyclerView
    private var cachedOfficialAccounts: List<ContactListItem.OfficialAccount>? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        // 创建 SwipeRefreshLayout 作为根容器
        swipeRefreshLayout = SwipeRefreshLayout(requireContext()).apply {
            // 创建 RecyclerView
            recyclerView = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context)
                setPadding(0, 16, 0, 16)
                clipToPadding = false
                setBackgroundColor("#fdfdfd".toColorInt())
            }
            // 设置刷新指示器颜色
            setColorSchemeResources(
                R.color.primary,
                R.color.secondary,
                R.color.accent
            )
            addView(recyclerView)
        }
        return swipeRefreshLayout
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // 设置下拉刷新监听
        swipeRefreshLayout.setOnRefreshListener {
            onRefresh()
        }

        loadContactsForMessage()
    }

    /**
     * 下拉刷新回调
     */
    private fun onRefresh() {
        lifecycleScope.launch {
            try {
                // 并行执行：刷新联系人列表 + 获取新闻 + 获取健康数据
                val newsResult = withContext(Dispatchers.IO) {
                    NewsUtils.getLatestNews()
                }

                val fitnessResult = withContext(Dispatchers.IO) {
                    fitnessService.getTodayFitnessData()
                }

                // 更新新闻预览
                if (newsResult.isSuccess) {
                    val newsList = newsResult.getOrNull()
                    if (!newsList.isNullOrEmpty()) {
                        val firstNews = newsList.first()
                        preferencesStorage.latestNewsPreview = "${firstNews.title} - ${firstNews.source}"
                        Log.d("MessageListFragment", "刷新获取到 ${newsList.size} 条新闻")
                    }
                }

                // 更新健康数据预览
                if (fitnessResult.isSuccess) {
                    val fitnessData = fitnessResult.getOrNull()
                    if (fitnessData != null) {
                        val preview = "今日 ${fitnessData.steps} 步，消耗 ${fitnessData.calories} 卡"
                        preferencesStorage.latestFitnessPreview = preview
                        Log.d("MessageListFragment", "刷新获取到健康数据: ${fitnessData.steps} 步")
                    }
                }

                // 刷新联系人列表
                loadContactsForMessageInternal()
            } catch (e: Exception) {
                Log.e("MessageListFragment", "刷新失败", e)
            } finally {
                swipeRefreshLayout.isRefreshing = false
            }
        }
    }

    fun refresh() {
        loadContactsForMessage()
    }

    private fun loadContactsForMessage() {
        lifecycleScope.launch {
            loadContactsForMessageInternal()
        }
    }

    private suspend fun loadContactsForMessageInternal() {
        val officialAccounts = getOfficialAccounts()
        val officialIds = officialAccounts.map { it.roleId }.toSet()
        val normalRoles = roleManager.listRoles().filter { it.id !in officialIds }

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
                val draftText = try {
                    if (session != null) {
                        sessionDao.getDraft(session.id)
                    } else null
                } catch (e: Exception) {
                    null
                }
                // 解析音频时长
                val audioDuration = extractAudioDuration(latestMsg?.metadataJson)
                // 解析撤回状态和发送者
                val isRevoked = isMessageRevoked(latestMsg?.metadataJson)
                val sender = latestMsg?.sender
                ContactItem(
                    role = role,
                    latestMessage = latestMsg?.content,
                    latestMessageTime = latestMsg?.timestamp,
                    latestMessageType = latestMsg?.type,
                    latestMessageDuration = audioDuration,
                    draftText = draftText,
                    isLatestMessageRevoked = isRevoked,
                    latestMessageSender = sender
                )
            }
        }

        val sortedList = buildMessageContactList(contactItems, officialAccounts)
        val newsPreview = preferencesStorage.latestNewsPreview
        val fitnessPreview = preferencesStorage.latestFitnessPreview
        recyclerView.adapter = ContactsAdapter(
            items = sortedList,
            newsPreview = newsPreview,
            fitnessPreview = fitnessPreview,
            onEditRole = { role -> showEditRoleDialog(role) },
            onDeleteRole = { role -> showDeleteRoleDialog(role) },
            onRoleClick = { role -> navigateToChat(role) },
            onOfficialAccountClick = { item -> navigateToOfficialAccount(item) }
        )
    }

    private fun buildMessageContactList(
        contacts: List<ContactItem>,
        officialAccounts: List<ContactListItem.OfficialAccount>
    ): List<ContactListItem> {
        val result = mutableListOf<ContactListItem>()
        result.addAll(officialAccounts)
        val sortedContacts = contacts.sortedByDescending { it.latestMessageTime ?: 0L }
        result.addAll(sortedContacts.map { ContactListItem.Contact(it) })
        return result
    }

    private suspend fun getOfficialAccounts(): List<ContactListItem.OfficialAccount> {
        cachedOfficialAccounts?.let { return it }

        val officialAccounts = mutableListOf<ContactListItem.OfficialAccount>()

        // 新闻公众号
        var newsRole = roleManager.listRoles().find { it.name == "新闻" && it.isOfficialAccount }
        val existingNonOfficial = roleManager.listRoles().find { it.name == "新闻" && !it.isOfficialAccount }
        if (existingNonOfficial != null) {
            roleManager.deleteRole(existingNonOfficial.id)
        }

        if (newsRole == null) {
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
        officialAccounts.add(ContactListItem.OfficialAccount(
            name = "新闻",
            avatar = newsRole.avatar,
            roleId = newsRole.id,
            showPreview = true,
            accountType = ContactListItem.AccountType.NEWS
        ))

        // 运动健康公众号
        var fitnessRole = roleManager.listRoles().find { it.name == "运动健康" && it.isOfficialAccount }
        val existingNonOfficialFitness = roleManager.listRoles().find { it.name == "运动健康" && !it.isOfficialAccount }
        if (existingNonOfficialFitness != null) {
            roleManager.deleteRole(existingNonOfficialFitness.id)
        }

        if (fitnessRole == null) {
            fitnessRole = roleManager.createRole(
                RoleConfig(
                    name = "运动健康",
                    description = "运动健康公众号",
                    personality = Personality(
                        traits = listOf(PersonalityTrait.SUPPORTIVE),
                        speakingStyle = SpeakingStyle.CASUAL,
                        responseLength = ResponseLength.SHORT
                    ),
                    promptTemplate = "你是一个运动健康公众号，提供运动数据和健康建议。",
                    isOfficialAccount = true
                )
            )
        }
        officialAccounts.add(ContactListItem.OfficialAccount(
            name = "运动健康",
            avatar = fitnessRole.avatar,
            roleId = fitnessRole.id,
            showPreview = true,
            accountType = ContactListItem.AccountType.FITNESS
        ))

        // Agent 智能体公众号（对齐 ContactsFragment，确保信息页也能正确进入 AgentAccountChatActivity）
        var agentRole = roleManager.listRoles().find { it.name == "Agent" && it.isOfficialAccount }
        val existingNonOfficialAgent = roleManager.listRoles().find { it.name == "Agent" && !it.isOfficialAccount }
        if (existingNonOfficialAgent != null) {
            roleManager.deleteRole(existingNonOfficialAgent.id)
        }

        if (agentRole == null) {
            agentRole = roleManager.createRole(
                RoleConfig(
                    name = "Agent",
                    description = "AI Agent 智能体（Claude/Gemini/Codex）",
                    personality = Personality(
                        traits = listOf(PersonalityTrait.ANALYTICAL),
                        speakingStyle = SpeakingStyle.FORMAL,
                        responseLength = ResponseLength.MEDIUM
                    ),
                    promptTemplate = "你是一个统一的 AI Agent 入口，支持多 agent 类型（Claude/Gemini/Codex）。",
                    isOfficialAccount = true
                )
            )
        }
        officialAccounts.add(ContactListItem.OfficialAccount(
            name = "Agent",
            avatar = agentRole.avatar,
            roleId = agentRole.id,
            showPreview = true,
            accountType = ContactListItem.AccountType.AGENT
        ))

        cachedOfficialAccounts = officialAccounts
        return officialAccounts
    }

    private fun showEditRoleDialog(role: BotRole) {
        val intent = Intent(requireContext(), RolePersonalityConfigActivity::class.java)
        intent.putExtra("role_id", role.id)
        startActivity(intent)
    }

    private fun showDeleteRoleDialog(role: BotRole) {
        AlertDialog.Builder(requireContext(), R.style.PixelDialog)
            .setTitle("删除角色")
            .setMessage("确定要删除角色 \"${role.name}\" 吗？")
            .setPositiveButton("删除") { _, _ ->
                if (roleManager.deleteRole(role.id)) {
                    contactCache.invalidate()
                    loadContactsForMessage()
                    ToastTop.show(requireActivity().findViewById(android.R.id.content), "角色已删除")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun navigateToChat(role: BotRole) {
        roleManager.setActiveRole(role.id)
        val intent = Intent(requireContext(), ChatActivity::class.java)
        startActivity(intent)
        requireActivity().overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
    }

    private fun navigateToOfficialAccount(item: ContactListItem.OfficialAccount) {
        val intent = when (item.accountType) {
            ContactListItem.AccountType.NEWS -> {
                Intent(requireContext(), OfficialAccountChatActivity::class.java)
            }
            ContactListItem.AccountType.FITNESS -> {
                Intent(requireContext(), FitnessAccountChatActivity::class.java)
            }
            ContactListItem.AccountType.AGENT -> {
                Intent(requireContext(), com.example.chat.ui.official.agent.AgentAccountChatActivity::class.java)
            }
        }
        intent.putExtra("role_name", item.name)
        startActivity(intent)
        requireActivity().overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
    }

    companion object {
        fun newInstance() = MessageListFragment()
    }

    /**
     * 从 metadataJson 中提取音频时长
     * 支持数字和字符串两种格式
     */
    private fun extractAudioDuration(metadataJson: String?): Int? {
        if (metadataJson.isNullOrBlank()) return null
        return try {
            @Suppress("UNCHECKED_CAST")
            val map = gson.fromJson(metadataJson, Map::class.java) as Map<String, Any>
            when (val value = map["audioDuration"]) {
                is Number -> value.toInt()
                is String -> value.toIntOrNull()
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 检查消息是否已撤回
     */
    private fun isMessageRevoked(metadataJson: String?): Boolean {
        if (metadataJson.isNullOrBlank()) return false
        return try {
            @Suppress("UNCHECKED_CAST")
            val map = gson.fromJson(metadataJson, Map::class.java) as Map<String, Any>
            map["isRevoked"] == "true" || map["isRevoked"] == true
        } catch (e: Exception) {
            false
        }
    }
}
