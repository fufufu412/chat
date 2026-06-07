package com.example.chat.core.protocol.mcpapps.config

/**
 * Content Security Policy 内容生成
 *
 * CF-02: 允许外部字体加载，支持 MCP App 使用 Google Fonts 等 CDN
 *
 * 注意：动态 import() 需要：
 * - script-src 允许模块加载的域名
 * - connect-src 允许模块 URL（因为 import() 本质是 fetch）
 */
object CSPolicy {

    /**
     * 生成 CSP 内容（不含 meta 标签）
     *
     * 注意：保留 'unsafe-inline' 兼容性（许多 MCP 应用使用内联脚本），
     * 但移除 'unsafe-eval'（eval() 在 MCP 应用中罕见，且是 XSS 的高危入口）。
     * HTML 净化（C2 修复）会移除内联 <script> 标签，双重防护。
     */
    fun generate(): String = """
        default-src 'self' 'unsafe-inline' blob: data:;
        img-src 'self' data: blob: https: http:;
        media-src 'self' blob: data: https: http:;
        connect-src 'self' https: http: wss: ws:;
        font-src 'self' data: https://fonts.googleapis.com https://fonts.gstatic.com https:;
        style-src 'self' 'unsafe-inline' https://fonts.googleapis.com https:;
        script-src 'self' 'unsafe-inline' blob: data: https:;
    """.trimIndent().replace("\n", " ").replace("\\s+".toRegex(), " ")
}
