package com.example.chat.infra.localtool.tools

import android.content.Context
import com.example.chat.infra.localtool.anno.ToolParam
import com.example.chat.infra.utils.NewsItem
import com.example.chat.infra.utils.NewsUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 新闻工具类
 * 提供获取新闻的功能
 * 注意：所有方法都是 suspend 函数，避免阻塞调用线程
 */
class NewsTool(private val context: Context) {

    /**
     * 获取最新新闻
     * @param category 新闻类别（可选），支持：sports(体育), domestic(国内), business(商业), education(教育), environment(环境), technology(科技), entertainment(娱乐), health(健康), science(科学), world(国际), politics(政治)
     * @return 新闻列表的JSON字符串，包含标题、描述、来源、类别、发布时间等信息
     */
    suspend fun getLatestNews(@ToolParam("category", defaultValue = "") category: String? = null): String {
        return withContext(Dispatchers.IO) {
            val result = NewsUtils.getLatestNews(category)
            result.fold(
                onSuccess = { newsList ->
                    if (newsList.isEmpty()) {
                        "暂无新闻"
                    } else {
                        formatNewsList(newsList)
                    }
                },
                onFailure = { error ->
                    "获取新闻失败: ${error.message}"
                }
            )
        }
    }

    /**
     * 获取体育新闻
     */
    suspend fun getSportsNews(): String {
        return getLatestNews("sports")
    }

    /**
     * 获取科技新闻
     */
    suspend fun getTechNews(): String {
        return getLatestNews("technology")
    }

    /**
     * 获取娱乐新闻
     */
    suspend fun getEntertainmentNews(): String {
        return getLatestNews("entertainment")
    }

    /**
     * 获取健康新闻
     */
    suspend fun getHealthNews(): String {
        return getLatestNews("health")
    }

    /**
     * 获取商业新闻
     */
    suspend fun getBusinessNews(): String {
        return getLatestNews("business")
    }

    private fun formatNewsList(newsList: List<NewsItem>): String {
        val sb = StringBuilder()
        sb.append("共获取到 ${newsList.size} 条新闻：\n\n")

        newsList.take(10).forEachIndexed { index, news ->
            sb.append("${index + 1}. ${news.title}\n")
            sb.append("   来源：${news.source}\n")
            sb.append("   类别：${news.category}\n")
            sb.append("   时间：${news.pubDate}\n")
            sb.append("   摘要：${news.description}\n")
            if (news.link != null) {
                sb.append("   链接：${news.link}\n")
            }
            sb.append("\n")
        }

        return sb.toString()
    }
}