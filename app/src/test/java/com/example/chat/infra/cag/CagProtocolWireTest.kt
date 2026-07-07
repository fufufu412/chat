package com.example.chat.infra.cag

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CAG 协议 wire 兼容性测试
 *
 * 复用 Rust 端 cag-protocol/src/commands.rs::tests 中的 JSON 样本，
 * 验证 Kotlin 端反序列化必须与 Rust 一致。
 */
class CagProtocolWireTest {

    @Test
    fun `parse rust python-client format with ISO timestamp`() {
        val json = """
        {
            "metadata": {
                "task_id": "550e8400-e29b-41d4-a716-446655440000",
                "session_id": "660e8400-e29b-41d4-a716-446655440001",
                "user_id": "testuser",
                "device_id": "test-device",
                "timestamp": 1751093436379
            },
            "command": {
                "type": "CreateTask",
                "data": {
                    "agent_type": "Claude",
                    "prompt": "Say hello in Chinese",
                    "priority": 1,
                    "context": null,
                    "permission_mode": null
                }
            }
        }
        """.trimIndent()

        val inbound = CagJson.decodeFromString<InboundCommand>(json)
        assertEquals("testuser", inbound.metadata.userId.value)
        assertEquals("test-device", inbound.metadata.deviceId.value)
        val cmd = inbound.command as Command.CreateTask
        assertEquals(AgentType.Claude, cmd.agentType)
        assertEquals("Say hello in Chinese", cmd.prompt)
        assertEquals(1, cmd.priority)
    }

    @Test
    fun `parse CreateTask with permission_mode`() {
        val json = """
        {
            "metadata": {
                "task_id": "550e8400-e29b-41d4-a716-446655440000",
                "session_id": "660e8400-e29b-41d4-a716-446655440001",
                "user_id": "testuser",
                "device_id": "test-device",
                "timestamp": 1751093436379
            },
            "command": {
                "type": "CreateTask",
                "data": {
                    "agent_type": "Claude",
                    "prompt": "Say hello",
                    "priority": 1,
                    "context": null,
                    "permission_mode": "default",
                    "working_dir": null
                }
            }
        }
        """.trimIndent()

        val inbound = CagJson.decodeFromString<InboundCommand>(json)
        val cmd = inbound.command as Command.CreateTask
        assertEquals("default", cmd.permissionMode)
        assertNull(cmd.workingDir)
    }

    @Test
    fun `parse CreateTask with working_dir`() {
        val json = """
        {
            "metadata": {
                "task_id": "550e8400-e29b-41d4-a716-446655440000",
                "session_id": "660e8400-e29b-41d4-a716-446655440001",
                "user_id": "testuser",
                "device_id": "test-device",
                "timestamp": 1751093436379
            },
            "command": {
                "type": "CreateTask",
                "data": {
                    "agent_type": "Claude",
                    "prompt": "Analyze this project",
                    "priority": 1,
                    "context": null,
                    "permission_mode": "acceptEdits",
                    "working_dir": "H:\\rust\\my-project"
                }
            }
        }
        """.trimIndent()

        val inbound = CagJson.decodeFromString<InboundCommand>(json)
        val cmd = inbound.command as Command.CreateTask
        assertEquals("Claude", cmd.agentType.name)
        assertEquals("Analyze this project", cmd.prompt)
        assertEquals("acceptEdits", cmd.permissionMode)
        assertEquals("H:\\rust\\my-project", cmd.workingDir)
    }

    @Test
    fun `CreateTask without working_dir defaults to null`() {
        val cmd = Command.CreateTask(
            agentType = AgentType.Claude,
            prompt = "hello",
        )
        assertNull(cmd.workingDir)
        assertNull(cmd.permissionMode)
        val json = CagJson.encodeCommand(cmd)
        val decoded = CagJson.decodeCommand(json) as Command.CreateTask
        assertNull(decoded.workingDir)
        assertNull(decoded.permissionMode)
    }

    @Test
    fun `CreateTask round-trips with both new fields`() {
        val cmd: Command = Command.CreateTask(
            agentType = AgentType.Claude,
            prompt = "test",
            permissionMode = "plan",
            workingDir = "/tmp/work",
        )
        val json = CagJson.encodeCommand(cmd)
        assertTrue("expected working_dir in JSON: $json", json.contains("\"working_dir\":\"/tmp/work\""))
        assertTrue("expected permission_mode in JSON: $json", json.contains("\"permission_mode\":\"plan\""))
        val decoded = CagJson.decodeCommand(json) as Command.CreateTask
        assertEquals("plan", decoded.permissionMode)
        assertEquals("/tmp/work", decoded.workingDir)
    }

    @Test
    fun `serialize Reconnect command has type tag`() {
        val cmd: Command = Command.Reconnect()
        val json = CagJson.encodeCommand(cmd)
        assertTrue("expected type tag, got: $json", json.contains("\"type\":\"Reconnect\""))
        val decoded = CagJson.decodeCommand(json)
        assertTrue(decoded is Command.Reconnect)
    }

    @Test
    fun `serialize CreateTask has type tag`() {
        val cmd = Command.CreateTask(
            agentType = AgentType.Claude,
            prompt = "hello",
            priority = 0,
            context = null,
            permissionMode = null,
        )
        val json = CagJson.encodeCommand(cmd)
        assertTrue("expected type tag, got: $json", json.contains("\"type\":\"CreateTask\""))
        assertTrue("expected data field, got: $json", json.contains("\"data\""))
    }

    @Test
    fun `Heartbeat round-trips`() {
        val cmd: Command = Command.Heartbeat(status = "active")
        val json = CagJson.encodeCommand(cmd)
        val decoded = CagJson.decodeCommand(json)
        assertTrue(decoded is Command.Heartbeat)
        assertEquals("active", (decoded as Command.Heartbeat).status)
    }

    @Test
    fun `SendMessage round-trips`() {
        val cmd: Command = Command.SendMessage(prompt = "follow-up prompt")
        val json = CagJson.encodeCommand(cmd)
        val decoded = CagJson.decodeCommand(json)
        assertTrue(decoded is Command.SendMessage)
        assertEquals("follow-up prompt", (decoded as Command.SendMessage).prompt)
    }

    @Test
    fun `CancelTask round-trips`() {
        val cmd: Command = Command.CancelTask(reason = "user cancelled")
        val json = CagJson.encodeCommand(cmd)
        val decoded = CagJson.decodeCommand(json)
        assertTrue(decoded is Command.CancelTask)
        assertEquals("user cancelled", (decoded as Command.CancelTask).reason)
    }

    @Test
    fun `ReplyPermission round-trips`() {
        val cmd: Command = Command.ReplyPermission(
            permissionId = "perm-001",
            granted = true,
            reason = null,
        )
        val json = CagJson.encodeCommand(cmd)
        val decoded = CagJson.decodeCommand(json)
        assertTrue(decoded is Command.ReplyPermission)
        val rp = decoded as Command.ReplyPermission
        assertEquals("perm-001", rp.permissionId)
        assertTrue(rp.granted)
    }

    @Test
    fun `inbound command round-trips`() {
        val original = InboundCommand(
            metadata = CommandMetadata(
                taskId = TaskId.new(),
                sessionId = SessionId.new(),
                userId = UserId("user-1"),
                deviceId = DeviceId("device-1"),
                timestamp = 1751093436379L,
            ),
            command = Command.Heartbeat(status = "active"),
        )
        val fullJson = CagJson.encodeToString(original)
        val decoded = CagJson.decodeFromString<InboundCommand>(fullJson)
        assertEquals(original.metadata.userId, decoded.metadata.userId)
        assertEquals(original.metadata.taskId, decoded.metadata.taskId)
        assertTrue(decoded.command is Command.Heartbeat)
    }
}
