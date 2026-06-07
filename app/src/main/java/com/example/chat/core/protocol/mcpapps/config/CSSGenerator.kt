package com.example.chat.core.protocol.mcpapps.config

/**
 * CSS 变量与基础样式生成
 *
 * 职责：
 * - 生成 CSS 变量（Host 上下文：安全区、主题色、字体缩放、WebView 尺寸）
 * - 生成基础样式（reset + 弹窗/下拉/遮罩定位 + Container Queries）
 */

/**
 * Host 上下文配置
 * 用于注入 CSS 变量，让 MCP App 适配 Host 环境
 */
data class HostContext(
    val safeAreaTop: Int = 0,
    val safeAreaBottom: Int = 0,
    val safeAreaLeft: Int = 0,
    val safeAreaRight: Int = 0,
    val colorScheme: String = "light",  // "light" or "dark"
    val fontScale: Float = 1.0f,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0
)

object CSSGenerator {

    /**
     * 生成 CSS 变量（Host 上下文）
     *
     * 允许 MCP App 使用 CSS 变量适配 Host 环境：
     * --mcp-safe-area-top/bottom：安全区域（刘海屏、底部手势栏）
     * --mcp-theme-color：主题色（深色/浅色模式）
     * --mcp-font-scale：字体缩放比例（无障碍）
     * --mcp-viewport-width/height：WebView 尺寸
     */
    fun generateVariables(hostContext: HostContext): String {
        val bgPrimary = if (hostContext.colorScheme == "dark") "#1a1a1a" else "#ffffff"
        val bgSecondary = if (hostContext.colorScheme == "dark") "#2d2d2d" else "#f5f5f5"
        val textPrimary = if (hostContext.colorScheme == "dark") "#ffffff" else "#1a1a1a"
        val textSecondary = if (hostContext.colorScheme == "dark") "#b3b3b3" else "#666666"

        return """
            :root {
                /* 安全区域（适配刘海屏、底部手势栏） */
                --mcp-safe-area-top: ${hostContext.safeAreaTop}px;
                --mcp-safe-area-bottom: ${hostContext.safeAreaBottom}px;
                --mcp-safe-area-left: ${hostContext.safeAreaLeft}px;
                --mcp-safe-area-right: ${hostContext.safeAreaRight}px;

                /* 主题色（支持深色/浅色模式） */
                --mcp-color-scheme: ${hostContext.colorScheme};
                --mcp-bg-primary: $bgPrimary;
                --mcp-bg-secondary: $bgSecondary;
                --mcp-text-primary: $textPrimary;
                --mcp-text-secondary: $textSecondary;

                /* 字体缩放（支持无障碍大字体） */
                --mcp-font-scale: ${hostContext.fontScale};

                /* WebView 尺寸（供 Container Queries 使用） */
                --mcp-viewport-width: ${hostContext.viewportWidth}px;
                --mcp-viewport-height: ${hostContext.viewportHeight}px;
            }

            /* 自动适配系统深色模式 */
            @media (prefers-color-scheme: dark) {
                :root:not([data-mcp-theme="light"]) {
                    --mcp-color-scheme: dark;
                    --mcp-bg-primary: #1a1a1a;
                    --mcp-bg-secondary: #2d2d2d;
                    --mcp-text-primary: #ffffff;
                    --mcp-text-secondary: #b3b3b3;
                }
            }
        """.trimIndent()
    }

    /**
     * 生成基础样式（改进版）
     *
     * 改进点：
     * 1. 移除对 dialog/popup 的 transform: none !important，保留动画效果
     * 2. 弹窗使用 fixed 定位突破 WebView 高度限制
     * 3. 下拉菜单保持 transform，但限制最大高度
     */
    fun generateBaseStyles(): String {
        return """
            * { box-sizing: border-box; }
            html, body {
                margin: 0;
                padding: 0;
                font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                -webkit-font-smoothing: antialiased;
                width: 100%;
                height: 100%;
                /* 允许内容溢出，确保弹窗/下拉菜单可见 */
                overflow: auto;
            }

            /* GPU 合成层优化：仅对明确需要动画的元素设置 */
            .loading, .spinner, .animate {
                will-change: transform, opacity;
            }

            /* 弹窗安全区：使用 fixed 定位突破 WebView 高度限制 */
            [data-mcp-portal],
            [role="dialog"]:not([data-mcp-inline]),
            [role="alertdialog"]:not([data-mcp-inline]),
            .modal:not(.inline-modal),
            .dialog:not(.inline-dialog) {
                position: fixed !important;
                z-index: 9999 !important;
            }

            /* 弹窗背景遮罩 */
            .modal-backdrop,
            .dialog-backdrop,
            [data-mcp-backdrop] {
                position: fixed !important;
                inset: 0 !important;
                z-index: 9998 !important;
                background: rgba(0, 0, 0, 0.5);
            }

            /* 下拉菜单：限制最大高度，防止超出视口 */
            .dropdown-menu,
            .popover,
            [data-mcp-dropdown] {
                max-height: calc(100vh - 100px);
                overflow-y: auto;
            }

            /* P2 修复：弹窗遮罩层需要覆盖整个视口 */
            .modal-mask {
                position: fixed !important;
                inset: 0 !important;
                z-index: 9998 !important;
                justify-content: center !important;
                align-items: center !important;
                background: rgba(0, 0, 0, 0.55) !important;
                overflow-y: auto !important;
            }

            /* P2 修复：确保 hidden 类能正常隐藏弹窗 */
            .modal-mask.hidden {
                display: none !important;
            }

            /* P2 修复：弹窗内容区域 */
            .modal-box {
                position: relative !important;
                z-index: 9999 !important;
                max-height: 80vh !important;
                overflow-y: auto !important;
            }

            /* P2 修复：搜索结果网格 - 确保两列布局 */
            .search-results-grid {
                display: grid !important;
                grid-template-columns: 1fr 1fr !important;
                gap: 10px !important;
            }

            /* P2 修复：搜索结果卡片 - 确保水平排列 */
            .search-result-card {
                display: flex !important;
                flex-direction: row !important;
                align-items: stretch !important;
            }

            /* Container Queries 支持 */
            [data-mcp-container] {
                container-type: inline-size;
                container-name: mcp-app;
            }

            @container mcp-app (max-width: 300px) {
                [data-mcp-compact] {
                    flex-direction: column;
                }
            }
        """.trimIndent()
    }
}
