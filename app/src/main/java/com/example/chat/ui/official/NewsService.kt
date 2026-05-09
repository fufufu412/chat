package com.example.chat.ui.official

import com.example.chat.infra.utils.NewsItem
import com.example.chat.infra.utils.NewsUtils
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NewsService @Inject constructor() {

    suspend fun getLatestNews(category: String? = null): Result<List<NewsItem>> {
        return NewsUtils.getLatestNews(category)
    }
}
