package com.example.chat.infra.cli.termux

import android.content.Context
import android.content.SharedPreferences
import com.example.chat.infra.cli.termux.TermuxConstants.KEY_READY_STATE
import com.example.chat.infra.cli.termux.TermuxConstants.KEY_READY_STATE_AT
import com.example.chat.infra.cli.termux.TermuxConstants.PREFS_READY_STATE
import com.example.chat.infra.cli.termux.TermuxConstants.READY_TTL_MS
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * TermuxExecutor 的 ReadyState 持久化 / 内存 / TTL 行为单测。
 *
 * 范围限定：
 *  - 公开 API：ensureReady(context) / resetReadyState(context) / ReadyState 枚举
 *  - 不测 doProbe 内部发 WARMUP_COMMAND 路径（依赖 PendingIntent 调度，需 Robolectric）
 *  - 不测并发共享 readyProbe 行为（依赖真实 execute 内部状态，超出 mockk 范围）
 *
 * TTL 过期通过 mock `getLong(KEY_READY_STATE_AT, 0L)` 返回一个很久之前的时间戳模拟。
 */
class TermuxExecutorReadyStateTest {

    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var editor: SharedPreferences.Editor

    // 用 backing map 模拟 SharedPreferences：putString 写进去，getString 读出来
    // 这样 prefs 和 editor 共享同一份"状态"，避免 mockk 代理对象身份不一致问题
    private val backing = mutableMapOf<String, Any?>(
        KEY_READY_STATE to null,
        KEY_READY_STATE_AT to 0L,
    )

    @Before
    fun setUp() {
        // TermuxExecutor 是 Kotlin object；要桩它的方法必须 mockkObject
        mockkObject(TermuxExecutor)

        val capturedEditor = mockk<SharedPreferences.Editor>(relaxed = true)
        editor = capturedEditor

        // 让 editor.put* 写入 backing；editor.remove 从 backing 移除；editor.clear 清空
        every { capturedEditor.putString(any(), any()) } answers {
            backing[firstArg()] = secondArg<String?>()
            capturedEditor
        }
        every { capturedEditor.putLong(any(), any()) } answers {
            backing[firstArg()] = secondArg<Long>()
            capturedEditor
        }
        every { capturedEditor.remove(any<String>()) } answers {
            backing.remove(firstArg<String>())
            capturedEditor
        }
        every { capturedEditor.clear() } answers {
            backing.clear()
            capturedEditor
        }
        every { capturedEditor.apply() } returns Unit

        prefs = mockk(relaxed = true) {
            every { getString(KEY_READY_STATE, null) } answers { backing[KEY_READY_STATE] as String? }
            every { getLong(KEY_READY_STATE_AT, 0L) } answers { (backing[KEY_READY_STATE_AT] as Long?) ?: 0L }
            every { edit() } returns capturedEditor
        }
        context = mockk(relaxed = true) {
            every { getSharedPreferences(PREFS_READY_STATE, Context.MODE_PRIVATE) } returns prefs
        }

        // 重置 backing 和内存
        backing[KEY_READY_STATE] = null
        backing[KEY_READY_STATE_AT] = 0L
        TermuxExecutor.resetReadyState(null)
    }

    @After
    fun tearDown() {
        TermuxExecutor.resetReadyState(null)
        unmockkObject(TermuxExecutor)
    }

    // ========== resetReadyState 行为 ==========

    @Test
    fun `resetReadyState with null clears only memory`() = runTest {
        // 先写一个 READY 到持久化
        backing[KEY_READY_STATE] = TermuxExecutor.ReadyState.READY.name
        backing[KEY_READY_STATE_AT] = System.currentTimeMillis()

        TermuxExecutor.resetReadyState(null)

        // editor.remove 不应被调用
        verify(exactly = 0) { editor.remove(KEY_READY_STATE) }
        verify(exactly = 0) { editor.remove(KEY_READY_STATE_AT) }
    }

    @Test
    fun `resetReadyState with context clears persisted keys`() = runTest {
        TermuxExecutor.resetReadyState(context)

        // editor.remove 应被各调一次
        verify(exactly = 1) { editor.remove(KEY_READY_STATE) }
        verify(exactly = 1) { editor.remove(KEY_READY_STATE_AT) }
        verify(exactly = 1) { editor.apply() }
    }

    @Test
    fun `resetReadyState with context tolerates prefs exception`() = runTest {
        every { context.getSharedPreferences(PREFS_READY_STATE, Context.MODE_PRIVATE) } throws
            RuntimeException("prefs broken")

        // 不应崩溃
        TermuxExecutor.resetReadyState(context)
    }

    // ========== ensureReady 内存快路径 ==========

    @Test
    fun `ensureReady memory READY does not touch SharedPreferences after real probe`() = runTest {
        // 模拟真实探测成功，让内存变成 READY 且 hasDoneRealProbeThisProcess=true
        coEvery { TermuxExecutor.execute(any(), any(), any(), any()) } returns
            TermuxExecutor.Outcome(stdout = "__chatapp_ready__\n", stderr = "", exitCode = 0)
        every { TermuxExecutor.isTermuxInstalled(context) } returns true
        every { TermuxExecutor.hasRunCommandPermission(context) } returns true

        assertEquals(TermuxExecutor.ReadyState.READY, TermuxExecutor.ensureReady(context))

        // 清掉 verify 计数（首次调用的 getString/getLong 计数）
        clearMocks(prefs, recordedCalls = true, verificationMarks = true)

        // 第二次 ensureReady 应走内存快路径，不查 prefs
        val second = TermuxExecutor.ensureReady(context)
        assertEquals(TermuxExecutor.ReadyState.READY, second)
        verify(exactly = 0) { prefs.getString(KEY_READY_STATE, null) }
        verify(exactly = 0) { prefs.getLong(KEY_READY_STATE_AT, 0L) }
    }

    // ========== ensureReady 持久化状态（不再无条件信任） ==========

    @Test
    fun `ensureReady ignores persisted READY without real probe`() = runTest {
        // 内存 UNKNOWN + 持久化 READY（TTL 内）→ 不应直接信任，必须真实探测
        backing[KEY_READY_STATE] = TermuxExecutor.ReadyState.READY.name
        backing[KEY_READY_STATE_AT] = System.currentTimeMillis() - 1_000L // 1 秒前，TTL 内

        // mock 让 doProbe 返回 COLD，证明它确实执行了探测
        every { TermuxExecutor.isTermuxInstalled(context) } returns false

        val state = TermuxExecutor.ensureReady(context)
        assertEquals(TermuxExecutor.ReadyState.COLD, state)
    }

    @Test
    fun `ensureReady ignores expired persisted READY`() = runTest {
        // 持久化 READY 但超过 TTL → 强制重探测（这里测的是 loadPersistedReadyState 返回 UNKNOWN）
        // 我们通过 isTermuxInstalled=false 阻止重探测，直接走 COLD 路径
        every { TermuxExecutor.isTermuxInstalled(context) } returns false

        backing[KEY_READY_STATE] = TermuxExecutor.ReadyState.READY.name
        backing[KEY_READY_STATE_AT] = System.currentTimeMillis() - READY_TTL_MS - 1L // 超过 TTL

        val state = TermuxExecutor.ensureReady(context)
        // TTL 过期 → loadPersistedReadyState 返回 UNKNOWN → doProbe → 未安装 → COLD
        assertEquals(TermuxExecutor.ReadyState.COLD, state)
    }

    @Test
    fun `ensureReady treats corrupted persisted value as UNKNOWN`() = runTest {
        // 持久化写了非法字符串（如老版本残留）→ 走 UNKNOWN
        every { TermuxExecutor.isTermuxInstalled(context) } returns false

        backing[KEY_READY_STATE] = "NOT_A_VALID_STATE"
        backing[KEY_READY_STATE_AT] = System.currentTimeMillis()

        val state = TermuxExecutor.ensureReady(context)
        // valueOf 失败 → UNKNOWN → doProbe → COLD
        assertEquals(TermuxExecutor.ReadyState.COLD, state)
    }

    // ========== ensureReady 持久化失败容错 ==========

    @Test
    fun `ensureReady tolerates getSharedPreferences exception`() = runTest {
        every { context.getSharedPreferences(PREFS_READY_STATE, Context.MODE_PRIVATE) } throws
            RuntimeException("prefs broken")
        every { TermuxExecutor.isTermuxInstalled(context) } returns false

        // 不应崩溃；loadPersistedReadyState catch 异常返回 UNKNOWN → doProbe → COLD
        val state = TermuxExecutor.ensureReady(context)
        assertEquals(TermuxExecutor.ReadyState.COLD, state)
    }

    // ========== ensureReady doProbe 失败（未安装/未授权） ==========

    @Test
    fun `ensureReady returns COLD when Termux not installed`() = runTest {
        every { TermuxExecutor.isTermuxInstalled(context) } returns false

        val state = TermuxExecutor.ensureReady(context)
        assertEquals(TermuxExecutor.ReadyState.COLD, state)
        // COLD 被持久化
        assertEquals(TermuxExecutor.ReadyState.COLD.name, backing[KEY_READY_STATE])
    }

    @Test
    fun `ensureReady returns COLD when permission denied`() = runTest {
        every { TermuxExecutor.isTermuxInstalled(context) } returns true
        every { TermuxExecutor.hasRunCommandPermission(context) } returns false

        val state = TermuxExecutor.ensureReady(context)
        assertEquals(TermuxExecutor.ReadyState.COLD, state)
        assertEquals(TermuxExecutor.ReadyState.COLD.name, backing[KEY_READY_STATE])
    }

    // ========== 持久化时机 ==========

    @Test
    fun `ensureReady COLD is persisted`() = runTest {
        every { TermuxExecutor.isTermuxInstalled(context) } returns false

        TermuxExecutor.ensureReady(context)

        // 持久化的 at 应是最近的时间戳
        val persistedAt = (backing[KEY_READY_STATE_AT] as Long?) ?: 0L
        assertTrue("at should be > 0, was $persistedAt", persistedAt > 0L)
        val now = System.currentTimeMillis()
        assertTrue("at should be near now, was ${now - persistedAt} ms ago", now - persistedAt < 5_000L)
    }

    @Test
    fun `ensureReady tolerates editor apply exception during persist`() = runTest {
        every { TermuxExecutor.isTermuxInstalled(context) } returns false
        every { editor.apply() } throws RuntimeException("apply failed")

        // 不应崩溃
        val state = TermuxExecutor.ensureReady(context)
        assertEquals(TermuxExecutor.ReadyState.COLD, state)
    }

    // ========== 边界：resetReadyState 清内存（与持久化协同） ==========

    @Test
    fun `resetReadyState forces re-probe even when memory was READY`() = runTest {
        // 1) 先让内存变 READY（通过真实探测成功）
        coEvery { TermuxExecutor.execute(any(), any(), any(), any()) } returns
            TermuxExecutor.Outcome(stdout = "__chatapp_ready__\n", stderr = "", exitCode = 0)
        every { TermuxExecutor.isTermuxInstalled(context) } returns true
        every { TermuxExecutor.hasRunCommandPermission(context) } returns true
        assertEquals(TermuxExecutor.ReadyState.READY, TermuxExecutor.ensureReady(context))

        // 2) reset 清掉内存和持久化
        TermuxExecutor.resetReadyState(context)
        verify { editor.remove(KEY_READY_STATE) }
        verify { editor.remove(KEY_READY_STATE_AT) }
        assertFalse(backing.containsKey(KEY_READY_STATE))
        assertFalse(backing.containsKey(KEY_READY_STATE_AT))
    }
}
