package com.example.chat.ui.official.news

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.utils.NewsItem
import com.example.chat.ui.official.news.components.*
import com.example.chat.ui.official.news.theme.NewsTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class OfficialAccountChatActivity : FragmentActivity() {

    @Inject
    lateinit var newsService: NewsService

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    // UI 状态
    private var newsItems by mutableStateOf<List<NewsItem>>(emptyList())
    private var isLoading by mutableStateOf(false)
    private var isShowingCategories by mutableStateOf(true)
    private var currentCategory by mutableStateOf<String?>(null)

    // 分类列表
    private val categories = listOf(
        NewsCategory("sports", "体育", getCategoryColor("sports")),
        NewsCategory("domestic", "国内", getCategoryColor("domestic")),
        NewsCategory("business", "商业", getCategoryColor("business")),
        NewsCategory("education", "教育", getCategoryColor("education")),
        NewsCategory("environment", "环境", getCategoryColor("environment"))
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val roleName = intent.getStringExtra("role_name") ?: "公众号"

        setContent {
            NewsTheme {
                NewsDashboardScreen(
                    categories = categories,
                    newsItems = newsItems,
                    isLoading = isLoading,
                    isShowingCategories = isShowingCategories,
                    currentCategory = currentCategory,
                    onBackClick = { handleBackPress() },
                    onCategoryClick = { category -> loadNewsForCategory(category) },
                    onNewsClick = { news -> openNewsLink(news.link) },
                    modifier = Modifier
                )
            }
        }
    }

    /**
     * 处理返回按钮
     */
    private fun handleBackPress() {
        if (!isShowingCategories) {
            showCategories()
        } else {
            finish()
        }
    }

    /**
     * 显示分类选择页面
     */
    private fun showCategories() {
        isShowingCategories = true
        currentCategory = null
        newsItems = emptyList()
    }

    /**
     * 加载指定分类的新闻
     */
    private fun loadNewsForCategory(category: String) {
        isShowingCategories = false
        currentCategory = category
        isLoading = true

        lifecycleScope.launch {
            val result = newsService.getLatestNews(category)

            isLoading = false

            result.onSuccess { items ->
                newsItems = items
                // 保存最新新闻预览
                if (items.isNotEmpty()) {
                    val latestNews = items.first()
                    val preview = "${latestNews.title}\n${latestNews.description}"
                    preferencesStorage.latestNewsPreview = preview.take(100)
                }
                if (items.isEmpty()) {
                    Toast.makeText(this@OfficialAccountChatActivity, "暂无相关新闻", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { error ->
                Toast.makeText(this@OfficialAccountChatActivity, "获取新闻失败: ${error.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 打开新闻链接
     */
    private fun openNewsLink(link: String?) {
        if (link.isNullOrEmpty()) {
            Toast.makeText(this, "暂无详情链接", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "无法打开链接", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBackPress()
    }
}
