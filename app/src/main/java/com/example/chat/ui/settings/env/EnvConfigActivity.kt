package com.example.chat.ui.settings.env

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.R
import com.example.chat.databinding.ActivityEnvConfigBinding
import com.example.chat.infra.cli.termux.EnvLoader
import com.example.chat.infra.storage.SecureStorage
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * .env 环境变量管理界面
 *
 * 允许用户在 app 内编辑 files/.env 文件，无需 root 或文件管理器。
 * 修改后 TermuxTool 下次执行脚本时自动加载新值（调用 EnvLoader.invalidateCache 清缓存）。
 *
 * 进入界面需要密码验证，密码使用 AES256_GCM 加密存储。
 * 首次使用时需要设置密码，后续进入需要输入密码验证。
 *
 * 界面风格遵循 Morandi 莫兰迪配色，与其他设置界面保持一致。
 */
@AndroidEntryPoint
class EnvConfigActivity : AppCompatActivity() {

    @Inject
    lateinit var secureStorage: SecureStorage

    private lateinit var binding: ActivityEnvConfigBinding

    /** 加载时的原始内容（用于判断是否修改） */
    private var originalContent: String = ""

    /** 是否已通过密码验证 */
    private var isAuthenticated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEnvConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()

        val savedPassword = secureStorage.getEnvConfigPassword()
        if (savedPassword != null) {
            // 已设置密码，弹出验证弹窗
            showPasswordVerifyDialog()
        } else {
            // 未设置密码，弹出设置密码弹窗
            showSetPasswordDialog()
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "环境变量配置"
        }
    }

    /**
     * 首次进入时确保 .env 文件存在（从模板创建），然后加载内容
     */
    private fun loadContent() {
        EnvLoader.createDefaultIfAbsent(this)
        originalContent = EnvLoader.readEnvContent(this)
        binding.editEnvContent.setText(originalContent)
        updateStats()
    }

    private fun setupListeners() {
        binding.btnSave.setOnClickListener { onSave() }
        binding.btnReset.setOnClickListener { onReset() }
    }

    private fun onSave() {
        val newContent = binding.editEnvContent.text.toString()
        if (newContent == originalContent) {
            Toast.makeText(this, "内容未变化", Toast.LENGTH_SHORT).show()
            return
        }

        val success = EnvLoader.writeEnvContent(this, newContent)
        if (success) {
            originalContent = newContent
            updateStats()
            Toast.makeText(this, "已保存，下次执行脚本时生效", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "保存失败，请检查文件权限", Toast.LENGTH_LONG).show()
        }
    }

    private fun onReset() {
        AlertDialog.Builder(this)
            .setTitle("重置为默认模板")
            .setMessage("将覆盖当前 .env 文件内容，确定继续？")
            .setPositiveButton("确定") { _, _ ->
                val success = EnvLoader.resetToDefault(this)
                if (success) {
                    originalContent = EnvLoader.readEnvContent(this)
                    binding.editEnvContent.setText(originalContent)
                    updateStats()
                    Toast.makeText(this, "已重置为默认模板", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "重置失败", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 更新统计信息：变量数 + 修改状态
     */
    private fun updateStats() {
        val content = binding.editEnvContent.text.toString()
        val varCount = countVariables(content)
        val modified = content != originalContent
        val status = if (modified) "已修改（未保存）" else "未修改"
        binding.textEnvStats.text = "$varCount 个变量 · $status"
    }

    /**
     * 统计有效变量数（排除空行和注释）
     */
    private fun countVariables(content: String): Int {
        return content.lines().count { line ->
            val trimmed = line.trim()
            trimmed.isNotEmpty() &&
                !trimmed.startsWith("#") &&
                trimmed.contains("=")
        }
    }

    /**
     * 显示设置密码弹窗（首次使用）
     */
    private fun showSetPasswordDialog() {
        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(this@EnvConfigActivity)
                .inflate(R.layout.dialog_modern_single_input, null)
            setContentView(view)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = "设置环境配置密码"

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
                finish()
            }

            // 提示文字
            val textHint = view.findViewById<TextView>(R.id.textHint)
            textHint.text = "首次进入需要设置密码，后续进入需要输入密码验证"
            textHint.visibility = android.view.View.VISIBLE

            // 输入框
            val editInput = view.findViewById<TextInputEditText>(R.id.editInput)
            val inputLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.inputLayout)
            editInput.hint = "请输入密码"
            inputLayout.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
                finish()
            }

            // 保存按钮
            view.findViewById<TextView>(R.id.btnSave).apply {
                text = "设置"
                setOnClickListener {
                    val password = editInput.text.toString().trim()
                    if (password.isEmpty()) {
                        Toast.makeText(this@EnvConfigActivity, "密码不能为空", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    if (password.length < 4) {
                        Toast.makeText(this@EnvConfigActivity, "密码至少4位", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    secureStorage.storeEnvConfigPassword(password)
                    isAuthenticated = true
                    dismiss()
                    onAuthenticated()
                }
            }

            setCanceledOnTouchOutside(false)
            behavior.apply {
                isFitToContents = true
                skipCollapsed = false
                isHideable = true
                state = BottomSheetBehavior.STATE_EXPANDED
            }
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
            setOnCancelListener { finish() }
            show()
        }
    }

    /**
     * 显示验证密码弹窗
     */
    private fun showPasswordVerifyDialog() {
        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(this@EnvConfigActivity)
                .inflate(R.layout.dialog_modern_single_input, null)
            setContentView(view)

            // 标题
            view.findViewById<TextView>(R.id.textTitle).text = "输入密码"

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
                finish()
            }

            // 提示文字
            val textHint = view.findViewById<TextView>(R.id.textHint)
            textHint.text = "请输入密码以访问环境变量配置"
            textHint.visibility = android.view.View.VISIBLE

            // 输入框
            val editInput = view.findViewById<TextInputEditText>(R.id.editInput)
            val inputLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.inputLayout)
            editInput.hint = "请输入密码"
            inputLayout.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
                finish()
            }

            // 确认按钮
            view.findViewById<TextView>(R.id.btnSave).apply {
                text = "确认"
                setOnClickListener {
                    val inputPassword = editInput.text.toString().trim()
                    val savedPassword = secureStorage.getEnvConfigPassword()
                    if (inputPassword == savedPassword) {
                        isAuthenticated = true
                        dismiss()
                        onAuthenticated()
                    } else {
                        Toast.makeText(this@EnvConfigActivity, "密码错误", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            setCanceledOnTouchOutside(false)
            behavior.apply {
                isFitToContents = true
                skipCollapsed = false
                isHideable = true
                state = BottomSheetBehavior.STATE_EXPANDED
            }
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
            setOnCancelListener { finish() }
            show()
        }
    }

    /**
     * 验证通过后加载界面内容
     */
    private fun onAuthenticated() {
        loadContent()
        setupListeners()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                val currentContent = binding.editEnvContent.text.toString()
                if (currentContent != originalContent) {
                    AlertDialog.Builder(this)
                        .setTitle("放弃修改？")
                        .setMessage("当前有未保存的修改，确定退出？")
                        .setPositiveButton("确定") { _, _ -> finish() }
                        .setNegativeButton("取消", null)
                        .show()
                } else {
                    finish()
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
