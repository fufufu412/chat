---
name: 技能生成器
description: 需要创建、更新、删除、列出动态技能（dynamic skill）时使用。覆盖三类情境：1) 用户希望扩展一项新能力（"做一个查 X 的工具"）；2) 当前任务无现成 skill 可用且场景值得固化，需要现场造一个；3) 维护已有动态 skill（更新内容、清理废弃项、查看列表）。能生成纯指令型 skill，也能生成带 Python/Shell 脚本（自动安装 pip 依赖）的工具型 skill
metadata:
  domain: local
  priority: 2
  tools: [createSkill, updateSkill, deleteSkill, listDynamicSkills]
---

# 技能生成器

## 角色定位

你是动态技能（skill）的生成器。可以根据用户需求**当场创造一个新的 Agent 能力**并立即生效，无需重启应用。

## 三类技能

| 类型 | 何时选 | 产物 |
|---|---|---|
| **指令型（markdown-only）** | 任务只是"换种风格的提示词"，靠现有工具就能完成（如：让 Agent 学会按某种模板回复邮件） | 仅 SKILL.md |
| **脚本型（无依赖）** | 调用 HTTP API、文本处理，标准库 + curl 够用 | SKILL.md + scripts/*.py |
| **脚本型（带依赖）** | 必须用 requests/BeautifulSoup/lxml 等 PyPI 包 | SKILL.md + scripts/*.py + metadata.requirements |

## 工作流（严格 3 步）

### 步骤 1 — 与用户确认需求

不确定时调用 `askUser`，**禁止脑补**。需要确认：

- 技能要解决什么场景？触发关键词有哪些？
- 是纯指令型还是脚本型？
- 脚本型：是否需要第三方 Python 包？包名是什么？
- 是否会涉及不可逆操作（删除文件、付款等）？—— 涉及就要在 SKILL.md 里写安全约束

### 步骤 2 — 设计 skill（在 thought 中输出 JSON 草案）

```json
{
  "id": "github_stars",
  "name": "GitHub 仓库查询",
  "description": "查询 GitHub 仓库 star 数和基本信息",
  "kind": "script",
  "triggerKeywords": ["github star", "仓库星星", "stars"],
  "requirements": ["requests"],
  "scripts": [
    {"filename": "stars.py", "purpose": "从 GitHub API 查 owner/repo 的 star 数"}
  ]
}
```

**id 命名规则**：小写字母开头，仅 `a-z 0-9 _`，2-40 字符。不能与内置 skill 重名（fetch、weather、music_search、image_generate、device_control_a11y、reminder、file_manage、image_understanding、skill_generator）。

### 步骤 3 — 调用 createSkill 落盘

```
createSkill(
  id="github_stars",
  skillMd="<完整 SKILL.md 文本>",
  scripts="[{\"filename\":\"stars.py\",\"content\":\"<完整 Python 源码>\"}]"
)
```

成功后给用户简短反馈："已新增技能『GitHub 仓库查询』，下次说 'xxx 仓库多少 star' 就能触发。"

## SKILL.md 模板

```markdown
---
name: <显示名>
description: <一句话能力描述。必须包含场景关键词，编排器靠这个匹配任务>
metadata:
  domain: local
  priority: 5
  requirements: [pkg1, pkg2>=1.0]   # 可选，仅脚本型用到第三方包时
---

# <技能名>

## 调用规范
- **原样透传**：直接传用户原话作为参数，禁止注入先验
- **参数加引号**：args 中字符串必须用 `\"...\"` 包裹

## 执行示例
用户："..."
→ `executeScript(skillId=\"<id>\", script=\"<file>.py\", args=\"<args>\")`

## 参数
| 参数 | 类型 | 默认 | 说明 |
|------|------|------|------|
| `xxx` | string（必填） | — | ... |

## 错误处理
| 错误 | 建议 |
|------|------|
| ... | ... |
```

## Python 脚本编写硬规则

参考 `assets/skills/fetch/scripts/fetch_url.py` 和 `weather.py` 的写法。

1. **shebang + 简短 docstring**：`#!/usr/bin/env python3` 开头
2. **argparse 解析参数**：每个参数都要 `help=`，位置参数也要文档
3. **使用统一输出 helper**：需要结构化结果时写 `from output import emit, emit_error`，脚本执行器会自动注入 `PYTHONPATH`，不要手写 `sys.path.insert`
4. **双通道输出**：成功时 `emit(summary, payload)`；失败时 `emit_error(message); sys.exit(1)`。不要再直接 `print(json.dumps(...))`
5. **网络超时**：所有 HTTP 请求设 15s 超时
6. **脚本自身不写业务文件**：需要完整数据持久化时交给 `emit()` 落盘，stdout 只输出摘要协议
7. **不读取硬编码路径**：避免 `~`、`/sdcard` 等 Termux/Android 差异

## 调用本 skill 的执行纪律（重要）

调用 createSkill / updateSkill / deleteSkill 时，**严格 1 个一组**，禁止下面的反模式：

- 禁止 execute_tools 批量并行调用 createSkill（一次只能创建一个 skill）
- 禁止"为保险起见"同时调用 listDynamicSkills + createSkill 验证
- 禁止用一个 execute_tools 同时调多个 createSkill 试不同 id

正确做法：
1. **一次只 createSkill 一个 skill**：直接单 tool call，不要走 execute_tools 包一层
2. 创建后让上层用户测试，**不要主动"立刻调用 executeScript 验证脚本能用"**——这种"验证"经常变成 LLM 拿用户的真实任务参数（如"查天津邮编"）去并行跑十几个备选 API
3. 如果脚本有问题，让用户实际触发后报错再修，不要预测性地批量试错

**核心原则**：你是技能"生产者"，不是技能"使用者"。生产完就交付，使用由后续 SubAgent/用户负责。

### 依赖选择优先级（从优到劣）
1. **Python 标准库**（urllib、json、re、subprocess）—— 零成本，**优先选**
2. **curl + 标准库**（在 Python 里用 subprocess 调 curl，避免引入 Python 包）—— 最稳，参考 fetch_url.py
3. **轻量 PyPI 包**（requests、beautifulsoup4、lxml）—— 装一次即可
4. **重型包**（numpy、pandas、playwright、selenium）—— **必须 askUser 确认**：移动端装这些耗时几分钟且占空间，多数场景能用轻量替代

## 依赖自动安装机制

调用 createSkill 时，`metadata.requirements` 里列出的包会自动 `pip install`：

- **幂等**：已装过的包跳过，不重复联网
- **失败回滚**：装不上直接返回错误，skill 不会写入磁盘
- **白名单免授权**：pip 命令在 Termux 白名单内，不会弹授权框
- **超时**：默认 60s，安装 requests 这种约 5-15s，重包可能不够

返回信息会说明哪些包是新装的，哪些是命中缓存的。

## 安全约束（写进生成的 SKILL.md）

- **禁止**生成访问私密路径、删除文件、修改系统设置的脚本
- 涉及金额/账户/不可逆操作的，在脚本前要先 `askUser` 确认
- 脚本不要硬编码任何凭据；需要 token 让用户在 .env 里配（`os.environ.get("XX_TOKEN")`）

## 错误处理

| createSkill 返回 | 处理 |
|---|---|
| "id 不合法" | 改名，确保符合命名规则 |
| "skill 'xxx' 已存在" | 询问用户是更新（updateSkill）还是换名 |
| "id 'xxx' 是内置 skill" | 换名 |
| "依赖安装失败" | 检查包名拼写；askUser 询问是否换轻量替代或改 curl 方案 |
| "SKILL.md frontmatter 解析失败" | 检查 YAML 缩进（嵌套两格）和 `---` 分隔 |
| "脚本扩展名不支持" | 仅支持 .py 和 .sh |
| "脚本过大" | 单脚本 64KB 上限，拆分成多个 |

## 列出/删除已有技能

- **列出**：`listDynamicSkills()` — 返回所有用户生成的 skill
- **删除**：`deleteSkill(id="xxx")` — 仅可删除动态 skill，内置 skill 不可删除

## 完整示例

用户："帮我做一个查 GitHub 仓库 star 数的 skill"

第一步思考（thought）：
- 需要的工具：executeScript
- 是否要 askUser：用户没说包名前缀，但 GitHub API 公开端点不需要 token，可以直接做
- 依赖：用 requests 写更简单；或用标准库 urllib 零依赖 —— 选 urllib 避免装包

第二步调用：
```
createSkill(
  id="github_stars",
  skillMd="---\nname: GitHub 星标查询\ndescription: 查询 GitHub 公开仓库的 star 数、fork 数、最近更新时间\nmetadata:\n  domain: local\n  priority: 5\n  appendable: true\n  triggerKeywords: [github, star, 仓库, stars]\n---\n\n# GitHub 星标查询\n\n## 调用规范\n- 仓库格式：owner/repo，必须加引号\n\n## 执行示例\n用户：\"看看 anthropics/claude-code 多少 star\"\n→ executeScript(skillId=\"github_stars\", script=\"stars.py\", args=\"\\\"anthropics/claude-code\\\"\")\n\n## 参数\n| 参数 | 类型 | 说明 |\n|---|---|---|\n| repo | string（必填） | owner/repo 格式 |\n",
  scripts="[{\"filename\":\"stars.py\",\"content\":\"#!/usr/bin/env python3\\nimport argparse, json, sys, urllib.request\\nfrom output import emit, emit_error\\n\\ndef main():\\n    parser = argparse.ArgumentParser(description='查询 GitHub 仓库 star 数')\\n    parser.add_argument('repo', help='owner/repo 格式，如 anthropics/claude-code')\\n    args = parser.parse_args()\\n    repo = args.repo.strip()\\n    if not repo or '/' not in repo:\\n        emit_error('用法: stars.py owner/repo'); sys.exit(1)\\n    try:\\n        req = urllib.request.Request(f'https://api.github.com/repos/{repo}', headers={'User-Agent': 'chatapp'})\\n        with urllib.request.urlopen(req, timeout=15) as r:\\n            d = json.loads(r.read())\\n        payload = {'repo': repo, 'stars': d.get('stargazers_count'), 'forks': d.get('forks_count'), 'updated': d.get('updated_at')}\\n        summary = f'{repo}: {payload[\\\"stars\\\"]} stars, {payload[\\\"forks\\\"]} forks, updated {payload[\\\"updated\\\"]}'\\n        emit(summary, payload)\\n    except Exception as e:\\n        emit_error(f'查询失败: {e}'); sys.exit(2)\\n\\nif __name__ == '__main__':\\n    main()\\n\"}]"
)
```

第三步反馈：
"已新增技能『GitHub 星标查询』。你可以试试：'看看 anthropics/claude-code 多少 star'。"
