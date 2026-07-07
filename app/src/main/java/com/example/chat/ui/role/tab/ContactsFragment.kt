package com.example.chat.ui.role.tab

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.personality.model.Personality
import com.example.chat.core.personality.model.PersonalityTrait
import com.example.chat.core.role.*
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.ContactItem
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.ui.official.fitness.FitnessAccountChatActivity
import com.example.chat.ui.official.news.OfficialAccountChatActivity
import com.example.chat.ui.role.common.SidebarView
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.role.common.ContactListItem
import com.example.chat.ui.role.common.ContactsAdapter
import com.example.chat.ui.role.config.RolePersonalityConfigActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class ContactsFragment : Fragment() {

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var contactCache: ContactCache

    private lateinit var recyclerView: RecyclerView
    private lateinit var sidebarContainer: SidebarView
    private var cachedOfficialAccounts: List<ContactListItem.OfficialAccount>? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val rootLayout = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(android.graphics.Color.parseColor("#fdfdfd"))
        }

        recyclerView = RecyclerView(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            layoutManager = LinearLayoutManager(context)
            setPadding(0, 16, 0, 16)
            clipToPadding = false
        }

        sidebarContainer = SidebarView(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(30, ViewGroup.LayoutParams.MATCH_PARENT)
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(0, 4, 0, 4)
            setBackgroundColor(android.graphics.Color.WHITE)
        }

        rootLayout.addView(recyclerView)
        rootLayout.addView(sidebarContainer)
        return rootLayout
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupSidebar()
        loadContactsForContacts()
    }

    fun refresh() {
        loadContactsForContacts()
    }

    private fun setupSidebar() {
        sidebarContainer.removeAllViews()
        val letters = listOf("A", "B", "C", "D", "E", "F", "G", "H", "I",
            "J", "K", "L", "M", "N", "O", "P", "Q", "R",
            "S", "T", "U", "V", "W", "X", "Y", "Z", "#")

        for (letter in letters) {
            val textView = TextView(requireContext()).apply {
                text = letter
                textSize = 12f
                setTextColor(requireContext().getColor(R.color.miku_text))
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    0,
                    1f
                )
            }
            sidebarContainer.addView(textView)
        }

        sidebarContainer.setOnSidebarTouchListener { y, action ->
            handleSidebarTouch(y, action)
        }
    }

    private fun handleSidebarTouch(y: Float, action: Int) {
        if (action == android.view.MotionEvent.ACTION_DOWN ||
            action == android.view.MotionEvent.ACTION_MOVE ||
            action == android.view.MotionEvent.ACTION_HOVER_MOVE) {
            if (sidebarContainer.childCount == 0) return
            val itemHeight = sidebarContainer.height.toFloat() / sidebarContainer.childCount
            if (itemHeight <= 0) return
            val index = (y / itemHeight).toInt().coerceIn(0, sidebarContainer.childCount - 1)
            val letter = (sidebarContainer.getChildAt(index) as? TextView)?.text?.toString() ?: return

            scrollToLetter(letter)

            for (i in 0 until sidebarContainer.childCount) {
                (sidebarContainer.getChildAt(i) as? TextView)?.setTextColor(
                    if (i == index) requireContext().getColor(R.color.miku_primary)
                    else requireContext().getColor(R.color.miku_text_secondary)
                )
            }
        }
    }

    private fun scrollToLetter(letter: String) {
        val adapter = recyclerView.adapter as? ContactsAdapter ?: return
        val position = adapter.getPositionForLetter(letter)
        if (position >= 0) {
            (recyclerView.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(position, 0)
        }
    }

    private fun loadContactsForContacts() {
        lifecycleScope.launch {
            val officialAccounts = getOfficialAccounts().map { it.copy(showPreview = false) }
            contactCache.invalidate()

            if (contactCache.isCacheValid()) {
                contactCache.getContacts()?.let {
                    val filteredContacts = it.filter { contact ->
                        !contact.role.isOfficialAccount
                    }.map { contact ->
                        ContactListItem.Contact(ContactItem(contact.role, null, null, null, null, null, false, null), showMessageInfo = false)
                    }
                    val sortedList = buildSortedContactList(filteredContacts, officialAccounts)
                    recyclerView.adapter = createAdapter(sortedList)
                    return@launch
                }
            }

            val officialIds = officialAccounts.map { it.roleId }.toSet()
            val normalRoles = roleManager.listRoles().filter { it.id !in officialIds }

            val contactItems = normalRoles.map { role ->
                ContactListItem.Contact(ContactItem(role, null, null, null, null, null, false, null), showMessageInfo = false)
            }
            val sortedList = buildSortedContactList(contactItems, officialAccounts)
            recyclerView.adapter = createAdapter(sortedList)
        }
    }

    private fun createAdapter(items: List<ContactListItem>): ContactsAdapter {
        return ContactsAdapter(
            items = items,
            newsPreview = null,
            onEditRole = { role -> showEditRoleDialog(role) },
            onDeleteRole = { role -> showDeleteRoleDialog(role) },
            onRoleClick = { role -> navigateToChat(role) },
            onOfficialAccountClick = { item -> navigateToOfficialAccount(item) }
        )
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
        officialAccounts.add(ContactListItem.OfficialAccount("新闻", newsRole.avatar, newsRole.id, showPreview = false, accountType = ContactListItem.AccountType.NEWS))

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
        officialAccounts.add(ContactListItem.OfficialAccount("运动健康", fitnessRole.avatar, fitnessRole.id, showPreview = false, accountType = ContactListItem.AccountType.FITNESS))

        // Agent 智能体公众号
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
        officialAccounts.add(ContactListItem.OfficialAccount("Agent", agentRole.avatar, agentRole.id, showPreview = false, accountType = ContactListItem.AccountType.AGENT))

        cachedOfficialAccounts = officialAccounts
        return officialAccounts
    }

    private fun buildSortedContactList(
        contacts: List<ContactListItem.Contact>,
        officialAccounts: List<ContactListItem.OfficialAccount> = emptyList()
    ): List<ContactListItem> {
        val result = mutableListOf<ContactListItem>()

        if (officialAccounts.isNotEmpty()) {
            result.add(ContactListItem.SectionHeader("公众号"))
            result.addAll(officialAccounts)
        }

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
                    loadContactsForContacts()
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
        intent.putExtra("role_id", item.roleId)
        intent.putExtra("role_name", item.name)
        startActivity(intent)
    }

    companion object {
        fun newInstance() = ContactsFragment()
    }
}
