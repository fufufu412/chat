package com.example.chat.infra.cag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * CagTopics 单元测试
 * 镜像 Rust 端 cag-protocol/src/topics.rs 的测试
 */
class CagTopicsTest {

    @Test
    fun `command topic`() {
        assertEquals("chatapp/users/bob/command", CagTopics.command("bob"))
    }

    @Test
    fun `event topic`() {
        assertEquals("chatapp/users/carol/event", CagTopics.event("carol"))
    }

    @Test
    fun `permission topic`() {
        assertEquals("chatapp/users/dave/permission", CagTopics.permission("dave"))
    }

    @Test
    fun `notification topic`() {
        assertEquals("chatapp/users/eve/notification", CagTopics.notification("eve"))
    }

    @Test
    fun `heartbeat topic`() {
        assertEquals("chatapp/users/frank/heartbeat", CagTopics.heartbeat("frank"))
    }

    @Test
    fun `presence topic`() {
        assertEquals("chatapp/users/grace/presence", CagTopics.presence("grace"))
    }

    @Test
    fun `parses event topic`() {
        val parsed = CagTopics.parse("chatapp/users/alice/event")
        assertEquals("alice", parsed?.userId)
        assertEquals("event", parsed?.suffix)
    }

    @Test
    fun `parses command topic`() {
        val parsed = CagTopics.parse("chatapp/users/bob/command")
        assertEquals("bob", parsed?.userId)
        assertEquals("command", parsed?.suffix)
    }

    @Test
    fun `returns null for invalid topic`() {
        assertNull(CagTopics.parse("invalid/topic"))
    }

    @Test
    fun `returns null for too short topic`() {
        assertNull(CagTopics.parse("chatapp/users"))
    }

    @Test
    fun `returns null for wrong prefix`() {
        assertNull(CagTopics.parse("other/users/alice/event"))
    }

    @Test
    fun `returns null for unknown suffix`() {
        assertNull(CagTopics.parse("chatapp/users/alice/unknown"))
    }
}
