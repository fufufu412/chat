# Memory Service API 文档

Base URLs:
- **V1**: `http://{host}:8000/api/v1/memory` (写入时实体消解)
- **V2**: `http://{host}:8000/api/v2/memory` (ADD-Only + 检索时融合)

所有请求/响应均为 JSON 格式。交互式文档可访问 `http://{host}:8000/docs` (Swagger UI)。

---

## 目录

- [V2 API (ADD-Only)](#v2-api-add-only)
  - [V2 健康检查](#v2-健康检查)
  - [V2 添加记忆](#v2-添加记忆)
  - [V2 批量添加记忆](#v2-批量添加记忆)
  - [V2 智能搜索](#v2-智能搜索)
  - [V2 融合机制说明](#v2-融合机制说明)
- [基础端点](#基础端点)
  - [健康检查](#健康检查)
- [记忆管理](#记忆管理)
  - [添加记忆](#添加记忆)
  - [添加记忆（LLM 决策）](#添加记忆llm-决策)
  - [更新记忆](#更新记忆)
  - [删除记忆](#删除记忆)
  - [删除全部](#删除全部)
  - [获取单条记忆](#获取单条记忆)
- [搜索](#搜索)
  - [语义搜索](#语义搜索)
  - [三元组搜索](#三元组搜索)
  - [多跳关系搜索](#多跳关系搜索)
  - [智能搜索](#智能搜索)
  - [时间点搜索](#时间点搜索)
  - [智能时间点搜索](#智能时间点搜索)
- [知识图谱](#知识图谱)
  - [获取用户图谱](#获取用户图谱)
  - [获取用户三元组](#获取用户三元组)
  - [实体时间线](#实体时间线)
- [用户与统计](#用户与统计)
  - [用户列表](#用户列表)
  - [用户统计](#用户统计)
  - [记忆历史](#记忆历史)
- [调试端点](#调试端点)
  - [列出记忆](#列出记忆)
  - [测试嵌入](#测试嵌入)
  - [测试 LLM](#测试-llm)
  - [测试实体抽取](#测试实体抽取)
  - [检查 Neo4j](#检查-neo4j)
  - [检查 Qdrant](#检查-qdrant)
- [持续学习系统](#持续学习系统)
  - [系统状态](#系统状态)
  - [手动训练](#手动训练)
  - [错误统计](#错误统计)
  - [错误样本](#错误样本)
  - [模型信息](#模型信息)
  - [训练历史](#训练历史)

---

## V2 API (ADD-Only)

> **V2 特点**：写入时跳过实体消解（速度提升 81.7%），检索时通过多信号融合排序和去重

### V2 健康检查

检测 V2 服务状态。

```
GET /api/v2/memory/health
```

**响应示例：**

```json
{
  "status": "healthy",
  "version": "v2",
  "mode": "ADD-Only",
  "description": "Mem0 v3 style memory management"
}
```

---

### V2 添加记忆

ADD-Only 模式添加单条记忆，**跳过实体消解**，速度更快。

```
POST /api/v2/memory/add
```

**请求体：**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `user_id` | string | 是 | 用户标识 |
| `content` | string | 是 | 记忆内容文本 |
| `observation_date` | string | 否 | 观察时间（ISO 格式） |
| `metadata` | object | 否 | 附加元数据 |

**请求示例：**

```json
{
  "user_id": "user_001",
  "content": "我最喜欢吃重庆火锅和烤鱼",
  "metadata": {"source": "chat"}
}
```

**响应：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | bool | 是否成功 |
| `memory_id` | string | 记忆 UUID |
| `event` | string | 操作类型：`ADD` (V2 始终是 ADD) |
| `message` | string | 详情信息 |

**响应示例：**

```json
{
  "success": true,
  "memory_id": "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
  "event": "ADD",
  "message": "Memory added (ADD-Only mode)"
}
```

**内部流程：**
1. 时间提取（规则优先 + LLM 兜底）
2. Embedding → Qdrant
3. LLM 实体/关系抽取 → Neo4j
4. **直接存储（无实体消解）** ← 与 V1 的关键区别

---

### V2 批量添加记忆

批量添加多条记忆，使用**单次 LLM 调用**提取所有实体，性能极高。

```
POST /api/v2/memory/add-batch
```

**请求体：**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `memories` | array | 是 | 记忆列表 |

每个 memory 对象包含：

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `user_id` | string | 是 | 用户标识 |
| `content` | string | 是 | 记忆内容 |
| `metadata` | object | 否 | 元数据 |

**请求示例：**

```json
{
  "memories": [
    {
      "user_id": "user_001",
      "content": "我喜欢吃川菜",
      "metadata": {"source": "chat"}
    },
    {
      "user_id": "user_002",
      "content": "我住在上海",
      "metadata": {"source": "profile"}
    }
  ]
}
```

**响应：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `total` | int | 总数量 |
| `success_count` | int | 成功数量 |
| `failed_count` | int | 失败数量 |
| `overall_success` | bool | 是否全部成功 |
| `results` | array | 每条记忆的结果 |
| `total_time_seconds` | float | 总耗时（秒） |

**响应示例：**

```json
{
  "total": 2,
  "success_count": 2,
  "failed_count": 0,
  "overall_success": true,
  "results": [
    {
      "success": true,
      "memory_id": "abc123",
      "event": "ADD",
      "message": "Memory added (ADD-Only mode)"
    },
    {
      "success": true,
      "memory_id": "def456",
      "event": "ADD",
      "message": "Memory added (ADD-Only mode)"
    }
  ],
  "total_time_seconds": 10.95
}
```

**性能对比：**
- V1 批量添加（5条）：~142s
- V2 批量添加（5条）：~26s
- **性能提升：81.7%** 🚀

---

### V2 智能搜索

检索时融合排序：语义搜索 + 时间衰减 + 实体重叠 + 自动去重。

**语义缓存：** 重复查询自动缓存，命中时响应时间 <1.3ms。

```
POST /api/v2/memory/search
```

**请求体：**

| 字段 | 类型 | 必填 | 默认 | 说明 |
|------|------|------|------|------|
| `query` | string | 是 | - | 搜索查询 |
| `user_id` | string | 是 | - | 用户标识 |
| `limit` | int | 否 | `10` | 最大返回数量 |
| `enable_fusion` | bool | 否 | `true` | 是否启用融合排序 |
| `time_decay_factor` | float | 否 | `0.3` | 时间衰减权重 (0.0-1.0) |

**请求示例：**

```json
{
  "query": "moljok 的职业",
  "user_id": "moljok_v2",
  "limit": 5,
  "enable_fusion": true,
  "time_decay_factor": 0.3
}
```

**响应：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | bool | 是否成功 |
| `results` | array | 搜索结果 |
| `total` | int | 结果数量 |
| `query` | string | 原始查询 |
| `fusion_enabled` | bool | 是否启用融合 |

每个 result 包含：

| 字段 | 类型 | 说明 |
|------|------|------|
| `memory_id` | string | 记忆 ID |
| `text` | string | 记忆文本 |
| `score` | float | **融合分数** |
| `semantic_score` | float | 语义分数 |
| `recency_score` | float | 时间分数 (0-1) |
| `entity_score` | float | 实体重叠分数 (0-1) |
| `entities` | array | 关联实体 |
| `valid_from` | string | 生效时间 |
| `valid_until` | string | 过期时间 |

**响应示例：**

```json
{
  "success": true,
  "results": [
    {
      "memory_id": "abc123",
      "text": "moljok 是一名软件工程师，专注于 AI 和机器学习领域",
      "score": 0.5851,
      "semantic_score": 0.3708,
      "recency_score": 0.9990,
      "entity_score": 0.5000,
      "entities": [
        {"name": "moljok", "type": "person"},
        {"name": "AI", "type": "concept"}
      ],
      "valid_from": "2026-04-20T16:06:52+00:00",
      "valid_until": null
    }
  ],
  "total": 1,
  "query": "moljok 的职业",
  "fusion_enabled": true
}
```

**融合评分公式：**

```
combined_score = semantic * 0.5 + recency * 0.3 + entity * 0.2
```

**时间衰减公式：**

```
recency_score = 2^(-days_old / 365)
```

- 新记忆：score ≈ 1.0
- 1 年前：score ≈ 0.37
- 2 年前：score ≈ 0.14

**检索时去重：**
V2 自动检测并移除重复记忆，保留分数更高的版本。

---

### V2 融合机制说明

获取融合排序的详细机制说明。

```
GET /api/v2/memory/search/explain
```

**响应示例：**

```json
{
  "fusion_formula": "combined = semantic * 0.5 + recency * 0.3 + entity * 0.2",
  "weights": {
    "semantic": 0.5,
    "recency": 0.3,
    "entity": 0.2
  },
  "recency_decay": {
    "formula": "score = 2^(-days_old / 365)",
    "half_life": "365 days",
    "examples": {
      "new_memory": "~1.0",
      "1_year_old": "~0.37",
      "2_years_old": "~0.14"
    }
  },
  "deduplication": "Retrieval-time deduplication based on text similarity"
}
```

---

## 基础端点

### 健康检查

检测服务及各组件连接状态。

```
GET /health
```

**响应示例：**

```json
{
  "status": "healthy",
  "service": "memory-service",
  "version": "1.1.0",
  "redis": "connected"
}
```

---

## 记忆管理

### 添加记忆

直接添加一条记忆，自动完成嵌入、实体抽取、图谱写入。

```
POST /api/v1/memory/add
```

**请求体：**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `user_id` | string | 是 | 用户标识 |
| `content` | string | 是 | 记忆内容文本 |
| `observation_date` | string | 否 | 观察时间（ISO 格式），不提供则从内容中自动提取 |
| `metadata` | object | 否 | 附加元数据 |

**请求示例：**

```json
{
  "user_id": "user_001",
  "content": "我最喜欢吃重庆火锅和烤鱼",
  "metadata": {"source": "chat"}
}
```

**带观察时间的请求示例：**

```json
{
  "user_id": "user_001",
  "content": "摩尔参加了人工智能大会",
  "observation_date": "2025-06-15T10:00:00"
}
```

**自动时间提取示例：**

```json
{
  "user_id": "user_001",
  "content": "摩尔上个月去了北京出差"
}
```
> 系统会自动从内容中提取"上个月"并转换为具体时间（如 2026-03-20）

**响应：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | bool | 是否成功 |
| `memory_id` | string | 记忆 UUID |
| `event` | string | 操作类型：`ADD` |
| `message` | string | 详情信息 |

**响应示例：**

```json
{
  "success": true,
  "memory_id": "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
  "event": "ADD",
  "message": ""
}
```

**内部流程：**
1. Redis 幂等检查（哈希去重）
2. **时间提取**：LLM 从内容中提取时间表达式（如"上个月"→2026-03-20）或使用 observation_date
3. Embedding → Qdrant (稠密向量 + BM25 稀疏向量)
4. LLM 实体/关系抽取 → Neo4j
5. 实体消歧 + Entity Collection 更新
6. 存储 valid_from 时间戳到图数据库和向量库

---

### 添加记忆（LLM 决策）

通过 LLM 智能决策，对比已有记忆后决定 ADD / UPDATE / DELETE / NOOP。

```
POST /api/v1/memory/add_with_decision
```

**查询参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `user_id` | string | 是 | 用户标识 |
| `content` | string | 是 | 新内容 |
| `last_k_messages` | string | 否 | 最近对话上下文 |

**响应：** `List[AddMemoryResponse]` — 可能产生多条操作（ADD + UPDATE + DELETE 等）。

---

### 更新记忆

通过 LLM 对比旧记忆与新内容，决定合并策略。

```
POST /api/v1/memory/update
```

**请求体：**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `user_id` | string | 是 | 用户标识 |
| `memory_id` | string | 是 | 目标记忆 ID |
| `new_content` | string | 是 | 新内容 |

**响应：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | bool | 是否成功 |
| `memory_id` | string | 记忆 ID |
| `event` | string | `ADD` / `UPDATE` / `DELETE` / `NOOP` |
| `message` | string | 详情 |
| `old_memory` | string\|null | 更新前的旧内容 |

---

### 删除记忆

删除指定记忆，同步清理 Neo4j 实体关联和 Qdrant 向量。

```
POST /api/v1/memory/delete
```

**请求体：**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `user_id` | string | 是 | 用户标识 |
| `memory_id` | string | 是 | 记忆 ID |

**响应：**

```json
{
  "success": true,
  "memory_id": "a1b2c3d4-...",
  "message": ""
}
```

---

### 删除全部

清空所有记忆、实体、向量及 Redis 缓存。**危险操作**，用于开发/测试。

```
DELETE /api/v1/memory/all
```

**响应：**

```json
{
  "success": true,
  "deleted_memories": 15,
  "deleted_entities": 23,
  "deleted_vectors": 2,
  "deleted_redis_keys": 48,
  "message": "All data deleted successfully"
}
```

---

### 获取单条记忆

获取指定记忆详情及其关联的实体关系。

```
GET /api/v1/memory/{memory_id}
```

**路径参数：**

| 参数 | 类型 | 说明 |
|------|------|------|
| `memory_id` | string | 记忆 UUID |

**响应：**

```json
{
  "success": true,
  "memory": {
    "id": "a1b2c3d4-...",
    "text": "我最喜欢吃重庆火锅和烤鱼",
    "user_id": "user_001",
    "valid_from": "2024-01-15T08:30:00Z",
    "valid_until": null
  },
  "relationships": [
    {
      "from_entity": "用户",
      "to_entity": "重庆火锅",
      "relation": "RELATED_TO",
      "description": "喜欢吃"
    }
  ]
}
```

---

## 搜索

### 语义搜索

多信号融合检索：Semantic + BM25 + Entity Boost，支持动态结果筛选和时间过滤。

```
POST /api/v1/memory/search
```

**请求体：**

| 字段 | 类型 | 必填 | 默认 | 说明 |
|------|------|------|------|------|
| `user_id` | string | 是 | - | 用户标识 |
| `query` | string | 是 | - | 搜索查询文本 |
| `limit` | int | 否 | `10` | 最大返回数量 (1-100) |
| `current_only` | bool | 否 | `true` | 仅返回当前有效记忆 |
| `as_of` | string | 否 | `null` | ISO 时间点查询 (如 `"2024-06-01T00:00:00Z"`) |
| `include_expired` | bool | 否 | `false` | 包含已过期/被取代的记忆 |

**请求示例：**

```json
{
  "user_id": "user_001",
  "query": "晚上吃什么好",
  "limit": 5
}
```

**响应：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | bool | 是否成功 |
| `results` | array | 搜索结果列表 |
| `total` | int | 实际返回数量 |

每个 result 包含：

| 字段 | 类型 | 说明 |
|------|------|------|
| `memory_id` | string | 记忆 ID |
| `text` | string | 记忆文本 |
| `score` | float | 融合分数 (0.1, 1.0]，动态过滤后保证 > 0.1 |
| `entities` | array | 关联实体 `[{"name": "...", "type": "..."}]` |
| `valid_from` | string\|null | 生效时间 |
| `valid_until` | string\|null | 过期时间 (null = 当前有效) |

**响应示例：**

```json
{
  "success": true,
  "results": [
    {
      "memory_id": "a1b2c3d4-...",
      "text": "我最喜欢吃重庆火锅和烤鱼",
      "score": 0.2843,
      "entities": [{"name": "重庆火锅", "type": "food"}],
      "valid_from": "2024-01-15T08:30:00Z",
      "valid_until": null
    }
  ],
  "total": 1
}
```

**评分说明：**
- 分数范围：动态过滤后 `(0.1, 1.0]`
- 融合公式：`(semantic + bm25_sigmoid + entity_boost) / max_possible`
- 动态筛选：先过滤 score > 0.1 → 取前 80% → 不超过 limit

---

### 三元组搜索

通过实体关系边搜索记忆。

```
POST /api/v1/memory/search/triple
```

**请求体：**

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `user_id` | string | 是 | 用户标识 |
| `source_entity` | string | 是 | 源实体名 (如 `"摩尔"`) |
| `target_entity` | string | 否 | 目标实体名 (如 `"腾讯"`)，为空则匹配所有 |

**响应：** 同 [语义搜索](#语义搜索) 的 `SearchResponse` 结构。

---

### 多跳关系搜索

搜索实体间的多跳关系路径，例如“小明的朋友的朋友是谁”。

```
POST /api/v1/memory/search/multi-hop
```

**请求体：**

| 字段 | 类型 | 必填 | 默认 | 说明 |
|------|------|------|------|------|
| `user_id` | string | 是 | - | 用户标识 |
| `source_entity` | string | 是 | - | 源实体名 (如 `"摩尔"`) |
| `target_entity` | string | 否 | `null` | 目标实体名，为空则查找所有路径 |
| `max_hops` | int | 否 | `2` | 最大跳数 (1-5) |

**请求示例：**

```json
{
  "user_id": "user_001",
  "source_entity": "小明",
  "max_hops": 2
}
```

**响应：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | bool | 是否成功 |
| `paths` | array | 关系路径列表 |
| `total` | int | 路径数量 |
| `source_entity` | string | 源实体 |
| `target_entity` | string\|null | 目标实体 |

每个 path 包含：

| 字段 | 类型 | 说明 |
|------|------|------|
| `entities` | array | 路径中的实体序列 |
| `relationships` | array | 路径中的关系序列 |
| `length` | int | 路径长度（跳数） |
| `memories` | array | 关联的记忆 ID 列表 |

**响应示例：**

```json
{
  "success": true,
  "paths": [
    {
      "entities": ["小明", "小红", "小刚"],
      "relationships": ["朋友", "同学"],
      "length": 2,
      "memories": ["mem-001", "mem-002"]
    }
  ],
  "total": 1,
  "source_entity": "小明",
  "target_entity": null
}
```

---

### 智能搜索

LLM 智能识别搜索意图，自动选择语义搜索或多跳关系搜索，或两者结合。

```
POST /api/v1/memory/search/smart
```

**请求体：**

| 字段 | 类型 | 必填 | 默认 | 说明 |
|------|------|------|------|------|
| `user_id` | string | 是 | - | 用户标识 |
| `query` | string | 是 | - | 自然语言查询 |
| `limit` | int | 否 | `10` | 最大返回数量 |

**请求示例：**

```json
{
  "user_id": "user_001",
  "query": "小明怎么认识小红的",
  "limit": 5
}
```

**响应：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | bool | 是否成功 |
| `intent` | object | 识别的意图 |
| `semantic_results` | array | 语义搜索结果 |
| `multi_hop_paths` | array | 多跳关系路径（如有） |
| `semantic_total` | int | 语义结果数量 |
| `multi_hop_total` | int | 多跳路径数量 |

意图对象包含：

| 字段 | 类型 | 说明 |
|------|------|------|
| `intent_type` | string | `"semantic"` / `"multi-hop"` / `"both"` |
| `source_entity` | string\|null | 提取的源实体 |
| `target_entity` | string\|null | 提取的目标实体 |
| `hops` | int | 推断的跳数 |
| `confidence` | float | 识别置信度 (0.0-1.0) |
| `reasoning` | string | 识别推理过程 |

**响应示例：**

```json
{
  "success": true,
  "intent": {
    "intent_type": "multi-hop",
    "source_entity": "小明",
    "target_entity": "小红",
    "hops": 2,
    "confidence": 0.85,
    "reasoning": "查询包含‘怎么认识’，暗示寻找两人之间的关系路径"
  },
  "semantic_results": [
    {
      "memory_id": "mem-001",
      "text": "小明和小红在编程比赛中认识",
      "score": 0.75,
      "entities": [{"name": "小明", "type": "person"}, {"name": "小红", "type": "person"}]
    }
  ],
  "multi_hop_paths": [
    {
      "entities": ["小明", "小李", "小红"],
      "relationships": ["同事", "朋友"],
      "length": 2,
      "memories": ["mem-002", "mem-003"]
    }
  ],
  "semantic_total": 1,
  "multi_hop_total": 1
}
```

**意图识别示例：**

| 查询 | 识别意图 | 说明 |
|------|---------|------|
| "摩尔喜欢什么" | semantic | 简单语义查询 |
| "小明的朋友的朋友是谁" | multi-hop | 明显多跳关系 |
| "摩尔怎么认识小红" | both | 既需要语义也需要路径 |
| "推荐晚上吃的" | semantic | 隐式意图，检索食物偏好 |

---

### 时间点搜索

查询某个历史时间点的记忆快照："在那个时间点我们知道什么？"

**注意：** 该端点使用**查询参数**（query parameters），不是 JSON body。

```
POST /api/v1/memory/search/as_of?user_id=xxx&as_of=xxx&limit=50
```

**查询参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `user_id` | string | 是 | 用户标识 |
| `as_of` | string | 是 | ISO 时间 (如 `"2024-06-01T00:00:00Z"`) |
| `limit` | int | 否 | 最大数量 (默认 50) |

**Python 示例：**

```python
import requests

# 正确方式：使用 params 传递查询参数
resp = requests.post(
    "http://localhost:8000/api/v1/memory/search/as_of",
    params={
        "user_id": "user_001",
        "as_of": "2024-06-01T00:00:00Z",
        "limit": 10
    }
)
print(resp.json())

# ❌ 错误方式：使用 json 会报错
# resp = requests.post(url, json={"user_id": "...", "as_of": "..."})  # 会返回 422 错误
```

**响应示例：**

```json
{
  "success": true,
  "as_of": "2024-06-01T00:00:00Z",
  "results": [
    {
      "id": "a1b2c3d4-...",
      "text": "摩尔在深圳南山区工作",
      "valid_from": "2024-01-15T00:00:00Z",
      "valid_until": null
    }
  ],
  "total": 3
}
```

---

### 智能时间点搜索

使用自然语言时间表达式的智能时间点搜索，LLM 自动解析时间并查询。

```
POST /api/v1/memory/search/smart-as_of
```

**请求体：**

| 字段 | 类型 | 必填 | 默认 | 说明 |
|------|------|------|------|------|
| `user_id` | string | 是 | - | 用户标识 |
| `time_expression` | string | 是 | - | 自然语言时间表达式 |
| `query` | string | 否 | `null` | 可选的语义查询 |
| `limit` | int | 否 | `50` | 最大返回数量 |

**请求示例：**

```json
{
  "user_id": "user_001",
  "time_expression": "上个月",
  "limit": 10
}
```

```json
{
  "user_id": "user_001",
  "time_expression": "2024年初",
  "query": "摩尔",
  "limit": 10
}
```

**响应：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `success` | bool | 是否成功 |
| `time_intent` | object | 时间解析结果 |
| `as_of_datetime` | string | 解析后的 ISO 时间 |
| `results` | array | 记忆结果列表 |
| `total` | int | 结果数量 |
| `has_query` | bool | 是否提供了语义查询 |

时间意图对象包含：

| 字段 | 类型 | 说明 |
|------|------|------|
| `original_expression` | string | 原始时间表达式 |
| `parsed_datetime` | string | 解析后的 ISO 时间 |
| `confidence` | float | 解析置信度 (0.0-1.0) |
| `reasoning` | string | 解析推理过程 |
| `relative_description` | string | 相对时间描述 |

**响应示例：**

```json
{
  "success": true,
  "time_intent": {
    "original_expression": "上个月",
    "parsed_datetime": "2026-03-21T06:12:09.332542+00:00",
    "confidence": 0.80,
    "reasoning": "当前时间2026-04-20，上个月为2026-03",
    "relative_description": "1个月前"
  },
  "as_of_datetime": "2026-03-21T06:12:09.332542+00:00",
  "results": [
    {
      "id": "mem-001",
      "text": "摩尔上个月去了北京出差",
      "valid_from": "2026-03-20T00:00:00",
      "valid_until": null
    }
  ],
  "total": 1,
  "has_query": false
}
```

**支持的时间表达式：**

| 表达式类型 | 示例 | 说明 |
|-----------|------|------|
| 相对时间 | "上个月"、"昨天"、"去年" | 相对于当前时间 |
| 绝对时间 | "2024年6月"、"2023年初" | 具体时间 |
| 模糊时间 | "半年前"、"几年前" | 大概时间范围 |

---

## 知识图谱

### 获取用户图谱

获取用户的完整知识图谱（节点 + 边），可用于可视化。

```
GET /api/v1/memory/graph/{user_id}?limit=100
```

**路径参数：**

| 参数 | 类型 | 说明 |
|------|------|------|
| `user_id` | string | 用户标识 |

**查询参数：**

| 参数 | 类型 | 默认 | 说明 |
|------|------|------|------|
| `limit` | int | `100` | 最大节点数 |

**响应：**

```json
{
  "success": true,
  "nodes": [
    {"id": "摩尔", "type": "person", "description": "Python后端工程师"},
    {"id": "深圳南山区", "type": "location", "description": ""}
  ],
  "edges": [
    {
      "source": "摩尔",
      "target": "深圳南山区",
      "relation": "RELATED_TO",
      "description": "在此工作",
      "strength": 0.9
    }
  ]
}
```

---

### 获取用户三元组

获取用户所有 (实体, 关系, 实体) 三元组。

```
GET /api/v1/memory/triples/{user_id}
```

**响应：**

```json
[
  {
    "source_entity": "摩尔",
    "relation": "RELATED_TO",
    "target_entity": "深圳湾体育中心",
    "description": "每周末打篮球",
    "strength": 0.9
  }
]
```

---

## 调试端点

以下端点用于开发和调试，生产环境建议禁用。

### 列出记忆

列出用户的所有记忆（用于调试）。

```
GET /api/v1/memory/debug/list
```

**响应：**

```json
{
  "success": true,
  "results": [
    {"id": "mem-001", "text": "...", "score": 0.95},
    {"id": "mem-002", "text": "...", "score": 0.87}
  ]
}
```

---

### 测试嵌入

测试 Embedding 模型是否正常工作。

```
GET /api/v1/memory/debug/embed
```

**响应：**

```json
{
  "success": true,
  "vector_type": "list",
  "vector_len": 2048,
  "vector_sample": [0.123, -0.456, 0.789, 0.012, -0.345]
}
```

---

### 测试 LLM

测试 LLM 客户端连接和响应。

```
GET /api/v1/memory/debug/llm
```

**响应：**

```json
{
  "success": true,
  "response": "Hello world test",
  "model": "MiniMax-M2.7",
  "base_url": "https://api.minimax.chat/v1"
}
```

---

### 测试实体抽取

测试 GraphRAG 风格的实体/关系抽取。

```
GET /api/v1/memory/debug/entity
```

**响应：**

```json
{
  "success": true,
  "text": "摩尔在深圳工作，他是一名软件工程师，喜欢打篮球",
  "entities": [
    {"name": "摩尔", "type": "person", "description": "软件工程师"},
    {"name": "深圳", "type": "location", "description": ""},
    {"name": "打篮球", "type": "activity", "description": ""}
  ],
  "relationships": [
    {
      "from": "摩尔",
      "to": "深圳",
      "type": "RELATED_TO",
      "description": "在此工作",
      "strength": 0.9
    }
  ],
  "triples": [
    {
      "source": "摩尔",
      "relation": "RELATED_TO",
      "target": "深圳",
      "description": "在此工作",
      "strength": 0.9
    }
  ]
}
```

---

### 检查 Neo4j

检查 Neo4j 图数据库中的数据存储情况。

```
GET /api/v1/memory/debug/neo4j
```

**响应：**

```json
{
  "success": true,
  "memory_count": 10,
  "entity_count": 20,
  "memories": [
    {"m.id": "mem-001", "m.text": "...", "m.user_id": "user_001"}
  ],
  "entities": [
    {"e.name": "摩尔", "e.type": "person", "e.description": "..."}
  ],
  "relationships": [
    {
      "from_entity": "摩尔",
      "rel_type": "RELATED_TO",
      "to_entity": "深圳",
      "description": "在此工作",
      "strength": 0.9
    }
  ]
}
```

---

### 检查 Qdrant

检查 Qdrant 向量数据库的状态。

```
GET /api/v1/memory/debug/qdrant
```

**响应：**

```json
{
  "success": true,
  "status": "green",
  "indexed_vectors_count": 150,
  "points_count": 150,
  "entity_collection_status": "green",
  "entity_collection_points": 50
}
```

---

### 实体时间线

追踪某个实体的知识演变历史。

```
GET /api/v1/memory/timeline/{user_id}/{entity_name}
```

**路径参数：**

| 参数 | 类型 | 说明 |
|------|------|------|
| `user_id` | string | 用户标识 |
| `entity_name` | string | 实体名 (如 `"摩尔"`) |

**响应：**

```json
{
  "success": true,
  "entity_name": "摩尔",
  "user_id": "user_001",
  "timeline": [
    {
      "id": "mem-001",
      "text": "摩尔在深圳南山区工作",
      "valid_from": "2024-01-15T00:00:00Z",
      "valid_until": "2024-06-01T00:00:00Z"
    },
    {
      "id": "mem-002",
      "text": "摩尔跳槽到北京工作",
      "valid_from": "2024-06-01T00:00:00Z",
      "valid_until": null
    }
  ],
  "total": 2
}
```

---

## 用户与统计

### 用户列表

获取所有用户及其记忆/实体数量。

```
GET /api/v1/memory/users
```

**响应：**

```json
{
  "success": true,
  "users": [
    {"user_id": "user_001", "memory_count": 15, "entity_count": 23},
    {"user_id": "user_002", "memory_count": 8, "entity_count": 12}
  ]
}
```

---

### 用户统计

获取指定用户的记忆统计信息。

```
GET /api/v1/memory/stats/{user_id}
```

**响应：**

```json
{
  "success": true,
  "memory_count": 15,
  "entity_count": 23
}
```

---

### 记忆历史

获取用户记忆的时间线（当前有效 + 已过期）。

```
GET /api/v1/memory/history/{user_id}
```

**查询参数：**

| 参数 | 类型 | 默认 | 说明 |
|------|------|------|------|
| `include_current` | bool | `true` | 包含当前有效记忆 |
| `include_expired` | bool | `true` | 包含已过期记忆 |
| `limit` | int | `50` | 最大数量 |

**响应：**

```json
{
  "success": true,
  "user_id": "user_001",
  "history": [
    {
      "memory_id": "a1b2c3d4-...",
      "text": "摩尔在深圳南山区工作",
      "event": "ADD",
      "valid_from": "2024-01-15T08:30:00Z",
      "valid_until": null,
      "is_current": true
    }
  ],
  "total": 1
}
```

---

## 持续学习系统

> **功能**：自动收集 FastText 意图识别错误，每天凌晨 3 点强化训练，模型持续进化。

### 系统状态

获取持续学习系统的完整状态，包括模型信息、错误统计、训练历史和定时任务状态。

```
GET /api/v1/learning/status
```

**响应示例：**

```json
{
  "success": true,
  "status": {
    "model_info": {
      "model_path": "/path/to/models/intent_classifier.bin",
      "model_size_bytes": 1234567,
      "created_at": "2026-04-21T03:00:15",
      "training_samples": 500,
      "precision": 0.95,
      "recall": 0.93
    },
    "error_stats": {
      "total_errors": 42,
      "error_types": {
        "multi-hop -> semantic": 25,
        "semantic -> multi-hop": 17
      },
      "period_days": 7,
      "date_range": {
        "from": "2026-04-14",
        "to": "2026-04-21"
      }
    },
    "training_history": [
      {
        "timestamp": "2026-04-21T03:00:15",
        "trigger": "scheduled",
        "days": 7,
        "training_samples": 42,
        "success": true,
        "model_path": "/path/to/models/intent_classifier.bin",
        "training_time_seconds": 15.3
      }
    ],
    "scheduler": {
      "next_run": "2026-04-22T03:00:00",
      "is_running": true
    }
  }
}
```

---

### 手动训练

手动触发模型训练，立即使用最近的错误样本强化 FastText 模型。

```
POST /api/v1/learning/train
```

**请求体：**

| 字段 | 类型 | 必填 | 默认 | 说明 |
|------|------|------|------|------|
| `days` | int | 否 | `7` | 使用最近多少天的错误样本 |

**请求示例：**

```json
{
  "days": 7
}
```

**响应示例：**

```json
{
  "success": true,
  "message": "Training completed successfully",
  "result": {
    "timestamp": "2026-04-21T10:30:00",
    "trigger": "manual",
    "days": 7,
    "training_samples": 42,
    "original_samples": 500,
    "total_samples": 542,
    "success": true,
    "model_path": "/path/to/models/intent_classifier.bin",
    "backup_path": "/path/to/models/backups/intent_classifier_20260421_103000.bin",
    "training_time_seconds": 15.3
  }
}
```

---

### 错误统计

获取最近 N 天的错误样本统计信息。

```
GET /api/v1/learning/errors/stats?days=7
```

**查询参数：**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|------|------|------|------|------|
| `days` | int | 否 | `7` | 统计最近多少天 |

**响应示例：**

```json
{
  "success": true,
  "stats": {
    "total_errors": 42,
    "error_types": {
      "multi-hop -> semantic": 25,
      "semantic -> multi-hop": 17
    },
    "most_common_errors": [
      ["multi-hop -> semantic", 25],
      ["semantic -> multi-hop", 17]
    ],
    "period_days": 7,
    "date_range": {
      "from": "2026-04-14",
      "to": "2026-04-21"
    }
  }
}
```

---

### 错误样本

获取最近 N 天的详细错误样本列表。

```
GET /api/v1/learning/errors?days=7
```

**查询参数：**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|------|------|------|------|------|
| `days` | int | 否 | `7` | 获取最近多少天的数据 |
| `limit` | int | 否 | `100` | 最大返回数量 |

**响应示例：**

```json
{
  "success": true,
  "errors": [
    {
      "timestamp": "2026-04-21T09:15:30",
      "query": "张三怎么认识李四",
      "predicted": "multi-hop",
      "correct": "semantic",
      "user_id": "test_user",
      "metadata": {
        "fasttext_confidence": 0.65,
        "llm_confidence": 0.92,
        "response_time": 2.5,
        "auto_labeled_by": "LLM",
        "labeling_method": "fasttext_vs_llm_comparison"
      }
    }
  ],
  "total": 1
}
```

---

### 模型信息

获取当前 FastText 模型的详细信息。

```
GET /api/v1/learning/model
```

**响应示例：**

```json
{
  "success": true,
  "model_info": {
    "model_path": "/path/to/models/intent_classifier.bin",
    "model_size_bytes": 1234567,
    "model_size_mb": 1.18,
    "created_at": "2026-04-21T03:00:15",
    "age_hours": 7.5,
    "training_samples": 500,
    "precision": 0.95,
    "recall": 0.93,
    "f1_score": 0.94,
    "classes": ["semantic", "multi-hop"],
    "exists": true
  }
}
```

---

### 训练历史

获取最近的训练历史记录。

```
GET /api/v1/learning/history?limit=10
```

**查询参数：**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|------|------|------|------|------|
| `limit` | int | 否 | `10` | 返回最近多少条记录 |

**响应示例：**

```json
{
  "success": true,
  "history": [
    {
      "timestamp": "2026-04-21T03:00:15",
      "trigger": "scheduled",
      "days": 7,
      "training_samples": 42,
      "original_samples": 500,
      "total_samples": 542,
      "success": true,
      "model_path": "/path/to/models/intent_classifier.bin",
      "backup_path": "/path/to/models/backups/intent_classifier_20260421_030015.bin",
      "training_time_seconds": 15.3
    },
    {
      "timestamp": "2026-04-20T10:30:00",
      "trigger": "manual",
      "days": 7,
      "training_samples": 35,
      "original_samples": 500,
      "total_samples": 535,
      "success": true,
      "model_path": "/path/to/models/intent_classifier.bin",
      "backup_path": "/path/to/models/backups/intent_classifier_20260420_103000.bin",
      "training_time_seconds": 12.8
    }
  ],
  "total": 2
}
```

**触发类型：**
- `scheduled`: 定时任务触发（每天凌晨 3 点）
- `manual`: 手动触发（通过 API）

---

## 错误处理

所有端点在出错时返回标准 HTTP 错误码：

| 状态码 | 说明 |
|--------|------|
| `200` | 请求成功 |
| `404` | 记忆不存在 |
| `503` | 服务未初始化 |
| `500` | 服务器内部错误 |

错误响应格式：

```json
{
  "detail": "Memory not found"
}
```

---

## 集成示例

### Python

```python
import requests

BASE = "http://localhost:8000/api/v1/memory"

# 1. 添加记忆（自动提取时间）
resp = requests.post(f"{BASE}/add", json={
    "user_id": "user_001",
    "content": "摩尔上个月去了北京出差"
})
memory_id = resp.json()["memory_id"]

# 2. 语义搜索（支持隐式意图）
resp = requests.post(f"{BASE}/search", json={
    "user_id": "user_001",
    "query": "周末去哪里玩",
    "limit": 5
})
for r in resp.json()["results"]:
    print(f"[{r['score']:.2f}] {r['text']}")

# 3. 智能搜索（LLM 意图识别）
resp = requests.post(f"{BASE}/search/smart", json={
    "user_id": "user_001",
    "query": "小明怎么认识小红的",
    "limit": 5
})
result = resp.json()
print(f"意图: {result['intent']['intent_type']}")
print(f"置信度: {result['intent']['confidence']}")
if result['multi_hop_paths']:
    print(f"找到 {result['multi_hop_total']} 条关系路径")

# 4. 多跳关系搜索
resp = requests.post(f"{BASE}/search/multi-hop", json={
    "user_id": "user_001",
    "source_entity": "小明",
    "max_hops": 2
})
for path in resp.json()["paths"]:
    print(f"路径: {' -> '.join(path['entities'])}")

# 5. 获取知识图谱
resp = requests.get(f"{BASE}/graph/user_001")
graph = resp.json()
print(f"节点: {len(graph['nodes'])}, 边: {len(graph['edges'])}")

# 6. 时间点搜索（查询参数）
resp = requests.post(
    f"{BASE}/search/as_of",
    params={
        "user_id": "user_001",
        "as_of": "2026-03-01T00:00:00",
        "limit": 10
    }
)
print(f"在 2026-03-01 有 {resp.json()['total']} 条记忆")

# 7. 智能时间点搜索（自然语言时间）
resp = requests.post(f"{BASE}/search/smart-as_of", json={
    "user_id": "user_001",
    "time_expression": "上个月",
    "limit": 10
})
result = resp.json()
print(f"解析时间: {result['time_intent']['parsed_datetime']}")
print(f"找到 {result['total']} 条记忆")

# 8. 删除单条记忆
requests.post(f"{BASE}/delete", json={
    "user_id": "user_001",
    "memory_id": memory_id
})
```

### cURL

```bash
# 添加记忆
curl -X POST http://localhost:8000/api/v1/memory/add \
  -H "Content-Type: application/json" \
  -d '{"user_id":"user_001","content":"我最喜欢吃重庆火锅"}'

# 搜索
curl -X POST http://localhost:8000/api/v1/memory/search \
  -H "Content-Type: application/json" \
  -d '{"user_id":"user_001","query":"晚上吃什么","limit":3}'

# 智能搜索
curl -X POST http://localhost:8000/api/v1/memory/search/smart \
  -H "Content-Type: application/json" \
  -d '{"user_id":"user_001","query":"小明怎么认识小红","limit":5}'

# 时间点搜索（查询参数）
curl -X POST "http://localhost:8000/api/v1/memory/search/as_of?user_id=user_001&as_of=2026-03-01T00:00:00&limit=10"

# 智能时间点搜索
curl -X POST http://localhost:8000/api/v1/memory/search/smart-as_of \
  -H "Content-Type: application/json" \
  -d '{"user_id":"user_001","time_expression":"上个月","limit":10}'

# 健康检查
curl http://localhost:8000/health

# 持续学习系统
curl http://localhost:8000/api/v1/learning/status
curl -X POST http://localhost:8000/api/v1/learning/train \
  -H "Content-Type: application/json" \
  -d '{"days": 7}'
```
