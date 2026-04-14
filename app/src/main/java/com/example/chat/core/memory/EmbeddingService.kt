package com.example.chat.core.memory

/**
 * 嵌入服务接口
 * 用于将文本转换为向量表示
 */
interface EmbeddingService {
    /**
     * 获取单个文本的嵌入向量
     * @param text 输入文本
     * @return 嵌入向量（浮点数列表）
     */
    suspend fun getEmbedding(text: String): List<Float>

    /**
     * 批量获取文本的嵌入向量
     * @param texts 输入文本列表
     * @return 嵌入向量列表
     */
    suspend fun getBatchEmbeddings(texts: List<String>): List<List<Float>>
}