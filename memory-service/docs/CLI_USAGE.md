# Memory Service CLI 使用指南

将 Memory Service V2 API 封装为命令行工具，方便快速测试和使用。

## 📦 安装

### 方法 1: 开发模式安装（推荐）

```bash
cd memory-service
pip install -e .
```

开发模式的好处：
- ✅ 修改代码后立即生效，无需重新安装
- ✅ 方便调试和开发

### 方法 2: 直接运行

```bash
cd memory-service
python -m cli.memory_cli --help
```

## 🚀 快速开始

### 1. 确保服务已启动

```bash
# 启动 Memory Service
cd memory-service
python -m uvicorn main:app --host 0.0.0.0 --port 8000
```

### 2. 检查服务状态

```bash
memory health
```

### 3. 添加记忆

```bash
# 单条添加
memory add -u user_001 -c "我喜欢吃川菜"

# 批量添加
memory batch-add -f cli/example_memories.json
```

### 4. 搜索记忆

```bash
# 语义搜索
memory search -u user_001 -q "我的职业"

# 多跳查询
memory search -u user_001 -q "张三怎么认识李四"
```

## 📖 完整命令列表

### 记忆管理

#### `memory add` - 添加单条记忆

```bash
memory add --user-id user_001 --content "我喜欢吃川菜"

# 带元数据
memory add -u user_001 -c "我住在上海" -m '{"source": "profile"}'

# 带观察时间
memory add -u user_001 -c "我上个月去了北京" -d "2026-03-15"

# 格式化输出
memory add -u user_001 -c "我喜欢打篮球" --pretty
```

**参数：**
- `-u, --user-id` (必填): 用户 ID
- `-c, --content` (必填): 记忆内容
- `-m, --metadata`: 元数据 JSON 字符串
- `-d, --observation-date`: 观察时间 (ISO 格式)
- `--pretty`: 格式化输出完整 JSON

---

#### `memory batch-add` - 批量添加记忆

```bash
memory batch-add -f cli/example_memories.json
memory batch-add -f memories.json --pretty
```

**JSON 文件格式：**

```json
{
  "memories": [
    {"user_id": "user_001", "content": "我喜欢吃川菜"},
    {"user_id": "user_001", "content": "我住在上海"},
    {"user_id": "user_002", "content": "我喜欢打篮球"}
  ]
}
```

**参数：**
- `-f, --file` (必填): JSON 文件路径
- `--pretty`: 格式化输出完整 JSON

---

### 搜索

#### `memory search` - 智能搜索

```bash
# 基本搜索
memory search -u user_001 -q "我的职业"

# 限制返回数量
memory search -u user_001 -q "我的朋友" -l 5

# 禁用融合排序
memory search -u user_001 -q "记忆内容" --no-fusion

# 禁用智能搜索（仅语义搜索）
memory search -u user_001 -q "简单查询" --no-smart

# 调整时间衰减
memory search -u user_001 -q "最近的活动" --time-decay 0.5
```

**参数：**
- `-u, --user-id` (必填): 用户 ID
- `-q, --query` (必填): 搜索查询
- `-l, --limit`: 返回数量 (默认: 10)
- `--no-fusion`: 禁用融合排序
- `--no-smart`: 禁用智能搜索（FastText/LLM 意图识别）
- `--time-decay`: 时间衰减因子 (0.0-1.0, 默认: 0.3)
- `--pretty`: 格式化输出完整 JSON

**输出示例：**

```
🔍 搜索完成 (耗时: 522ms, 结果: 3)
🎯 意图: semantic (置信度: 0.95)
💭 推理: 查询询问用户的职业信息

📝 搜索结果:
  1. [0.5851] 我是一名软件工程师，专注于 AI 开发
     语义=0.371, 时间=0.999, 实体=0.500
  2. [0.4523] 我在腾讯工作，负责后端开发
     语义=0.285, 时间=0.950, 实体=0.300
```

**多跳查询示例：**

```bash
memory search -u user_001 -q "张三怎么认识李四"
```

**输出：**

```
🔍 搜索完成 (耗时: 1250ms, 结果: 2)
🔗 意图: multi-hop (置信度: 0.88)
💭 推理: 查询包含'怎么认识'，暗示寻找两人之间的关系路径

🔗 多跳路径 (1 条):
  1. 张三 -> 用户 -> 李四
     关系: 同事, 朋友

📝 搜索结果:
  1. [0.6234] 张三是我的同事，我们一起工作两年了
     语义=0.450, 时间=0.980, 实体=0.600
```

---

### 缓存管理

#### `memory cache-stats` - 查看缓存统计

```bash
memory cache-stats
```

**输出示例：**

```
📊 语义缓存统计:
  总查询数: 150
  命中数: 95
  未命中数: 55
  命中率: 63.3%
  缓存大小: 85
```

---

#### `memory cache-clear` - 清空缓存

```bash
memory cache-clear
```

会提示确认：
```
确定要清空缓存吗？ [y/N]: y
✅ 缓存已清空
```

---

### 持续学习系统

#### `memory learning status` - 查看系统状态

```bash
memory learning status
memory learning status --pretty
```

**输出示例：**

```
🤖 模型信息:
  路径: /path/to/models/intent_classifier.bin
  大小: 1.18 MB
  训练样本: 500
  准确率: 95.0% | 召回率: 93.0%

❌ 错误统计 (最近 7 天):
  总错误数: 42
  错误类型:
    - multi-hop -> semantic: 25
    - semantic -> multi-hop: 17

⏰ 定时任务:
  状态: ✅ 运行中
  下次运行: 2026-04-22T03:00:00
```

---

#### `memory learning train` - 手动触发训练

```bash
# 使用最近 7 天的错误样本
memory learning train

# 使用最近 14 天的错误样本
memory learning train --days 14

# 格式化输出
memory learning train --pretty
```

**输出示例：**

```
🚀 开始训练 (使用最近 7 天的错误样本)...
✅ 训练完成 (耗时: 15.3s)
📊 训练样本: 42
📚 总样本: 542
💾 模型路径: /path/to/models/intent_classifier.bin
```

---

#### `memory learning errors` - 查看错误样本

```bash
# 查看最近 7 天的错误
memory learning errors

# 查看最近 30 天，最多 50 条
memory learning errors --days 30 --limit 50

# 格式化输出
memory learning errors --pretty
```

**输出示例：**

```
❌ 错误样本 (最近 7 天, 共 42 条):

  1. [2026-04-21T09:15:30]
     查询: 张三怎么认识李四
     预测: multi-hop → 正确: semantic

  2. [2026-04-21T08:30:00]
     查询: 小明的朋友的朋友是谁
     预测: semantic → 正确: multi-hop
```

---

#### `memory learning history` - 查看训练历史

```bash
# 查看最近 10 次训练
memory learning history

# 查看最近 20 次
memory learning history --limit 20

# 格式化输出
memory learning history --pretty
```

**输出示例：**

```
📚 训练历史 (最近 10 次):

  1. ✅ [2026-04-21T03:00:15]
     ⏰ 触发方式: scheduled
     📊 训练样本: 42
     ⏱️  耗时: 15.3s

  2. ✅ [2026-04-20T10:30:00]
     👤 触发方式: manual
     📊 训练样本: 35
     ⏱️  耗时: 12.8s
```

---

### 系统工具

#### `memory health` - 健康检查

```bash
memory health
```

**输出示例：**

```
✅ 服务状态: healthy
📦 版本: v2
🔧 模式: ADD-Only
```

---

#### `memory explain` - 查看融合评分机制

```bash
memory explain
```

**输出示例：**

```
📊 融合评分机制:
  公式: combined = semantic * 0.5 + recency * 0.3 + entity * 0.2
  权重:
    - semantic: 0.5
    - recency: 0.3
    - entity: 0.2

⏰ 时间衰减:
  公式: score = 2^(-days_old / 365)
  半衰期: 365 days
```

---

## 🎯 使用场景

### 场景 1: 快速测试记忆添加

```bash
# 1. 添加几条测试记忆
memory add -u test_user -c "我喜欢吃川菜"
memory add -u test_user -c "我住在上海"
memory add -u test_user -c "我是一名工程师"

# 2. 搜索记忆
memory search -u test_user -q "我的职业"
memory search -u test_user -q "我喜欢吃什么"
```

---

### 场景 2: 批量导入数据

```bash
# 1. 准备 JSON 文件
cat > my_memories.json << EOF
{
  "memories": [
    {"user_id": "user_001", "content": "记忆 1"},
    {"user_id": "user_001", "content": "记忆 2"}
  ]
}
EOF

# 2. 批量导入
memory batch-add -f my_memories.json
```

---

### 场景 3: 测试多跳查询

```bash
# 1. 添加关系数据
memory add -u user_001 -c "张三是我的同事"
memory add -u user_001 -c "张三和李四是大学同学"
memory add -u user_001 -c "李四是一名产品经理"

# 2. 查询关系路径
memory search -u user_001 -q "张三怎么认识李四"
memory search -u user_001 -q "我和李四有什么关系"
```

---

### 场景 4: 监控持续学习系统

```bash
# 1. 查看系统状态
memory learning status

# 2. 查看错误样本
memory learning errors --days 7

# 3. 手动触发训练
memory learning train --days 7

# 4. 查看训练历史
memory learning history --limit 5
```

---

### 场景 5: 性能测试

```bash
# 1. 清空缓存
memory cache-clear

# 2. 首次查询（缓存未命中）
memory search -u user_001 -q "我的职业"

# 3. 再次查询（缓存命中，应该更快）
memory search -u user_001 -q "我的职业"

# 4. 查看缓存统计
memory cache-stats
```

---

## 🔧 高级用法

### 自定义服务地址

编辑 `cli/memory_cli.py` 第 17 行：

```python
DEFAULT_BASE_URL = "http://localhost:8000"  # 修改为你的地址
```

---

### 脚本化使用

创建 `test.sh`：

```bash
#!/bin/bash

# 批量添加记忆
memory batch-add -f cli/example_memories.json

# 执行搜索
memory search -u user_001 -q "我的职业" -l 5
memory search -u user_001 -q "张三怎么认识李四"

# 查看缓存
memory cache-stats
```

运行：
```bash
chmod +x test.sh
./test.sh
```

---

### Python 脚本中使用

```python
import subprocess
import json

# 执行 CLI 命令
result = subprocess.run(
    ["memory", "search", "-u", "user_001", "-q", "我的职业", "--pretty"],
    capture_output=True,
    text=True
)

# 解析输出
output = json.loads(result.stdout)
print(f"找到 {output['total']} 条结果")
```

---

## 🐛 故障排查

### 问题 1: 连接失败

**错误：**
```
❌ 连接失败：无法连接到 http://localhost:8000
```

**解决：**
```bash
# 确保服务已启动
python -m uvicorn main:app --host 0.0.0.0 --port 8000
```

---

### 问题 2: 命令未找到

**错误：**
```
bash: memory: command not found
```

**解决：**
```bash
# 重新安装 CLI
pip install -e .

# 或者使用 Python 模块方式运行
python -m cli.memory_cli search -u user_001 -q "测试"
```

---

### 问题 3: JSON 格式错误

**错误：**
```
❌ 元数据必须是有效的 JSON 格式
```

**解决：**
```bash
# 确保 JSON 格式正确
memory add -u user_001 -c "测试" -m '{"source": "chat"}'  # ✅ 正确
memory add -u user_001 -c "测试" -m "source: chat"        # ❌ 错误
```

---

## 📝 命令速查表

| 命令 | 说明 | 示例 |
|------|------|------|
| `memory add` | 添加单条记忆 | `memory add -u user_001 -c "内容"` |
| `memory batch-add` | 批量添加 | `memory batch-add -f memories.json` |
| `memory search` | 智能搜索 | `memory search -u user_001 -q "查询"` |
| `memory cache-stats` | 缓存统计 | `memory cache-stats` |
| `memory cache-clear` | 清空缓存 | `memory cache-clear` |
| `memory learning status` | 系统状态 | `memory learning status` |
| `memory learning train` | 手动训练 | `memory learning train --days 7` |
| `memory learning errors` | 错误样本 | `memory learning errors --days 7` |
| `memory learning history` | 训练历史 | `memory learning history` |
| `memory health` | 健康检查 | `memory health` |
| `memory explain` | 评分机制 | `memory explain` |

---

## 🎉 总结

CLI 工具提供了完整的命令行接口来操作 Memory Service：

✅ **记忆管理**：单条/批量添加  
✅ **智能搜索**：语义缓存 + FastText 意图识别 + 多跳查询  
✅ **缓存管理**：查看统计、清空缓存  
✅ **持续学习**：监控状态、手动训练、查看错误  
✅ **系统工具**：健康检查、评分机制说明  

安装后即可使用 `memory` 命令，无需记忆复杂的 API 端点！
