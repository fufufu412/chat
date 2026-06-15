---
name: 网络搜索
description: 网络搜索：根据用户关键词进行 DuckDuckGo 检索 + 语义召回 + BGE-Reranker，返回 Top5 相关结果及正文摘要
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
- **不增参数**：脚本仅支持 `query`（必填）、`--limit`。
- **超出能力的需求**（如"只看图片""按时间筛选""打开链接"）直接告知用户。

---

## 检索流程

脚本内部固定走完整 RAG 流程：

```
DuckDuckGo 搜索 → 取前 20 条 → 抓取正文 → 启发式过滤垃圾页
  → Embedding 召回 → BGE-Reranker → Top K
```

无需手动开关，传 `query` 即自动启用全部阶段。

---

## 执行示例

用户："搜一下 Python 教程"
→ `executeScript(skillId="web_search_skill", script="search_web.py", args="\"Python教程\"")`

用户："帮我找 3 个 React 入门网站"
→ `executeScript(skillId="web_search_skill", script="search_web.py", args="\"React入门\" --limit 3")`

---

## 参数

| 参数 | 简写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `query` | — | 字符串（必填） | — | 搜索关键词，必须加引号 |
| `--limit` | `-l` | 整数 | 5 | 最终返回条数（Top K） |

---

## 依赖安装

脚本依赖如下包，首次使用若报错请用 `run` 安装后重试：

```text
run(command="pip install beautifulsoup4 sentence-transformers FlagEmbedding")
```

> 说明：首次调用 Embedding/Rerank 模型时会有较慢的下载与加载过程，后续调用即在内存中复用。

---

## 错误处理

| 错误 | 建议 |
|------|------|
| "unrecognized arguments" | 关键词未加引号，改为 `args="\"关键词\" --limit 5"` |
| "缺少依赖 beautifulsoup4" | `run(command="pip install beautifulsoup4")` |
| "缺少依赖 sentence-transformers" | `run(command="pip install sentence-transformers")` |
| "缺少依赖 FlagEmbedding" | `run(command="pip install FlagEmbedding")` |
| "搜索失败: timeout" | 检查网络 |
| "搜索失败: 403" | 稍后重试 |
| "未找到与「xxx」相关的内容" | 全部候选被垃圾页过滤掉，可换关键词重试 |
