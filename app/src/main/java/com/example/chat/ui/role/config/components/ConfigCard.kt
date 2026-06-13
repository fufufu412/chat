package com.example.chat.ui.role.config.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.chat.ui.role.config.theme.MorandiColors
import java.io.File

/**
 * 顶栏 — 标题 + 返回 + 预览按钮
 *
 * 设计要点：
 * - 顶部状态栏透明，整体融入背景
 * - 返回按钮：圆形 36dp 触摸区域，箭头图标 20dp
 * - 标题居中截断，字号 17sp，半粗体
 * - 预览按钮：胶囊形 28dp 高度，图标+文字
 * - 底部 0.5dp 分割线，颜色 Divider
 */
@Composable
fun PersonalityTopBar(
    title: String,
    onBack: () -> Unit,
    onPreview: () -> Unit
) {
    Surface(
        color = MorandiColors.Surface,
        shadowElevation = 0.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .statusBarsPadding()
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 返回按钮 — 圆形触摸区域
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ArrowBack,
                        contentDescription = "返回",
                        tint = MorandiColors.TextPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // 标题
                Text(
                    text = title,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                    color = MorandiColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )

                // 预览按钮 — 胶囊形
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MorandiColors.PrimaryLight.copy(alpha = 0.35f),
                    modifier = Modifier
                        .height(32.dp)
                        .clickable(onClick = onPreview)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Visibility,
                            contentDescription = null,
                            tint = MorandiColors.PrimaryDark,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "预览",
                            fontSize = 13.sp,
                            color = MorandiColors.PrimaryDark,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // 底部细分割线
            androidx.compose.material3.HorizontalDivider(
                thickness = 0.5.dp,
                color = MorandiColors.Divider
            )
        }
    }
}

/**
 * 头像卡片
 */
@Composable
fun AvatarCard(avatarPath: String?, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MorandiColors.Surface,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(MorandiColors.PrimaryLight, MorandiColors.Primary)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (avatarPath != null) {
                    AsyncImage(
                        model = File(avatarPath),
                        contentDescription = "头像",
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Text("📷", fontSize = 24.sp)
                }
            }
            Spacer(Modifier.width(16.dp))
            Column {
                Text("角色头像", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = MorandiColors.TextPrimary)
                Text("点击更换头像", fontSize = 12.sp, color = MorandiColors.TextSecondary)
            }
        }
    }
}

/**
 * 配置卡片 — 统一的列表项样式
 */
@Composable
fun ConfigCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tint: Color = MorandiColors.Primary,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MorandiColors.Surface,
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 图标方块
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = title, tint = tint, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = MorandiColors.TextPrimary)
                Text(
                    subtitle,
                    fontSize = 12.sp,
                    color = MorandiColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Icon(
                PersonalityIcons.ChevronRight,
                contentDescription = "展开",
                tint = MorandiColors.TextHint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
