package com.example.chat.core.agent.artifact

import android.content.Context
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.infra.storage.PreferencesStorage
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * ArtifactJanitor.skillKeyOf 单元测试。
 *
 * 覆盖 P1 协议化重构后两类前缀的解析:
 *  - `script_<skillId>_*` → `<skillId>`
 *  - `tool_<toolName>_*` → `<toolName>`
 *  - 其它文件 → `_other`
 */
class ArtifactJanitorSkillKeyTest {

    // 直接 new,只调 skillKeyOf(无 IO,无依赖)
    private val janitor = ArtifactJanitor(
        context = mockk<Context>(relaxed = true),
        prefs = mockk<PreferencesStorage>(relaxed = true),
        config = mockk<AgentConfigLoader>(relaxed = true),
    )

    // ── script_ 前缀(历史兼容) ──

    @Test
    fun scriptPrefixExtractsSkillId() {
        assertEquals("weather", janitor.skillKeyOf("script_weather_20260626_001319_123456.json"))
        assertEquals("news", janitor.skillKeyOf("script_news_20260626_001319_999999.json"))
    }

    @Test
    fun scriptPrefixWithUnderscoreInId() {
        // id 里允许下划线,只切第一个下划线
        assertEquals("my_skill", janitor.skillKeyOf("script_my_skill_20260626_001319_123456.json"))
    }

    @Test
    fun scriptPrefixWithTxt() {
        // 后缀不只 json,也可能是 txt
        assertEquals("weather", janitor.skillKeyOf("script_weather_20260626_001319_123456.txt"))
    }

    // ── tool_ 前缀(新支持) ──

    @Test
    fun toolPrefixExtractsToolName() {
        assertEquals("readFile", janitor.skillKeyOf("tool_readFile_20260626_001319_123456.txt"))
        assertEquals("getUITree", janitor.skillKeyOf("tool_getUITree_20260626_001319_123456.json"))
    }

    @Test
    fun toolPrefixWithMcpName() {
        // MCP 工具名通常带前缀,如 `mcp_filesystem_read`
        assertEquals("mcp_filesystem_read", janitor.skillKeyOf("tool_mcp_filesystem_read_20260626_001319_123456.json"))
    }

    @Test
    fun toolPrefixWithUnderscoreInName() {
        assertEquals("my_tool", janitor.skillKeyOf("tool_my_tool_20260626_001319_123456.txt"))
    }

    // ── 不匹配任何前缀 ──

    @Test
    fun unknownPrefixGoesToOther() {
        assertEquals("_other", janitor.skillKeyOf("random_xxx_20260626.json"))
        assertEquals("_other", janitor.skillKeyOf("data.json"))
    }

    @Test
    fun noUnderscoreAfterPrefixGoesToOther() {
        // 形如 `script_only` 没有第二个下划线 → _other
        assertEquals("_other", janitor.skillKeyOf("script_only.json"))
    }

    @Test
    fun emptyFilenameGoesToOther() {
        assertEquals("_other", janitor.skillKeyOf(""))
    }
}
