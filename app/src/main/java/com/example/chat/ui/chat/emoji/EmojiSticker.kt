package com.example.chat.ui.chat.emoji

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import java.io.FileOutputStream

/**
 * 表情包数据模型
 * 使用 assets/emoji/ 目录下的图片文件
 */
data class EmojiSticker(
    val id: String,
    val name: String,
    val fileName: String,  // assets/emoji/ 下的文件名，如 "sad.gif"
    val description: String = "",  // 表情包描述（来自 emojis.json）
    val emotionTags: List<String> = emptyList()  // 情绪标签（来自 emojis.json）
) {
    /**
     * 获取 assets URI
     * 格式: file:///android_asset/emoji/emoji_1.png
     */
    fun getAssetUri(): Uri {
        return "file:///android_asset/emoji/$fileName".toUri()
    }
}

/**
 * 表情包资源加载辅助函数
 */
object EmojiStickerLoader {
    private const val EMOJI_DIR = "emoji"
    private const val EMOJIS_JSON = "emojis.json"

    /**
     * 从 assets/emojis.json 加载表情包列表
     */
    fun loadStickersFromAssets(context: Context): List<EmojiSticker> {
        return try {
            val json = context.assets.open("$EMOJI_DIR/$EMOJIS_JSON").bufferedReader().use { it.readText() }
            parseEmojisJson(json)
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    /**
     * 预加载所有表情包到缓存目录
     * 启动时调用，避免系统清理缓存后首次使用需要等待复制
     */
    fun preloadAllStickers(context: Context) {
        val stickers = loadStickersFromAssets(context)
        stickers.forEach { sticker ->
            copyToCache(context, sticker)
        }
    }

    /**
     * 解析 emojis.json
     */
    private fun parseEmojisJson(json: String): List<EmojiSticker> {
        return try {
            val gson = com.google.gson.Gson()
            val root = gson.fromJson(json, EmojiRoot::class.java)
            root.stickers.map { sticker ->
                EmojiSticker(
                    id = sticker.id,
                    name = sticker.name,
                    fileName = sticker.fileName,
                    description = sticker.description,
                    emotionTags = sticker.emotionTags
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    /**
     * 将 assets 中的表情包图片复制到缓存目录
     * 返回缓存文件的 Uri，用于发送
     */
    fun copyToCache(context: Context, sticker: EmojiSticker): Uri? {
        return try {
            val cacheDir = File(context.cacheDir, "emoji_stickers")
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }

            val destFile = File(cacheDir, "${sticker.id}_${sticker.fileName}")

            // 如果缓存已存在，直接返回
            if (destFile.exists()) {
                return Uri.fromFile(destFile)
            }

            // 从 assets 复制到缓存
            context.assets.open("$EMOJI_DIR/${sticker.fileName}").use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            }

            Uri.fromFile(destFile)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * JSON 数据结构
     */
    private data class EmojiRoot(val stickers: List<EmojiStickerJson>)
    private data class EmojiStickerJson(
        val id: String,
        val name: String,
        val fileName: String,
        val description: String = "",
        val emotionTags: List<String> = emptyList()
    )
}
