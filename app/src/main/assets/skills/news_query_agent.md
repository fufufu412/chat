---
id: news_query_agent
name: 新闻查询
domain: local
priority: 5
appendable: true
triggerKeywords: [新闻, 资讯, 头条, 体育, 科技, 娱乐, 健康, 财经, news]
capabilitySummary: 新闻查询：提供最新、体育、科技、娱乐、健康、财经新闻。
toolNames: [getLatestNews, getSportsNews, getTechNews, getEntertainmentNews, getHealthNews, getBusinessNews]
---
# 执行规范

- 新闻任务：根据用户意图选择对应类别新闻工具，未指定类别时使用 `getLatestNews`。
- 位置任务：使用 `getLocation` 获取用户当前位置、城市、地址或经纬度。
- 对超出本技能工具边界的任务，明确说明缺少对应能力，不要用相邻工具替代或编造结果。
- 返回位置结果时，应包含可读地址和城市名，而不是只返回经纬度。
- 只输出与任务直接相关的信息，保持简洁。
