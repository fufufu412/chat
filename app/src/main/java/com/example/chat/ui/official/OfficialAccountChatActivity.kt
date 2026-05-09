package com.example.chat.ui.official

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ActivityOfficialAccountChatBinding
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.utils.NewsItem
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class OfficialAccountChatActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOfficialAccountChatBinding
    private lateinit var newsAdapter: NewsAdapter
    private lateinit var categoryAdapter: CategoryAdapter

    @Inject
    lateinit var newsService: NewsService

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    private var currentCategory: String? = null
    private var isShowingCategories = true

    companion object {
        val CATEGORIES = listOf(
            "sports" to "体育",
            "domestic" to "国内",
            "business" to "商业",
            "education" to "教育",
            "environment" to "环境"
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOfficialAccountChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val roleName = intent.getStringExtra("role_name") ?: "公众号"
        binding.textRoleName.text = roleName

        setupViews()
        setupCategoryRecyclerView()
    }

    private fun setupViews() {
        binding.btnBack.setOnClickListener {
            if (!isShowingCategories) {
                showCategories()
            } else {
                finish()
            }
        }
    }

    private fun setupCategoryRecyclerView() {
        categoryAdapter = CategoryAdapter(CATEGORIES) { categoryKey ->
            loadNewsForCategory(categoryKey)
        }
        binding.recyclerCategories.layoutManager = LinearLayoutManager(this)
        binding.recyclerCategories.adapter = categoryAdapter
    }

    private fun showCategories() {
        isShowingCategories = true
        currentCategory = null

        binding.recyclerCategories.visibility = View.VISIBLE
        binding.recyclerMessages.visibility = View.GONE
    }

    private fun loadNewsForCategory(category: String) {
        isShowingCategories = false
        currentCategory = category

        binding.recyclerCategories.visibility = View.GONE
        binding.recyclerMessages.visibility = View.GONE
        binding.loadingContainer.visibility = View.VISIBLE

        if (!::newsAdapter.isInitialized) {
            newsAdapter = NewsAdapter(mutableListOf())
            binding.recyclerMessages.layoutManager = LinearLayoutManager(this)
            binding.recyclerMessages.adapter = newsAdapter
        }

        lifecycleScope.launch {
            val result = newsService.getLatestNews(category)

            binding.loadingContainer.visibility = View.GONE
            binding.recyclerMessages.visibility = View.VISIBLE

            result.onSuccess { items ->
                newsAdapter.updateData(items)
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

    override fun onBackPressed() {
        if (!isShowingCategories) {
            showCategories()
        } else {
            super.onBackPressed()
        }
    }
}

// 分类适配器
class CategoryAdapter(
    private val categories: List<Pair<String, String>>,
    private val onCategoryClick: (String) -> Unit
) : RecyclerView.Adapter<CategoryAdapter.CategoryViewHolder>() {

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): CategoryViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_category_card, parent, false)
        return CategoryViewHolder(view)
    }

    override fun onBindViewHolder(holder: CategoryViewHolder, position: Int) {
        holder.bind(categories[position])
    }

    override fun getItemCount(): Int = categories.size

    inner class CategoryViewHolder(itemView: android.view.View) : RecyclerView.ViewHolder(itemView) {
        private val textCategoryName: TextView = itemView.findViewById(R.id.textCategoryName)

        fun bind(category: Pair<String, String>) {
            textCategoryName.text = category.second
            itemView.setOnClickListener {
                onCategoryClick(category.first)
            }
        }
    }
}

// 新闻适配器
class NewsAdapter(private val items: MutableList<NewsItem>) : RecyclerView.Adapter<NewsAdapter.NewsViewHolder>() {

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): NewsViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_news_card, parent, false)
        return NewsViewHolder(view)
    }

    override fun onBindViewHolder(holder: NewsViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    fun updateData(newItems: List<NewsItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    class NewsViewHolder(itemView: android.view.View) : RecyclerView.ViewHolder(itemView) {

        private val imageNews: ImageView = itemView.findViewById(R.id.imageNews)
        private val textTitle: TextView = itemView.findViewById(R.id.textTitle)
        private val textDescription: TextView = itemView.findViewById(R.id.textDescription)
        private val textSource: TextView = itemView.findViewById(R.id.textSource)
        private val textCategory: TextView = itemView.findViewById(R.id.textCategory)
        private val textPubDate: TextView = itemView.findViewById(R.id.textPubDate)
        private val cardContainer: LinearLayout = itemView.findViewById(R.id.cardContainer)

        fun bind(news: NewsItem) {
            textTitle.text = news.title
            textDescription.text = news.description
            textSource.text = news.source
            textCategory.text = getCategoryText(news.category)
            textPubDate.text = news.pubDate

            if (!news.imageUrl.isNullOrEmpty()) {
                imageNews.visibility = View.VISIBLE
                imageNews.load(news.imageUrl) {
                    crossfade(true)
                    placeholder(R.drawable.ic_news)
                    error(R.drawable.ic_news)
                }
            } else {
                imageNews.visibility = View.GONE
            }

            if (!news.link.isNullOrEmpty()) {
                cardContainer.setOnClickListener {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(news.link))
                        itemView.context.startActivity(intent)
                    } catch (e: Exception) {
                        Toast.makeText(itemView.context, "无法打开链接", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        private fun getCategoryText(category: String): String {
            return when (category) {
                "sports" -> "体育"
                "domestic" -> "国内"
                "business" -> "商业"
                "education" -> "教育"
                "environment" -> "环境"
                else -> category
            }
        }
    }
}
