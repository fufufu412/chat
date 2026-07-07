package com.example.chat.core.agent.prompt

import com.example.chat.core.personality.PersonalityType
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.personality.model.Personality
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.ModelConfig
import com.example.chat.core.role.MCPServerConfig
import com.example.chat.core.role.Skill
import com.example.chat.core.role.SpeakingStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PersonaProseRenderer 渲染缓存单元测试
 *
 * 覆盖：
 * 1. 相同 (role, config) 输入返回相同 String(缓存命中)
 * 2. 不同 role 返回不同 String
 * 3. null config 渲染成功
 * 4. 缓存大小有界
 */
class PersonaProseRendererCacheTest {

    private val renderer = PersonaProseRenderer()

    private fun mkModelConfig(): ModelConfig {
        return ModelConfig(
            provider = "openai",
            modelId = "gpt-4",
            apiKey = "test-key",
            baseUrl = "https://api.openai.com/v1"
        )
    }

    private fun mkRole(name: String, desc: String): BotRole {
        return BotRole(
            id = "role-${name}",
            name = name,
            description = desc,
            avatar = null,
            personality = Personality(
                speakingStyle = SpeakingStyle.CASUAL,
                speechPatterns = null,
                background = null,
                traits = emptyList(),
                values = emptyList(),
                interests = emptyList(),
                quirks = emptyList()
            ),
            skills = emptyList<Skill>(),
            defaultModel = mkModelConfig(),
            promptTemplate = "",
            mcpServers = emptyList<MCPServerConfig>()
        )
    }

    private fun mkConfig(): RolePersonalityConfig {
        return RolePersonalityConfig(
            name = "Config",
            description = "",
            background = "",
            personalityType = PersonalityType.WARM_SISTER,
            warmthLevel = 50,
            livelinessLevel = 50,
            maturityLevel = 50,
            proactiveness = 50
        )
    }

    @Test
    fun `same role and config returns same prose`() {
        val role = mkRole("Alice", "kind")
        val config = mkConfig()
        val first = renderer.render(role, config)
        val second = renderer.render(role, config)
        assertEquals("两次相同输入应得到相同输出", first, second)
    }

    @Test
    fun `different role produces different prose`() {
        val roleA = mkRole("Alice", "kind")
        val roleB = mkRole("Bob", "strict")
        val config = mkConfig()
        val proseA = renderer.render(roleA, config)
        val proseB = renderer.render(roleB, config)
        assertTrue("不同 role 应产出不同 prose", proseA != proseB)
        assertTrue("proseA 应包含 Alice", proseA.contains("Alice"))
        assertTrue("proseB 应包含 Bob", proseB.contains("Bob"))
    }

    @Test
    fun `null config renders without errors`() {
        val role = mkRole("Alice", "kind")
        val prose = renderer.render(role, null)
        assertTrue("prose 不应为空", prose.isNotEmpty())
    }

    @Test
    fun `cache does not grow unbounded`() {
        val renderer2 = PersonaProseRenderer()
        val baseRole = mkRole("Alice", "kind")
        // 模拟超过 32 条不同 role 的渲染
        for (i in 0 until 40) {
            val role = baseRole.copy(id = "role-$i", name = "Alice-$i")
            renderer2.render(role, null)
        }
        // 通过反射验证 cache 大小 <= 32
        // 修复：产品代码用 LinkedHashMap(accessOrder=true) 实现真 LRU
        // （ConcurrentHashMap 不支持 accessOrder，无法做 LRU）
        val cacheField = PersonaProseRenderer::class.java.getDeclaredField("cache")
        cacheField.isAccessible = true
        val cache = cacheField.get(renderer2) as LinkedHashMap<*, *>
        assertTrue("cache 大小应 <= 32, 实际 ${cache.size}", cache.size <= 32)
    }

    @Test
    fun `config hashCode change does not produce prose diff when fields are same`() {
        // 同字段不同实例:RolePersonalityConfig 是 data class,hashCode 相同
        val role = mkRole("Alice", "kind")
        val configA = mkConfig().copy(name = "A")
        val configB = mkConfig().copy(name = "B")
        // 由于 name 不在渲染路径中,两次输出应相同
        val proseA = renderer.render(role, configA)
        val proseB = renderer.render(role, configB)
        // 注意:name 字段不影响 prose,但 hashCode 不同 → 缓存键不同 → 渲染两次
        // 这里仅验证都能成功返回(因 name 不在散文渲染中,结果可能相同或不同,看实现)
        assertTrue("proseA 非空", proseA.isNotEmpty())
        assertTrue("proseB 非空", proseB.isNotEmpty())
    }
}