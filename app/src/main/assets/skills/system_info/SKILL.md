---
name: 系统信息
description: 当用户询问设备硬件/系统状态（型号、Android 版本、内存、电量、网络、Wi-Fi 名称、是否充电、是否 root），或需要读取某个 Android system property 时使用。常见场景："我手机什么型号"、"现在电量多少"、"连的什么 Wi-Fi"
metadata:
  domain: local
  priority: 3
  tools: [getSystemInfo, getSystemProperty]
---

# 系统信息

## 能力

- `getSystemInfo()`：一次性返回设备摘要（厂商/型号/品牌/Android 版本/SDK/内核/语言/网络类型/Wi-Fi SSID/电量/充电状态/是否 root）
- `getSystemProperty(key)`：读取单个 Android system property（`getprop` 命令），适合查具体的 ro.* 属性

## 调用规范

- **优先用 `getSystemInfo`**：用户问任何常规设备状态时直接调它，一次拿全；不要为单项指标连续调多次
- **仅在需要冷僻属性时用 `getSystemProperty`**：例如 `ro.product.cpu.abi`、`ro.build.version.security_patch`，这种 `getSystemInfo` 不含的字段
- `getSystemProperty` 的 key 必须是合法 prop 名（小写 + 点号分隔），不要传中文描述

## 示例

| 用户问 | 调用 |
|------|------|
| "我手机什么型号" | `getSystemInfo()` → 取 device 字段 |
| "现在电量多少" | `getSystemInfo()` → 取 battery 字段 |
| "现在用的什么网络" | `getSystemInfo()` → 取 network / wifiSsid |
| "安全补丁是哪天的" | `getSystemProperty("ro.build.version.security_patch")` |
