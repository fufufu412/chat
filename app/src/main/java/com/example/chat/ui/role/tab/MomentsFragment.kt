package com.example.chat.ui.role.tab

import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.infra.moments.MomentsRepository
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.moments.MomentsAdapter
import com.example.chat.ui.moments.MomentsItem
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

    @Inject
    lateinit var momentsRepository: MomentsRepository

    private lateinit var container: FrameLayout
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: TextView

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
        // FrameLayout 包含 RecyclerView（数据态）和 TextView（空态），二者互斥显示
        this.container = FrameLayout(requireContext()).apply {
            setBackgroundColor(requireContext().getColor(R.color.miku_background))
        }

        recyclerView = RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(context)
            clipToPadding = false
        }
        this.container.addView(
            recyclerView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        emptyView = TextView(requireContext()).apply {
            text = "这里空空如也"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(requireContext().getColor(R.color.miku_text_secondary))
            visibility = View.GONE
        }
        this.container.addView(
            emptyView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        return this.container
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        observeMoments()
    }

    fun refresh() {
        // Flow 是热的，重新订阅会立即拿到当前数据；这里直接重启观察即可
        observeMoments()
    }

    private fun observeMoments() {
        viewLifecycleOwner.lifecycleScope.launch {
            momentsRepository.observePosts().collect { posts ->
                if (posts.isEmpty()) {
                    showEmptyState()
                } else {
                    showMoments(posts)
                }
            }
        }
    }

    private fun showEmptyState() {
        recyclerView.visibility = View.GONE
        emptyView.visibility = View.VISIBLE
    }

    private fun showMoments(posts: List<MomentsItem.Post>) {
        emptyView.visibility = View.GONE
        recyclerView.visibility = View.VISIBLE
        val items = buildMomentsItems(posts)
        recyclerView.adapter = MomentsAdapter(
            items,
            onHeaderBackgroundClick = {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    backgroundPickerLauncher.launch("image/*")
                }
            },
            onLikeClick = { ToastTop.show(requireActivity().findViewById(android.R.id.content), "点赞功能待实现") },
            onCommentClick = { ToastTop.show(requireActivity().findViewById(android.R.id.content), "评论功能待实现") }
        )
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
