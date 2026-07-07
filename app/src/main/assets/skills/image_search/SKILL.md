---
name: 图片搜索
description: 需要根据关键词从网上搜索图片链接时使用，返回可直接展示的图片 URL 列表。覆盖用户说“找几张图片”“搜一下图片”“搜一下xxx的图片资源”“给我看看某物照片/壁纸/头像”的场景；
metadata:
  domain: local
  priority: 6
  tools: [executeScript]
ui: ui://local/image-search-app
---

# 图片搜索

## 调用规范

- **原样透传**：用用户原话中的搜索对象作为关键词，禁止自行添加无关限定词。
- **关键词必须加引号**：`args` 中的关键词必须用双引号包裹，防止空格或特殊字符被 shell 拆分。
- **只返回图片链接**：结果中的 URL 是核心交付物，必须原样保留在最终回复中。
- **不自动打开外部页面**：如果用户要打开原网页，需要先询问打开哪一条。
- **不增参数**：脚本仅支持 `query`（必填）、`--limit`、`--json`。

---

## 执行示例

用户："搜几张猫咪图片"
→ `executeScript(skillId="image_search", script="image_search.py", args="\"猫咪\"")`

用户："找 3 张赛博朋克城市壁纸"
→ `executeScript(skillId="image_search", script="image_search.py", args="\"赛博朋克城市壁纸\" --limit 3")`

用户："搜索 miku 头像，以 JSON 返回"
→ `executeScript(skillId="image_search", script="image_search.py", args="\"miku 头像\" --json")`

---

## 参数

| 参数 | 简写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `query` | — | 字符串（必填） | — | 图片搜索关键词，必须加引号 |
| `--limit` | `-l` | 整数 | 6 | 返回条数 |
| `--json` | — | 标志 | false | 以 JSON 格式输出，同时落盘完整 payload |

---

## 输出格式

默认输出 Markdown 列表，每条包含：

```md
1. ![标题](图片URL)
   来源: 页面URL
```

Android 聊天界面会把可识别的图片 URL 渲染为真实图片。

---

## 错误处理

| 错误 | 建议 |
|------|------|
| "unrecognized arguments" | 关键词未加引号，改为 `args="\"关键词\""` |
| "关键词不能为空" | 提供明确图片搜索关键词 |
| "未找到相关图片" | 换更具体的关键词 |
| "curl 失败" | 检查网络连接 |
| "HTTP 403/404" | 搜索源暂不可访问，稍后重试 |
