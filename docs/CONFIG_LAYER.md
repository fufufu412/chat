# 配置中心（Nacos）

> 适用版本：当前 `main` 分支。
> 配套代码：`infra/config/`、`tools/nacos-sync/pack-config.sh`。

本应用支持把部分运行时配置从 APK 内置（`assets/`）迁移到 Nacos 配置中心，实现**不发版即可更新**。

## 1. 哪些资源走 Nacos

| 资源目录 | Nacos dataId | 加载器 | 失败兜底 |
|---|---|---|---|
| `assets/config.yaml`（MinIO/Nacos 连接信息） | `chat-app` | `ConfigManager` | assets → 缓存 |
| `assets/prompts/**`（Prompt 模板） | `chat-prompts` | `PromptTemplateLoader` | assets 扫描 |
| `assets/model_context_window/**`（模型元数据） | `chat-models` | `ModelContextWindowMap` | assets 扫描 |

> 其它资源（emoji、ONNX 模型、SKILL.md、file_preview 等）继续随 APK 发布，不走 Nacos。

## 2. Nacos 端约定

- **namespace**：`public`（默认）
- **group**：`DEFAULT_GROUP`
- **dataId** 列表见上表

### 2.1 `chat-app`（yaml）

完整应用配置，字段与 `assets/config.yaml` 一致：
```yaml
nacos:
  server-addr: 39.106.125.131:8848
  namespace: public
  group: DEFAULT_GROUP
  data-id: chat-app
minio:
  endpoint: http://39.106.125.131:9000
  access-key: minioadmin
  secret-key: minioadmin123
  bucket-name: chat
```

### 2.2 `chat-prompts`（JSON 数组）

**格式**：`PromptTemplateDto` 对象的 JSON 数组，每个元素对应 `assets/prompts/**/_template.json` 的内容。
```json
[
  { "id": "chat_system", "name": "聊天系统 Prompt", "category": "CHAT",
    "version": "2.0.0", "template": "...", "variables": [...], "metadata": {...} },
  { "id": "chat_simple", ... },
  ...
]
```

字段说明见 `core/prompt/PromptTemplate.kt`。

### 2.3 `chat-models`（JSON 对象）

**格式**：
```json
{
  "exactMap": {
    "gpt-4o": 128000,
    "claude-sonnet-4-6": 200000,
    ...
  },
  "providerFallback": {
    "openai": 128000,
    "anthropic": 200000,
    ...
  }
}
```

- `exactMap`：modelId → 上下文窗口（精确匹配）
- `providerFallback`：provider → 兜底窗口（精确匹配未命中时使用）

## 3. 加载策略（三级 fallback）

```
Nacos 远端
   │ 失败 ↓
assets 内置
   │ 失败 ↓
filesDir/config_cache/<dataId>  （上次成功拉到的 Nacos 快照）
```

- 启动时拉取一次，**无长轮询**。远端变更需用户重启 App 生效
- 缓存写在 `filesDir/config_cache/{dataId}`，按 dataId 隔离
- 解析失败时自动删除缓存，避免毒丸

## 4. 时序说明

```
ChatApplication.onCreate
    └─ ModelContextWindowMap.init(ctx, remoteTextLoader)   ← 此时 Nacos 未注入
                                                              自动回退 assets
Splash → AppInitializer.initialize
    └─ ConfigManager.initialize()                          ← 注入 NacosConfig
    └─ ModelContextWindowMap.retryLoad()                   ← 重新走 Nacos 通道
    └─ promptRuntime.initialize()                          ← 内部走 Nacos 通道
```

设计原因：`ConfigManager` 的 Nacos 连接信息本身需要从 Nacos 拉取，存在鸡生蛋问题，故采用"先 assets 兜底、再异步重试 Nacos"的两段式加载。

## 5. 上传流程（运维）

### 5.1 打包

```bash
# 仅打包到 dist/nacos-config/
./tools/nacos-sync/pack-config.sh

# 打包 + 上传
NACOS_SERVER=39.106.125.131:8848 ./tools/nacos-sync/pack-config.sh --upload
```

脚本会：
1. 扫描 `app/src/main/assets/prompts/**/*_template.json`，合并为 `chat-prompts.json`
2. 扫描 `app/src/main/assets/model_context_window/`，合并为 `chat-models.json`
3. （可选）通过 Nacos OpenAPI 上传

### 5.2 手动上传

如果 `pack-config.sh --upload` 不可用，也可通过 Nacos 控制台手工上传 `dist/nacos-config/chat-prompts.json` 和 `chat-models.json`。

## 6. 添加新的可配置资源

按下面 3 步走：

1. **新增 dataId 常量** → `infra/config/ConfigKeys.kt`
2. **复用 `RemoteTextLoader.loadText(dataId, assetPath)` 拉取** → 在自己的 Loader 中调用
3. **定义 Nacos 端 JSON 格式** → 更新本文档第 2 节

无需新增 HTTP / 缓存 / 兜底逻辑，复用现有基础设施。
