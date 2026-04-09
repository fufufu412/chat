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
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ActivityOfficialAccountChatBinding
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class OfficialAccountChatActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOfficialAccountChatBinding
    private lateinit var adapter: NewsAdapter

    @Inject
    lateinit var newsService: NewsService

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
        setupCategoryChips()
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

    private fun setupCategoryChips() {
        binding.chipGroupCategories.removeAllViews()

        for ((categoryKey, categoryName) in CATEGORIES) {
            val chip = Chip(this).apply {
                text = categoryName
                isCheckable = true
                isCheckedIconVisible = false
                setChipBackgroundColorResource(R.color.miku_surface)
                setTextColor(ContextCompat.getColor(context, R.color.miku_text))
                chipStrokeWidth = 2f
                setChipStrokeColorResource(R.color.miku_primary)

                setOnClickListener {
                    loadNewsForCategory(categoryKey)
                }
            }
            binding.chipGroupCategories.addView(chip)
        }
    }

    private fun showCategories() {
        isShowingCategories = true
        currentCategory = null

        binding.chipGroupCategories.visibility = View.VISIBLE
        binding.recyclerMessages.visibility = View.GONE
    }

    private fun loadNewsForCategory(category: String) {
        isShowingCategories = false
        currentCategory = category

        binding.chipGroupCategories.visibility = View.GONE
        binding.recyclerMessages.visibility = View.VISIBLE

        if (!::adapter.isInitialized) {
            adapter = NewsAdapter(mutableListOf())
            binding.recyclerMessages.layoutManager = LinearLayoutManager(this)
            binding.recyclerMessages.adapter = adapter
        }

        Toast.makeText(this, "加载中...", Toast.LENGTH_SHORT).show()

        lifecycleScope.launch {
            val result = newsService.getLatestNews(category)

            result.onSuccess { items ->
                adapter.updateData(items)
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
