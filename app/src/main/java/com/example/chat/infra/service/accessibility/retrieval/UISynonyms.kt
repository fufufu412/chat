package com.example.chat.infra.service.accessibility.retrieval

/**
 * UI 同义词表
 *
 * 内置高频 UI 操作词的同义词映射，用于查询扩展。
 * 查询 "付款" 时自动扩展为 ["付款", "支付", "结算", ...] 提高召回率。
 */
object UISynonyms {

    /** 同义词组：key 为代表词，value 为该组所有同义词 */
    private val SYNONYM_GROUPS: Map<String, Set<String>> = mapOf(
        "支付" to setOf("付款", "结算", "买单", "下单", "购买", "付费"),
        "搜索" to setOf("查找", "搜一搜", "找", "检索", "搜"),
        "确认" to setOf("确定", "提交", "完成", "好的", "OK", "ok", "Done"),
        "取消" to setOf("关闭", "退出", "×", "X", "x", "跳过"),
        "返回" to setOf("后退", "上一页", "Back", "back"),
        "删除" to setOf("移除", "清除", "清空"),
        "设置" to setOf("设定", "选项", "偏好", "配置", "Settings"),
        "登录" to setOf("登陆", "注册", "Sign in", "Login", "login"),
        "发送" to setOf("发布", "投递", "Send", "send"),
        "分享" to setOf("转发", "Share", "share"),
        "收藏" to setOf("喜欢", "关注", "加关注", "Like", "like"),
        "刷新" to setOf("重新加载", "Refresh", "refresh"),
        "更多" to setOf("全部", "展开", "查看更多", "查看全部"),
        "首页" to setOf("主页", "Home", "home"),
        "我的" to setOf("个人中心", "Mine", "mine", "Profile"),
        "购物车" to setOf("购物袋", "Cart", "cart"),
        "播放" to setOf("Play", "play", "开始播放"),
        "暂停" to setOf("Pause", "pause", "停止"),
        "下载" to setOf("保存", "Download", "download"),
        "上传" to setOf("Upload", "upload"),
        "编辑" to setOf("修改", "Edit", "edit"),
        "复制" to setOf("拷贝", "Copy", "copy"),
        "粘贴" to setOf("Paste", "paste"),
        "同意" to setOf("允许", "Accept", "accept", "同意并继续"),
        "拒绝" to setOf("不同意", "Deny", "deny", "拒绝并退出"),
        "切换" to setOf("Switch", "switch", "转换"),
        "筛选" to setOf("过滤", "Filter", "filter"),
        "排序" to setOf("Sort", "sort"),
        "评价" to setOf("评论", "评分", "Review", "review"),
        "客服" to setOf("联系客服", "在线客服", "帮助"),
        "地址" to setOf("收货地址", "配送地址"),
        "优惠券" to setOf("券", "红包", "折扣"),
        "加入购物车" to setOf("加购", "添加到购物车"),
        "立即购买" to setOf("马上买", "立即下单", "立即抢购", "立即拍", "去购买")
    )

    /**
     * 反向索引：任意词 → 该组所有同义词（含自身）
     *
     * 例如 "付款" → ["支付", "付款", "结算", "买单", "下单", "购买", "付费"]
     */
    val REVERSE_INDEX: Map<String, Set<String>> = buildReverseIndex()

    private fun buildReverseIndex(): Map<String, Set<String>> {
        val index = mutableMapOf<String, Set<String>>()
        for ((key, synonyms) in SYNONYM_GROUPS) {
            val fullGroup = synonyms + key
            for (word in fullGroup) {
                index[word] = fullGroup
            }
        }
        return index
    }

    /**
     * 扩展查询词：返回原词 + 所有同义词
     *
     * 先尝试精确匹配，再尝试子串匹配（查询词包含在某同义词中，或某同义词包含在查询词中）
     */
    fun expand(query: String): Set<String> {
        // 精确匹配
        val exact = REVERSE_INDEX[query]
        if (exact != null) return exact

        // 子串匹配：查询词中包含某个同义词 key
        val result = mutableSetOf(query)
        for ((word, group) in REVERSE_INDEX) {
            if (query.contains(word) || word.contains(query)) {
                result.addAll(group)
            }
        }
        return result
    }
}
