package com.example.chat.infra.cli.termux

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * 轻量级 singleflight（对应 golang.org/x/sync/singleflight 的核心思想）。
 *
 * 场景：多个并发协程对同一 key 做相同的同步/计算工作，只让第一个执行，
 * 其余协程共享其结果（含异常）。避免重复 IO、避免对同一资源的并发写入冲突。
 *
 * 协议：Mutex + ConcurrentHashMap（"AtomicReference<Result<T>>" 的 map 形式）。
 * - ConcurrentHashMap 的每个 entry 在概念上即一个 "AtomicReference<Deferred<T>>" 槽；
 * - Mutex 保护"检查 + 创建 Deferred"临界区（双检锁），让意图清晰；
 * - 实际 block 在锁外执行，可任意挂起；
 * - block 结束（成功/异常/取消）后 finally 清空槽，等待者拿到共享结果。
 *
 * 注意：awaiter 在 block 执行期间进入，会拿到同一 Deferred 的结果。
 * 若 block 抛 CancellationException，awaiter 同样被取消（结构化并发）。
 */
class Singleflight<T> {
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<T>>()
    private val createMutex = Mutex()

    /**
     * 共享执行：若同 key 已有在飞任务则 await 共享结果；否则执行 [block] 并广播结果。
     */
    suspend fun doWork(key: String, block: suspend () -> T): T {
        // 快速路径：无锁读
        inFlight[key]?.let { return it.await() }

        // 慢速路径：抢锁竞争"创建者"身份
        val newDeferred = CompletableDeferred<T>()
        val won = createMutex.withLock {
            if (inFlight[key] == null) {
                inFlight[key] = newDeferred
                true
            } else {
                false
            }
        }

        if (!won) {
            // 未抢到：槽里已是别人的 deferred，await 共享结果
            return inFlight[key]!!.await()
        }

        return try {
            val result = block()
            newDeferred.complete(result)
            result
        } catch (e: CancellationException) {
            newDeferred.cancel()
            throw e
        } catch (e: Throwable) {
            newDeferred.completeExceptionally(e)
            throw e
        } finally {
            // 仅当槽里仍是当前 deferred 时移除（防御性，避免误删同 key 的新槽）
            inFlight.remove(key, newDeferred)
        }
    }
}
