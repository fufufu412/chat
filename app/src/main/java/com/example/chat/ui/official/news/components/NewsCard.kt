package com.example.chat.ui.official.news.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.chat.R
import com.example.chat.infra.utils.NewsItem
import com.example.chat.ui.official.news.theme.NewsColors

/**
 * 新闻分类数据类
 */
data class NewsCategory(
    val key: String,
    val name: String,
    val color: Color
)

/**
 * 获取分类颜色
 */
fun getCategoryColor(categoryKey: String): Color {
    return when (categoryKey) {
        "sports" -> NewsColors.CategorySports
        "domestic" -> NewsColors.CategoryDomestic
        "business" -> NewsColors.CategoryBusiness
        "education" -> NewsColors.CategoryEducation
        "environment" -> NewsColors.CategoryEnvironment
        else -> NewsColors.Primary
    }
}

/**
 * 新闻卡片组件 - 带图片、分类标签和点击动画
 */
@Composable
fun NewsCard(
    news: NewsItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    // 点击缩放动画
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.98f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "scale"
    )

    Card(
        modifier = modifier
            .fillMaxWidth()
            .scale(scale)
            .clickable(
                interactionSource = interactionSource,
                indication = null
            ) { onClick() },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = NewsColors.CardBackground
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = 2.dp
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            // 新闻图片（如果有）
            if (!news.imageUrl.isNullOrEmpty()) {
                AsyncImage(
                    model = news.imageUrl,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Crop,
                    placeholder = null,
                    error = null
                )
                Spacer(modifier = Modifier.height(12.dp))
            }

            // 分类标签和来源行
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 分类标签
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(getCategoryColor(news.category))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = getCategoryText(news.category),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Medium
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                // 来源
                Text(
                    text = news.source,
                    style = MaterialTheme.typography.bodySmall,
                    color = NewsColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.weight(1f))

                // 发布时间
                Text(
                    text = formatPubDate(news.pubDate),
                    style = MaterialTheme.typography.bodySmall,
                    color = NewsColors.TextSecondary
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 标题
            Text(
                text = news.title,
                style = MaterialTheme.typography.titleMedium,
                color = NewsColors.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 22.sp
            )

            Spacer(modifier = Modifier.height(6.dp))

            // 描述
            Text(
                text = news.description,
                style = MaterialTheme.typography.bodyMedium,
                color = NewsColors.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 20.sp
            )
        }
    }
}

/**
 * 获取分类显示文本
 */
fun getCategoryText(category: String): String {
    return when (category) {
        "sports" -> "体育"
        "domestic" -> "国内"
        "business" -> "商业"
        "education" -> "教育"
        "environment" -> "环境"
        else -> category
    }
}

/**
 * 格式化发布时间（简化显示）
 */
fun formatPubDate(pubDate: String): String {
    // 如果是完整日期格式，简化为 "MM-DD HH:mm"
    return try {
        if (pubDate.contains("-") && pubDate.length >= 16) {
            val parts = pubDate.split(" ")
            if (parts.size >= 2) {
                val datePart = parts[0]
                val timePart = parts[1].take(5) // 取 HH:mm
                val monthDay = datePart.substring(5) // 取 MM-DD
                "$monthDay $timePart"
            } else pubDate
        } else pubDate
    } catch (e: Exception) {
        pubDate
    }
}

// Preview
@Composable
fun NewsCardPreview() {
    val sampleNews = NewsItem(
        title = "朝鲜进行一系列重要武器系统试验",
        description = "新京报以文字、图片、视频等全媒体形式,为用户提供全天候热点新闻...",
        source = "新京报",
        category = "domestic",
        pubDate = "2026-04-08 23:42",
        imageUrl = null,
        link = null
    )
    NewsCard(news = sampleNews, onClick = {})
}