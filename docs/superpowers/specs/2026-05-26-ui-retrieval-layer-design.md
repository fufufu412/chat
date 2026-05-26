# UI 检索层设计：用语义检索替代 UI 树全量注入

**日期**: 2026-05-26
**状态**: 设计完成，待实现

## 问题

当前设备操控子代理通过 `getUITree` 获取完整 UI 树（最多 300 元素，~36K 字符 / ~9000 tokens），直接塞给 LLM 让其"在文本中找元素"。这是错误抽象：

- **Token 浪费**：一次 getUITree 就占 9000 tokens，多轮交互（截图→UI树→分析→点击→截图→UI树）轻松超出预算
- **LLM 不擅长海量结构检索**：让 LLM 在几百个节点中 grep 目标，效率极低
- **复杂页面更严重**：京东/美团/支付页/长 Feed/WebView 混合页面，UI 树可达 5K-50K tokens

**本质**：搜索应该下沉到工具层，LLM 只负责推理、规划、决策。

## 方案

### 架构

```
AccessibilityNodeInfo
       ↓
UITreeAccessibilityService（已有，500ms 缓存 TTL）
       ↓
UITree（已有，≤300 元素）
       ↓
UIIndexBuilder.build(uiTree)          ← 新增：O(N×L) 一次扫描构建索引
       ↓
UIIndex（倒排索引 + 属性索引）         ← 新增：数据结构
       ↓
UIRetriever.search(query, filters)    ← 新增：同义词扩展 → 召回 → BM25 精排
       ↓
Top-K 结果（~200 chars）返回 LLM
```

### 核心组件

#### 1. UIIndex — 索引数据结构

```kotlin
class UIIndex(
    val elements: List<UIElement>,
    val packageName: String,
    val activityName: String,

    // 倒排索引：字符 bigram → 元素索引列表
    val bigramIndex: Map<String, List<Int>>,

    // 单字符索引（处理单字查询）
    val unigramIndex: Map<Char, List<Int>>,

    // 属性索引（预分类）
    val clickableIds: Set<Int>,
    val scrollableIds: Set<Int>,
    val editableIds: Set<Int>,

    // BM25 预计算参数
    val avgDocLen: Float,
    val docCount: Int,
    val bigramDF: Map<String, Int>
)
```

#### 2. UIIndexBuilder — 索引构建器

一次扫描 O(N×L)，N=元素数(≤300)，L=平均文本长度(≤50)：

```
for each element:
    1. 合并文本：text = displayText + " " + contentDescription
    2. 分词：中文 → 字符 bigram，英文 → 按空格/驼峰整词
    3. 写入 bigramIndex 和 unigramIndex
    4. 按属性分类写入 clickableIds / scrollableIds / editableIds
    5. 累加文档长度

计算 avgDocLen 和 bigramDF
```

#### 3. UISynonyms — 内置同义词表

~40 组高频 UI 操作词，静态定义：

```kotlin
val SYNONYM_GROUPS = mapOf(
    "支付" to setOf("付款", "结算", "买单", "下单", "购买"),
    "搜索" to setOf("查找", "搜一搜", "找", "检索"),
    "确认" to setOf("确定", "提交", "完成", "好的", "OK"),
    "取消" to setOf("关闭", "返回", "退出", "×", "X"),
    "删除" to setOf("移除", "清除", "清空"),
    "设置" to setOf("设定", "选项", "偏好", "配置"),
    "登录" to setOf("登陆", "注册", "Sign in", "Login"),
    "发送" to setOf("提交", "发布", "投递"),
    "分享" to setOf("转发", "Share"),
    "收藏" to setOf("喜欢", "关注", "加关注", "Like"),
    "刷新" to setOf("重新加载", "Refresh"),
    "更多" to setOf("全部", "展开", "查看更多", "..."),
    "返回" to setOf("后退", "上一页", "Back"),
    "首页" to setOf("主页", "Home"),
    "我的" to setOf("个人中心", "Mine", "Profile"),
    // ... 更多
)

// 反向索引：任意词 → 该组所有词
val REVERSE_INDEX: Map<String, Set<String>>
```

#### 4. UIRetriever — 检索引擎

```
search(query, filter?, topK=5):
    1. 同义词扩展：query → expandedTerms
    2. 分词：对所有 terms 生成 bigrams
    3. 倒排召回：合并所有 bigram 的 posting list → candidateIds
    4. 属性过滤：按 filter 参数过滤（clickable/scrollable/editable）
    5. BM25 精排：对候选集逐个算分
    6. 加分项：完全包含原文 +0.3，clickable +0.1，文本开头匹配 +0.1
    7. 返回 Top-K，按 score 降序
```

#### 5. BM25Scorer — 评分器

```
score(query_bigrams, element) = Σ {
    idf(bigram) × (tf × (k1 + 1)) / (tf + k1 × (1 - b + b × docLen / avgDocLen))
}

参数：k1 = 1.2, b = 0.75
idf = log((N - df + 0.5) / (df + 0.5) + 1)
```

### 新增工具 API

在 `AccessibilityTool` 中新增 4 个工具方法：

#### findElement(query, filter?, topK?)

核心检索工具。返回匹配的 Top-K 元素，每个元素包含索引、类名、文本、属性、坐标、分数。

```
输入：findElement(query="付款按钮", filter="clickable", topK=3)
输出：
找到 3 个匹配元素：
[17] Button "立即付款" (clickable) tap(540,1820) score=0.95
[23] TextView "付款方式" tap(200,960) score=0.72
[31] Button "去付款" (clickable) tap(540,2100) score=0.68
```

#### getPageSummary()

轻量页面概览，替代 getUITree 作为"观察页面"的第一步。

```
输出：
应用: com.jd.app (京东)
页面: ProductDetailActivity
可交互元素: 23 个 (按钮12, 输入框2, 可滚动区域3, 其他6)
关键文本: ["加入购物车", "立即购买", "商品评价(2.3万)", "¥299.00"]
可滚动区域: 1 个主列表
```

#### tapByQuery(query, index?)

合并 findElement + a11yTap 为一步，检索到即点击。

```
输入：tapByQuery(query="立即购买")
输出：点击成功: [17] Button "立即购买" tap(540,1820) score=0.95 [共3个匹配]
```

#### scrollUntilFound(query, direction?, maxScrolls?)

每次滚动后用 UIRetriever 检索（替代简单 contains 匹配）。

```
输入：scrollUntilFound(query="评价", direction="down")
输出：滚动 2 次后找到: [42] TextView "商品评价(2.3万)" (clickable) tap(540,1560) score=0.91
```

### 现有工具保留策略

| 工具 | 保留 | 变化 |
|------|------|------|
| getUITree | 保留 | 从 Skill 默认 toolNames 中移除，作降级 fallback |
| a11yTap / a11ySwipe / a11yLongPress / a11yInputText | 保留 | 不变 |
| globalAction | 保留 | 不变 |
| clickByText | 保留 | 被 tapByQuery 覆盖，保留兼容 |
| waitForElement | 保留 | 内部改用 UIRetriever 模糊匹配 |
| scrollToFind | 保留 | 被 scrollUntilFound 覆盖，保留兼容 |
| getCurrentPageInfo | 保留 | 被 getPageSummary 增强，保留兼容 |

### Skill 改造

`device_control_a11y_agent.md` toolNames 更新：

```yaml
# 新 toolNames
toolNames: [launchApp, searchApp, captureScreen, analyzeScreenshot,
  findElement, getPageSummary, tapByQuery, scrollUntilFound,
  a11yTap, a11yLongPress, a11ySwipe, a11yInputText,
  keyEvent, startActivity, executeCommand, globalAction,
  waitForElement, askUser]
```

工作流程更新：
```
旧：captureScreen → getUITree(36K chars) → LLM 在文本中找元素 → a11yTap
新：getPageSummary(300 chars) → findElement/tapByQuery → 完成
```

### 降级机制

findElement 无结果时返回提示：
```
未找到匹配"xxx"的元素。建议：1) 换关键词重试 2) 调用 getUITree 查看完整页面
```

getUITree 仍注册在工具系统中，LLM 可自主决定降级调用。

### UIIndex 生命周期

跟随 UITree 缓存机制：
- 懒构建：首次检索工具调用时才 build
- UITree 未变则复用缓存的 UIIndex
- UITree 变化（500ms TTL 过期后刷新）则重建索引

### 中英文混合处理

- 中文：字符 bigram（"立即" → ["立即"]，"立即支付" → ["立即", "即支", "支付"]）
- 英文：按空格/驼峰分词，整词作为 token（"Search" → ["search"]，不拆为 bigram）
- 检测：遇到连续 ASCII 字符视为英文单词

### 安全

UIIndex 构建在 UITree 之上，继承已有的 UITreeSecurityFilter 五层防护：
- 敏感页面整体拦截 → UITree 返回 null → UIIndex 不构建
- 节点级脱敏（手机号、银行卡等已替换为 [REDACTED]）
- 无需额外安全逻辑

### 性能预估

| 操作 | 时间 |
|------|------|
| UIIndex 构建 | < 2ms |
| 同义词扩展 | < 0.1ms |
| 倒排召回 | < 0.5ms |
| BM25 精排 | < 0.5ms |
| findElement 端到端（缓存命中）| < 5ms |
| findElement 端到端（UITree 刷新）| ~50-100ms |

### Token 消耗对比

典型任务「打开京东搜索耳机」：

```
旧：3 轮 getUITree → ~27,000 tokens（仅工具返回值）
新：getPageSummary + tapByQuery + a11yInputText → ~130 tokens（降低 99.5%）
```

### 文件变更清单

| 文件 | 变更 | 说明 |
|------|------|------|
| `infra/service/accessibility/retrieval/UIIndex.kt` | 新增 | 索引数据结构 |
| `infra/service/accessibility/retrieval/UIIndexBuilder.kt` | 新增 | 索引构建器 |
| `infra/service/accessibility/retrieval/UIRetriever.kt` | 新增 | 检索引擎 |
| `infra/service/accessibility/retrieval/UISynonyms.kt` | 新增 | 同义词表 |
| `infra/service/accessibility/retrieval/BM25Scorer.kt` | 新增 | BM25 评分器 |
| `infra/service/accessibility/UITreeAccessibilityService.kt` | 修改 | cachedUIIndex 懒构建 |
| `infra/cli/tools/AccessibilityTool.kt` | 修改 | 新增 4 个工具方法 |
| `assets/skills/device_control_a11y_agent.md` | 修改 | toolNames + 工作流文档 |

### 后续迭代（不在 V1 范围）

- **findNearby**：空间关系查询（"第二个商品的购买按钮"）
- **UI Scene Graph**：父子/同 Card 关系建模
- **Embedding rerank**：对 BM25 Top-K 做语义精排（需轻量模型）
- **OCR/Vision fallback**：检索层可替换底层数据源，上层工具 API 不变
