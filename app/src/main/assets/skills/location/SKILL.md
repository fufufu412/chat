---
name: 位置查询
description: 获取用户当前位置（基于设备定位）：地址 + 经纬度
allowed-tools: getLocation
metadata:
  domain: local
  priority: 5
  appendable: true
  triggerKeywords: [位置, 地理, 地址, 经纬度]
---

## 使用要点
- `getLocation` 一次调用即可拿到完整位置信息（地址 + 经纬度），**禁止重复调用**。
- 拿到结果后立即调用 `finish`，answer 中直接写出位置，不要再调任何工具。
