---
name: 新闻查询
description: 新闻查询：提供最新、体育、科技、娱乐、健康、财经等 18 类新闻。
allowed-tools: executeScript
metadata:
  domain: local
  priority: 5
  appendable: true
  triggerKeywords: [新闻, 资讯, 头条, 体育, 科技, 娱乐, 健康, 财经, news]
---

# 执行规范

使用脚本获取新闻（每类最多 10 条）：

- 最新新闻（默认）：
  `executeScript(skillId="news_query", script="fetch_news.py")`

- 按类别获取（例如科技类 3 条）：
  `executeScript(skillId="news_query", script="fetch_news.py", args="--category tech --limit 3")`

- 按关键词过滤（标题包含关键字）：
  `executeScript(skillId="news_query", script="fetch_news.py", args="--keyword AI")`

- 组合使用（类别+条数+关键词）：
  `executeScript(skillId="news_query", script="fetch_news.py", args="--category sports --limit 5 --keyword 篮球")`

## 支持参数

脚本仅支持以下三个参数，**请勿使用其他参数名**（如 `--source`、`--date`、`--country` 等均无效）：

| 参数 | 简写 | 类型 | 默认值 | 说明 |
|------|------|------|--------|------|
| `--category` | `-c` | 字符串 | `latest` | 新闻类别，见下方类别表 |
| `--limit` | `-l` | 整数 | `5` | 返回新闻条数，**最大为 10**（API 免费版限制） |
| `--keyword` | `-k` | 字符串 | 空 | 标题中包含的关键词（不区分大小写） |

## 类别参数

`--category` 支持以下值（与脚本中的 `CATEGORY_MAP` 一致）：

| 参数值 | 含义 | 参数值 | 含义 |
|--------|------|--------|------|
| `latest` | 最新（默认） | `lifestyle` | 生活 |
| `breaking` | 突发 | `politics` | 政治 |
| `business` | 财经 | `science` | 科学 |
| `crime` | 犯罪 | `sports` | 体育 |
| `domestic` | 国内 | `tech` | 科技 |
| `education` | 教育 | `top` | 头条 |
| `entertainment` | 娱乐 | `tourism` | 旅游 |
| `environment` | 环境 | `world` | 国际 |
| `food` | 美食 | `other` | 其他 |
| `health` | 健康 | | |

## 限制与注意事项

1. **`--limit` 最大为 10**：脚本内部会截断大于 10 的值，但建议调用时不超过 10。
2. **返回格式**：脚本输出 Markdown 格式的新闻列表，包含标题、来源、发布时间和链接。
3. **无结果处理**：若无匹配新闻，输出“未找到相关新闻”。