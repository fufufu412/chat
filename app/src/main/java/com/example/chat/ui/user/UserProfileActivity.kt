package com.example.chat.ui.user

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.databinding.ActivityUserProfileBinding
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class UserProfileActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUserProfileBinding

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    private var pendingAvatarPath: String? = null

    private val avatarPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { selectedUri ->
            val avatarPath = copyAvatarToInternalStorage(selectedUri)
            if (avatarPath != null) {
                pendingAvatarPath = avatarPath
                binding.imageUserAvatar.load(File(avatarPath)) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
            }
        }
    }

    private fun copyAvatarToInternalStorage(uri: Uri): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val avatarDir = File(filesDir, "avatars")
            if (!avatarDir.exists()) {
                avatarDir.mkdirs()
            }
            val avatarFile = File(avatarDir, "${UUID.randomUUID()}.jpg")
            avatarFile.outputStream().use { outputStream ->
                inputStream.use { inputStream2 ->
                    inputStream2.copyTo(outputStream)
                }
            }
            avatarFile.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUserProfileBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadUserData()
        setupListeners()
    }

    private fun loadUserData() {
        // Load avatar
        val avatarPath = preferencesStorage.userAvatarPath
        if (!avatarPath.isNullOrEmpty()) {
            binding.imageUserAvatar.load(File(avatarPath)) {
                crossfade(true)
                placeholder(R.drawable.icon)
                error(R.drawable.icon)
            }
        }

        // Load nickname
        binding.editNickname.setText(preferencesStorage.userNickname)
    }

    private fun setupListeners() {
        // Back button
        binding.btnBack.setOnClickListener {
            finish()
        }

        // Change avatar button
        binding.btnChangeAvatar.setOnClickListener {
            avatarPickerLauncher.launch("image/*")
        }

        // Avatar image click
        binding.imageUserAvatar.setOnClickListener {
            avatarPickerLauncher.launch("image/*")
        }

        // Save button
        binding.btnSave.setOnClickListener {
            saveUserData()
        }
    }

    private fun saveUserData() {
        val nickname = binding.editNickname.text.toString().trim()
        if (nickname.isNotEmpty()) {
            preferencesStorage.userNickname = nickname
        }

        // Save avatar if changed
        pendingAvatarPath?.let {
            preferencesStorage.userAvatarPath = it
        }

        Toast.makeText(this, "保存成功", Toast.LENGTH_SHORT).show()
        finish()
    }
}
