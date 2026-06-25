package com.example.chat.infra.cli.termux

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * [Singleflight] 单元测试。
 *
 * 注意：去重语义依赖真实并发（多个 caller 在 block 执行期间同时进入 doWork），
 * runTest 的 TestDispatcher 是协作式，无法复现，因此涉及并发的用例用 runBlocking + IO。
 */
class SingleflightTest {

    @Test
    fun `concurrent same-key calls share one execution`() = runBlocking {
        val sf = Singleflight<String>()
        val invocations = AtomicInteger(0)

        // block 内 delay 200ms 持有，确保 10 个 IO worker 全部进入 doWork 后
        // 才让 owner 完成 → 9 个 awaiter 共享同一 in-flight deferred。
        val results = (1..10).map {
            async(Dispatchers.IO) {
                sf.doWork("k") {
                    invocations.incrementAndGet()
                    delay(200)
                    "result"
                }
            }
        }.awaitAll()

        assertEquals(10, results.size)
        assertTrue(results.all { it == "result" })
        // 关键断言：10 个并发 caller 共享一次 block 执行
        assertEquals(1, invocations.get())
    }

    @Test
    fun `different keys do not share execution`() = runBlocking {
        val sf = Singleflight<String>()
        val invocations = AtomicInteger(0)

        // 三个不同 key 并发，每个 block delay 150ms 持有：互不共享，各跑一次
        val results = listOf("a", "b", "c").map { key ->
            async(Dispatchers.IO) {
                sf.doWork(key) {
                    invocations.incrementAndGet()
                    delay(150)
                    key.uppercase()
                }
            }
        }.awaitAll()

        assertEquals(listOf("A", "B", "C"), results)
        assertEquals(3, invocations.get())
    }

    @Test
    fun `concurrent same-key with different block only first block runs`() = runBlocking {
        val sf = Singleflight<String>()
        val invocations = AtomicInteger(0)
        val releaseBlock = CompletableDeferred<Unit>()

        val results = coroutineScope {
            launch(Dispatchers.IO) {
                delay(100)
                releaseBlock.complete(Unit)
            }
            val first = async(Dispatchers.IO) {
                sf.doWork("k") {
                    invocations.incrementAndGet()
                    releaseBlock.await()
                    "first"
                }
            }
            val second = async(Dispatchers.IO) {
                sf.doWork("k") {
                    invocations.incrementAndGet()
                    "second" // 若被调用说明未去重
                }
            }
            listOf(first, second).awaitAll()
        }

        // 两个 caller 共享"first"结果，"second" 块从未执行
        assertEquals(listOf("first", "first"), results)
        assertEquals(1, invocations.get())
    }

    @Test
    fun `exception in block is propagated to all awaiters`() = runTest {
        val sf = Singleflight<String>()
        val gate = CompletableDeferred<Unit>()

        val results = (1..5).map {
            async {
                runCatching {
                    sf.doWork("k") {
                        gate.await()
                        throw RuntimeException("boom")
                    }
                }
            }
        }
        // 让出调度，等所有协程进入 doWork
        delay(50)
        gate.complete(Unit)

        val outcomes = results.awaitAll()
        assertEquals(5, outcomes.size)
        outcomes.forEach { r ->
            assertTrue(r.isFailure)
            assertEquals("boom", r.exceptionOrNull()?.message)
        }
    }

    @Test
    fun `new caller after completion starts a fresh execution`() = runTest {
        val sf = Singleflight<Int>()
        val invocations = AtomicInteger(0)

        val first = sf.doWork("k") { invocations.incrementAndGet(); 1 }
        // 槽已清空，新调用再次执行
        val second = sf.doWork("k") { invocations.incrementAndGet(); 2 }

        assertEquals(1, first)
        assertEquals(2, second)
        assertEquals(2, invocations.get())
    }

    @Test
    fun `owner cancellation cancels awaiters`() = runTest {
        val sf = Singleflight<String>()
        val gate = CompletableDeferred<Unit>()

        val owner = launch {
            sf.doWork("k") {
                gate.await()
                "never"
            }
        }
        val awaiter = async {
            sf.doWork("k") { "never2" }
        }
        // 等两个协程都进入 doWork
        delay(50)
        owner.cancel()
        gate.complete(Unit)

        try {
            awaiter.await()
            fail("awaiter should be cancelled")
        } catch (e: CancellationException) {
            // 预期：结构化并发下 owner 取消会传播给 awaiter
        }
    }
}
