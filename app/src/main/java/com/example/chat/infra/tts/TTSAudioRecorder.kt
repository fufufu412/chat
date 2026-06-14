package com.example.chat.infra.tts

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * TTS 音频累积保存服务
 * 监听 TTS 音频流，累积 PCM 数据并封装为 WAV 格式保存
 */
@Singleton
class TTSAudioRecorder @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "TTSAudioRecorder"

        // WAV 文件头参数（与 DoubaoTTSService 一致）
        private const val SAMPLE_RATE = 24000
        private const val CHANNELS = 1
        private const val BITS_PER_SAMPLE = 16

        // 音频目录
        private const val AUDIO_DIR = "tts_audio"
    }

    private var pcmBuffer = ByteArrayOutputStream()
    private var currentSessionId: String? = null
    private var startTime: Long = 0
    private var callback: Callback? = null

    interface Callback {
        fun onAudioSaved(sessionId: String, filePath: String, durationSeconds: Int)
        fun onError(sessionId: String, error: String)
    }

    fun setCallback(callback: Callback?) {
        this.callback = callback
    }

    /**
     * 开始累积音频
     */
    fun startSession(sessionId: String) {
        Log.d(TAG, "开始音频会话: $sessionId")
        pcmBuffer.reset()
        currentSessionId = sessionId
        startTime = System.currentTimeMillis()
    }

    /**
     * 接收 PCM 音频数据
     */
    fun appendAudioData(pcmData: ByteArray) {
        if (currentSessionId != null) {
            pcmBuffer.write(pcmData, 0, pcmData.size)
            Log.d(TAG, "累积音频数据: ${pcmData.size} bytes, 总计: ${pcmBuffer.size()} bytes")
        }
    }

    /**
     * 结束累积，保存为 WAV 文件
     */
    suspend fun finishSession(): AudioResult? = withContext(Dispatchers.IO) {
        val sessionId = currentSessionId
        Log.d(TAG, "finishSession: sessionId=$sessionId, buffer size=${pcmBuffer.size()}")
        if (sessionId == null) {
            Log.w(TAG, "finishSession: no active session")
            return@withContext null
        }

        try {
            val pcmData = pcmBuffer.toByteArray()
            if (pcmData.isEmpty()) {
                Log.w(TAG, "音频数据为空，跳过保存")
                currentSessionId = null
                return@withContext null
            }

            // 计算时长
            val durationSeconds = calculateDuration(pcmData.size)

            // 创建音频目录
            val audioDir = File(context.filesDir, AUDIO_DIR)
            if (!audioDir.exists()) {
                audioDir.mkdirs()
            }

            // 保存为 WAV 文件
            val file = File(audioDir, "$sessionId.wav")
            saveAsWav(file, pcmData)

            Log.d(TAG, "音频保存成功: ${file.absolutePath}, 时长: ${durationSeconds}s")

            // 回调通知
            callback?.onAudioSaved(sessionId, file.absolutePath, durationSeconds)

            AudioResult(
                filePath = file.absolutePath,
                durationSeconds = durationSeconds,
                fileSize = file.length()
            )
        } catch (e: Exception) {
            Log.e(TAG, "保存音频失败: ${e.message}", e)
            callback?.onError(sessionId, e.message ?: "Unknown error")
            null
        } finally {
            currentSessionId = null
            pcmBuffer.reset()
        }
    }

    /**
     * 取消当前会话
     */
    fun cancelSession() {
        Log.d(TAG, "取消音频会话: $currentSessionId")
        currentSessionId = null
        pcmBuffer.reset()
    }

    /**
     * 清理旧文件
     */
    fun cleanupOldFiles(maxRetention: Int) {
        if (maxRetention <= 0) return

        val audioDir = File(context.filesDir, AUDIO_DIR)
        if (!audioDir.exists()) return

        val files = audioDir.listFiles()?.sortedByDescending { it.lastModified() }
        if (files != null && files.size > maxRetention) {
            files.drop(maxRetention).forEach { file ->
                if (file.delete()) {
                    Log.d(TAG, "删除旧音频文件: ${file.name}")
                }
            }
        }
    }

    /**
     * 清理所有音频文件
     */
    fun clearAllFiles() {
        val audioDir = File(context.filesDir, AUDIO_DIR)
        if (audioDir.exists()) {
            audioDir.listFiles()?.forEach { it.delete() }
            Log.d(TAG, "已清理所有 TTS 音频文件")
        }
    }

    /**
     * 按 sessionId 清理该会话的 TTS 音频文件
     * 文件命名规则: {sessionId}.wav
     *
     * @return 删除的文件数量
     */
    fun deleteAudioBySessionId(sessionId: String): Int {
        if (sessionId.isBlank()) return 0
        val audioDir = File(context.filesDir, AUDIO_DIR)
        if (!audioDir.exists()) return 0
        val target = File(audioDir, "$sessionId.wav")
        return if (target.exists() && target.delete()) {
            Log.d(TAG, "已清理 sessionId=$sessionId 的 TTS 音频")
            1
        } else {
            0
        }
    }

    /**
     * 获取音频文件总数
     */
    fun getAudioFileCount(): Int {
        val audioDir = File(context.filesDir, AUDIO_DIR)
        return audioDir.listFiles()?.size ?: 0
    }

    /**
     * 获取音频文件总大小（字节）
     */
    fun getAudioFilesTotalSize(): Long {
        val audioDir = File(context.filesDir, AUDIO_DIR)
        return audioDir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    /**
     * 计算 PCM 数据时长（秒）
     */
    private fun calculateDuration(pcmSize: Int): Int {
        // PCM 16bit 单声道: 每秒字节数 = 采样率 * 2
        val bytesPerSecond = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
        return pcmSize / bytesPerSecond
    }

    /**
     * 保存为 WAV 文件
     */
    private fun saveAsWav(file: File, pcmData: ByteArray) {
        FileOutputStream(file).use { fos ->
            // 写入 WAV 头
            val header = createWavHeader(pcmData.size)
            fos.write(header)

            // 写入 PCM 数据
            fos.write(pcmData)
        }
    }

    /**
     * 创建 WAV 文件头
     */
    private fun createWavHeader(pcmSize: Int): ByteArray {
        val header = ByteArray(44)
        val buffer = ByteBuffer.wrap(header)
        buffer.order(ByteOrder.LITTLE_ENDIAN)

        // RIFF header
        buffer.put("RIFF".toByteArray())
        buffer.putInt(36 + pcmSize)  // 文件大小 - 8
        buffer.put("WAVE".toByteArray())

        // fmt chunk
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)  // fmt chunk 大小
        buffer.putShort(1)  // 音频格式 (1 = PCM)
        buffer.putShort(CHANNELS.toShort())
        buffer.putInt(SAMPLE_RATE)
        buffer.putInt(SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8))  // 字节率
        buffer.putShort((CHANNELS * (BITS_PER_SAMPLE / 8)).toShort())  // 块对齐
        buffer.putShort(BITS_PER_SAMPLE.toShort())

        // data chunk
        buffer.put("data".toByteArray())
        buffer.putInt(pcmSize)

        return header
    }
}

/**
 * 音频保存结果
 */
data class AudioResult(
    val filePath: String,      // WAV 文件路径
    val durationSeconds: Int,  // 音频时长（秒）
    val fileSize: Long         // 文件大小
)