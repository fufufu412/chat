package com.example.chat.ui.role.common

// 通讯录混合列表项
sealed class ContactListItem {
    data class SectionHeader(val letter: String) : ContactListItem()
    data class Contact(val contactItem: com.example.chat.infra.cache.ContactItem, val showMessageInfo: Boolean = true) : ContactListItem()
    data class OfficialAccount(
        val name: String,
        val avatar: String?,
        val roleId: String,
        val showPreview: Boolean = true,
        val accountType: AccountType = AccountType.NEWS
    ) : ContactListItem()

    enum class AccountType {
        NEWS,       // 新闻公众号
        FITNESS,    // 运动健康公众号
        AGENT       // Agent 智能体公众号
    }
}
