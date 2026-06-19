package com.example.chat.ui.moments

import android.os.Bundle
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ActivityMomentsBinding
import com.example.chat.infra.config.ConfigManager
import com.example.chat.infra.minio.MinioService
import com.example.chat.infra.storage.MomentsPostDao
import com.example.chat.infra.storage.MomentsPostEntity
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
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

    @Inject
    lateinit var momentsPostDao: MomentsPostDao

    @Inject
    lateinit var minioService: MinioService

    @Inject
    lateinit var configManager: ConfigManager

    @Inject
    lateinit var gson: Gson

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
                    updateBackgroundImage(backgroundPath)
                }
            }
        }
    }

    private fun updateBackgroundImage(path: String) {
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

        // 初始化配置管理器
        lifecycleScope.launch {
            configManager.initialize()
            // 配置就绪后加载朋友圈
            observeMoments()
        }
    }

    /**
     * 观察朋友圈数据变化，自动刷新列表
     */
    private fun observeMoments() {
        lifecycleScope.launch {
            momentsPostDao.getAllPosts().collect { posts ->
                val items = buildMomentsItems(posts)
                updateRecyclerView(items)
            }
        }
    }

    private fun loadMoments() {
        // 由 Flow 自动驱动，这里保留空实现兼容
    }

    private fun updateRecyclerView(items: List<MomentsItem>) {
        val recyclerMoments = findViewById<RecyclerView>(R.id.recyclerMoments)
        recyclerMoments.layoutManager = LinearLayoutManager(this)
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

    /**
     * 从 Room 数据构建朋友圈列表项
     * 图片 URL 通过 MinIO 签名 URL 获取
     */
    private suspend fun buildMomentsItems(posts: List<MomentsPostEntity>): List<MomentsItem> {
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

        // 将 Room 实体转换为 MomentsItem.Post
        for (post in posts) {
            // 解析图片对象名列表
            val imageObjectList: List<String> = try {
                gson.fromJson(post.imageObjects, object : TypeToken<List<String>>() {}.type)
            } catch (e: Exception) {
                emptyList()
            }

            // 获取图片签名 URL
            val imageUrls = mutableListOf<String>()
            for (objName in imageObjectList) {
                try {
                    val url = minioService.getPresignedUrl(objName)
                    imageUrls.add(url)
                } catch (e: Exception) {
                    // 签名 URL 获取失败，跳过该图片
                }
            }

            // 获取视频签名 URL
            var videoUrl: String? = null
            if (!post.videoObject.isNullOrEmpty()) {
                try {
                    videoUrl = minioService.getPresignedUrl(post.videoObject)
                } catch (e: Exception) {
                    // 忽略
                }
            }

            // 解析点赞列表
            val likesList: List<String> = try {
                gson.fromJson(post.likes, object : TypeToken<List<String>>() {}.type)
            } catch (e: Exception) {
                emptyList()
            }

            items.add(MomentsItem.Post(
                id = post.id,
                userId = post.userId,
                userName = post.userName,
                userAvatar = post.userAvatar,
                content = post.content,
                images = imageUrls,
                video = videoUrl,
                videoThumbnail = null,
                timestamp = post.timestamp,
                liked = post.liked,
                likes = likesList,
                location = post.location
            ))
        }

        return items
    }
}
