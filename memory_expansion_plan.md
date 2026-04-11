# 记忆系统扩展方案 - 知识图谱集成

## 一、现有架构分析

### 1.1 当前记忆系统结构

| 层级 | 实现 | 容量 | 说明 |
|------|------|------|------|
| **L1 短期记忆** | `SlidingWindowMemory` | 50条/会话, 500条全局 | 基于ArrayList的滑动窗口，O(1)操作 |
| **L2 上下文管理** | `ContextManager` | 20条/会话 | 简单摘要，未持久化 |
| **L3 持久化** | `ChatDatabase(Room)` | 无限制 | MessageEntity + SessionEntity |

### 1.2 当前数据模型

```kotlin
// Message (内存)
data class Message(
    val id: String,
    val sessionId: String,
    val sender: Sender,  // USER, BOT
    val type: MessageType,
    val content: String,
    val timestamp: Long,
    val metadata: Map<String, Any>
)

// 关系：Session -> Messages (1:N)
```

---

## 二、知识图谱技术选型

### 2.1 方案对比

| 方案 | 类型 | 是否需要后端 | 适用场景 | 推荐度 |
|------|------|-------------|----------|--------|
| **Room模拟图结构** | 嵌入式 | 否 | 中小规模，本地优先 | ⭐⭐⭐⭐ |
| **JGraphT** | 嵌入式图算法库 | 否 | 图算法计算 | ⭐⭐⭐ |
| **Neo4j嵌入式** | 嵌入式图数据库 | 否 | 复杂图查询(已停止维护) | ⭐⭐ |
| **Dgraph/Neo4j云服务** | 图数据库服务 | 是 | 跨设备同步，生产环境 | ⭐⭐⭐⭐⭐ |

### 2.2 推荐方案：混合架构

**核心思路**：本地使用Room构建类图谱结构，服务端按需部署图数据库

```
┌─────────────────────────────────────────────────────────────┐
│                        Android 端                            │
├─────────────────────────────────────────────────────────────┤
│  L1: SlidingWindowMemory (内存, 50条/会话)                    │
│  L2: KnowledgeGraphMemory (Room持久化, 实体+关系)             │
│  L3: ContextSummaryManager (LLM摘要)                         │
└─────────────────────────────────────────────────────────────┘
                              │ IPC/API
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                      服务端 (可选)                           │
├─────────────────────────────────────────────────────────────┤
│  Dgraph / Neo4j / TuGraph                                  │
│  - 跨设备知识图谱同步                                         │
│  - 复杂图查询 (多跳推理)                                      │
│  - 大规模知识库检索                                          │
└─────────────────────────────────────────────────────────────┘
```

---

## 三、Room模拟图谱实现方案

### 3.1 图谱数据模型设计

```kotlin
// ========== 节点表 (Entities) ==========

/**
 * 知识实体节点
 * 代表对话中的重要概念、人物、地点等
 */
@Entity(tableName = "kg_entities")
data class KnowledgeEntity(
    @PrimaryKey val id: String,           // UUID
    val sessionId: String,                  // 所属会话
    val name: String,                       // 实体名称
    val type: EntityType,                   // 实体类型
    val summary: String,                    // LLM生成的实体摘要
    val importance: Float = 0.5f,          // 重要程度 0-1
    val mentionCount: Int = 1,             // 被提及次数
    val firstMentionedAt: Long,            // 首次提及时间
    val lastMentionedAt: Long,              // 最近提及时间
    val createdAt: Long = System.currentTimeMillis()
)

enum class EntityType {
    PERSON,        // 人物
    OBJECT,       // 物体/物品
    LOCATION,     // 地点
    EVENT,        // 事件
    CONCEPT,      // 概念
    TOPIC,        // 话题
    EMOTION,      // 情感状态
    PREFERENCE,   // 偏好/习惯
    FACTS         // 事实信息
}

// ========== 关系表 (Edges/Relationships) ==========

/**
 * 实体关系边
 */
@Entity(
    tableName = "kg_relations",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceEntityId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = KnowledgeEntity::class,
            parentColumns = ["id"],
            childColumns = ["targetEntityId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("sourceEntityId"),
        Index("targetEntityId"),
        Index("sessionId")
    ]
)
data class KnowledgeRelation(
    @PrimaryKey val id: String,
    val sessionId: String,
    val sourceEntityId: String,            // 源实体
    val targetEntityId: String,            // 目标实体
    val relationType: RelationType,        // 关系类型
    val description: String,                // 关系描述
    val confidence: Float = 0.5f,          // 置信度
    val evidenceMessageId: String?,        // 来源消息ID
    val createdAt: Long = System.currentTimeMillis()
)

enum class RelationType {
    KNOWS,            // 认识
    LIKES,            // 喜欢
    DISLIKES,         // 不喜欢
    HAS,              // 拥有
    PART_OF,          // 是...的一部分
    RELATED_TO,       // 与...相关
    CAUSED_BY,        // 由...引起
    BEFORE,           // 在...之前
    AFTER,            // 在...之后
    MEANS,            // 意思是
    SAYS,             // 说
    FEELS,            // 感觉
    WANTS,            // 想要
    MENTIONED_IN,     // 在...中提及
}

// ========== 事件表 (从消息中提取) ==========

/**
 * 从对话中提取的重要事件
 */
@Entity(tableName = "kg_events")
data class KnowledgeEvent(
    @PrimaryKey val id: String,
    val sessionId: String,
    val eventType: String,                  // 事件类型
    val description: String,               // 事件描述
    val participantIds: String,             // 参与实体ID列表 (JSON)
    val happenedAt: Long?,                  // 发生时间
    val mentionedAt: Long,                 // 在对话中被提及的时间
    val importance: Float = 0.5f
)

// ========== 记忆碎片表 (Extracted Facts) ==========

/**
 * 从对话中提取的事实碎片
 */
@Entity(tableName = "kg_facts")
data class KnowledgeFact(
    @PrimaryKey val id: String,
    val sessionId: String,
    val content: String,                   // 事实内容
    val subjectEntityId: String?,           // 主语实体
    val sourceMessageId: String?,           // 来源消息
    val category: FactCategory,             // 分类
    val verified: Boolean = false,          // 是否验证
    val createdAt: Long = System.currentTimeMillis()
)

enum class FactCategory {
    PERSONAL_INFO,    // 个人信息
    PREFERENCE,        // 偏好
    BEHAVIOR,          // 行为模式
    RELATIONSHIP,      // 关系
    FACTUAL,           // 客观事实
    OPINION,           // 观点
    GOAL,              // 目标/计划
}
```

### 3.2 实体关系图示意

```
用户说: "我老板张三昨天批评了我，我很难过"

                        ┌──────────────────────────────────────────┐
                        │           知识图谱构建                   │
                        └──────────────────────────────────────────┘

    ┌─────────────┐                    ┌─────────────────┐
    │   节点1     │                    │     节点2        │
    │ "张三"      │◄─── 关系: ────────►│    "老板"       │
    │ PERSON      │    IS_BOSS_OF      │   OBJECT        │
    │ importance=0.8  │                    │                 │
    └─────────────┘                    └─────────────────┘
         │
         │ 关系: FEELS (感到)
         ▼
    ┌─────────────┐                    ┌─────────────────┐
    │   节点3     │                    │     节点4        │
    │ "难过"       │◄── 关系: ────────►│    "批评"        │
    │ EMOTION     │    CAUSED_BY      │    EVENT        │
    │ importance=0.6  │                    │                 │
    └─────────────┘                    └─────────────────┘
```

### 3.3 核心架构

```kotlin
/**
 * 知识图谱管理器
 * 整合短期记忆和长期知识图谱
 */
@Singleton
class KnowledgeGraphMemory @Inject constructor(
    private val entityDao: KnowledgeEntityDao,
    private val relationDao: KnowledgeRelationDao,
    private val llmProvider: LLMProvider  // 用于实体抽取和关系预测
) {
    // 配置参数
    companion object {
        const val MAX_ENTITIES_PER_SESSION = 500
        const val MAX_RELATIONS_PER_SESSION = 1000
        const val ENTITY_EXTRACTION_THRESHOLD = 5  // 每N条消息触发一次抽取
    }

    /**
     * 从消息中构建知识图谱
     * 1. 命名实体识别 (NER) - 提取实体
     * 2. 关系抽取 - 预测实体间关系
     * 3. 事实提取 - 关键信息结构化
     */
    suspend fun buildFromMessages(messages: List<Message>)

    /**
     * 检索相关记忆
     * 1. 语义检索 - 找到相关实体
     * 2. 图遍历 - 找到关联信息
     * 3. 排序 - 按重要性/时效性排序
     */
    suspend fun retrieve(query: String, sessionId: String, limit: Int = 10): List<MemoryFragment>

    /**
     * 获取增强上下文
     * 将知识图谱中的相关信息注入到prompt中
     */
    fun getEnhancedContext(sessionId: String, baseMessages: List<Message>): EnhancedContext
}

/**
 * 检索结果
 */
data class MemoryFragment(
    val content: String,            // 格式化后的记忆内容
    val sourceType: SourceType,     // SHORT_TERM / KG_ENTITY / KG_FACT
    val relevanceScore: Float,      // 相关性得分
    val metadata: Map<String, Any>
)

enum class SourceType {
    SLIDING_WINDOW,
    KG_ENTITY,
    KG_FACT,
    KG_EVENT,
    SUMMARY
}
```

---

## 四、需要的后端服务评估

### 4.1 什么时候需要后端？

| 场景 | 不需要后端 | 需要后端 |
|------|-----------|---------|
| 单设备使用 | ✅ Room模拟图谱 | |
| 多设备同步 | | ✅ 图数据库服务 |
| 复杂图查询(多跳) | 有限支持 | ✅ Dgraph/Neo4j |
| 大规模知识库(>10万节点) | | ✅ 专业图数据库 |
| 跨用户知识共享 | | ✅ 图数据库服务 |

### 4.2 推荐的后端图数据库

| 数据库 | 特点 | 部署方式 | 免费额度 |
|--------|------|----------|---------|
| **Dgraph** | Go编写，高性能，支持GraphQL | 自托管/Dgraph Cloud | 1GB存储 |
| **Neo4j Aura** | 最成熟，生态完善 | Neo4j Cloud | 50K节点 |
| **TuGraph** | 蚂蚁开源，高性能 | 自托管 | 无限 |
| **AWS Neptune** | 全托管，Gremlin/SPARQL | AWS托管 | 按需付费 |

### 4.3 轻量化替代方案 (无需后端)

如果主要是单设备使用，可以使用：

```kotlin
// 方案1: Room + JGraphT 组合
// JGraphT 用于图算法（最短路径、PageRank等）
implementation("org.jgrapht:jgrapht-core:1.5.2")

// 方案2: 纯Room模拟 (推荐起步方案)
// 利用Room的@Relation注解实现简单的图查询
@Query("""
    SELECT e.* FROM kg_entities e
    INNER JOIN kg_relations r ON e.id = r.targetEntityId
    WHERE r.sourceEntityId = :entityId
""")
fun getRelatedEntities(entityId: String): List<KnowledgeEntity>
```

---

## 五、分阶段实施计划

### Phase 1: 基础层 - Room图谱结构 (1-2周)

**目标**: 建立知识图谱的数据模型和基础CRUD

**任务**:
- [ ] 设计并实现 `KnowledgeEntity`、`KnowledgeRelation` 实体
- [ ] 创建 `KnowledgeGraphDatabase` (Room)
- [ ] 实现基础DAO接口
- [ ] 编写单元测试

**文件变更**:
```
app/src/main/java/com/example/chat/infra/storage/
├── KnowledgeGraphDatabase.kt      # 新建
├── dao/
│   ├── KnowledgeEntityDao.kt      # 新建
│   └── KnowledgeRelationDao.kt    # 新建
└── entity/
    ├── KnowledgeEntity.kt          # 新建
    ├── KnowledgeRelation.kt        # 新建
    └── ...
```

### Phase 2: 提取层 - LLM实体关系抽取 (1-2周)

**目标**: 从对话历史中自动提取实体和关系

**任务**:
- [ ] 设计NER提示模板 (参考DeepSeek/NER Prompt)
- [ ] 实现 `EntityExtractor` 服务
- [ ] 实现 `RelationExtractor` 服务
- [ ] 集成到 `ContextManager`

**LLM Prompt 设计**:
```
你是一个知识图谱专家。请从对话中提取实体和关系。

对话:
{conversation_history}

请以JSON格式返回:
{
  "entities": [
    {"name": "实体名", "type": "PERSON|OBJECT|... ", "summary": "一句话描述"}
  ],
  "relations": [
    {"source": "实体1", "target": "实体2", "type": "关系类型", "description": "关系描述"}
  ]
}
```

### Phase 3: 检索层 - 记忆检索引擎 (1-2周)

**目标**: 实现语义检索和图遍历

**任务**:
- [ ] 实现 `MemoryRetriever` - 混合检索(关键词+语义)
- [ ] 实现 `GraphTraverser` - 图遍历算法
- [ ] 实现记忆重要性评估和过期策略
- [ ] 优化检索性能

### Phase 4 (可选): 服务层 - 后端同步 (2-3周)

**目标**: 支持多设备同步和复杂查询

**任务**:
- [ ] 设计服务端API
- [ ] 选择并部署图数据库 (推荐Dgraph)
- [ ] 实现数据同步机制
- [ ] 安全加固

---

## 六、技术栈汇总

| 层级 | 技术 | 说明 |
|------|------|------|
| **数据模型** | Room Entity + JPA-like Relations | 嵌入式，无需后端 |
| **图算法** | JGraphT (可选) | 最短路径、PageRank |
| **实体识别** | LLM (同现有API) | 利用现有Doubao/其他LLM |
| **向量检索** | 本地向量 (FAISS Lite / ANN) | 可选，加速语义检索 |
| **后端图数据库** | Dgraph / Neo4j Cloud | 可选，多设备场景 |
| **序列化** | Kotlinx.serialization + Room TypeConverter | 复杂对象存储 |

---

## 七、总结

### 7.1 是否需要后端？

**短期（单设备）**: ❌ 不需要
- 使用Room模拟图谱结构
- 利用现有LLM进行实体/关系抽取
- 通过滑动窗口控制数据量

**长期（多设备/生产环境）**: ✅ 推荐
- 部署Dgraph或Neo4j Cloud
- 实现增量同步机制
- 利用图数据库的Cypher/GraphQL查询能力

### 7.2 开发优先级

```
Phase 1 (基础层) ─────► Phase 2 (提取层) ─────► Phase 3 (检索层)
   必须              推荐                  可选(高级)
   本地Room           LLM抽取               图遍历
```

建议先实现Phase 1-2，在单设备上验证效果后再决定是否需要Phase 4的后端服务。
