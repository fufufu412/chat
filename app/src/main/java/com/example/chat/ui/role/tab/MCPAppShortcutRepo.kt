package com.example.chat.ui.role.tab

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MCPAppShortcutRepo @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gson: Gson
) {
    private val prefs: SharedPreferences = context.getSharedPreferences(
        PREFS_NAME, Context.MODE_PRIVATE
    )

    fun getAll(): List<MCPAppShortcut> {
        val json = prefs.getString(KEY_SHORTCUTS, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<MCPAppShortcut>>() {}.type
            gson.fromJson(json, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(shortcut: MCPAppShortcut) {
        val list = getAll().toMutableList()
        list.add(shortcut)
        save(list)
    }

    fun remove(id: String) {
        val list = getAll().filter { it.id != id }
        save(list)
    }

    fun update(shortcut: MCPAppShortcut) {
        val list = getAll().map { if (it.id == shortcut.id) shortcut else it }
        save(list)
    }

    fun exists(serverId: String, toolName: String): Boolean {
        return getAll().any { it.serverId == serverId && it.toolName == toolName }
    }

    private fun save(list: List<MCPAppShortcut>) {
        prefs.edit().putString(KEY_SHORTCUTS, gson.toJson(list)).apply()
    }

    companion object {
        private const val PREFS_NAME = "mcp_app_shortcuts"
        private const val KEY_SHORTCUTS = "shortcuts"
    }
}
