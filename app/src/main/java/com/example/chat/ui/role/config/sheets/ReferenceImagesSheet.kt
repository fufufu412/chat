package com.example.chat.ui.role.config.sheets

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.chat.core.response.ReferenceImageConfig
import com.example.chat.core.response.ReferenceImagesConfig
import com.example.chat.ui.role.config.theme.MorandiColors
import com.example.chat.ui.role.config.util.copyUriToInternalStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Sheet: 参考图配置
 *
 * 2 列网格展示已添加的参考图，支持：
 * - 点击 + 添加图片
 * - 长按描述编辑（输入框）
 * - 点击删除按钮移除
 * - 显示当前数量 / 上限
 *
 * @param interactive 是否响应内部交互（关闭动画期间设为 false 避免卡顿）
 */
@Composable
fun ReferenceImagesSheet(
    config: ReferenceImagesConfig,
    onConfirm: (ReferenceImagesConfig) -> Unit,
    onDismiss: () -> Unit,
    interactive: Boolean = true
) {
    var localConfig by remember { mutableStateOf(config) }
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    val scope = rememberCoroutineScope()

    val pickImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (!localConfig.canAddMore()) return@rememberLauncherForActivityResult
        scope.launch {
            val path = withContext(Dispatchers.IO) {
                activity?.let { copyUriToInternalStorage(it, uri, "reference_images") }
            }
            if (path != null) {
                val newImage = ReferenceImageConfig(
                    id = java.util.UUID.randomUUID().toString(),
                    localPath = path,
                    description = "",
                    order = localConfig.images.size,
                    createdAt = System.currentTimeMillis()
                )
                localConfig = localConfig.addImage(newImage)
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = MorandiColors.Surface,
        shadowElevation = 16.dp,
        modifier = Modifier.fillMaxWidth().heightIn(max = 720.dp)
    ) {
        // Column 必须 fillMaxWidth + fillMaxHeight，
        // 否则内部 LazyVerticalGrid 的 2 列宽度和 weight(1f) 高度都会异常
        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
            // 把手
            Box(
                modifier = Modifier
                    .padding(top = 12.dp)
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MorandiColors.Divider)
            )

            // 标题栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = "关闭",
                        tint = MorandiColors.TextSecondary
                    )
                }
                Text(
                    "参考图配置",
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                    color = MorandiColors.TextPrimary
                )
                Text(
                    "${localConfig.images.size}/${ReferenceImagesConfig.MAX_COUNT}",
                    fontSize = 13.sp,
                    color = MorandiColors.TextSecondary
                )
            }

            // 提示条
            Surface(
                color = MorandiColors.HappyTint.copy(alpha = 0.35f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(
                    "参考图用于图片生成时保持人物特征一致。建议上传：身材照、面部特写、常穿的衣服等。",
                    modifier = Modifier.padding(12.dp),
                    fontSize = 12.sp,
                    color = MorandiColors.TextPrimary,
                    lineHeight = 18.sp
                )
            }

            // 网格列表
            if (localConfig.images.isEmpty()) {
                EmptyImagesState(
                    canAdd = localConfig.canAddMore(),
                    onAdd = { pickImageLauncher.launch("image/*") }
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    userScrollEnabled = interactive,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    items(localConfig.images, key = { it.id }) { image ->
                        // wrapContentHeight 让 items 自然撑开
                        // aspectRatio(1f) 在 fillMaxWidth 上才能正常计算
                        ReferenceImageItem(
                            image = image,
                            onDescriptionChange = { newDesc ->
                                localConfig = localConfig.updateDescription(image.id, newDesc)
                            },
                            onDelete = {
                                localConfig = localConfig.removeImage(image.id)
                            }
                        )
                    }
                }
            }

            // 底部按钮行
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 添加按钮
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (localConfig.canAddMore()) {
                        MorandiColors.PrimaryLight.copy(alpha = 0.25f)
                    } else MorandiColors.SurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clickable(enabled = localConfig.canAddMore()) {
                            pickImageLauncher.launch("image/*")
                        }
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Outlined.AddPhotoAlternate,
                            contentDescription = null,
                            tint = if (localConfig.canAddMore()) MorandiColors.Primary else MorandiColors.TextHint,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (localConfig.canAddMore()) "添加参考图" else "已达上限",
                            color = if (localConfig.canAddMore()) MorandiColors.Primary else MorandiColors.TextHint,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                Spacer(Modifier.width(10.dp))

                // 确认按钮
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MorandiColors.Primary,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clickable {
                            onConfirm(localConfig)
                        }
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "完成",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

/**
 * 空状态展示
 */
@Composable
private fun EmptyImagesState(canAdd: Boolean, onAdd: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(
                shape = CircleShape,
                color = MorandiColors.SurfaceVariant,
                modifier = Modifier.size(72.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Outlined.AddPhotoAlternate,
                        contentDescription = null,
                        tint = MorandiColors.TextHint,
                        modifier = Modifier.size(36.dp)
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "还没有参考图",
                fontSize = 14.sp,
                color = MorandiColors.TextPrimary,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "添加参考图，让生成的图片风格一致",
                fontSize = 12.sp,
                color = MorandiColors.TextSecondary
            )
            if (canAdd) {
                Spacer(Modifier.height(16.dp))
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MorandiColors.Primary,
                    modifier = Modifier.clickable(onClick = onAdd)
                ) {
                    Text(
                        "添加图片",
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

/**
 * 单个参考图卡片
 */
@Composable
private fun ReferenceImageItem(
    image: ReferenceImageConfig,
    onDescriptionChange: (String) -> Unit,
    onDelete: () -> Unit
) {
    var description by remember(image.id) { mutableStateOf(image.description) }
    // 外部删除时同步清空
    LaunchedEffect(image.description) {
        if (image.description != description && description.isEmpty()) {
            description = image.description
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MorandiColors.SurfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        // Column 必须 fillMaxWidth，否则内部子项在网格中会被压缩
        Column(modifier = Modifier.fillMaxWidth()) {
            // 图片区域：aspectRatio(1f) 保证正方形，
            // 在 2 列网格中宽度 = (父宽度 - 间距) / 2，高度自然等于宽度
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .background(MorandiColors.Divider)
                    .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
            ) {
                if (image.localPath.startsWith("content://")) {
                    AsyncImage(
                        model = Uri.parse(image.localPath),
                        contentDescription = "参考图",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    AsyncImage(
                        model = File(image.localPath),
                        contentDescription = "参考图",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }

                // 删除按钮（右上角悬浮）
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.5f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(28.dp)
                        .clickable(onClick = onDelete)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "删除",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // 描述输入
            androidx.compose.foundation.text.BasicTextField(
                value = description,
                onValueChange = {
                    description = it
                    onDescriptionChange(it)
                },
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontSize = 12.sp,
                    color = MorandiColors.TextPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                decorationBox = { inner ->
                    Box {
                        if (description.isEmpty()) {
                            Text(
                                "添加说明（可选）",
                                fontSize = 12.sp,
                                color = MorandiColors.TextHint
                            )
                        }
                        inner()
                    }
                }
            )
        }
    }
}
