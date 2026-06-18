---
name: 音乐搜索
description: 音乐搜索：根据用户给出的歌曲名搜索并返回播放链接，支持快速打开播放链接
allowed-tools: executeScript, executeCommand
metadata:
  domain: local
  priority: 5
  appendable: true
  triggerKeywords: [搜歌, 找歌, 搜一下, 找一下, 搜索歌曲, 听歌, 听一下, 想听, 歌曲, 歌名, 音乐, 歌, 搜一首, 找一首, music, song]
---

# 音乐搜索

## 调用规范

- **原样透传**：用用户原话作为歌曲名，**禁止**注入歌手/专辑/年份等先验知识。
- **歌曲名必须加引号**：`args` 中的歌曲名必须用双引号包裹，防止含空格的名字被拆成多个参数。
- **禁止自动打开链接**：在用户明确打开链接的时候先进行询问打开哪一条链接再进行打开
- **不增参数**：脚本仅支持 `name`（必填）、`--limit`。

---

## 执行示例

用户："搜一下晴天"
→ `executeScript(skillId="music_search", script="search_music.py", args="\"晴天\"")`

用户："找 3 周杰伦的歌"
→ `executeScript(skillId="music_search", script="search_music.py", args="\"周杰伦\" --limit 3")`

用户："搜一下七里香，打开播放链接"
→ 先搜索：`executeScript(skillId="music_search", script="search_music.py", args="\"七里香\"")`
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
