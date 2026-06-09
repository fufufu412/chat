---
name: 新闻查询
description: 新闻查询：提供最新、体育、科技、娱乐、健康、财经新闻。
allowed-tools: executeScript
metadata:
  domain: local
  priority: 5
  appendable: true
  triggerKeywords: [新闻, 资讯, 头条, 体育, 科技, 娱乐, 健康, 财经, news]
---
# 执行规范

使用脚本获取新闻：
- 最新新闻：`executeScript(skillId="news_query", script="fetch_news.py")`
- 科技新闻：`executeScript(skillId="news_query", script="fetch_news.py", args="--category tech --limit 3")`
- 关键词过滤：`executeScript(skillId="news_query", script="fetch_news.py", args="--keyword AI")`
- 类别: latest|sports|tech|entertainment|health|business
- 支持 `--json` 参数输出 JSON 格式
