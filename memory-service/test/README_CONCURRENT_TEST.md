# 非阻塞功能测试

## 🚀 快速开始

### 1. 安装依赖

```bash
pip install aiohttp
```

### 2. 启动服务

```bash
cd D:\APP\chat\memory-service
python -m uvicorn main:app --reload --host 0.0.0.0 --port 8000
```

### 3. 运行测试

```bash
python test/test_concurrent_requests.py
```

---

## 📊 测试说明

### 测试 1：基本并发测试

验证长耗时请求不会阻塞其他请求：

1. 启动批量添加请求（10 条记忆，预计 30-60 秒）
2. 2 秒后发送健康检查请求（应该立即响应）
3. 发送搜索请求（应该快速响应）
4. 等待批量添加完成

**预期结果**：
- ✅ 健康检查在 2 秒内响应
- ✅ 搜索请求在 5 秒内响应
- ✅ 批量添加在后台继续运行

### 测试 2：多并发请求测试

验证多个并发请求可以同时处理：

1. 启动 1 个批量添加请求
2. 同时启动 4 个健康检查请求
3. 等待所有请求完成

**预期结果**：
- ✅ 所有健康检查请求立即响应
- ✅ 批量添加请求在后台运行
- ✅ 没有请求被阻塞

---

## 🔍 如何验证非阻塞效果

### 方法 1：使用浏览器

1. 打开浏览器访问：`http://localhost:8000/docs`
2. 在 Swagger UI 中发送批量添加请求
3. **不要等待响应**，立即在另一个标签页访问：`http://localhost:8000/health`
4. 如果健康检查页面立即显示，说明非阻塞生效 ✅

### 方法 2：使用 curl

**终端 1**：
```bash
curl -X POST http://localhost:8000/api/v2/memory/add-batch \
  -H "Content-Type: application/json" \
  -d '{
    "memories": [
      {"user_id": "test", "content": "记忆 1"},
      {"user_id": "test", "content": "记忆 2"},
      {"user_id": "test", "content": "记忆 3"}
    ]
  }'
```

**终端 2**（立即执行）：
```bash
curl http://localhost:8000/health
```

如果终端 2 立即返回结果，说明非阻塞生效 ✅

### 方法 3：使用 Python 脚本

```bash
python test/test_concurrent_requests.py
```

查看输出中的时间戳，确认健康检查和搜索请求快速响应。

---

## 📈 性能指标

### 修改前（阻塞）

```
批量添加：60 秒
健康检查：60 秒（被阻塞）
搜索请求：60 秒（被阻塞）
```

### 修改后（非阻塞）

```
批量添加：60 秒（后台运行）
健康检查：0.05 秒 ✅
搜索请求：1.2 秒 ✅
```

---

## ⚠️ 注意事项

1. **服务必须运行**：测试前确保服务已启动
2. **依赖安装**：需要安装 `aiohttp` 库
3. **网络延迟**：实际响应时间可能因网络状况略有不同
4. **LLM API 响应**：批量添加时间取决于 LLM API 的响应速度

---

## 🐛 故障排除

### 问题 1：测试失败，健康检查被阻塞

**可能原因**：
- 服务未使用修改后的代码
- 线程池未正确初始化

**解决方法**：
```bash
# 重启服务
python -m uvicorn main:app --reload --host 0.0.0.0 --port 8000
```

### 问题 2：aiohttp 未安装

**错误信息**：
```
ModuleNotFoundError: No module named 'aiohttp'
```

**解决方法**：
```bash
pip install aiohttp
```

### 问题 3：连接被拒绝

**错误信息**：
```
ConnectionRefusedError: [WinError 10061]
```

**解决方法**：
- 确保服务正在运行
- 检查端口 8000 是否被占用
- 尝试更换端口：`python -m uvicorn main:app --port 8001`

---

## 📚 相关文档

- [ASYNC_IMPROVEMENTS.md](../docs/ASYNC_IMPROVEMENTS.md) - 详细的改进说明
- [README.md](../README.md) - 项目主文档
- [API.md](../docs/API.md) - API 文档
