package com.example.chat.infra.cli.termux

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/**
 * 轻量级 singleflight(对应 golang.org/x/sync/singleflight 的核心思想)。
 *
 * 场景:多个并发协程对同一 key 做相同的同步/计算工作,只让第一个执行,
 * 其余协程共享其结果(含异常)。避免重复 IO、避免对同一资源的并发写入冲突。
 *
 * 协议:ConcurrentHashMap.putIfAbsent 原子操作。
 * - putIfAbsent(key, newDeferred) 返回 null 表示当前 caller 成功放入 -> owner;
 *   返回非 null 表示已被他人放入 -> awaiter,await 共享结果。
 * - 整个"放入 + 读取"是 ConcurrentHashMap 的原子操作,**无 A-B-A 竞态**。
 * - block 在锁外执行(此处根本无锁),可任意挂起;
 * - block 结束(成功/异常/取消)后 finally 清空槽,等待者拿到共享结果。
 *
 * 历史版本曾用 Mutex + 快速路径无锁读实现,但存在 A-B-A 竞态:
 *   owner 出锁 -> finally remove(inFlight 空) 时,awaiter 已经抢锁检查
 *   看到非空、出锁后读 inFlight[key] -> null -> NPE。
 *   改用 putIfAbsent 后该竞态自然消失。
 *
 * 注意:awaiter 在 block 执行期间进入,会拿到同一 Deferred 的结果。
 * 若 block 抛 CancellationException,awaiter 同样被取消(结构化并发)。
 */
class Singleflight<T> {
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<T>>()

    /**
     * 共享执行:若同 key 已有在飞任务则 await 共享结果;否则执行 [block] 并广播结果。
     */
    suspend fun doWork(key: String, block: suspend () -> T): T {
        val newDeferred = CompletableDeferred<T>()
        // putIfAbsent 是原子的:要么放入成功(返回 null,我当 owner),要么他人已放入(返回他人 deferred)
        val existing = inFlight.putIfAbsent(key, newDeferred)
        if (existing != null) {
            // awaiter:等待 owner 完成,拿到共享结果
            return existing.await()
        }
        // owner:执行 block 并广播结果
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
            // 仅当槽里仍是 current deferred 时移除(防御性,避免误删同 key 的新槽)
            inFlight.remove(key, newDeferred)
        }
    }
}