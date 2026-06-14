package com.example.chat.core.agent.protocol.toolcall

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * JsonObject 便捷扩展
 *
 * 消除元工具解码中重复的 json.get("key")?.asString ?: "" 模式。
 * 所有方法对齐现有元工具中的默认值行为。
 */
object JsonExt {

    fun JsonObject.getString(key: String): String =
        get(key)?.asString ?: ""

    fun JsonObject.getStringOrNull(key: String): String? =
        get(key)?.asString

    fun JsonObject.getInt(key: String, default: Int = 0): Int =
        get(key)?.asInt ?: default

    fun JsonObject.getFloat(key: String, default: Float = 0f): Float =
        get(key)?.asFloat ?: default

    fun JsonObject.getBoolean(key: String, default: Boolean = false): Boolean =
        get(key)?.asBoolean ?: default

    fun JsonObject.getStringList(key: String): List<String>? {
        val arr = get(key)?.asJsonArray ?: return null
        return arr.mapNotNull { it?.asString }
    }

    fun JsonObject.getStringListOrEmpty(key: String): List<String> =
        getStringList(key) ?: emptyList()

    fun JsonObject.getJsonObject(key: String): JsonObject? =
        get(key)?.asJsonObject

    fun JsonObject.getJsonArray(key: String): JsonArray? =
        get(key)?.asJsonArray

    fun JsonArray.toStringList(): List<String> =
        mapNotNull { it?.asString }

    fun JsonArray.toJsonObjectList(): List<JsonObject> =
        mapNotNull { it?.asJsonObject }
}
