---
name: 网络搜索
description: 网络搜索：根据用户关键词搜索 Bing 并返回结果链接，可选获取页面正文内容，支持快速打开链接
allowed-tools: executeScript, executeCommand
metadata:
  domain: web
  priority: 5
  appendable: true
  triggerKeywords: [搜索, 搜一下, 查一下, 找一下, 百度一下, 搜搜, 查查, 找找, 搜索一下, 查资料, 找资料, 搜资料, web, search, google, bing, 查询, 查, 找, 搜, 网络搜索, 网页搜索, 信息, 了解, 什么是, 怎么, 如何, 为什么, 哪里, 哪个, 谁是]
---

# 网络搜索

## 调用规范

- **原样透传**：用用户原话作为 `query`，**禁止**擅自修改或拆分关键词。
- **不增参数**：脚本仅支持 `query`（必填）、`--limit`、`--json`、`--content`。
- **默认不打开**：仅在用户**明确**说"打开 / 查看 / 浏览"时才调用 `executeCommand`。
- **超出能力的需求**（如"只看图片""按时间筛选"）直接告知用户，不要瞎传参数。

---

## 执行流程

### 步骤 1 — 搜索（必做，**且只做这一次**）

**下面 4 个命令互斥，根据需要选 1 个**——不是 4 个都要执行：

| 场景 | 命令 |
|------|------|
| 默认（人类可读） | `executeScript(skillId="web_search", script="search_web.py", args="<关键词>")` |
| 只要前 3 条 | `executeScript(skillId="web_search", script="search_web.py", args="<关键词> --limit 3")` |
| 要程序化处理 | `executeScript(skillId="web_search", script="search_web.py", args="<关键词> --json")` |
| 要页面正文 | `executeScript(skillId="web_search", script="search_web.py", args="<关键词> --content")` |

### 步骤 2 — 打开（可选，**仅在用户明确说"打开/查看/浏览"时**才执行）

```text
executeCommand(command="am start -W -a android.intent.action.VIEW -d <url> --activity-launch-adjacent")
```

- 先询问用户要打开哪一个链接，不要自行决定
- 一次最多打开 1 个链接，不要批量

---

## 参数

| 参数 | 写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `query` | — | 字符串（必填） | — | 搜索关键词 |
| `--limit` | `-l` | 整数 | 5 | 返回条数 |
| `--json` | — | 开关 | false | JSON 输出 |
| `--content` | `-c` | 开关 | false | 获取页面正文 |

## 返回结构

**默认（Markdown 文本）**：

```
「关键词」搜索结果（共 5 条）：

1. **标题**
   链接: https://example.com
   摘要: 内容摘要...
```

**`--json` 输出**：

```json
{
  "query": "Python教程",
  "results": [
    {
      "url": "https://www.runoob.com/python",
      "title": "Python 基础教程 | 菜鸟教程",
      "summary": "Python 是一种解释型..."
    }
  ]
}
```

**`--content` 输出（额外包含正文）**：

```json
{
  "query": "FastAPI",
  "results": [
    {
      "url": "https://fastapi.tiangolo.com",
      "title": "FastAPI",
      "summary": "...",
      "content": "FastAPI 是一个现代、快速的 Web 框架..."
    }
  ]
}
```

---

## 使用示例

| 用户请求 | 响应动作 |
|---------|---------|
| "搜索 Python 教程" | 执行 `search_web.py "Python教程"` |
| "查一下 FastAPI 怎么用" | 执行 `search_web.py "FastAPI使用方法"` |
| "帮我找 3 个 Python 入门网站" | 执行 `search_web.py "Python入门" --limit 3` |
| "搜索并获取内容" | 执行 `search_web.py "关键词" --content` |
| "打开第一个结果" | 先展示结果，询问确认后执行 `executeCommand` 打开对应 URL |

---

## 注意事项

- 需设备可访问公网（Bing 搜索）
- 脚本依赖：`httpx`、`beautifulsoup4`、`lxml`
- 页面内容提取为纯文本，可能丢失格式（表格、代码块等）
- 内容截断至 1000 字符，避免过长输出
- 某些网站可能阻止爬取，正文获取可能失败
- 默认使用 Bing 中国版 (`cn.bing.com`)，搜索结果偏向中文内容

---

## 依赖安装

```bash
# Termux 环境
pip install httpx beautifulsoup4 lxml

# 或指定版本
pip install httpx>=0.25 beautifulsoup4>=4.12 lxml>=5.0
```

---

## 错误处理

| 错误 | 原因 | 建议 |
|------|------|------|
| "未找到相关内容" | 搜索无结果 | 建议更换关键词 |
| "搜索失败: timeout" | 网络超时 | 检查网络连接 |
| "搜索失败: 403" | 被搜索引擎拦截 | 稍后重试或更换网络 |
| "正文获取失败" | 页面无法访问 | 查看链接本身即可 |