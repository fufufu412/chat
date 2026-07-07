---
name: 音乐搜索
description: 需要根据歌曲名（可选限定歌手）查找音乐的播放链接时使用，返回候选播放 URL 列表。覆盖用户直接说"想听 X"、"搜一下 X"、"给我放 X"的场景，也覆盖多步任务中需要拿到一个可播放 URL 的中间步骤。结果是搜索候选；播放/打开链接需要单独的命令执行步骤
metadata:
  domain: local
  priority: 5
  tools: [executeScript]
ui: ui://local/music-search-app
---

# 音乐搜索

## 调用规范

- **原样透传**：用用户原话作为歌曲名，**禁止**注入歌手/专辑/年份等先验知识。
- **歌曲名必须加引号**：`args` 中的歌曲名必须用双引号包裹，防止含空格的名字被拆成多个参数。
- **禁止自动打开链接**：在用户明确打开链接的时候先进行询问打开哪一条链接再进行打开
- **不增参数**：脚本仅支持 `name`（必填）、`--limit`。
- **URL 是核心交付物**：搜索结果中的链接（每条 `[歌名 - 歌手](url)` 格式）必须原样出现在最终回复中。**禁止只列歌名而省略 URL**；**禁止把 markdown 链接改写成纯文本**；**禁止以「自然叙述」为由丢掉任何一条链接**。如果用户问"有哪些歌"或"列出来"，必须把完整的歌曲名 + URL 全部列出。

---

## 执行示例

用户："搜一下晴天"
→ `executeScript(skillId="music_search", script="music_search.py", args="\"晴天\"")`

用户："找 3 周杰伦的歌"
→ `executeScript(skillId="music_search", script="music_search.py", args="\"周杰伦\" --limit 3")`

用户："搜一下七里香，打开播放链接"
→ 先搜索：`executeScript(skillId="music_search", script="music_search.py", args="\"七里香\"")`
→ 必须先询问用户打开哪一条。
→ 得到用户的回复之后，`executeCommand(command="am start -W -a android.intent.action.VIEW -d <url>")`

---

## 参数

| 参数 | 简写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `name` | — | 字符串（必填） | — | 歌曲名，必须加引号 |
| `--limit` | `-l` | 整数 | 5 | 返回条数 |

---

## 错误处理

| 错误 | 建议 |
|------|------|
| "unrecognized arguments" | 歌曲名未加引号，改为 `args="\"歌曲名\""` |
| "未找到相关歌曲" | 建议换歌名 |
| "curl 失败" | 检查网络 |
