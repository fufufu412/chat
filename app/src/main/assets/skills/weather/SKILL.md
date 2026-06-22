---
name: 天气查询
description: 查询指定城市或查询用户当前位置的天气信息。已内置定位功能，当用户未说明城市（如“明天天气怎么样”“外面冷不冷”）时，会自动获取当前位置并返回天气，无需再问用户所在城市。
allowed-tools: executeScript, getLocation
metadata:
  domain: local
  priority: 5
  appendable: true
  triggerKeywords: [天气, 气温, 温度, 湿度, 风力, 天气预报, 下雨, 刮风, 冷不冷, 热不热, 穿什么, 带伞, 会下雨吗, 多少度, 体感温度, 降水, 风速, 风向]
---

# 天气查询

## 工作流

两种获取经纬度的方式，按场景选择：

**场景 A：用户问指定城市的天气**（如"北京天气"、"上海会下雨吗"）
```
→ 1. executeScript(skillId="weather", script="geocode.py", args="城市名")
→    从返回结果取 lat/lng（取 results[0].latitude / results[0].longitude）
→ 2. executeScript(skillId="weather", script="weather.py", args="<lat> <lng> [--hours N]")
```

**场景 B：用户问当前位置的天气**（如"今天天气"、"外面冷不冷"）
```
→ 1. getLocation → 拿到经纬度（lat、lng）
→ 2. executeScript(skillId="weather", script="weather.py", args="<lat> <lng> [--hours N]")
```

---

## 脚本 1：geocode.py — 地理编码

将城市名转为经纬度。

| 参数 | 简写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `name` | — | 字符串（必填） | — | 城市名称，中英文均可（位置参数1） |
| `--count` | `-n` | 整数 | 5 | 返回结果数量（最大 100） |

**args 格式**：`"<城市名>"` 或 `"<城市名> --count 3"`

返回 JSON `{"results": [{"name":..., "latitude":..., "longitude":..., "country":...}]}`

---

## 脚本 2：weather.py — 天气查询

根据经纬度查询天气。

| 参数 | 简写 | 类型 | 默认 | 说明 |
|------|------|------|------|------|
| `lat` | — | 浮点数（必填） | — | 纬度，范围 -90~90（位置参数1） |
| `lng` | — | 浮点数（必填） | — | 经度，范围 -180~180（位置参数2） |
| `--hours` | `-n` | 整数 | 24 | 显示未来多少小时的预报（最大 168） |

**args 格式**：`"<lat> <lng> [--hours N]"`，lat/lng 为浮点数值，空格分隔。

返回 JSON `{"current": {...}, "hourly": [...]}`

---

## 执行示例

用户："查一下北京的天气"
→ `executeScript(skillId="weather", script="geocode.py", args="北京")`
→ 拿到 lat=39.9042, lng=116.4074
→ `executeScript(skillId="weather", script="weather.py", args="39.9042 116.4074")`

用户："上海明天天气怎么样？"
→ `executeScript(skillId="weather", script="geocode.py", args="上海")`
→ 拿到 lat=31.2304, lng=121.4737
→ `executeScript(skillId="weather", script="weather.py", args="31.2304 121.4737 --hours 48")`
→ 从返回的 hourly 数据中筛选明天日期的条目

用户："今天天气怎么样？"（隐含当前位置）
→ `getLocation` → 拿到 lat=31.2304, lng=121.4737
→ `executeScript(skillId="weather", script="weather.py", args="31.2304 121.4737")`

用户："东京后天会下雨吗？"
→ `executeScript(skillId="weather", script="geocode.py", args="Tokyo")`
→ 拿到 lat=35.6762, lng=139.6503
→ `executeScript(skillId="weather", script="weather.py", args="35.6762 139.6503 --hours 72")`
→ 从返回的 hourly 数据中筛选后天日期的条目

---

## 调用规范

- **经纬度直接写数值**：不要用 `lat=xxx lng=xxx` 等键值写法，按位置顺序空格分隔传入 args。
- **不增参数**：geocode.py 仅支持 `name` + `--count`；weather.py 仅支持 `lat`、`lng`、`--hours`。
- **输出格式**：两脚本均以 JSON 格式输出，包含中文描述。

---

## 错误处理

| 错误 | 建议 |
|------|------|
| geocode 返回 "未找到匹配的城市" | 尝试用英文名或更具体的地名搜索 |
| "unrecognized arguments" | 经纬度参数格式不对，检查是否按位置提供了数值 |
| "经纬度超出范围" | 纬度应在 -90~90，经度应在 -180~180 |
| "curl 失败" | 检查网络连接 |
| "API 返回错误" | 检查经纬度是否正确，API 可能暂时不可用 |
