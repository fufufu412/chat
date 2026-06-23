---
name: 命令执行
description: 当用户明确要求"执行 shell 命令"、"跑一下 XX 命令"、"用 termux 跑 XX"、"用 adb 跑 XX"，或需要执行一次性临时脚本（非已存在的 skill 脚本）时使用。常见场景："帮我跑 ls /sdcard"、"用 curl 测一下网络"、"看看 python 版本"、"用 am 启动一个 activity"。已封装为 skill 的能力（如 weather/fetch）请直接加载对应 skill，**不要**用本 skill 重复实现
metadata:
  domain: local
  priority: 2
  tools: [execute, executeCommand, checkEnvironment]
---

# 命令执行

## 能力

- `execute(command, workDir?)`：在 **Termux** 中执行任意 shell 命令（用户态、可装 pip 包）
- `executeCommand(command)`：通过 **Shizuku/ADB 权限** 执行 shell 命令（系统级，如 `am start`、`input tap`、`pm list packages`）
- `checkEnvironment()`：检查 Termux 是否安装、RunCommandService 是否就绪、Python 是否可用

## execute 与 executeCommand 的边界

| 选哪个 | 看用户意图 |
|--------|-----------|
| `execute` | Python/pip/curl/grep/cat 等用户态工具，或显式说"用 termux" |
| `executeCommand` | `am start`、`input keyevent`、`pm list`、`dumpsys` 等需要 ADB 权限的系统命令，或显式说"用 adb / shizuku" |

## 何时使用 / 不使用

**使用本 skill**：
- 用户主动要求执行某条命令（"跑一下 `df -h`"、"试试 ping baidu.com"）
- 调试场景：检查环境变量、文件存在性、网络连通性
- 临时一次性脚本，不值得封装成 skill
- 通过 `am start` 打开某个 URI / Intent

**不要使用本 skill**：
- 任务匹配现有 skill（天气、网页抓取、音乐搜索等）→ 加载那个 skill 用 `executeScript`
- 调用 skill 内置脚本 → 用 `executeScript`，不要手写 `python /path/to/skill/scripts/xxx.py`
- 在应用内做 UI 点击/输入 → 加载 `device_control_a11y` 或 `device_control_vision`

## 安全约束

- Termux `execute`：白名单（python / ls / cat / grep / curl 等只读命令）直接执行；其它需用户授权；黑名单（`rm -rf /`、`dd if=`、`reboot` 等）直接拒绝
- Shizuku `executeCommand`：白名单（input / am / pm / wm 等只读子命令）直接执行；其它需用户授权；命令参数禁止含 `; & | $ \``等元字符
- 涉及破坏性操作（删文件、覆盖配置、解锁屏幕、卸载应用）时，调用前先 `askUser` 确认
- 用户拒绝授权时视为执行失败，**不要**尝试规避或反复重试

## 调用规范

- `command` 用单条 shell 语句，需要多条用 `&&` 串联，**禁止**注入换行符
- `workDir` 默认 Termux home（`/data/data/com.termux/files/home`），仅在需要切目录时传
- 命令首次失败时先 `checkEnvironment` 排查环境，不要无限重试同一条命令

## 示例

```
用户："看看 python 装了没"
→ execute(command="python3 --version")

用户："列一下 sdcard 根目录"
→ execute(command="ls -la /sdcard")

用户："用 am 打开这个链接 https://example.com"
→ executeCommand(command="am start -W -a android.intent.action.VIEW -d https://example.com")

用户："termux 能用吗"
→ checkEnvironment()
```

