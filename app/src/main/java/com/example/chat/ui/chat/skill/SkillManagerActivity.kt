package com.example.chat.ui.chat.skill

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.agent.parser.FrontmatterParser
import com.example.chat.core.agent.skill.DynamicSkillStore
import com.example.chat.databinding.ActivitySkillManagerBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * 技能详情页
 *
 * 入口：
 * - ChatActivity.onSkillFileLongPress（用户长按聊天中的 SKILL.md 文件卡片）
 *
 * 功能：
 * - 顶部展示 skill 元数据（name / description / domain / requirements / scripts 数量）
 * - 中部列出 SKILL.md 与 scripts/ 下的每个脚本文件，点击走 FileTool 现有预览通道
 * - 底部"删除"按钮：调用 DynamicSkillStore.delete，二次确认弹窗
 */
@AndroidEntryPoint
class SkillManagerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SKILL_ID = "skill_id"
    }

    private lateinit var binding: ActivitySkillManagerBinding
    private lateinit var adapter: SkillFileAdapter

    @Inject
    lateinit var dynamicSkillStore: DynamicSkillStore

    private val skillId: String by lazy {
        intent.getStringExtra(EXTRA_SKILL_ID).orEmpty()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySkillManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.textSkillId.text = skillId

        adapter = SkillFileAdapter(
            onFileClick = { item -> openFilePreview(item) }
        )
        binding.recyclerFiles.layoutManager = LinearLayoutManager(this)
        binding.recyclerFiles.adapter = adapter

        binding.btnDelete.setOnClickListener {
            confirmAndDelete()
        }

        loadSkill()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    /**
     * 加载 skill 元数据 + 文件列表
     */
    private fun loadSkill() {
        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) { collectSkillSnapshot(skillId) }
            if (snapshot == null) {
                binding.textEmptyState.visibility = View.VISIBLE
                binding.recyclerFiles.visibility = View.GONE
                binding.btnDelete.isEnabled = false
                binding.textDescription.text = getString(R.string.skill_manager_not_found)
                return@launch
            }
            binding.textEmptyState.visibility = View.GONE
            binding.recyclerFiles.visibility = View.VISIBLE
            binding.btnDelete.isEnabled = true

            binding.textSkillName.text = snapshot.name.ifBlank { skillId }
            binding.textDescription.text = snapshot.description.ifBlank {
                getString(R.string.skill_manager_no_description)
            }
            binding.textDomain.text = snapshot.domain.ifBlank { "—" }
            binding.textRequirements.text = if (snapshot.requirements.isEmpty()) {
                getString(R.string.skill_manager_no_requirements)
            } else {
                snapshot.requirements.joinToString(", ")
            }

            supportActionBar?.title = snapshot.name.ifBlank { skillId }

            adapter.submit(snapshot.files)
        }
    }

    /**
     * 二次确认后删除 skill
     */
    private fun confirmAndDelete() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.skill_manager_delete_title)
            .setMessage(getString(R.string.skill_manager_delete_message, skillId))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.skill_manager_delete_confirm) { _, _ ->
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        dynamicSkillStore.delete(skillId).isSuccess
                    }
                    if (ok) finish()
                }
            }
            .show()
    }

    /**
     * 复用 FileTool.readFile 同款路径：FileProvider 共享 → 由其他 Activity 预览。
     * 这里仅触发 ACTION_VIEW + file:// 共享给系统选择器，由用户选择预览应用。
     * 完整 Markdown 预览集成在 ChatFilesActivity 中已实现，可在后续迭代对齐。
     */
    private fun openFilePreview(item: SkillFileAdapter.Item) {
        val file = File(item.filePath)
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "text/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, getString(R.string.skill_manager_open_with))
        try {
            startActivity(chooser)
        } catch (_: Exception) {
            // 系统无应用可处理，降级为 share
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, getString(R.string.skill_manager_share)))
        }
    }

    /**
     * 同步收集 skill 快照
     */
    private data class SkillSnapshot(
        val name: String,
        val description: String,
        val domain: String,
        val requirements: List<String>,
        val files: List<SkillFileAdapter.Item>,
    )

    private fun collectSkillSnapshot(id: String): SkillSnapshot? {
        if (id.isBlank()) return null
        val skillDir = com.example.chat.core.agent.skill.SkillsPath.skillDir(this, id)
        if (!skillDir.isDirectory) return null

        val skillMdFile = File(skillDir, com.example.chat.core.agent.skill.SkillsPath.SKILL_MD)
        var name = id
        var description = ""
        var domain = ""
        val requirements = mutableListOf<String>()

        if (skillMdFile.exists()) {
            val raw = runCatching { skillMdFile.readText() }.getOrNull().orEmpty()
            val parsed = runCatching { FrontmatterParser.parse(raw) }.getOrNull()
            parsed?.fields?.let { fields ->
                name = fields["name"]?.toString()?.takeIf { it.isNotBlank() } ?: name
                description = fields["description"]?.toString().orEmpty()
                domain = fields["metadata.domain"]?.toString().orEmpty()
                @Suppress("UNCHECKED_CAST")
                val reqs = fields["metadata.requirements"] as? List<*>
                if (reqs != null) {
                    requirements.addAll(reqs.mapNotNull { it?.toString() })
                }
            }
        }

        val files = mutableListOf<SkillFileAdapter.Item>()

        // 1) SKILL.md 主文件置顶
        if (skillMdFile.exists()) {
            files += SkillFileAdapter.Item(
                fileName = com.example.chat.core.agent.skill.SkillsPath.SKILL_MD,
                fileType = "md",
                fileSize = skillMdFile.length(),
                filePath = skillMdFile.absolutePath,
            )
        }

        // 2) scripts/ 子目录
        val scriptsDir = File(skillDir, com.example.chat.core.agent.skill.SkillsPath.SCRIPTS)
        if (scriptsDir.isDirectory) {
            scriptsDir.listFiles { f -> f.isFile }
                ?.sortedBy { it.name }
                ?.forEach { sf ->
                    files += SkillFileAdapter.Item(
                        fileName = sf.name,
                        fileType = sf.extension.lowercase().ifEmpty { "txt" },
                        fileSize = sf.length(),
                        filePath = sf.absolutePath,
                    )
                }
        }

        return SkillSnapshot(
            name = name,
            description = description,
            domain = domain,
            requirements = requirements,
            files = files,
        )
    }
}