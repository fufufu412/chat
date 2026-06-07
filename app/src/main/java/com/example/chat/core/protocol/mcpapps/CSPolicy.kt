package com.example.chat.core.protocol.mcpapps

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
     */
    fun generate(): String = """
        default-src 'self' 'unsafe-inline' 'unsafe-eval' blob: data:;
        img-src 'self' data: blob: https: http:;
        media-src 'self' blob: data: https: http:;
        connect-src 'self' https: http: wss: ws:;
        font-src 'self' data: https://fonts.googleapis.com https://fonts.gstatic.com https:;
        style-src 'self' 'unsafe-inline' https://fonts.googleapis.com https:;
        script-src 'self' 'unsafe-inline' 'unsafe-eval' blob: data: https:;
    """.trimIndent().replace("\n", " ").replace("\\s+".toRegex(), " ")
}
