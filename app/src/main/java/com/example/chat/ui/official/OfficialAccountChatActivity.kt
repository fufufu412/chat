package com.example.chat.ui.official

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ActivityOfficialAccountChatBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class OfficialAccountChatActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOfficialAccountChatBinding
    private lateinit var adapter: NewsAdapter

    @Inject
    lateinit var newsService: NewsService

    private var newsItems: List<NewsItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOfficialAccountChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val roleName = intent.getStringExtra("role_name") ?: "公众号"
        binding.textRoleName.text = roleName

        setupRecyclerView()
        setupListeners()
        loadNews()
    }

    private fun setupRecyclerView() {
        adapter = NewsAdapter(newsItems.toMutableList())
        binding.recyclerMessages.layoutManager = LinearLayoutManager(this)
        binding.recyclerMessages.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            finish()
        }
    }

    private fun loadNews() {
        // 显示加载状态
        binding.recyclerMessages.visibility = View.GONE

        lifecycleScope.launch {
            val result = newsService.getLatestNews()

            result.onSuccess { items ->
                newsItems = items
                adapter.updateData(items)
                binding.recyclerMessages.visibility = View.VISIBLE
            }.onFailure { error ->
                Toast.makeText(this@OfficialAccountChatActivity, "获取新闻失败: ${error.message}", Toast.LENGTH_SHORT).show()
                // 显示错误信息
                binding.recyclerMessages.visibility = View.VISIBLE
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

            // 加载图片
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

            // 点击打开链接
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
