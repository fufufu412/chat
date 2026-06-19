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
import com.example.chat.infra.moments.MomentsRepository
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

    @Inject
    lateinit var minioService: MinioService

    @Inject
    lateinit var configManager: ConfigManager

    @Inject
    lateinit var momentsRepository: MomentsRepository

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
        // Header 重新由 Flow 渲染时构造，这里无需额外动作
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
            momentsRepository.observePosts().collect { posts ->
                val items = buildMomentsItems(posts)
                updateRecyclerView(items)
            }
        }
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
     * 在帖子列表前拼上 Header（用户头像/昵称/朋友圈背景图）。
     */
    private fun buildMomentsItems(posts: List<MomentsItem.Post>): List<MomentsItem> {
        val header = MomentsItem.Header(
            backgroundImage = secureStorage.momentsBackgroundImage,
            avatar = preferencesStorage.userAvatarPath,
            nickname = preferencesStorage.userNickname ?: "我"
        )
        return listOf<MomentsItem>(header) + posts
    }
}
