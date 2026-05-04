package com.example.chat.ui.moments

import android.net.Uri
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ActivityMomentsBinding
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class MomentsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMomentsBinding

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var secureStorage: SecureStorage

    private var pendingBackgroundImage: String? = null

    // 背景图选择器
    private val backgroundPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { selectedUri ->
            lifecycleScope.launch {
                val backgroundPath = copyBackgroundToInternalStorage(selectedUri)
                if (backgroundPath != null) {
                    secureStorage.momentsBackgroundImage = backgroundPath
                    // 刷新背景图显示
                    updateBackgroundImage(backgroundPath)
                }
            }
        }
    }

    private fun updateBackgroundImage(path: String) {
        // 通知适配器刷新，或者直接更新 header
        loadMoments()
    }

    private suspend fun copyBackgroundToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val backgroundDir = File(filesDir, "moments")
            if (!backgroundDir.exists()) {
                backgroundDir.mkdirs()
            }
            val backgroundFile = File(backgroundDir, "${UUID.randomUUID()}.jpg")
            backgroundFile.outputStream().use { outputStream ->
                inputStream.use { inputStream2 ->
                    inputStream2.copyTo(outputStream)
                }
            }
            backgroundFile.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMomentsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadMoments()
    }

    private fun loadMoments() {
        val recyclerMoments = findViewById<RecyclerView>(R.id.recyclerMoments)
        recyclerMoments.layoutManager = LinearLayoutManager(this)

        // 构建朋友圈数据（待接入真实数据源）
        val items = buildMomentsData()
        recyclerMoments.adapter = MomentsAdapter(items) {
            // 背景图点击事件
            backgroundPickerLauncher.launch("image/*")
        }

        // 列表加载淡入动画
        recyclerMoments.alpha = 0f
        recyclerMoments.animate()
            .alpha(1f)
            .setDuration(300)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
    }

    private fun buildMomentsData(): List<MomentsItem> {
        val items = mutableListOf<MomentsItem>()

        // 用户头部信息
        val userNickname = preferencesStorage.userNickname ?: "我"
        val userAvatar = preferencesStorage.userAvatarPath
        val backgroundImage = secureStorage.momentsBackgroundImage

        items.add(MomentsItem.Header(
            backgroundImage = backgroundImage,
            avatar = userAvatar,
            nickname = userNickname
        ))

        // 模拟朋友圈帖子数据（待接入真实数据源）
        items.add(MomentsItem.Post(
            id = "1",
            userId = "user1",
            userName = "张三",
            userAvatar = null,
            content = "今天天气真好！出门散散步，感受春天的气息。🌸",
            images = listOf(
                "https://picsum.photos/200/200?random=1",
                "https://picsum.photos/200/200?random=2",
                "https://picsum.photos/200/200?random=3"
            ),
            timestamp = System.currentTimeMillis() - 300000 // 5分钟前
        ))

        items.add(MomentsItem.Post(
            id = "2",
            userId = "user2",
            userName = "李四",
            userAvatar = null,
            content = "分享一组美食图片，看着都饿了！",
            images = listOf(
                "https://picsum.photos/200/200?random=4",
                "https://picsum.photos/200/200?random=5"
            ),
            timestamp = System.currentTimeMillis() - 3600000 // 1小时前
        ))

        items.add(MomentsItem.Post(
            id = "3",
            userId = "user3",
            userName = "王五",
            userAvatar = null,
            content = "周末愉快！看了场电影，很不错推荐给大家。",
            images = emptyList(),
            video = "https://example.com/video.mp4",
            videoThumbnail = "https://picsum.photos/200/150?random=6",
            timestamp = System.currentTimeMillis() - 86400000 // 1天前
        ))

        items.add(MomentsItem.Post(
            id = "4",
            userId = "user4",
            userName = "赵六",
            userAvatar = null,
            content = "新买的相机到了，迫不及待想试试效果！",
            images = listOf(
                "https://picsum.photos/200/200?random=7",
                "https://picsum.photos/200/200?random=8",
                "https://picsum.photos/200/200?random=9",
                "https://picsum.photos/200/200?random=10"
            ),
            timestamp = System.currentTimeMillis() - 172800000 // 2天前
        ))

        return items
    }
}
