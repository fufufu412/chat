package com.example.chat.infra.llm

import com.example.chat.core.error.AgentCircuitBreaker
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.protocol.APIMessage
import com.example.chat.infra.llm.stream.StreamCallback
import com.example.chat.infra.llm.stream.StreamDelta
import com.google.gson.Gson
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 验证 [DefaultLLMConnector.streamComplete] 在父协程被取消时的取消语义。
 *
 * **核心修复语义**：
 * - 父协程 cancel → OkHttp call 关闭 → SSE 循环退出
 * - 退出方式必须是抛 [CancellationException]，**而不是**返回 `Result.success(部分内容)`
 *
 * **为什么这很重要**：
 * - 旧实现把"取消引起的 IOException"当作"网络中断"处理，break 后返回 Result.success，
 *   上游 ReactRunner 拿到部分结果继续下一轮 LLM 调用 → "停止按钮无效"。
 * - 新实现显式检查 coroutineContext.isActive，若已取消则抛 CancellationException，
 *   上游按取消语义干净退出。
 *
 * 测试策略：用 Java stdlib 的 [ServerSocket] 跑一个进程内 HTTP 服务，
 * 模拟 SSE 长流。避免引入新的测试依赖（mockwebserver 等）。
 */
class DefaultLLMConnectorCancelTest {

    private var serverSocket: ServerSocket? = null
    private var serverPort: Int = 0
    private val serverExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "fake-sse-server").apply { isDaemon = true }
    }
    @Volatile private var stopServer = false
    private val gson = Gson()

    @Before
    fun setUp() {
        // 绑定 0 → 让 OS 分配空闲端口
        serverSocket = ServerSocket(0)
        serverPort = serverSocket!!.localPort
        stopServer = false
    }

    @After
    fun tearDown() {
        stopServer = true
        try { serverSocket?.close() } catch (_: Exception) {}
        serverExecutor.shutdownNow()
    }

    // ─────────────────── helper ───────────────────

    /**
     * 起一个 fake SSE 服务：
     * - 接受 1 个连接
     * - 写入完整 HTTP 响应头 + 持续写入 chunk（每个 chunk 间 sleep [chunkDelayMs]）
     * - 总共写 [chunkCount] 个 chunk；写完最后一个后等服务端停止（不主动关闭）
     */
    private fun startFakeSseServer(
        chunkCount: Int,
        chunkDelayMs: Long,
        includeDone: Boolean = false
    ): CountDownLatch {
        val serverReadyLatch = CountDownLatch(1)
        val receivedRequestLatch = CountDownLatch(1)

        serverExecutor.submit {
            try {
                serverReadyLatch.countDown()
                val socket = serverSocket!!.accept()
                receivedRequestLatch.countDown()
                socket.soTimeout = 0

                // 读 request line + headers（消费掉，避免 client 阻塞）
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                // 简化：只读取到 headers 结束
                var line = reader.readLine()
                while (line != null && line.isNotEmpty()) {
                    line = reader.readLine()
                }

                // 写响应头
                val out: OutputStream = socket.getOutputStream()
                val headers = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: text/event-stream\r\n")
                    append("Transfer-Encoding: chunked\r\n")
                    append("Connection: close\r\n")
                    append("\r\n")
                }
                out.write(headers.toByteArray(Charsets.UTF_8))
                out.flush()

                // 写 chunk
                for (i in 0 until chunkCount) {
                    if (stopServer) break
                    val data = """
                        data: {"id":"chunk$i","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"x$i"},"finish_reason":null}]}

                        """.trimIndent() + "\n\n"
                    val bytes = data.toByteArray(Charsets.UTF_8)
                    val chunkHeader = Integer.toHexString(bytes.size) + "\r\n"
                    out.write(chunkHeader.toByteArray(Charsets.UTF_8))
                    out.write(bytes)
                    out.write("\r\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                    if (chunkDelayMs > 0) {
                        Thread.sleep(chunkDelayMs)
                    }
                }

                if (includeDone) {
                    val doneData = "data: [DONE]\n\n"
                    val bytes = doneData.toByteArray(Charsets.UTF_8)
                    val chunkHeader = Integer.toHexString(bytes.size) + "\r\n"
                    out.write(chunkHeader.toByteArray(Charsets.UTF_8))
                    out.write(bytes)
                    out.write("\r\n".toByteArray(Charsets.UTF_8))
                    // 终止 chunk
                    out.write("0\r\n\r\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                }
                // 不主动关闭 socket，让流保持开启
            } catch (_: Exception) {
                // client 取消/断连时会抛异常，正常
            }
        }
        serverReadyLatch.await()
        return receivedRequestLatch
    }

    private fun newConnector(): DefaultLLMConnector {
        val retryExecutor = mockk<RetryExecutor>(relaxed = true)
        val circuitBreaker = mockk<AgentCircuitBreaker>(relaxed = true)
        val errorClassifier = mockk<ErrorClassifier>(relaxed = true)

        coEvery { retryExecutor.execute<Any>(any(), any()) } coAnswers {
            val block = secondArg<suspend (Any) -> Any>()
            Result.success(block(Unit))
        }
        every { circuitBreaker.canCallLLM(any(), any()) } returns true
        every { circuitBreaker.recordLLMSuccess(any(), any()) } returns Unit
        every { circuitBreaker.recordLLMFailure(any(), any()) } returns Unit

        return DefaultLLMConnector(
            gson = gson,
            retryExecutor = retryExecutor,
            circuitBreaker = circuitBreaker,
            errorClassifier = errorClassifier
        )
    }

    // ─────────────────── tests ───────────────────

    /**
     * 关键场景 1：父协程被取消时，streamComplete 必须抛 CancellationException，
     * 不能返回 Result.success。
     *
     * 修复前：readUtf8Line 抛 IOException → break → return Result.success(partialResp) → fail
     * 修复后：isActive 检查抛 CancellationException → pass
     */
    @Test
    fun streamComplete_throwsCancellationException_whenCoroutineCancelled() = runBlocking {
        // 持续推 20 个 chunk，每个间隔 100ms，给 cancel 充足窗口
        startFakeSseServer(chunkCount = 20, chunkDelayMs = 100L)
        val connector = newConnector()

        val request = ChatCompletionRequest(
            model = "test-model",
            messages = listOf(APIMessage(role = "user", content = "hi")),
            apiKey = "test-key",
            url = "http://127.0.0.1:$serverPort/chat/completions"
        )

        val receivedChunks = AtomicInteger(0)
        val callback = object : StreamCallback {
            override fun onDelta(delta: StreamDelta) {
                receivedChunks.incrementAndGet()
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val errorRef = AtomicReference<Throwable?>(null)
        val successRef = AtomicReference<Result<*>?>(null)

        val job = scope.launch {
            try {
                val result = connector.streamComplete(request, callback)
                successRef.set(result)
            } catch (e: CancellationException) {
                errorRef.set(e)
                throw e
            } catch (e: Throwable) {
                errorRef.set(e)
            }
        }

        // 等首批 chunk 到达后再 cancel（确保走到 SSE 循环体内）
        withTimeout(3000L) {
            while (receivedChunks.get() == 0) {
                delay(50)
            }
        }
        assertTrue(
            "应至少收到 1 个 chunk 才能进入 SSE 循环体，实际收到 ${receivedChunks.get()}",
            receivedChunks.get() >= 1
        )

        // 取消
        job.cancelAndJoin()
        scope.cancel()

        // 验证：必须抛 CancellationException，而不是 Result.success
        val err = errorRef.get()
        val success = successRef.get()
        if (success != null) {
            fail("streamComplete 在协程取消时不应返回成功结果，但实际返回: $success")
        }
        assertNotNull("streamComplete 在协程取消时必须抛 CancellationException，但实际未抛任何异常", err)
        assertTrue(
            "抛出的异常必须是 CancellationException，实际是: ${err!!::class.simpleName}",
            err is CancellationException
        )
    }

    /**
     * 关键场景 2：取消时机发生在 SSE 循环中间时（已收到多个 chunk），同样要抛 CancellationException。
     *
     * 这覆盖了 ensureActive() 协作点的语义：即便 socket 还在推送，循环也得响应取消。
     */
    @Test
    fun streamComplete_throwsCancellation_whenCancelledMidStream() = runBlocking {
        startFakeSseServer(chunkCount = 50, chunkDelayMs = 50L)
        val connector = newConnector()

        val request = ChatCompletionRequest(
            model = "test-model",
            messages = listOf(APIMessage(role = "user", content = "hi")),
            apiKey = "test-key",
            url = "http://127.0.0.1:$serverPort/chat/completions"
        )

        val chunkCount = AtomicInteger(0)
        val callback = object : StreamCallback {
            override fun onDelta(delta: StreamDelta) {
                chunkCount.incrementAndGet()
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val errorRef = AtomicReference<Throwable?>(null)
        val successRef = AtomicReference<Result<*>?>(null)

        val job = scope.launch {
            try {
                val result = connector.streamComplete(request, callback)
                successRef.set(result)
            } catch (e: CancellationException) {
                errorRef.set(e)
                throw e
            } catch (e: Throwable) {
                errorRef.set(e)
            }
        }

        // 等收到 ≥3 个 chunk 后再 cancel（确保在 SSE 循环中间）
        withTimeout(5000L) {
            while (chunkCount.get() < 3) {
                delay(50)
            }
        }

        job.cancelAndJoin()
        scope.cancel()

        val err = errorRef.get()
        val success = successRef.get()
        if (success != null) {
            fail("中途取消时不应返回成功结果，实际: $success")
        }
        assertTrue("中途取消必须抛 CancellationException", err is CancellationException)
    }

    /**
     * 反向用例：未取消时，完整 SSE 流（含 [DONE]）必须返回 Result.success。
     *
     * 确保修复没有破坏正常路径。
     */
    @Test
    fun streamComplete_returnsSuccess_whenNormalStreamCompletes() = runBlocking {
        // 4 个 chunk 后 done
        startFakeSseServer(chunkCount = 4, chunkDelayMs = 50L, includeDone = true)
        val connector = newConnector()

        val request = ChatCompletionRequest(
            model = "test-model",
            messages = listOf(APIMessage(role = "user", content = "hi")),
            apiKey = "test-key",
            url = "http://127.0.0.1:$serverPort/chat/completions"
        )

        val receivedContent = StringBuilder()
        val callback = object : StreamCallback {
            override fun onDelta(delta: StreamDelta) {
                if (delta is StreamDelta.Content) receivedContent.append(delta.text)
            }
        }

        val result = connector.streamComplete(request, callback)
        assertTrue("正常流应返回成功，实际: $result", result.isSuccess)
        val response = result.getOrThrow()
        val finalContent = response.choices.firstOrNull()?.message?.content
        assertTrue(
            "聚合后的内容应包含 x0~x3，实际: $finalContent",
            finalContent?.contains("x0") == true &&
                finalContent.contains("x3")
        )
    }

    /**
     * 反向用例：协程未取消时，远端断流（连接关闭）应返回 Result.success(部分内容) 或 Result.failure，
     * 不应抛 CancellationException。
     *
     * 验证"取消"与"网络中断"的区分：只有前者抛 CancellationException。
     */
    @Test
    fun streamComplete_doesNotThrowCancellation_whenRemoteEndsStreamEarly() = runBlocking {
        // 主动写少量 chunk 后关闭连接
        serverExecutor.submit {
            try {
                val socket = serverSocket!!.accept()
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                var line = reader.readLine()
                while (line != null && line.isNotEmpty()) line = reader.readLine()
                val out = socket.getOutputStream()
                out.write(
                    """
                    HTTP/1.1 200 OK
                    Content-Type: text/event-stream
                    Connection: close

                    """.trimIndent().toByteArray(Charsets.UTF_8)
                )
                out.flush()
                // 推 1 个 chunk
                val data = "data: {\"id\":\"chunk0\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"only\"},\"finish_reason\":null}]}\n\n"
                out.write(data.toByteArray(Charsets.UTF_8))
                out.flush()
                Thread.sleep(50)
                // 关闭 socket → client 端 read 抛 IOException
                socket.close()
            } catch (_: Exception) {}
        }

        val connector = newConnector()
        val request = ChatCompletionRequest(
            model = "test-model",
            messages = listOf(APIMessage(role = "user", content = "hi")),
            apiKey = "test-key",
            url = "http://127.0.0.1:$serverPort/chat/completions"
        )

        val callback = object : StreamCallback {
            override fun onDelta(delta: StreamDelta) = Unit
        }

        val errorRef = AtomicReference<Throwable?>(null)
        val result = try {
            connector.streamComplete(request, callback)
        } catch (e: Throwable) {
            errorRef.set(e)
            null
        }

        val err = errorRef.get()
        if (err is CancellationException) {
            fail("远端断流但协程未取消时，不应抛 CancellationException")
        }
        // 此处允许 Result.success（拿到部分内容）或 Result.failure（IOException 被 catch 吞后转为 failure）
        assertNotNull("流式调用应返回 Result（成功或失败均可）", result)
        assertFalse("远端断流时不应有 isActive=false 的 CancellationException", err is CancellationException)
    }
}