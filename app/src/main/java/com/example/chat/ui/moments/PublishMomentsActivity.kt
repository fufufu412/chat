package com.example.chat.ui.moments

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.databinding.ActivityPublishMomentsBinding
import com.example.chat.infra.location.LocationManager
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class PublishMomentsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPublishMomentsBinding

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var locationManager: LocationManager

    // 已选择的媒体文件路径列表
    private val selectedMedia = mutableListOf<PublishMedia>()

    // 媒体适配器（网格形式）
    private lateinit var mediaAdapter: PublishMediaGridAdapter

    // 位置信息
    private var currentLocation: String? = null

    // 图片选择器
    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        uris.forEach { uri ->
            lifecycleScope.launch {
                val path = copyMediaToInternalStorage(uri)
                if (path != null) {
                    selectedMedia.add(PublishMedia(path, false))
                    updateMediaList()
                }
            }
        }
    }

    // 视频选择器
    private val videoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            lifecycleScope.launch {
                val path = copyMediaToInternalStorage(it)
                if (path != null) {
                    selectedMedia.add(PublishMedia(path, true))
                    updateMediaList()
                }
            }
        }
    }

    // 位置权限请求
    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineLocationGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
        val coarseLocationGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] ?: false
        if (fineLocationGranted || coarseLocationGranted) {
            getAmapLocation()
        } else {
            Toast.makeText(this, "需要定位权限才能使用此功能", Toast.LENGTH_SHORT).show()
        }
    }

    data class PublishMedia(
        val path: String,
        val isVideo: Boolean = false
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPublishMomentsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupUI()
        loadUserInfo()
    }

    private fun setupUI() {
        // 关闭按钮
        binding.btnClose.setOnClickListener {
            finish()
        }

        // 发送按钮
        binding.btnSend.setOnClickListener {
            val content = binding.editContent.text.toString().trim()
            if (content.isEmpty() && selectedMedia.isEmpty()) {
                Toast.makeText(this, "请输入内容或选择图片", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // TODO: 调用 API 发布朋友圈，附带 currentLocation
            Toast.makeText(this, "发布功能待实现", Toast.LENGTH_SHORT).show()
            finish()
        }

        // 初始化媒体列表（网格形式）
        mediaAdapter = PublishMediaGridAdapter(
            mediaList = selectedMedia,
            onRemoveClick = { position ->
                selectedMedia.removeAt(position)
                updateMediaList()
            }
        )

        binding.recyclerMedia.layoutManager = GridLayoutManager(this, 3)
        binding.recyclerMedia.adapter = mediaAdapter

        // 底部工具栏按钮
        binding.btnPhoto.setOnClickListener {
            imagePickerLauncher.launch("image/*")
        }

        binding.btnVideo.setOnClickListener {
            videoPickerLauncher.launch("video/*")
        }

        binding.btnMention.setOnClickListener {
            Toast.makeText(this, "提到功能待实现", Toast.LENGTH_SHORT).show()
        }

        binding.btnLocation.setOnClickListener {
            checkLocationPermissionAndGet()
        }

        // 删除位置按钮
        binding.btnRemoveLocation.setOnClickListener {
            currentLocation = null
            binding.layoutLocation.visibility = View.GONE
        }
    }

    private fun checkLocationPermissionAndGet() {
        when {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED -> {
                getAmapLocation()
            }
            else -> {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        }
    }

    private fun getAmapLocation() {
        Toast.makeText(this, "正在获取位置...", Toast.LENGTH_SHORT).show()

        lifecycleScope.launch {
            val location = locationManager.getCurrentLocation(15000)
            if (location != null) {
                currentLocation = locationManager.getAddressDescription(location)
                binding.layoutLocation.visibility = View.VISIBLE
                binding.textLocation.text = currentLocation
            } else {
                Toast.makeText(this@PublishMomentsActivity, "获取位置失败，请检查 API Key 是否正确", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateLocationDisplay() {
        if (!currentLocation.isNullOrEmpty()) {
            binding.layoutLocation.visibility = View.VISIBLE
            binding.textLocation.text = currentLocation
        } else {
            binding.layoutLocation.visibility = View.GONE
        }
    }

    private fun loadUserInfo() {
        // 加载用户头像
        val userAvatar = preferencesStorage.userAvatarPath
        if (!userAvatar.isNullOrEmpty()) {
            binding.imageAvatar.load(File(userAvatar)) {
                crossfade(true)
                placeholder(R.drawable.icon)
                error(R.drawable.icon)
                transformations(CircleCropTransformation())
            }
        }

        // 加载用户昵称
        binding.textNickname.text = preferencesStorage.userNickname ?: "我"
    }

    private fun showMediaPicker() {
        val bottomSheet = layoutInflater.inflate(R.layout.bottom_sheet_publish_moments, null)

        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        dialog.setContentView(bottomSheet)

        bottomSheet.findViewById<View>(R.id.optionCamera)?.setOnClickListener {
            dialog.dismiss()
            Toast.makeText(this, "拍照功能待实现", Toast.LENGTH_SHORT).show()
        }

        bottomSheet.findViewById<View>(R.id.optionGallery)?.setOnClickListener {
            dialog.dismiss()
            imagePickerLauncher.launch("image/*")
        }

        bottomSheet.findViewById<View>(R.id.optionVideo)?.setOnClickListener {
            dialog.dismiss()
            videoPickerLauncher.launch("video/*")
        }

        dialog.show()
    }

    private fun updateMediaList() {
        mediaAdapter.notifyDataSetChanged()
        binding.recyclerMedia.visibility = if (selectedMedia.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private suspend fun copyMediaToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val mediaDir = File(filesDir, "moments_media")
            if (!mediaDir.exists()) {
                mediaDir.mkdirs()
            }
            val extension = if (uri.toString().contains("video")) "mp4" else "jpg"
            val mediaFile = File(mediaDir, "${UUID.randomUUID()}.$extension")
            mediaFile.outputStream().use { outputStream ->
                inputStream.use { inputStream2 ->
                    inputStream2.copyTo(outputStream)
                }
            }
            mediaFile.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}
