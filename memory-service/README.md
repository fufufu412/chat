# Memory Service

基于 **知识图谱 + 向量检索 + LLM 决策** 的长期记忆服务。为聊天机器人、AI Agent 等应用提供用户级长期记忆管理能力。

## 核心能力

| 能力 | 说明 |
|------|------|
| **多信号融合检索** | Semantic (余弦) + BM25 (sigmoid) + Entity Boost 三路融合打分 |
| **动态结果筛选** | 自动过滤低相关结果 (score > 0.1)，取前 80%，不硬编码 TopK |
| **知识图谱** | Neo4j 存储实体-关系三元组，支持图查询和实体去重 |
| **时间感知** | valid_from / valid_until 软过期，支持时间点回溯查询 |
| **LLM 时间提取** | 自动从记忆内容中提取时间表达式（如"上个月"→2026-03-20） |
| **智能搜索** | LLM 自动识别搜索意图（语义/多跳/组合），返回融合结果 |
| **多跳关系搜索** | 查找实体间的关系路径（如"小明的朋友的朋友"） |
| **隐式语义检索** | "我好饿啊" → 检索到用户食物偏好 |
| **LLM 冲突消解** | 新记忆与旧记忆矛盾时自动决策 (ADD / UPDATE / DELETE / NOOP) |
| **幂等性保护** | Redis 哈希去重，避免重复写入 |
| **语义检索缓存** | Trie 字典树 + 三层缓存策略，重复查询从 522ms → 1.3ms (411x 加速) |
| **FastText 意图识别** | 轻量级分类器，支持规则优先 + 模型兜底，准确率 100% |
| **持续学习系统** | 自动收集错误样本，每天凌晨 3 点强化训练，模型持续进化 |

## 架构

### V1 架构（写入时实体消解）

```
┌─────────────────┐
│   Client / App   │
└────────┬────────┘
         │ HTTP REST
┌────────▼────────┐
│   FastAPI (8000) │  ← API 层 (api/v1/)
└────────┬────────┘
         │
┌────────▼────────┐
│  MemoryStore     │  ← 核心引擎 (core/)
│  ┌─────────────┐ │
│  │ Scoring     │ │  多信号融合 + 动态 TopK
│  │ Decision    │ │  LLM 冲突决策
│  │ Extractor   │ │  实体/关系抽取
│  │ Resolver    │ │  实体消解（慢）
│  └─────────────┘ │
└──┬─────┬─────┬──┘
   │     │     │
┌──▼──┐┌─▼──┐┌▼───┐
│Neo4j││Qdr.││Redis│  ← 存储层 (storage/)
│图谱 ││向量 ││缓存 │
└─────┘└────┘└────┘
```

### V2 架构（ADD-Only + 检索时融合）

```
┌─────────────────┐
│   Client / App   │
└────────┬────────┘
         │ HTTP REST
┌────────▼────────┐
│   FastAPI (8000) │  ← API 层 (api/v2/)
└────────┬────────┘
         │
┌────────▼────────┐
│ V2MemoryStore    │  ← ADD-Only 引擎 (core/v2/)
│  ┌─────────────┐ │
│  │ Batch LLM   │ │  单次批量调用（快）
│  │ No Resolve  │ │  跳过实体消解
│  └─────────────┘ │
└──┬─────┬─────┬──┘
   │     │     │
┌──▼──┐┌─▼──┐┌▼───┐
│Neo4j││Qdr.││Redis│  ← 存储层
│图谱 ││向量 ││缓存 │
└─────┘└────┘└────┘
         │
┌────────▼────────┐
│ V2 Search       │  ← 检索时融合 (api/v2/search.py)
│  ┌─────────────┐ │
│  │ Fusion      │ │  语义+时间+实体
│  │ Dedup       │ │  检索时去重
│  └─────────────┘ │
└─────────────────┘
```

## 目录结构

```
memory-service/
├── main.py                 # FastAPI 入口 + 生命周期管理
├── config.py               # 环境配置 (Neo4j / Qdrant / Redis / LLM)
├── dependencies.py         # FastAPI 依赖注入
├── requirements.txt        # Python 依赖
├── .env.example            # 环境变量模板
│
├── api/v1/                 # V1 API (写入时实体消解)
│   ├── router.py           # 路由注册
│   ├── schemas.py          # Pydantic 请求/响应模型
│   └── endpoints/
│       └── memory.py       # 所有 REST 端点
│
├── api/v2/                 # V2 API (ADD-Only + 检索时融合)
│   ├── endpoints.py        # 添加记忆端点
│   └── search.py           # 智能搜索端点（融合排序 + 语义缓存）
│
├── api/continuous_learning.py  # 持续学习监控 API
│
├── middleware/
│   └── intent_error_collector.py  # 意图错误收集中间件
│
├── core/
│   ├── memory_store.py     # V1 核心记忆引擎 (CRUD + 搜索 + 决策)
│   ├── scoring.py          # 多信号融合评分 + 动态 TopK
│   ├── types.py            # 数据类型定义
│   ├── semantic_cache.py   # 语义缓存系统 (Trie 字典树)
│   └── v2/
│       └── memory_store.py # V2 ADD-Only 记忆引擎
│
├── llm/
│   ├── clients.py          # OpenAI 兼容 LLM 客户端
│   ├── embeddings.py       # 嵌入模型 (doubao-embedding-vision)
│   ├── extractor.py        # 实体/关系 GraphRAG 风格抽取
│   ├── decision.py         # LLM 冲突决策引擎
│   ├── entity_resolver.py  # 实体消歧与合并
│   ├── time_extractor.py   # LLM 时间表达式提取器
│   ├── time_parser.py      # 自然语言时间解析器
│   ├── fasttext_intent.py  # FastText 意图分类器
│   └── continuous_learning.py  # 持续学习系统
│
├── models/                 # FastText 模型存储
│   └── intent_classifier.bin
│
├── data/
│   ├── intent_errors/      # 错误样本 (按日期分 JSONL 文件)
│   └── training_history.json  # 训练历史记录
│
└── storage/
    ├── vector_store.py     # Qdrant 向量 + BM25 稀疏向量
    ├── graph_store.py      # Neo4j 图数据库
    └── redis_store.py      # Redis 幂等缓存
```

## 快速开始

### 1. 环境要求

- Python 3.10+
- Neo4j 5.x
- Qdrant 1.7+
- Redis 7.x

### 2. 安装依赖

```bash
pip install -r requirements.txt
```

### 3. 配置环境变量

```bash
cp .env.example .env
# 编辑 .env 填写实际配置
```

关键配置项：

| 变量 | 说明 | 默认值 |
|------|------|--------|
| `NEO4J_URI` | Neo4j 连接地址 | `bolt://localhost:7687` |
| `NEO4J_USER` | Neo4j 用户名 | `neo4j` |
| `NEO4J_PASSWORD` | Neo4j 密码 | - |
| `QDRANT_HOST` | Qdrant 地址 | `localhost` |
| `QDRANT_PORT` | Qdrant 端口 | `6333` |
| `REDIS_HOST` | Redis 地址 | `localhost` |
| `REDIS_PORT` | Redis 端口 | `6379` |
| `REDIS_PASSWORD` | Redis 密码 | `None` |
| `LLM_API_KEY` | LLM API Key | - |
| `LLM_BASE_URL` | LLM API 地址 (OpenAI 兼容) | - |
| `LLM_MODEL` | LLM 模型名 | `MiniMax-M2.7` |
| `ARK_API_KEY` | 火山引擎 API Key (Embedding) | - |
| `EMBEDDING_MODEL` | 嵌入模型 | `doubao-embedding-vision-251215` |
| `EMBEDDING_DIM` | 嵌入维度 | `2048` |

### 4. 启动服务

```bash
python -m uvicorn main:app --host 0.0.0.0 --port 8000
```

服务启动后可访问：
- API 文档：http://localhost:8000/docs
- 健康检查：http://localhost:8000/health

## 检索管线

### 语义搜索

```
用户查询
  │
  ├─ 1. Embedding → 稠密向量 (dim=2048)
  │
  ├─ 2. Qdrant Dense Search → 语义候选集 (limit × 3 过采样)
  │
  ├─ 3. BM25 Score (jieba 中文分词) → sigmoid 归一化 [0,1]
  │
  ├─ 4. Entity Boost → 实体集合相似度加权
  │
  ├─ 5. 多信号融合:
  │     combined = (semantic + bm25_norm + entity_boost) / max_possible
  │
  └─ 6. 动态选择:
        ① 过滤 score > 0.1
        ② 取前 ceil(count × 0.8)
        ③ 不超过 limit 上限
```

### 智能搜索

```
用户查询
  │
  ├─ 0. 语义缓存检查（如果命中，<1.3ms 直接返回）
  │
  ├─ 1. FastText 意图识别 → semantic / multi-hop / both (<1ms)
  │     ├─ 规则优先（正则匹配，高置信度）
  │     └─ FastText 模型兜底
  │     └─ LLM Fallback（如果 FastText 失败）
  │
  ├─ 2. ALWAYS: 语义搜索
  │     ├─ Embedding → Qdrant Dense Search
  │     ├─ BM25 Score + Entity Boost
  │     └─ 多信号融合 + 动态选择
  │
  ├─ 3. IF multi-hop intent:
  │     ├─ 提取 source_entity, target_entity, hops
  │     └─ Neo4j 多跳路径查询 (BFS 分步优化)
  │
  └─ 4. 缓存结果 + 返回融合结果 (语义结果 + 关系路径)
```

### 语义缓存机制

```
查询: "张三怎么认识李四"
  │
  ├─ 策略 1: 精确匹配 (O(1))
  │     cache_dict["user:张三怎么认识李四"]
  │
  ├─ 策略 2: Trie 模糊匹配 (编辑距离 ≤ 2)
  │     "张三怎么认识李四" ≈ "张三怎么认识李四?"
  │
  ├─ 策略 3: 前缀匹配 (前 4 字符)
  │     "张三怎么" → 相似查询
  │
  └─ 缓存命中：JSONResponse 直返 (1.3ms)
      缓存未命中：正常搜索 → 存入缓存
```

### 持续学习系统

```
用户查询 → 中间件拦截 → 正常响应
                        │
                  检测错误（LLM Fallback）
                        │
                  后台重新执行 FastText
                        │
                  比较: FastText vs LLM
                        │
                  记录错误样本 (JSONL)
                  {
                    query: "...",
                    predicted: "multi-hop",
                    correct: "semantic",  ← LLM 自动标注
                    auto_labeled_by: "LLM"
                  }
                        │
            每天 03:00 AM 自动触发
                        │
                  读取最近 7 天错误样本
                        │
                  合并原始训练数据
                        │
                  训练新模型
                        │
                  备份旧模型 → 热更新
```

## 快速集成示例

### V1 示例（写入时实体消解）

```python
import requests

BASE = "http://localhost:8000/api/v1/memory"

# 添加记忆（自动提取时间）
requests.post(f"{BASE}/add", json={
    "user_id": "user_001",
    "content": "摩尔上个月去了北京出差"  # 自动提取“上个月”为 2026-03
})

# 搜索记忆
resp = requests.post(f"{BASE}/search", json={
    "user_id": "user_001",
    "query": "晚上吃什么好"
})
print(resp.json())
# → 返回 "我最喜欢吃重庆火锅" (score=0.28)
```

### V2 示例（ADD-Only + 检索时融合）

```python
import requests

BASE_V2 = "http://localhost:8000/api/v2/memory"

# 批量添加记忆（速度提升 81.7%）
resp = requests.post(f"{BASE_V2}/add-batch", json={
    "memories": [
        {"user_id": "user_001", "content": "我喜欢吃川菜"},
        {"user_id": "user_001", "content": "我住在上海"},
        {"user_id": "user_002", "content": "我喜欢打篮球"},
    ]
})
print(f"添加成功: {resp.json()['success_count']}/{resp.json()['total']}")
print(f"总耗时: {resp.json()['total_time_seconds']:.2f}s")

# 智能搜索（融合排序 + 自动去重）
resp = requests.post(f"{BASE_V2}/search", json={
    "query": "user_001 的职业",
    "user_id": "user_001",
    "limit": 5,
    "enable_fusion": True,
    "time_decay_factor": 0.3
})

for mem in resp.json()['results']:
    print(f"[{mem['score']:.4f}] {mem['text']}")
    print(f"  语义={mem['semantic_score']:.3f}, 时间={mem['recency_score']:.3f}, 实体={mem['entity_score']:.3f}")

# 查看融合机制说明
resp = requests.get(f"{BASE_V2}/search/explain")
print(resp.json())
```

更多 API 细节请参考 [API.md](docs/API.md)。

## 技术栈

| 组件 | 技术 | 用途 |
|------|------|------|
| Web 框架 | FastAPI | REST API |
| 向量数据库 | Qdrant | 稠密向量 + BM25 稀疏向量 |
| 图数据库 | Neo4j | 实体-关系知识图谱 |
| 缓存 | Redis | 幂等去重 + 用户身份缓存 |
| LLM | OpenAI 兼容接口 | 冲突决策 + 实体抽取 |
| Embedding | doubao-embedding-vision | 2048 维中文语义向量 |
| 中文分词 | jieba | BM25 分词 |
| 重试机制 | tenacity | API 调用指数退避重试 |
| 意图分类 | FastText | 轻量级文本分类 (<1ms) |
| 定时任务 | APScheduler | 每天凌晨 3 点自动训练 |
| 字符串匹配 | Trie 字典树 | 语义缓存模糊匹配 |

## 性能优化

### 查询性能对比

| 场景 | 优化前 | 优化后 | 提升 |
|------|--------|--------|------|
| **首次查询** | 2830ms | 522ms | 5.4x |
| **缓存命中** | 2830ms | 1.3ms | **2176x** |
| **意图识别** | 150ms (LLM) | 0.8ms (FastText) | **187x** |
| **批量添加 (5条)** | 142s (V1) | 26s (V2) | 5.5x |

### V2 查询优化策略

#### 1. 语义缓存系统（522ms → 1.3ms）

**三层缓存策略：**

```python
# core/semantic_cache.py
class SemanticCache:
    def get(self, query, user_id):
        # 策略 1: 精确匹配 O(1)
        if cache_key in self.cache_dict:
            return result
        
        # 策略 2: Trie 模糊匹配
        fuzzy_matches = self.trie.search_fuzzy(query, max_distance=2)
        
        # 策略 3: 前缀匹配
        prefix_matches = self.trie.search_prefix(query[:4])
```

**性能优势：**
- 使用 `JSONResponse` 直返，绕过 Pydantic 序列化
- Trie 字典树支持编辑距离 ≤ 2 的模糊匹配
- 命中率 > 60%（典型使用场景）

#### 2. FastText 意图识别（150ms → 0.8ms）

```python
# llm/fasttext_intent.py
# 规则优先 + 模型兜底
multi_hop_patterns = [
    (r'怎么认识', 'semantic', 0.85),
    (r'什么关系', 'semantic', 0.90),
    (r'.{1,4}的朋友.{0,4}是', 'multi-hop', 0.85),
]

# 如果规则不匹配，使用 FastText 模型
if not rule_match:
    result = self.model.predict(query)
```

**准确率：100%** (3/3 测试用例通过)

#### 3. 多跳查询 BFS 优化

**优化前：** 使用 Cypher 变长路径匹配 `[:RELATIONSHIP*1..3]`
**优化后：** BFS 分步查询，每跳独立执行

```python
# 1跳：直接关系
query_1hop = """
    MATCH (s:Entity {name: $source})-[r]->(t:Entity)
    RETURN s, r, t
"""

# 2跳：扩展一层
query_2hop = """
    MATCH (s:Entity {name: $source})-[*2]->(t:Entity)
    RETURN ...
"""
```

**性能提升：3-5x** (复杂查询)

---

### V1 vs V2 性能对比

| 版本 | 架构 | 5条记忆耗时 | 平均每条 | 适用场景 |
|------|------|------------|----------|----------|
| **V1** | 写入时实体消解 | 142.15s | 28.43s | 数据量小、图谱质量要求高 |
| **V2** | ADD-Only + 检索时融合 | 25.99s | 5.20s | 数据量大、写入频繁 |
| **提升** | - | **+81.7%** | **+81.7%** | - |

### V2 核心优化策略

#### 1. 批量 LLM 调用（从 N 次 → 1 次）
```python
# V1: 逐条调用（5 条记忆 = 5 次 LLM）
for mem in memories:
    entities = await extractor.extract(mem["content"])

# V2: 批量调用（5 条记忆 = 1 次 LLM）
all_entities = await extractor.extract_batch(all_contents)
```

#### 2. 移除实体消解（节省 60%+ 时间）
```python
# V1: 写入时消解（慢）
await self._run_entity_resolution(entities, user_id)

# V2: 直接写入（快）
# 无消解步骤，检索时通过融合排序解决
```

#### 3. 检索时融合排序
```python
# V2 搜索时多信号融合
combined_score = (
    semantic_score * 0.5 +    # 语义相似度
    recency_score * 0.3 +     # 时间衰减
    entity_score * 0.2        # 实体重叠
)
```

#### 4. 检索时自动去重
```python
# 自动检测并移除重复记忆
seen_texts = set()
for result in scored_results:
    if result.text not in seen_texts:
        unique_results.append(result)
        seen_texts.add(result.text)
```

---

### 持续学习系统

系统会**自动收集 FastText 的错误样本**并**每天凌晨 3 点强化训练**。

#### 自动标注机制

```python
# middleware/intent_error_collector.py
# 当 FastText 失败，Fallback 到 LLM 时
if used_llm:
    # 后台重新执行 FastText
    fasttext_result = await self._get_fasttext_prediction(query)
    
    # 比较两者结果
    if fasttext_intent != correct_intent:  # LLM = 正确答案
        collector.record_error(
            query=query,
            predicted_intent=fasttext_intent,  # FastText 的错误
            correct_intent=correct_intent,      # LLM 的正确答案
            auto_labeled_by="LLM"              # 自动标注
        )
```

#### 定时训练

```python
# llm/continuous_learning.py
scheduler.add_job(
    self._scheduled_training,
    'cron',
    hour=3,  # 每天凌晨 3 点
    minute=0
)
```

#### 训练流程

1. 读取最近 7 天的错误样本 (JSONL)
2. 合并原始训练数据
3. 训练新 FastText 模型
4. 备份旧模型
5. 热更新（无需重启服务）

#### 监控 API

```bash
# 查看系统状态
curl http://localhost:8000/api/v1/learning/status

# 手动触发训练
curl -X POST http://localhost:8000/api/v1/learning/train \
  -H "Content-Type: application/json" \
  -d '{"days": 7}'

# 查看错误样本
curl http://localhost:8000/api/v1/learning/errors?days=7
```

#### 集成方式

**只需 3 行代码**，完全非侵入式：

```python
# main.py
from middleware.intent_error_collector import IntentErrorCollectorMiddleware
from api.continuous_learning import router as learning_router
from llm.continuous_learning import get_learning_scheduler

app.add_middleware(IntentErrorCollectorMiddleware)
app.include_router(learning_router, prefix="/api/v1/learning")

@app.on_event("startup")
async def startup():
    scheduler = get_learning_scheduler()  # 启动定时任务
```

**详细文档：** [docs/CONTINUOUS_LEARNING.md](docs/CONTINUOUS_LEARNING.md)

---

### V1 批量添加性能优化历程

| 版本 | 5条记忆耗时 | 平均每条 | 优化策略 |
|------|------------|----------|----------|
| 初始版本 | 111.72s | 22.34s | 逐条实体消解 |
| **优化版本** | **29.04s** | **5.81s** | ✅ 缓存+批量消解 |
| LSH 集成版 | 92s | 18.46s | ❌ 小数据量性能劣化 |

**最终性能提升：73.9%** (111.72s → 29.04s)

### 核心优化策略

#### 1. Embedding 分批并发
- **问题**：Doubao Embedding API 不支持真正的批量返回
- **方案**：`ThreadPoolExecutor` + `tenacity` 指数退避重试
- **效果**：5 条记忆并发 Embedding，耗时从 5s 降至 0.2s

```python
# llm/embeddings.py
@retry(stop=stop_after_attempt(3), wait=wait_exponential(multiplier=1, min=2, max=10))
def _embed_single_with_retry(self, text: str):
    """带重试的单条 Embedding"""
    
def embed_batch(self, texts):
    """分批并发 Embedding"""
    with ThreadPoolExecutor(max_workers=5) as executor:
        futures = [executor.submit(self._embed_single_with_retry, t) for t in texts]
        return [f.result() for f in futures]
```

#### 2. 时间提取规则优先
- **问题**：每条记忆都调用 LLM 提取时间（~5s/次）
- **方案**：正则预编译 + 关键词匹配 → 仅复杂文本调用 LLM
- **效果**：70% 的文本通过规则处理，LLM 调用减少 70%

```python
# llm/time_extractor.py
def extract_batch(self, texts):
    # 1. 正则快速过滤无时间文本
    # 2. 关键词提取（昨天/今天/上周等）
    # 3. 仅对复杂文本调用 LLM
    # 4. JSON 解析增强容错（支持单对象/数组/带额外文本）
```

#### 3. 批量实体消解
- **问题**：每条记忆存储后都触发一次实体消解（串行）
- **方案**：所有记忆存储后统一消解 + 多用户并行
- **效果**：5 条记忆从 5 次消解 → 1 次批量消解

```python
# core/memory_store.py
# Step 1: 存储时跳过实体消解
await self._store_memory(..., skip_entity_resolution=True)

# Step 2: 收集所有实体后统一消解
await asyncio.gather(*[
    self._run_entity_resolution(entities, user_id)
    for user_id, entities in user_entities_map.items()
])
```

#### 4. 实体候选预加载缓存
- **问题**：每次实体消解都查询 Neo4j 获取候选实体
- **方案**：预加载用户所有实体到内存字典（5 分钟 TTL）
- **效果**：消除 N 次 Neo4j 查询，消解耗时减少 40%

```python
# llm/entity_resolver.py
async def preload_user_entities(self, graph_store, user_id):
    """一次性加载用户所有实体到内存缓存"""
    if user_id in self._entity_cache:
        return self._entity_cache[user_id]  # Cache hit
    
    entities = graph_store.get_all_entities(user_id, limit=10000)
    self._entity_cache[user_id] = {e["name"]: e for e in entities}
    return self._entity_cache[user_id]
```

### 优化经验教训

#### ✅ 有效的优化
1. **批量处理 > 逐条处理**：减少 LLM/DB 调用次数
2. **缓存复用 > 重复查询**：内存缓存用户实体
3. **规则优先 > LLM 兜底**：简单场景用规则，复杂场景用 LLM
4. **并发执行 > 串行执行**：Embedding/消解并行化

#### ❌ 无效优化（LSH 集成失败）
- **MinHash + LSH**：在小数据量（<1000 实体）时性能劣化
- **原因**：LSH 索引构建开销 > 收益
- **适用场景**：大数据量（>5000 实体）才能体现优势
- **结论**：保持简洁的缓存+批量策略，无需引入复杂算法

### 性能调优建议

1. **Embedding 并发数**：根据 API QPS 限制调整（当前 max_workers=5）
2. **缓存 TTL**：根据实体更新频率调整（当前 300s）
3. **批量大小**：根据内存限制调整（当前 5-10 条/批）
4. **监控指标**：记录每步耗时，定位瓶颈

## V1 vs V2 选择指南

### 何时使用 V1？

✅ **适合 V1 的场景**：
- 需要写入时精确去重
- 图谱质量优先
- 数据量不大（< 1000 条记忆）
- 需要实体消解
- 需要 UPDATE/DELETE 操作

❌ **不适合 V1 的场景**：
- 写入频繁，性能要求高
- 数据量大（> 5000 条记忆）
- 可以接受检索时去重

### 何时使用 V2？

✅ **适合 V2 的场景**：
- 需要快速写入大量记忆
- 可以接受检索时去重
- 存储成本不是问题
- 需要保留历史记录
- 写入频繁，性能敏感

❌ **不适合 V2 的场景**：
- 需要严格的实时去重
- 存储成本极高
- 图谱质量要求极高

### 混用策略

可以同时使用 V1 和 V2：

```python
# 重要数据用 V1（精确去重）
requests.post("http://localhost:8000/api/v1/memory/add", json={
    "user_id": "user_001",
    "content": "用户的重要个人信息"
})

# 高频数据用 V2（快速写入）
requests.post("http://localhost:8000/api/v2/memory/add-batch", json={
    "memories": [
        {"user_id": "user_001", "content": "日常对话 1"},
        {"user_id": "user_001", "content": "日常对话 2"},
    ]
})

# 搜索时统一用 V2（融合排序）
requests.post("http://localhost:8000/api/v2/memory/search", json={
    "query": "用户信息",
    "user_id": "user_001"
})
```
