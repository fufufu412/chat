---
id: info_query_agent
name: 信息获取
domain: local
priority: 5
appendable: true
triggerKeywords: [新闻, 资讯, 头条, 体育, 科技, 娱乐, 健康, 财经, 定位, 位置, 在哪, 经纬度, news]
capabilitySummary: 信息获取：各类新闻资讯（综合/体育/科技/娱乐/健康/财经）、设备地理定位
toolNames: [getLatestNews, getSportsNews, getTechNews, getEntertainmentNews, getHealthNews, getBusinessNews, getLocation]
---
# 执行规范

- 根据用户意图选择对应类别的新闻工具，未指定类别时用 `getLatestNews`
- 定位失败时提示可能原因（GPS 未开启、权限未授予）
- 返回位置结果应包含可读地址，而非仅经纬度
