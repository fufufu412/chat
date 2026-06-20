---
name: 位置查询
description: 能够使用其来获取用户当前位置信息，包括经纬度和详细地址
allowed-tools: getLocation
metadata:
  domain: local
  priority: 5
  appendable: true
  triggerKeywords: [位置, 地理, 地址, 经纬度]
---

## 使用要点
- `getLocation` 一次调用即可拿到完整位置信息（地址 + 经纬度），重复调用无意义。
