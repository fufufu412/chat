package com.example.chat.ui.role.tab

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.moments.MomentsAdapter
import com.example.chat.ui.moments.MomentsItem
import com.example.chat.ui.common.UiNotifier
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class MomentsFragment : Fragment() {

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var secureStorage: SecureStorage

    private lateinit var recyclerView: RecyclerView

    private val backgroundPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { selectedUri ->
            lifecycleScope.launch {
                val backgroundPath = copyBackgroundToInternalStorage(selectedUri)
                if (backgroundPath != null) {
                    secureStorage.momentsBackgroundImage = backgroundPath
                    refresh()
                }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        recyclerView = RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(context)
            setBackgroundColor(requireContext().getColor(R.color.miku_background))
            clipToPadding = false
        }
        return recyclerView
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        loadMoments()
    }

    fun refresh() {
        loadMoments()
    }

    private fun loadMoments() {
        val userNickname = preferencesStorage.userNickname ?: "我"
        val userAvatar = preferencesStorage.userAvatarPath
        val backgroundImage = secureStorage.momentsBackgroundImage

        val items = buildMomentsData(userNickname, userAvatar, backgroundImage)
        recyclerView.adapter = MomentsAdapter(
            items,
            onHeaderBackgroundClick = { backgroundPickerLauncher.launch("image/*") },
            onLikeClick = { UiNotifier.info(requireActivity().findViewById(android.R.id.content), "点赞功能待实现") },
            onCommentClick = { UiNotifier.info(requireActivity().findViewById(android.R.id.content), "评论功能待实现") }
        )
    }

    private fun buildMomentsData(
        nickname: String,
        avatar: String?,
        backgroundImage: String?
    ): List<MomentsItem> {
        val items = mutableListOf<MomentsItem>()

        items.add(MomentsItem.Header(
            backgroundImage = backgroundImage,
            avatar = avatar,
            nickname = nickname
        ))

        // 模拟朋友圈帖子数据
        items.add(MomentsItem.Post(
            id = "1",
            userId = "user1",
            userName = "张三",
            userAvatar = null,
            content = "今天天气真好！出门散散步，感受春天的气息。",
            images = listOf(
                "https://picsum.photos/200/200?random=1",
                "https://picsum.photos/200/200?random=2",
                "https://picsum.photos/200/200?random=3"
            ),
            timestamp = System.currentTimeMillis() - 300000,
            likes = listOf("李四", "王五"),
            comments = listOf(
                MomentsItem.Comment("c1", "user2", "李四", "天气确实不错！", 0),
                MomentsItem.Comment("c2", "user3", "王五", "春天来了", 0)
            )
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
            timestamp = System.currentTimeMillis() - 3600000,
            likes = listOf("张三"),
            comments = listOf(
                MomentsItem.Comment("c3", "user1", "张三", "看着好想吃啊", 0)
            )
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
            timestamp = System.currentTimeMillis() - 86400000,
            likes = emptyList(),
            comments = emptyList()
        ))

        return items
    }

    private suspend fun copyBackgroundToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = requireContext().contentResolver.openInputStream(uri) ?: return null
            val backgroundDir = File(requireContext().filesDir, "moments")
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

    companion object {
        fun newInstance() = MomentsFragment()
    }
}
