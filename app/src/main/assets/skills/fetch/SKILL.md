---
name: 网页获取
description: 已知一个具体 URL 时使用，获取页面的正文内容（标题、描述、可读文本），返回纯文本供 Agent 进一步阅读、摘要、问答。覆盖用户直接给链接的场景，也覆盖多步任务中需要拉取某个已知 URL 内容的中间步骤。无 URL 的搜索场景不适用
metadata:
  domain: local
  priority: 5
  tools: [executeScript]
---

# 网页获取

## 调用规范

- **原样透传**：用用户提供的 URL 原样传入，**禁止**修改或猜测 URL。
- **URL 必须加引号**：`args` 中的 URL 必须用双引号包裹，防止特殊字符被 shell 解析。
- **不增参数**：脚本仅支持 `url`（必填）、`--max-length`、`--json`。

---

## 执行示例

用户："帮我看看 https://example.com 的内容"
→ `executeScript(skillId="fetch", script="fetch_url.py", args="\"https://example.com\"")`

用户："获取这个网页内容，最多 3000 字：https://example.com/article"
→ `executeScript(skillId="fetch", script="fetch_url.py", args="\"https://example.com/article\" --max-length 3000")`

用户："抓取 https://example.com 的内容，以 JSON 格式返回"
→ `executeScript(skillId="fetch", script="fetch_url.py", args="\"https://example.com\" --json")`

---

## 参数

| 参数 | 简写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `url` | — | 字符串（必填） | — | 目标 URL，必须加引号 |
| `--max-length` | `-m` | 整数 | 5000 | 返回文本最大字符数 |
| `--json` | — | 标志 | false | 以 JSON 格式输出 |

---

## 错误处理

| 错误 | 建议 |
|------|------|
| "unrecognized arguments" | URL 未加引号，改为 `args="\"https://...\""` |
| "URL 不能为空" | 需要提供有效的 URL |
| "URL 格式无效" | 检查 URL 是否以 http:// 或 https:// 开头 |
| "curl 失败" | 检查网络连接 |
| "HTTP 403/404" | 页面不可访问或需要登录 |
