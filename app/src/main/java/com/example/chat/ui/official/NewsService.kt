package com.example.chat.ui.official

import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NewsService @Inject constructor() {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()

    companion object {
        private const val API_KEY = "pub_f85732d14f4749f39d43d46b79f913b7"
        private const val BASE_URL = "https://newsdata.io/api/1/latest"
    }

    suspend fun getLatestNews(category: String? = null): Result<List<NewsItem>> = withContext(Dispatchers.IO) {
        try {
            var url = "$BASE_URL?apikey=$API_KEY&country=cn&language=zh"
            if (category != null) {
                url += "&category=$category"
            } else {
                url += "&category=sports,domestic,business,education,environment"
            }

            val request = Request.Builder()
                .url(url)
                .get()
                .build()

            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                return@withContext Result.failure(Exception("API请求失败: ${response.code}"))
            }

            val body = response.body?.string() ?: return@withContext Result.failure(Exception("响应为空"))

            val newsResponse = gson.fromJson(body, NewsResponse::class.java)

            if (newsResponse.status != "success") {
                return@withContext Result.failure(Exception("API状态失败"))
            }

            val newsItems = newsResponse.results?.mapNotNull { article ->
                articleToNewsItem(article)
            } ?: emptyList()

            Result.success(newsItems)
        } catch (e: Exception) {
            e.printStackTrace()
            Result.failure(e)
        }
    }

    private fun articleToNewsItem(article: NewsArticle): NewsItem? {
        val title = article.title ?: return null
        val description = article.description ?: "暂无描述"

        return NewsItem(
            title = title,
            description = if (description.length > 100) description.take(100) + "..." else description,
            source = article.sourceName ?: "未知来源",
            category = article.category?.firstOrNull() ?: "其他",
            pubDate = formatPubDate(article.pubDate),
            imageUrl = article.imageUrl,
            link = article.link
        )
    }

    private fun formatPubDate(pubDate: String?): String {
        if (pubDate == null) return ""
        return try {
            // 格式: 2026-04-08 23:43:49 -> 取日期和时间
            if (pubDate.length >= 16) {
                pubDate.take(16)
            } else {
                pubDate
            }
        } catch (e: Exception) {
            pubDate
        }
    }
}
