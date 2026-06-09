package com.example.chat.ui.settings.env

import android.os.Bundle
import android.view.MenuItem
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.databinding.ActivityEnvConfigBinding
import com.example.chat.infra.cli.termux.EnvLoader
import dagger.hilt.android.AndroidEntryPoint

/**
 * .env 环境变量管理界面
 *
 * 允许用户在 app 内编辑 files/.env 文件，无需 root 或文件管理器。
 * 修改后 TermuxTool 下次执行脚本时自动加载新值（调用 EnvLoader.invalidateCache 清缓存）。
 *
 * 界面风格遵循 Morandi 莫兰迪配色，与其他设置界面保持一致。
 */
@AndroidEntryPoint
class EnvConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityEnvConfigBinding

    /** 加载时的原始内容（用于判断是否修改） */
    private var originalContent: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEnvConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        loadContent()
        setupListeners()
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
