---
name: 网络搜索
description: 网络搜索：根据用户关键词搜索 Bing，返回结果链接与摘要，可选获取页面正文
allowed-tools: executeScript, run
metadata:
  domain: local
  priority: 5
  appendable: true
  triggerKeywords: [搜索, 搜一下, 查一下, 找一下, 百度一下, 搜搜, 查查, 找找, 搜索一下, 查资料, 找资料, 搜资料, web, search, google, bing, 查询, 查, 找, 搜, 网络搜索, 网页搜索, 信息, 了解, 什么是, 怎么, 如何, 为什么, 哪里, 哪个, 谁是]
---

# 网络搜索

## 调用规范

- **原样透传**：提取用户意图中的**核心关键词**传给脚本，**禁止**自行拼接、扩展或改写。如用户说"搜一下Agent架构"，关键词就是"Agent架构"，不要变成"AI Agent架构设计 核心组件 模式"。
- **关键词必须加引号**：`args` 中的关键词必须用双引号包裹，防止含空格/连字符被拆成多个参数。
- **不增参数**：脚本仅支持 `query`（必填）、`--limit`、`--content`。
- **超出能力的需求**（如"只看图片""按时间筛选""打开链接"）直接告知用户。

---

## 执行示例

用户："搜一下 Python 教程"
→ `executeScript(skillId="web_search_skill", script="search_web.py", args="\"Python教程\"")`

用户："帮我找 3 个 React 入门网站"
→ `executeScript(skillId="web_search_skill", script="search_web.py", args="\"React入门\" --limit 3")`

用户："查一下 Multi-Agent 架构的详细内容"
→ `executeScript(skillId="web_search_skill", script="search_web.py", args="\"Multi-Agent架构\" --content")`

---

## 参数

| 参数 | 简写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `query` | — | 字符串（必填） | — | 搜索关键词，必须加引号 |
| `--limit` | `-l` | 整数 | 5 | 返回条数 |
| `--content` | `-c` | 开关 | false | 获取页面正文（较慢，建议配合 `--limit 3`） |

---

## 依赖安装

脚本依赖 `beautifulsoup4`，首次使用若报错 `缺少依赖 beautifulsoup4`，用 `run` 安装后重试：

```text
run(command="pip install beautifulsoup4")
```

---

## 错误处理

| 错误 | 建议 |
|------|------|
| "unrecognized arguments" | 关键词未加引号，改为 `args="\"关键词\" --limit 5"` |
| "缺少依赖 beautifulsoup4" | `run(command="pip install beautifulsoup4")` |
| "搜索失败: timeout" | 检查网络 |
| "搜索失败: 403" | 稍后重试 |
