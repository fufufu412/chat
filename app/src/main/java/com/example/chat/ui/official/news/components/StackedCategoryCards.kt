package com.example.chat.ui.official.news.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.chat.ui.official.news.theme.NewsColors
import kotlinx.coroutines.launch

/**
 * 翻页动画状态
 */
enum class FlipAnimationState {
    IDLE,           // 空闲状态
    FLIP_FORWARD,   // 向前翻页（左滑）
    FLIP_BACKWARD   // 向后翻页（右滑）
}

/**
 * 堆叠卡片组件 - 书页翻页效果（循环）
 */
@Composable
fun StackedCategoryCards(
    categories: List<NewsCategory>,
    onCategoryClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (categories.isEmpty()) return

    // 当前显示的卡片索引
    var currentIndex by remember { mutableStateOf(0) }
    // 拖动偏移量
    var dragOffsetX by remember { mutableStateOf(0f) }
    // 是否正在拖动
    var isDragging by remember { mutableStateOf(false) }
    // 翻页动画状态
    var flipState by remember { mutableStateOf(FlipAnimationState.IDLE) }
    // 翻页动画进度
    var flipProgress by remember { mutableStateOf(0f) }
    // 动画协程作用域
    val scope = rememberCoroutineScope()

    // 书页尺寸
    val pageWidth = 320.dp
    val pageHeight = 480.dp
    // 每张书页右侧露出的宽度
    val tabWidth = 8f

    // 浅灰色书页颜色
    val pageColor = Color(0xFFE8E8E8)

    val totalCards = categories.size

    // 翻页动画进度
    val animatedFlipProgress by animateFloatAsState(
        targetValue = flipProgress,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "flipProgress"
    )

    // 拖动偏移量动画
    val animatedOffsetX by animateFloatAsState(
        targetValue = if (isDragging) dragOffsetX else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "offset"
    )

    // 执行翻页动画
    LaunchedEffect(flipState) {
        when (flipState) {
            FlipAnimationState.FLIP_FORWARD, FlipAnimationState.FLIP_BACKWARD -> {
                // 翻页动画
                animate(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = tween(350, easing = FastOutSlowInEasing)
                ) { value, _ ->
                    flipProgress = value
                }
                // 动画完成后更新索引并重置
                if (flipState == FlipAnimationState.FLIP_FORWARD) {
                    currentIndex = (currentIndex + 1) % totalCards
                } else {
                    currentIndex = if (currentIndex == 0) totalCards - 1 else currentIndex - 1
                }
                flipProgress = 0f
                flipState = FlipAnimationState.IDLE
            }
            FlipAnimationState.IDLE -> { }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(pageHeight + 32.dp),
        contentAlignment = Alignment.Center
    ) {
        // 正在翻页时，旧页放到最底部的动画
        if (flipState != FlipAnimationState.IDLE) {
            val oldPageIndex = if (flipState == FlipAnimationState.FLIP_FORWARD) {
                currentIndex
            } else {
                (currentIndex + 1) % totalCards
            }
            val oldCategory = categories[oldPageIndex]

            // 旧页动画：移动到最底部位置（最左边）
            val bottomOffsetX = (totalCards - 1) * tabWidth
            val animatedOldOffsetX by animateFloatAsState(
                targetValue = if (flipProgress > 0f) bottomOffsetX else 0f,
                animationSpec = tween(350, easing = FastOutSlowInEasing),
                label = "oldOffsetX"
            )

            CategoryStackedCard(
                category = oldCategory,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                pageColor = pageColor,
                cardOffsetX = animatedOldOffsetX,
                cardRotationZ = 0f,
                cardTranslationX = 0f,
                isTopCard = false,
                stackIndex = totalCards - 1,
                alpha = 1f,
                scale = 1f - animatedFlipProgress * 0.05f,
                onClick = { },
                onSwipe = { },
                onSwipeEnd = { }
            )
        }

        // 渲染堆叠卡片（从底部到顶部）
        for (stackOffset in (totalCards - 1) downTo 0) {
            val cardIndex = (currentIndex + stackOffset) % totalCards
            val category = categories[cardIndex]
            val isTopCard = stackOffset == 0

            // 卡片位置
            val cardOffsetX = stackOffset * tabWidth

            // 顶部卡片的翻页效果
            val cardRotationZ = if (isTopCard) {
                (animatedOffsetX / 1500f) * 15f
            } else {
                0f
            }

            val cardTranslationX = if (isTopCard) {
                animatedOffsetX
            } else {
                0f
            }

            CategoryStackedCard(
                category = category,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                pageColor = pageColor,
                cardOffsetX = cardOffsetX,
                cardRotationZ = cardRotationZ,
                cardTranslationX = cardTranslationX,
                isTopCard = isTopCard,
                stackIndex = stackOffset,
                onClick = {
                    if (isTopCard && flipState == FlipAnimationState.IDLE) {
                        onCategoryClick(category.key)
                    }
                },
                onSwipe = { delta ->
                    if (isTopCard && flipState == FlipAnimationState.IDLE) {
                        dragOffsetX += delta
                        isDragging = true
                    }
                },
                onSwipeEnd = {
                    if (isTopCard && isDragging && flipState == FlipAnimationState.IDLE) {
                        scope.launch {
                            when {
                                dragOffsetX < -100 -> {
                                    flipState = FlipAnimationState.FLIP_FORWARD
                                }
                                dragOffsetX > 100 -> {
                                    flipState = FlipAnimationState.FLIP_BACKWARD
                                }
                            }
                            dragOffsetX = 0f
                            isDragging = false
                        }
                    }
                }
            )
        }
    }
}

/**
 * 单个堆叠卡片 - 书页样式
 */
@Composable
fun CategoryStackedCard(
    category: NewsCategory,
    pageWidth: androidx.compose.ui.unit.Dp,
    pageHeight: androidx.compose.ui.unit.Dp,
    pageColor: Color,
    cardOffsetX: Float,
    cardRotationZ: Float,
    cardTranslationX: Float,
    isTopCard: Boolean,
    stackIndex: Int,
    alpha: Float = 1f,
    scale: Float = 1f,
    onClick: () -> Unit,
    onSwipe: (Float) -> Unit,
    onSwipeEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }

    Card(
        modifier = modifier
            .size(pageWidth, pageHeight)
            .graphicsLayer {
                translationX = cardOffsetX + cardTranslationX
                rotationZ = cardRotationZ
                cameraDistance = 12f * density
                rotationY = if (cardTranslationX != 0f) cardTranslationX / 80f else 0f
                this.alpha = alpha
                this.scaleX = scale
                this.scaleY = scale
            }
            .pointerInput(isTopCard) {
                if (isTopCard) {
                    detectHorizontalDragGestures(
                        onDragStart = { },
                        onDragEnd = { onSwipeEnd() },
                        onHorizontalDrag = { _, dragAmount ->
                            onSwipe(dragAmount)
                        }
                    )
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null
            ) { onClick() },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = pageColor
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = if (isTopCard) 8.dp else 4.dp
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            pageColor.copy(alpha = 1f),
                            pageColor.copy(alpha = 0.9f)
                        )
                    )
                )
        ) {
            // 分类名称
            Text(
                text = category.name,
                style = MaterialTheme.typography.titleLarge,
                color = NewsColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

// Preview
@Composable
fun StackedCategoryCardsPreview() {
    val categories = listOf(
        NewsCategory("sports", "体育", NewsColors.CategorySports),
        NewsCategory("domestic", "国内", NewsColors.CategoryDomestic),
        NewsCategory("business", "商业", NewsColors.CategoryBusiness),
        NewsCategory("education", "教育", NewsColors.CategoryEducation),
        NewsCategory("environment", "环境", NewsColors.CategoryEnvironment)
    )
    StackedCategoryCards(categories = categories, onCategoryClick = {})
}