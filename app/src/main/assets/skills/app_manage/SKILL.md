---
name: 应用管理
description: 需要启动某个 Android 应用，或需要通过应用中文名/关键词查询其包名时使用。覆盖任务首步"打开 X"，也覆盖多步任务中途需要重新拉起目标应用的情况。仅负责定位与启动；进入应用后的点击/输入请改用 device_control_a11y 或 device_control_vision
metadata:
  domain: local
  priority: 6
  tools: [searchApp, launchApp]
---

# 应用管理

## 能力范围

- **搜索包名** (`searchApp`)：根据应用中文名/英文名/关键词模糊查询已安装应用的包名，返回 top-5 匹配
- **启动应用** (`launchApp`)：根据完整包名启动应用，含启动成功的轮询确认

## 工作流

### 场景 A：用户给出明确应用名

```
1. searchApp(keyword="微信")
   → 拿到包名（如 com.tencent.mm）
2. launchApp(packageName="com.tencent.mm")
   → 返回是否启动成功
```

### 场景 B：用户已给出包名

直接 `launchApp`，跳过搜索。

## 调用规范

- `searchApp` 的关键词用用户原话，无需翻译为英文（如 "微信" 直接传，不要传 "wechat"）
- 同名多结果时（如"音乐"匹配到网易云/QQ音乐等），把候选列表返回给用户让其选，**不要擅自选第一个**
- 启动失败时如实告知用户，不要重复尝试
- 系统应用（设置、电话等）默认禁止启动，遇到拒绝直接告知用户

## 与其他 skill 的边界

- 仅"启动"用本 skill；启动后需要在应用内点击、搜索、填表 → 加载 `device_control_a11y` 或 `device_control_vision`
- 不负责应用卸载、应用商店搜索等管理操作
