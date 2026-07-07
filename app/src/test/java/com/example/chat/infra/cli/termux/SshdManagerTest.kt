package com.example.chat.infra.cli.termux

import android.content.Context
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.infra.storage.PreferencesStorage
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * SshdManager 单元测试：验证 Termux 未就绪时不会下发无意义命令。
 */
class SshdManagerTest {

    private lateinit var appContext: Context
    private lateinit var config: AgentConfigLoader
    private lateinit var prefs: PreferencesStorage
    private lateinit var sshdManager: SshdManager

    @Before
    fun setUp() {
        mockkObject(TermuxExecutor)

        appContext = mockk(relaxed = true)
        config = mockk(relaxed = true)
        prefs = mockk(relaxed = true)
        sshdManager = SshdManager(config, prefs)
    }

    @After
    fun tearDown() {
        unmockkObject(TermuxExecutor)
    }

    @Test
    fun `ensureSshdRunning returns false when Termux not installed`() = runTest {
        every { TermuxExecutor.isTermuxInstalled(appContext) } returns false

        val result = sshdManager.ensureSshdRunning(appContext)

        assertFalse(result)
        coVerify(exactly = 0) { TermuxExecutor.execute(any(), any(), any(), any()) }
    }

    @Test
    fun `ensureSshdRunning returns false when Termux not ready`() = runTest {
        every { TermuxExecutor.isTermuxInstalled(appContext) } returns true
        coEvery { TermuxExecutor.ensureReady(appContext) } returns TermuxExecutor.ReadyState.COLD

        val result = sshdManager.ensureSshdRunning(appContext)

        assertFalse(result)
        coVerify(exactly = 0) { TermuxExecutor.execute(any(), any(), any(), any()) }
    }

    @Test
    fun `ensureSshdRunning proceeds when Termux ready`() = runTest {
        every { TermuxExecutor.isTermuxInstalled(appContext) } returns true
        coEvery { TermuxExecutor.ensureReady(appContext) } returns TermuxExecutor.ReadyState.READY
        // 区分 sshd 安装探测 / 运行探测
        coEvery { TermuxExecutor.execute(any(), any(), any(), any()) } answers {
            val cmd = secondArg<String>()
            when {
                cmd.contains("command -v sshd") ->
                    TermuxExecutor.Outcome(stdout = "INSTALLED\n", stderr = "", exitCode = 0)
                cmd.contains("pgrep -x sshd") ->
                    TermuxExecutor.Outcome(stdout = "OK\n", stderr = "", exitCode = 0)
                else -> TermuxExecutor.Outcome(stdout = "", stderr = "", exitCode = 0)
            }
        }

        val result = sshdManager.ensureSshdRunning(appContext)

        assertTrue(result)
        coVerify(atLeast = 1) { TermuxExecutor.execute(any(), any(), any(), any()) }
    }
}
