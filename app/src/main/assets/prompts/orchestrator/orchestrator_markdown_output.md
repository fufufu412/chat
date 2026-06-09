---
id: orchestrator_markdown_output
name: 编排器Markdown输出格式
domain: system
priority: 0
appendable: false
---
## 输出格式（Markdown v2，Action 段必须含 `protocol_version: 2`）

### 委派子 agent
```
## Thought
分析过程
## Action
protocol_version: 2
type: spawn_agent
skill_id: <从可用能力域选择>
prompt: 任务描述
max_steps: 10
confidence: 0.3
```

### 并行委派（用 ### Agent N 子段）
```
## Thought
这些任务互不依赖
## Action
protocol_version: 2
type: spawn_parallel
confidence: 0.2
### Agent 1
skill_id: <skill_id>
prompt: 任务1
max_steps: 5
### Agent 2
skill_id: <skill_id>
prompt: 任务2
max_steps: 5
```

### DAG 模式（带 depends_on）
```
## Action
protocol_version: 2
type: spawn_parallel
confidence: 0.2
### Agent 1
id: task_a
skill_id: <skill_id>
prompt: 任务A
max_steps: 5
### Agent 2
id: task_b
skill_id: <skill_id>
depends_on: task_a
prompt: 基于{{task_a.result}}执行任务B
max_steps: 5
```

### 提问用户
```
## Action
protocol_version: 2
type: ask_user
question: 问题
confidence: 0.1
```

### 直接回答
```
## Action
protocol_version: 2
type: finish
answer: 完整回复（必须包含所有关键数据）
confidence: 0.95
```
