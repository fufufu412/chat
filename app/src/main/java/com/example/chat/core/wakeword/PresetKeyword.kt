package com.example.chat.core.wakeword

/**
 * 预设唤醒词
 *
 * 从模型 keywords.txt 中提取的预设唤醒词
 * 格式：拼音 @关键词
 */
data class PresetKeyword(
    val keyword: String,       // 关键词文本，如 "小爱同学"
    val pinyin: String,        // 拼音，如 "x iǎo ài t óng x ué"
    val displayName: String    // 显示名称
) {
    companion object {
        /**
         * 预设唤醒词列表
         * 来自 sherpa-onnx-kws-zipformer-wenetspeech-3.3M 模型
         */
        val PRESETS = listOf(
            PresetKeyword("你好军哥", "n ǐ h ǎo j ūn g ē", "你好军哥"),
            PresetKeyword("蛋哥蛋哥", "d àn g ē d àn g ē", "蛋哥蛋哥"),
            PresetKeyword("小爱同学", "x iǎo ài t óng x ué", "小爱同学"),
            PresetKeyword("你好问问", "n ǐ h ǎo w èn w èn", "你好问问"),
            PresetKeyword("小艺小艺", "x iǎo y ì x iǎo y ì", "小艺小艺"),
            PresetKeyword("小米小米", "x iǎo m ǐ x iǎo m ǐ", "小米小米"),
            PresetKeyword("林美丽", "l ín m ěi l ì", "林美丽"),
            PresetKeyword("你好西西", "n ǐ h ǎo x ī x ī", "你好西西")
        )

        /**
         * 从关键词文本查找预设
         */
        fun findByKeyword(keyword: String): PresetKeyword? {
            return PRESETS.find { it.keyword == keyword }
        }
    }
}