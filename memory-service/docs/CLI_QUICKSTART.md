# Memory CLI 快速开始

## 📦 安装（3 步完成）

### 步骤 1: 进入项目目录

```bash
cd D:\APP\chat\memory-service
```

### 步骤 2: 安装 CLI

```bash
pip install -e .
```

这会安装 `memory` 命令到你的系统。

### 步骤 3: 验证安装

```bash
memory --help
```

你应该看到完整的命令列表。

---

## 🚀 使用（先启动服务）

### 1. 启动 Memory Service

```bash
python -m uvicorn main:app --host 0.0.0.0 --port 8000
```

保持这个终端运行。

### 2. 打开新终端，测试 CLI

```bash
# 健康检查
memory health

# 添加记忆
memory add -u user_001 -c "我喜欢吃川菜"

# 搜索记忆
memory search -u user_001 -q "我喜欢吃什么"
```

---

## 📋 常用命令

| 命令 | 说明 | 示例 |
|------|------|------|
| `memory add` | 添加记忆 | `memory add -u user_001 -c "内容"` |
| `memory batch-add` | 批量添加 | `memory batch-add -f cli/example_memories.json` |
| `memory search` | 智能搜索 | `memory search -u user_001 -q "查询"` |
| `memory cache-stats` | 缓存统计 | `memory cache-stats` |
| `memory learning status` | 学习系统状态 | `memory learning status` |
| `memory health` | 健康检查 | `memory health` |

---

## 🎯 完整测试流程

```bash
# 1. 清空数据（如果需要）
curl -X DELETE http://localhost:8000/api/v1/memory/all

# 2. 批量添加示例数据
memory batch-add -f cli/example_memories.json

# 3. 语义搜索
memory search -u user_001 -q "我的职业"

# 4. 多跳查询
memory search -u user_001 -q "张三怎么认识李四"

# 5. 查看缓存统计
memory cache-stats

# 6. 查看学习系统状态
memory learning status
```

---

## ❓ 常见问题

### Q1: 提示 "command not found"

**解决方法 1**: 使用 Python 模块方式运行

```bash
python -m cli.memory_cli search -u user_001 -q "测试"
```

**解决方法 2**: 重新安装

```bash
pip install -e .
```

### Q2: 连接失败

确保 Memory Service 已启动：

```bash
python -m uvicorn main:app --host 0.0.0.0 --port 8000
```

### Q3: 查看详细帮助

```bash
memory --help
memory search --help
memory learning --help
```

---

## 📚 更多文档

完整使用指南：[docs/CLI_USAGE.md](CLI_USAGE.md)
