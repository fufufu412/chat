package com.example.chat.ui.official.news.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.chat.infra.utils.NewsItem
import com.example.chat.ui.official.news.theme.NewsColors

/**
 * 新闻主页面
 */
@Composable
fun NewsDashboardScreen(
    categories: List<NewsCategory>,
    newsItems: List<NewsItem>,
    isLoading: Boolean,
    isShowingCategories: Boolean,
    currentCategory: String?,
    onBackClick: () -> Unit,
    onCategoryClick: (String) -> Unit,
    onNewsClick: (NewsItem) -> Unit,
    modifier: Modifier = Modifier
) {
    // 入场动画状态
    var isVisible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        isVisible = true
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(NewsColors.Background)
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // 顶部栏
            NewsTopBar(
                title = if (isShowingCategories) "新闻资讯"
                        else getCategoryText(currentCategory ?: ""),
                onBackClick = onBackClick
            )

            when {
                isLoading -> {
                    // 加载状态
                    LoadingContent()
                }
                isShowingCategories -> {
                    // 分类选择页面
                    CategoryContent(
                        categories = categories,
                        onCategoryClick = onCategoryClick,
                        isVisible = isVisible
                    )
                }
                else -> {
                    // 新闻列表页面
                    NewsListContent(
                        newsItems = newsItems,
                        onNewsClick = onNewsClick,
                        isVisible = isVisible
                    )
                }
            }
        }
    }
}

/**
 * 顶部栏组件 - 透明背景
 */
@Composable
fun NewsTopBar(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(80.dp)
            .padding(top = 24.dp, start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 返回按钮
        IconButton(
            onClick = onBackClick,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp))
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = NewsColors.TextPrimary,
                modifier = Modifier.size(24.dp)
            )
        }

        // 标题 - 居中
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = NewsColors.TextPrimary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center
        )

        // 占位，保持标题居中
        Spacer(modifier = Modifier.size(48.dp))
    }
}

/**
 * 加载状态
 */
@Composable
fun LoadingContent(
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(48.dp),
                color = NewsColors.Primary
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "加载中...",
                style = MaterialTheme.typography.bodyMedium,
                color = NewsColors.TextSecondary
            )
        }
    }
}

/**
 * 分类内容 - 堆叠卡片翻页效果
 */
@Composable
fun CategoryContent(
    categories: List<NewsCategory>,
    onCategoryClick: (String) -> Unit,
    isVisible: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        // 堆叠卡片 - 带入场动画
        AnimatedVisibility(
            visible = isVisible,
            enter = fadeIn(
                animationSpec = tween(500, easing = FastOutSlowInEasing)
            ) + slideInVertically(
                animationSpec = tween(500, easing = FastOutSlowInEasing),
                initialOffsetY = { it / 3 }
            )
        ) {
            StackedCategoryCards(
                categories = categories,
                onCategoryClick = onCategoryClick
            )
        }
    }
}

/**
 * 新闻列表内容 - 带入场动画
 */
@Composable
fun NewsListContent(
    newsItems: List<NewsItem>,
    onNewsClick: (NewsItem) -> Unit,
    isVisible: Boolean,
    modifier: Modifier = Modifier
) {
    if (newsItems.isEmpty()) {
        // 空状态
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "暂无相关新闻",
                style = MaterialTheme.typography.bodyLarge,
                color = NewsColors.TextSecondary
            )
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(newsItems) { index, news ->
                AnimatedVisibility(
                    visible = isVisible,
                    enter = fadeIn(
                        animationSpec = tween(300, index * 50, FastOutSlowInEasing)
                    ) + slideInVertically(
                        animationSpec = tween(300, index * 50, FastOutSlowInEasing),
                        initialOffsetY = { it / 4 }
                    )
                ) {
                    NewsCard(
                        news = news,
                        onClick = { onNewsClick(news) },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }
        }
    }
}