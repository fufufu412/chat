---
name: 音乐搜索
description: 音乐搜索：根据用户给出的歌曲名搜索并返回播放链接，并且支持快速的打开歌曲的播放链接
allowed-tools: executeScript, executeCommand
metadata:
  domain: local
  priority: 5
  appendable: true
  triggerKeywords: [搜歌, 找歌, 搜一下, 找一下, 搜索歌曲, 听歌, 听一下, 想听, 歌曲, 歌名, 音乐, 歌, 搜一首, 找一首, music, song]
---

# 音乐搜索

## 调用规范

- **原样透传**：用用户原话作为 `name`，**禁止**注入歌手/专辑/年份等先验知识。
- **不增参数**：脚本仅支持 `name`（必填）、`--limit`、`--json`。
- **默认不打开**：仅在用户**明确**说"打开 / 试听 / 播放"时才调用 `executeCommand`。
- **超出能力的需求**（如"按歌手筛选"）直接告知用户，不要瞎传参数。

---

## 执行流程

### 步骤 1 — 搜索（必做，**且只做这一次**）

**下面 3 个命令互斥，根据需要选 1 个**——不是 3 个都要执行：

| 场景 | 命令 |
|------|------|
| 默认（人类可读） | `executeScript(skillId="music_search", script="search_music.py", args="<歌曲名>")` |
| 只要前 3 条 | `executeScript(skillId="music_search", script="search_music.py", args="<歌曲名> --limit 3")` |
| 要程序化处理 URL | `executeScript(skillId="music_search", script="search_music.py", args="<歌曲名> --json")` |

### 步骤 2 — 打开（可选，**仅在用户明确说"打开/试听/播放"时**才执行）

```text
executeCommand(command="am start -W -a android.intent.action.VIEW -d <url> --activity-launch-adjacent")
```

- 要像用户询问应该打开哪一个url，不要自行决定
- 一次最多打开 1 个链接，不要批量

---

## 参数

| 参数 | 简写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `name` | — | 字符串（必填） | — | 歌曲名 |
| `--limit` | `-l` | 整数 | 5 | 返回条数 |
| `--json` | — | 开关 | false | JSON 输出 |

## 返回结构

**默认（Markdown 文本）**：`1. 歌名 - 歌手 (url)`

**`--json` 输出**：

```json
{
  "query": "晴天",
  "results": [
    { "url": "http://www.gequbao.com/music/4188", "title": "晴天", "artist": "周杰伦" }
  ]
}
```

- `title` / `artist` 来源：搜索结果中 `<a>` 标签的 `title="歌名 - 歌手"` 属性（gequbao.com 始终带这个）
- 若提取失败（站点改版等），对应字段为 `null`；前 3 条会自动抓单页兜底
- **不要**根据 URL 编号（如 4188）揣测歌名/歌手；字段缺失时直接显示 `未知歌名` / 省略歌手

---

## 注意事项

- 需 Termux 可访问公网。
- 脚本仅用 `curl` + Python 标准库，不依赖 `requests` / `bs4`。
- Android 9+ 默认禁明文 HTTP，若浏览器打开后显示空白，可改用 https URL。