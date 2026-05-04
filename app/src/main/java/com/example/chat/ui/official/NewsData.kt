package com.example.chat.ui.official

import com.google.gson.annotations.SerializedName

/**
 * Newsdata.io API Response
 */
data class NewsResponse(
    val status: String,
    val totalResults: Int,
    val results: List<NewsArticle>?,
    val nextPage: String?
)

data class NewsArticle(
    @SerializedName("article_id")
    val articleId: String?,
    val title: String?,
    val description: String?,
    val link: String?,
    val category: List<String>?,
    @SerializedName("pubDate")
    val pubDate: String?,
    @SerializedName("image_url")
    val imageUrl: String?,
    @SerializedName("source_name")
    val sourceName: String?
)

/**
 * Processed news item for display
 */
data class NewsItem(
    val title: String,
    val description: String,
    val source: String,
    val category: String,
    val pubDate: String,
    val imageUrl: String?,
    val link: String?
)
