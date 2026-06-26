package com.example.chat.core.agent.react

import com.example.chat.core.agent.model.AttachedFileInfo

/**
 * 多模态上下文 — 本轮用户消息附带的图片/文件附件。
 *
 * 通过 [EphemeralLayerInjector] 注入到 user message 中，
 * 提示 LLM 使用 analyzeImage / readFile 工具。
 *
 * 设计原则：
 * - 与瞬时上下文分离：文件资源有独立的生命周期和清理策略
 * - 子任务委托时清空：子任务不应误读父任务的附件
 *
 * @param imageFilePaths 用户附带的图片文件路径列表
 * @param attachedFiles 用户附带的非图片文件列表（名称/类型/大小/路径）
 * @param quotedImageBase64 用户引用的图片 base64（引用回复模式）
 */
data class MultimodalContext(
    val imageFilePaths: List<String> = emptyList(),
    val attachedFiles: List<AttachedFileInfo> = emptyList(),
    val quotedImageBase64: String? = null
)
