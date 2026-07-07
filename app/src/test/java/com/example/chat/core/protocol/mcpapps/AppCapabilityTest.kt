package com.example.chat.core.protocol.mcpapps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * Phase 1 A-2 capability 数据结构与 issuer 单元测试。
 *
 * 覆盖场景：
 * - issue 返回的 capability 字段正确，token 唯一
 * - 默认 allowedMethods 覆盖全部 standard method（向后兼容）
 * - isMethodAllowed / isToolAllowed 在边界条件下的行为
 *   - 未知 token → false
 *   - TTL 过期 → false
 *   - method / tool 不在白名单 → false
 * - allowedTools 为 null 时不限制（向后兼容）
 * - allowedTools 非 null 时严格白名单
 * - revoke 立即失效，且幂等
 * - purgeExpired 只清理过期条目
 */
class AppCapabilityTest {

    private lateinit var fakeNow: AtomicLong
    private lateinit var issuer: AppCapabilityIssuer

    @Before
    fun setUp() {
        fakeNow = AtomicLong(1_000_000L)
        issuer = AppCapabilityIssuer(
            defaultTtlMs = 1_000L,  // 1 秒 TTL，便于测试过期
            nowProvider = { fakeNow.get() },
        )
    }

    // ============ issue 行为 ============

    @Test
    fun `issue returns capability with correct fields and unique token`() {
        val cap1 = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")
        val cap2 = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-2")

        assertEquals("local", cap1.serverId)
        assertEquals("ui://test", cap1.uiUri)
        assertEquals("inst-1", cap1.appInstanceId)
        assertEquals(fakeNow.get(), cap1.issuedAtMs)
        assertEquals(fakeNow.get() + 1_000L, cap1.expiresAtMs)
        assertNotNull(cap1.token)
        assertNotEquals(cap1.token, cap2.token)
        assertEquals(2, issuer.activeCount)
    }

    @Test
    fun `issue defaults allowedMethods to MCPAppsProtocol all standard methods`() {
        val cap = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")

        // 默认白名单覆盖全部 standard method（向后兼容现有 HTML）
        assertTrue(cap.allowedMethods.contains(MCPAppsProtocol.METHOD_TOOLS_CALL))
        assertTrue(cap.allowedMethods.contains(MCPAppsProtocol.METHOD_UI_INITIALIZE))
        assertTrue(cap.allowedMethods.contains(MCPAppsProtocol.METHOD_UI_OPEN_LINK))
        assertTrue(cap.allowedMethods.contains(MCPAppsProtocol.METHOD_APP_READY))
    }

    @Test
    fun `issue defaults allowedTools to null for backward compatibility`() {
        val cap = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")
        assertEquals(null, cap.allowedTools)
    }

    // ============ isValid 行为 ============

    @Test
    fun `isValid returns true within ttl`() {
        val cap = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")
        assertTrue(issuer.isValid(cap.token))

        fakeNow.addAndGet(500L)  // 推进 500ms，未到 1000ms TTL
        assertTrue(issuer.isValid(cap.token))
    }

    @Test
    fun `isValid returns false after ttl expiry`() {
        val cap = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")
        fakeNow.addAndGet(1_001L)  // 推进 1001ms，超过 1000ms TTL

        assertFalse(issuer.isValid(cap.token))
    }

    @Test
    fun `isValid returns false for unknown token`() {
        assertFalse(issuer.isValid("nonexistent-token"))
    }

    // ============ isMethodAllowed 行为 ============

    @Test
    fun `isMethodAllowed returns true for default method within ttl`() {
        val cap = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")
        assertTrue(issuer.isMethodAllowed(cap.token, MCPAppsProtocol.METHOD_TOOLS_CALL))
        assertTrue(issuer.isMethodAllowed(cap.token, MCPAppsProtocol.METHOD_UI_INITIALIZE))
    }

    @Test
    fun `isMethodAllowed returns false for non-default method`() {
        val cap = issuer.issue(
            serverId = "local",
            uiUri = "ui://test",
            instanceId = "inst-1",
            allowedMethods = setOf(MCPAppsProtocol.METHOD_TOOLS_CALL),
        )
        assertTrue(issuer.isMethodAllowed(cap.token, MCPAppsProtocol.METHOD_TOOLS_CALL))
        assertFalse(issuer.isMethodAllowed(cap.token, MCPAppsProtocol.METHOD_UI_OPEN_LINK))
    }

    @Test
    fun `isMethodAllowed returns false after ttl expiry`() {
        val cap = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")
        fakeNow.addAndGet(1_500L)  // 超过 TTL

        assertFalse(issuer.isMethodAllowed(cap.token, MCPAppsProtocol.METHOD_TOOLS_CALL))
    }

    @Test
    fun `isMethodAllowed returns false after revoke`() {
        val cap = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")
        issuer.revoke(cap.token)

        assertFalse(issuer.isMethodAllowed(cap.token, MCPAppsProtocol.METHOD_TOOLS_CALL))
    }

    @Test
    fun `isMethodAllowed returns false for unknown token`() {
        assertFalse(issuer.isMethodAllowed("nonexistent-token", MCPAppsProtocol.METHOD_TOOLS_CALL))
    }

    // ============ isToolAllowed 行为 ============

    @Test
    fun `isToolAllowed returns true when allowedTools is null (backward compat)`() {
        val cap = issuer.issue(
            serverId = "local",
            uiUri = "ui://test",
            instanceId = "inst-1",
            allowedTools = null,
        )
        // null 时允许任意 tool，包括危险 tool
        assertTrue(issuer.isToolAllowed(cap.token, "anyTool"))
        assertTrue(issuer.isToolAllowed(cap.token, "executeCommand"))
    }

    @Test
    fun `isToolAllowed enforces whitelist when allowedTools is non-null`() {
        val cap = issuer.issue(
            serverId = "local",
            uiUri = "ui://test",
            instanceId = "inst-1",
            allowedTools = setOf("getWeather", "searchMusic"),
        )
        assertTrue(issuer.isToolAllowed(cap.token, "getWeather"))
        assertTrue(issuer.isToolAllowed(cap.token, "searchMusic"))
        assertFalse(issuer.isToolAllowed(cap.token, "executeCommand"))
        assertFalse(issuer.isToolAllowed(cap.token, "runShell"))
    }

    @Test
    fun `isToolAllowed returns false after ttl expiry`() {
        val cap = issuer.issue(
            serverId = "local",
            uiUri = "ui://test",
            instanceId = "inst-1",
            allowedTools = setOf("getWeather"),
        )
        fakeNow.addAndGet(1_500L)

        assertFalse(issuer.isToolAllowed(cap.token, "getWeather"))
    }

    // ============ revoke 行为 ============

    @Test
    fun `revoke immediately invalidates capability`() {
        val cap = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")
        assertTrue(issuer.isValid(cap.token))
        assertEquals(1, issuer.activeCount)

        issuer.revoke(cap.token)

        assertFalse(issuer.isValid(cap.token))
        assertEquals(0, issuer.activeCount)
    }

    @Test
    fun `revoke is idempotent`() {
        val cap = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "inst-1")
        issuer.revoke(cap.token)
        issuer.revoke(cap.token)  // 重复 revoke 不抛异常
        issuer.revoke("never-existed-token")  // 对未知 token 也安全

        assertEquals(0, issuer.activeCount)
    }

    // ============ purgeExpired 行为 ============

    @Test
    fun `purgeExpired removes only expired entries`() {
        val alive = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "alive")
        val expired1 = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "expired1")
        val expired2 = issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "expired2")
        assertEquals(3, issuer.activeCount)

        fakeNow.addAndGet(1_500L)  // 全部过期

        issuer.purgeExpired()

        assertEquals(0, issuer.activeCount)  // 全部清除
    }

    @Test
    fun `purgeExpired keeps non-expired entries`() {
        issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "alive-1")
        issuer.issue(serverId = "local", uiUri = "ui://test", instanceId = "alive-2")

        fakeNow.addAndGet(500L)  // 未到 TTL

        issuer.purgeExpired()

        assertEquals(2, issuer.activeCount)
    }

    // ============ 默认 TTL 常量 ============

    @Test
    fun `DEFAULT_TTL_MS is 30 minutes`() {
        assertEquals(30L * 60L * 1000L, AppCapabilityIssuer.DEFAULT_TTL_MS)
    }
}
