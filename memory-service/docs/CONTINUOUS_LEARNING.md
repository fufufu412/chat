# FastText 持续学习系统使用指南

## 🎯 系统概述

这是一个**完全解耦、非侵入式**的 FastText 持续学习系统，可以自动收集错误样本并定期强化训练模型。

### 核心特性

✅ **零侵入**：不修改任何现有搜索逻辑  
✅ **自动化**：每天凌晨 3 点自动训练  
✅ **热更新**：无需重启服务即可更新模型  
✅ **可观测**：完整的监控和统计 API  
✅ **安全性**：自动备份，支持回滚  

---

## 📐 架构设计

```
用户请求 → V2 搜索 API → 中间件拦截 → 正常响应
                                    ↓
                              错误样本收集器
                                    ↓
                            JSONL 文件存储（按日期）
                                    ↓
                         定时调度器（每天 03:00）
                                    ↓
                            模型训练器
                                    ↓
                          热更新模型（无需重启）
```

---

## 🚀 快速开始

### 步骤 1: 安装依赖

```bash
pip install apscheduler
```

### 步骤 2: 集成到项目

#### 2.1 在 `main.py` 中添加中间件

```python
# main.py

# ... 现有代码 ...

# 添加持续学习中间件（在路由注册之前）
from middleware.intent_error_collector import IntentErrorCollectorMiddleware

app = FastAPI()

# 添加中间件（必须在路由注册之前）
app.add_middleware(IntentErrorCollectorMiddleware)

# ... 现有路由注册 ...
```

#### 2.2 注册监控 API

```python
# main.py

# ... 现有代码 ...

# 注册持续学习监控 API
from api.continuous_learning import router as learning_router

app.include_router(learning_router)
```

#### 2.3 启动调度器

```python
# main.py - lifespan 函数中

from contextlib import asynccontextmanager
from llm.continuous_learning import get_learning_scheduler

@asynccontextmanager
async def lifespan(app: FastAPI):
    # 启动时初始化
    scheduler = get_learning_scheduler()
    logger.info("Continuous learning scheduler started")
    
    yield
    
    # 关闭时清理
    scheduler.shutdown()
    logger.info("Continuous learning scheduler stopped")

app = FastAPI(lifespan=lifespan)
```

### 步骤 3: 验证安装

```bash
# 查看系统状态
curl http://localhost:8080/api/v1/learning/status

# 手动触发训练
curl -X POST http://localhost:8080/api/v1/learning/train \
  -H "Content-Type: application/json" \
  -d '{"days": 7}'
```

---

## 📊 监控 API

### 1. 查看系统状态

```bash
GET /api/v1/learning/status
```

**响应示例**：
```json
{
  "success": true,
  "status": {
    "model_info": {
      "exists": true,
      "path": "models/intent_classifier.bin",
      "size_mb": 2.5,
      "last_modified": "2026-04-21T21:39:41",
      "backups": [...]
    },
    "error_stats": {
      "total_errors": 15,
      "error_types": {
        "semantic -> multi-hop": 8,
        "multi-hop -> semantic": 7
      },
      "period_days": 7
    },
    "training_history": [...],
    "scheduler": {
      "next_run": "2026-04-22T03:00:00",
      "is_running": true
    }
  }
}
```

### 2. 手动触发训练

```bash
POST /api/v1/learning/train
Content-Type: application/json

{
  "days": 7
}
```

### 3. 查看错误统计

```bash
GET /api/v1/learning/errors/stats?days=7
```

### 4. 查看错误样本

```bash
GET /api/v1/learning/errors/samples?days=7&limit=100
```

### 5. 查看模型信息

```bash
GET /api/v1/learning/model/info
```

### 6. 恢复到备份

```bash
POST /api/v1/learning/model/revert?backup_index=0
```

---

## 🔧 工作原理

### 错误收集策略

中间件**自动检测并标注**错误：

#### 标注机制

```
用户查询
  ↓
主流程：FastText → (失败) → LLM Fallback → 返回结果
  ↓
中间件拦截：
  1. 检测到使用了 LLM Fallback
  2. 后台重新执行 FastText，获取其预测结果
  3. 比较两者：
     - FastText 预测 = multi-hop
     - LLM 结果 = semantic  ← 正确答案（黄金标准）
  4. 记录错误样本：
     {
       "query": "张三怎么认识李四",
       "predicted": "multi-hop",    // FastText 的错误预测
       "correct": "semantic",       // LLM 的正确答案
       "auto_labeled_by": "LLM"
     }
```

#### 什么时候记录错误？

1. **FastText 失败**：触发了 LLM Fallback
2. **结果不一致**：FastText 和 LLM 预测不同
3. **以 LLM 为准**：LLM 的意图 = 正确答案

#### 标注质量

- ✅ **高质量**：LLM 作为黄金标准，准确率 > 95%
- ✅ **自动化**：无需人工标注
- ✅ **持续积累**：每天都有新的标注数据

### 训练流程

```
1. 读取原始训练数据 (intent_training_data_large.txt)
2. 读取最近 N 天的错误样本
3. 合并并去重
4. 训练新模型
5. 备份旧模型
6. 验证新模型
7. 热更新（原子操作）
8. 记录训练历史
```

### 热更新机制

```python
# 原子操作，确保服务不中断
1. 加载新模型到内存（验证）
2. 替换文件：mv new_model.bin intent_classifier.bin
3. 更新内存中的模型引用
4. 如果失败，自动恢复备份
```

---

## 📁 文件结构

```
memory-service/
├── models/
│   ├── intent_classifier.bin              # 当前模型
│   ├── intent_classifier.bin.backup_*     # 模型备份
│   ├── intent_training_data_large.txt     # 原始训练数据
│   └── temp_training_data.txt             # 临时训练数据（训练后删除）
│
├── data/
│   ├── intent_errors/
│   │   ├── errors_2026-04-21.jsonl        # 错误样本（按日期）
│   │   ├── errors_2026-04-22.jsonl
│   │   └── ...
│   └── training_history.json              # 训练历史记录
│
├── llm/
│   ├── fasttext_intent.py                 # FastText 分类器
│   └── continuous_learning.py             # 持续学习系统
│
├── middleware/
│   └── intent_error_collector.py          # 错误收集中间件
│
└── api/
    └── continuous_learning.py             # 监控 API
```

---

## 🎓 最佳实践

### 1. 定期监控

```bash
# 每天查看错误统计
curl http://localhost:8080/api/v1/learning/errors/stats?days=1

# 每周查看训练效果
curl http://localhost:8080/api/v1/learning/status
```

### 2. 手动标注错误

如果发现错误样本，及时标注：

```bash
# 查看待标注样本
curl http://localhost:8080/api/v1/learning/errors/samples?days=1

# 编辑文件
vim data/intent_errors/errors_2026-04-21.jsonl

# 手动触发训练
curl -X POST http://localhost:8080/api/v1/learning/train
```

### 3. 模型回滚

如果新模型效果不好，立即回滚：

```bash
# 查看备份列表
curl http://localhost:8080/api/v1/learning/model/info

# 恢复到最新备份
curl -X POST http://localhost:8080/api/v1/learning/model/revert?backup_index=0
```

### 4. 调整训练频率

修改 `continuous_learning.py` 中的调度器配置：

```python
# 每天凌晨 3 点
self.scheduler.add_job(
    self._scheduled_training,
    'cron',
    hour=3,
    minute=0,
    id='daily_intent_training'
)

# 可以改为每 6 小时
# hour='*/6'

# 或每周一次
# day_of_week='sun', hour=3, minute=0
```

---

## 🔍 故障排查

### 问题 1: 调度器未启动

**症状**：`/status` 返回 `is_running: false`

**解决**：
```python
# 检查 main.py 是否正确初始化
scheduler = get_learning_scheduler()
```

### 问题 2: 错误样本未收集

**症状**：`error_stats.total_errors` 始终为 0

**检查**：
1. 中间件是否正确注册
2. 中间件注册顺序（必须在路由之前）
3. 查看日志：`grep "Error recorded" logs/*.log`

### 问题 3: 训练失败

**症状**：`/train` 返回 `success: false`

**检查**：
1. 训练数据是否存在
2. FastText 是否正确安装
3. 查看日志：`grep "Model retraining failed" logs/*.log`

### 问题 4: 模型未更新

**症状**：训练成功但模型未生效

**解决**：
```bash
# 检查模型文件时间戳
ls -lh models/intent_classifier.bin*

# 手动重新加载
curl -X POST http://localhost:8080/api/v1/learning/model/reload
```

---

## 📈 效果评估

### 监控指标

1. **错误率趋势**：每周错误样本数量应该递减
2. **模型准确率**：训练后的 precision/recall/f1
3. **响应时间**：FastText 推理时间应 < 10ms

### 预期效果

```
第 1 周：错误率 15%
第 2 周：错误率 10%  (↓ 33%)
第 3 周：错误率 7%   (↓ 30%)
第 4 周：错误率 5%   (↓ 29%)
```

---

## 🎯 总结

这个系统实现了：

✅ **完全解耦**：通过中间件拦截，不修改现有代码  
✅ **自动进化**：每天自动训练，模型越来越准  
✅ **安全可靠**：自动备份，支持回滚  
✅ **易于监控**：完整的 API 和统计信息  
✅ **生产就绪**：热更新、故障恢复、日志记录  

只需 3 步集成，即可让 FastText 模型持续自我优化！🚀
