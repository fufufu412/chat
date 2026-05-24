package com.example.chat.ui.settings.device

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.databinding.ActivityUiTreeBlacklistBinding
import com.example.chat.infra.cli.security.UITreeSecurityFilter
import com.example.chat.infra.storage.PreferencesStorage

class UITreeBlacklistActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUiTreeBlacklistBinding
    private lateinit var preferencesStorage: PreferencesStorage
    private lateinit var adapter: BlacklistAppAdapter
    private val userBlacklist = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUiTreeBlacklistBinding.inflate(layoutInflater)
        setContentView(binding.root)

        preferencesStorage = PreferencesStorage(this)
        userBlacklist.addAll(preferencesStorage.uiTreeBlacklistApps)

        setupToolbar()
        loadApps()
        setupSearch()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "UI树应用屏蔽"
        }
    }

    private fun loadApps() {
        val packages = packageManager.getInstalledPackages(0)
            .sortedWith(compareBy<android.content.pm.PackageInfo> { pkg ->
                val isBlocked = UITreeSecurityFilter.isBuiltInSensitiveApp(pkg.packageName)
                        || pkg.packageName in userBlacklist
                if (isBlocked) 0 else 1
            }.thenBy { pkg ->
                try {
                    pkg.applicationInfo?.loadLabel(packageManager)?.toString() ?: pkg.packageName
                } catch (e: Exception) {
                    pkg.packageName
                }
            })

        adapter = BlacklistAppAdapter(packages, userBlacklist) { _, _ ->
            saveBlacklist()
            updateSummary()
        }

        binding.recyclerApps.layoutManager = LinearLayoutManager(this)
        binding.recyclerApps.adapter = adapter
        updateSummary()
    }

    private fun setupSearch() {
        binding.editSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                adapter.filterByQuery(s?.toString() ?: "", this@UITreeBlacklistActivity)
            }
        })
    }

    private fun saveBlacklist() {
        preferencesStorage.uiTreeBlacklistApps = userBlacklist
        UITreeSecurityFilter.reloadUserBlacklist()
    }

    private fun updateSummary() {
        val builtInCount = adapter.getBuiltInCount()
        val totalBlocked = adapter.getBlockedCount()
        binding.textBlacklistSummary.text = "已屏蔽 ${totalBlocked} 个应用（内置 ${builtInCount} 个）"
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
