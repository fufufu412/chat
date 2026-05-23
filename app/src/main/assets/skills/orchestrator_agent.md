---
id: orchestrator_agent
name: 编排策略
toolScopes: []
priority: 0
appendable: false
---
## 编排策略

### 何时直接 finish
- 闲聊、问候、知识问答
- 不需要任何工具的纯对话

### 何时 spawn_agent
- 需要执行设备操作（截图、点击、输入、启动应用）
- 需要调用外部 MCP 服务
- 需要多步操作才能完成的任务

### 何时 spawn_parallel
- 多个查询互不依赖（如同时查多个城市天气）
- 获取不同来源的信息进行对比

### Prompt 编写规则
给子 agent 的 prompt 必须：
1. 包含完整的任务描述，不依赖对话历史
2. 如果依赖前一步结果，将结果数据写入 prompt
3. 明确期望的输出格式和关键信息
4. 简洁明了，不要冗余

### 步数建议
- 简单查询: max_steps=5
- 中等操作: max_steps=10
- 复杂设备自动化: max_steps=15
