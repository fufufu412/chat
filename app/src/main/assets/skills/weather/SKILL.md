---
name: 天气查询
description: 可以自行获取用户的位置，并进行查询天气信息（当前天气 + 逐小时预报）
allowed-tools: executeScript, getLocation
metadata:
  domain: local
  priority: 5
  appendable: true
  triggerKeywords: [天气, 气温, 温度, 湿度, 风力, 天气预报, 下雨, 刮风, 冷不冷, 热不热, 穿什么, 带伞, 会下雨吗, 多少度, 体感温度, 降水, 风速, 风向]
---

# 天气查询

## 示例

```
用户："今天天气怎么样？"
→ 1. getLocation → 拿到经纬度
→ 2. executeScript(skillId="weather", script="weather.py", args=按照要求的格式填入经纬度)
```

---

## 调用规范

- **经纬度必须加引号**：以防特殊格式被 shell 解析。
- **不增参数**：脚本仅支持 `lat`（必填）、`lng`（必填）、`--hours`。
- **输出格式**：始终以 JSON 格式输出，包含中文天气描述。

---

## 执行示例

用户："查一下北京的天气"
→ 查询北京的经纬度
→ `executeScript(skillId="weather", script="weather.py", args=按照要求的格式填入经纬度)`

用户："当前位置未来 6 小时的天气"
→ 先获取位置，然后：
→ `executeScript(skillId="weather", script="weather.py", args="按照要求的格式填入经纬度 --hours 6")`

用户："明天天气怎么样？"
→ 先获取位置，然后：
→ `executeScript(skillId="weather", script="weather.py", args="按照要求的格式填入经纬度 --hours 48")`
→ 从返回的 hourly 数据中筛选明天日期的条目

用户："后天会下雨吗？"
→ 先获取位置，然后：
→ `executeScript(skillId="weather", script="weather.py", args="按照要求的格式填入经纬度 --hours 72")`
→ 从返回的 hourly 数据中筛选后天日期的条目

---

## 参数

| 参数 | 简写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `lat` | — | 浮点数（必填） | — | 纬度，范围 -90~90 |
| `lng` | — | 浮点数（必填） | — | 经度，范围 -180~180 |
| `--hours` | `-n` | 整数 | 24 | 显示未来多少小时的预报（最大 168） |

---

## 错误处理

| 错误 | 建议 |
|------|------|
| "unrecognized arguments" | 经纬度参数格式不对，检查是否提供了两个数值 |
| "经纬度超出范围" | 纬度应在 -90~90，经度应在 -180~180 |
| "curl 失败" | 检查网络连接 |
| "API 返回错误" | 检查经纬度是否正确，API 可能暂时不可用 |
