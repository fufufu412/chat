# 重构 SubAgent Prompt 构建方式：从 append 迁移到模板系统

## 目标
将 `core/agent/sub/` 中的 prompt 构建从 `StringBuilder.append()` 方式迁移到 `assets/prompts/agent/` 模板 + `PromptRuntime` 渲染方式。

## 涉及文件

### 需要创建的模板文件（`assets/prompts/agent/`）
1. `subagent_plan_system_template.json` — 计划生成系统 Prompt
2. `subagent_plan_user_template.json` — 计划生成用户 Prompt
3. `subagent_replan_user_template.json` — 重规划用户 Prompt
4. `subagent_system_template.json` — 子代理执行系统 Prompt
5. `subagent_execute_user_template.json` — Plan-Execute 模式用户 Prompt
6. `subagent_user_template.json` — 纯 ReAct 模式用户 Prompt

### 需要修改的代码文件
1. `SubAgentPlanGenerator.kt` — 注入 `PromptRuntime`，用模板渲染替代 append
2. `SubAgentPromptBuilder.kt` — 注入 `PromptRuntime`，用模板渲染替代 append
3. `SubAgentSpawner.kt` — 传递 `PromptRuntime` 依赖
4. `PromptRuntime.kt` — 添加 SubAgent 模板 ID 常量

### 不修改的文件
- `WorkingMemory.kt` 的 `formatForPrompt()` — 这是数据格式化，不是 prompt 构建
- `SubAgentOutputParser.kt` / `OrchestratorOutputParser.kt` — 这些是解析器，不是 prompt 构建

## 实现步骤

### Step 1: 创建模板 JSON 文件

模板使用 Handlebars 风格语法（`{{var}}`、`{{#if}}`、`{{#each}}`），与现有 `PromptTemplateEngine` 兼容。

动态部分（工具列表、skill 内容、步骤历史）在代码中预渲染为字符串，作为变量传入模板。

### Step 2: 在 PromptRuntime 中注册模板 ID 常量

```kotlin
// SubAgent 模板 ID
const val SUBAGENT_PLAN_SYSTEM = "subagent_plan_system"
const val SUBAGENT_PLAN_USER = "subagent_plan_user"
const val SUBAGENT_REPLAN_USER = "subagent_replan_user"
const val SUBAGENT_SYSTEM = "subagent_system"
const val SUBAGENT_EXECUTE_USER = "subagent_execute_user"
const val SUBAGENT_USER = "subagent_user"
```

### Step 3: 重构 SubAgentPlanGenerator

- 构造函数添加 `promptRuntime: PromptRuntime`
- `buildPlanSystemPrompt()` → `promptRuntime.render(SUBAGENT_PLAN_SYSTEM, context)`
- `buildPlanUserPrompt()` → `promptRuntime.render(SUBAGENT_PLAN_USER, context)`
- `buildReplanUserPrompt()` → `promptRuntime.render(SUBAGENT_REPLAN_USER, context)`
- 保留 fallback 逻辑：模板渲染失败时降级到内联字符串

### Step 4: 重构 SubAgentPromptBuilder

- 构造函数添加 `promptRuntime: PromptRuntime`
- `buildSystemPrompt()` → 预计算动态部分（skill、工具、示例），传入模板渲染
- `buildExecuteUserPrompt()` → 模板渲染
- `buildUserPrompt()` → 模板渲染
- 保留 `loadSkillsForTask()`、`generateExampleArgs()` 等业务逻辑方法

### Step 5: 更新 SubAgentSpawner

- 注入 `PromptRuntime`
- 传递给 `SubAgentPlanGenerator` 和 `SubAgentPromptBuilder`

### Step 6: 添加 PromptCategory.AGENT

在 `PromptCategory` 枚举中添加 `AGENT` 分类，用于 SubAgent 相关模板。

### Step 7: 编译验证

## 设计决策

1. **动态内容作为预渲染变量传入**：工具列表、skill 内容、步骤历史等在代码中格式化为字符串，作为 `{{toolDescriptions}}` 等变量传入模板。模板只负责结构编排。

2. **保留 fallback**：模板加载/渲染失败时降级到内联字符串，确保不因模板问题导致功能不可用。

3. **category 使用 AGENT**：新增枚举值，语义更清晰。

4. **skill 文件保留**：`subagent_plan_format.md` 仍作为 skill 文件存在，其内容作为变量注入模板。
