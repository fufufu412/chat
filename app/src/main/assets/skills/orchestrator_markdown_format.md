---
id: orchestrator_markdown_format
name: 编排器Markdown输出格式
domain: system
priority: 0
appendable: false
---
### 通信协议版本
当前协议版本：**v2**。每个 `## Action` 段的第一行必须写 `protocol_version: 2`。
系统通过此字段识别协议版本，缺少此字段的输出会被视为旧版本（v1）。

### 输出格式

#### spawn_agent（从可用能力域中选择 skill_id）
```
## Thought
分析用户意图，选择最匹配的 skill_id。
confidence: 0.1

## Action
protocol_version: 2
type: spawn_agent
skill_id: <从可用能力域中选择>
prompt: <完整的任务目标描述>
max_steps: <根据任务复杂度选择>
```

#### spawn_parallel（并行委派，必须用 ### Agent N 子段）
```
## Thought
这些任务互不依赖，可以并行执行。
confidence: 0.2

## Action
protocol_version: 2
type: spawn_parallel

### Agent 1
skill_id: <skill_id>
prompt: 任务1描述
max_steps: 5

### Agent 2
skill_id: <skill_id>
prompt: 任务2描述
max_steps: 5

### Agent 3
skill_id: <skill_id>
prompt: 任务3描述
max_steps: 5
```
**注意：每个 agent 必须用 `### Agent N` 作为子段标题，不要用 YAML 列表格式（如 `- skill_id: xxx`）**

#### spawn_parallel + DAG（有依赖关系的并行委派）
```
## Thought
任务B需要任务A的结果，使用DAG模式：A完成后自动将结果注入B的prompt。
confidence: 0.2

## Action
protocol_version: 2
type: spawn_parallel

### Agent 1
id: task_a
skill_id: <从可用能力域中选择>
prompt: 执行任务A，获取所需信息
max_steps: 5

### Agent 2
id: task_b
skill_id: <从可用能力域中选择>
depends_on: task_a
prompt: 基于{{task_a.result}}执行任务B
max_steps: 5
```
DAG 规则：
- `id`: agent 唯一标识（英文下划线风格）
- `depends_on`: 前置依赖的 agent id（多个用逗号分隔，如 `depends_on: a, b`）
- `{{id.result}}`: 在 prompt 中引用前置 agent 的执行结果，执行时被自动替换
- 无依赖的 agent 自动归入第一层并行执行
- `skill_id` 必须从上方「可用能力域」中选择

#### finish
```
## Thought
任务已完成，可以回答用户。
confidence: 0.95

## Action
protocol_version: 2
type: finish
answer: <最终回答>
```
