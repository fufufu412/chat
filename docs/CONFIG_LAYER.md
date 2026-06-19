# 配置中心（Nacos）

> 适用版本：当前 `main` 分支。
> 配套代码：`infra/config/`、`tools/nacos-sync/pack-config.sh`。

本应用支持把部分运行时配置从 APK 内置（`assets/`）迁移到 Nacos 配置中心，实现**不发版即可更新**。

## 1. 哪些资源走 Nacos

| 资源目录 | Nacos dataId 数量 | 加载器 | 失败兜底 |
|---|---|---|---|
| `assets/config.yaml`（MinIO/Nacos 连接信息） | 1 (`chat-app`) | `ConfigManager` | assets → 缓存 |
| `assets/prompts/**`（Prompt 模板） | 4（按 category 拆） | `PromptTemplateLoader` | assets 扫描 |
| `assets/model_context_window/**`（模型元数据） | 16（按 provider 拆） + 1（index） | `ModelContextWindowMap` | assets 扫描 |

> 其它资源（emoji、ONNX 模型、SKILL.md、file_preview 等）继续随 APK 发布，不走 Nacos。

## 2. Nacos 端约定

- **namespace**：`public`（默认）
- **group**：`DEFAULT_GROUP`
- **dataId** 完整列表见下表，共 **21 个**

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

### 2.2 `chat-prompts.{category}`（JSON 数组，4 个）

按类别拆分，每个 dataId 内容是 `PromptTemplateDto` 数组：

| dataId | 内容 | 文件来源 |
|---|---|---|
| `chat-prompts.agent` | `[subagent_system, orchestrator_system, agent_summarize]` | `assets/prompts/agent/*_template.json` |
| `chat-prompts.analysis` | `[emotion_analysis, image_enhance]` | `assets/prompts/analysis/*_template.json` |
| `chat-prompts.chat` | `[chat_system, chat_simple, ...]` 13 条 | `assets/prompts/chat/*_template.json` |
| `chat-prompts.scheduler` | `[scheduler_*, ...]` 4 条 | `assets/prompts/scheduler/*_template.json` |

格式示例（`chat-prompts.chat` 的一条元素）：
```json
{
  "id": "chat_system",
  "name": "聊天系统 Prompt",
  "category": "CHAT",
  "version": "2.0.0",
  "template": "{{locationTimeSection}}\n\n{{coreIdentitySection}}\n\n...",
  "variables": [
    { "name": "coreIdentitySection", "type": "STRING", "required": true }
  ],
  "metadata": { "author": "system", "tags": ["chat", "system", "composite"] }
}
```

> 注：`prompts/memory/` 和 `prompts/orchestrator/` 下的 `.md` 文件由 `AgentPromptRuntime` 加载，不在本配置管理范围。

### 2.3 `chat-models.{provider}`（JSON 对象，16 个 + 1 个 index）

| dataId | 内容 | 字段 |
|---|---|---|
| `chat-models.index` | provider 兜底映射 | `{ "providerFallback": { "openai": 128000, ... } }` |
| `chat-models.openai` | OpenAI 模型窗口 | `{ "gpt-4o": 128000, "gpt-4.1": 1000000, ... }` |
| `chat-models.anthropic` | Anthropic 模型窗口 | `{ "claude-sonnet-4-6": 200000, ... }` |
| `chat-models.deepseek` | DeepSeek 模型窗口 | `{ "deepseek-chat": 1000000, ... }` |
| `chat-models.qwen` | 通义千问模型窗口 | `{ "qwen3-max": 262144, ... }` |
| `chat-models.doubao` | 豆包模型窗口 | `{ "doubao-1.6-pro": 256000, ... }` |
| `chat-models.moonshot` | 月之暗面模型窗口 | `{ "kimi-k2-thinking": 256000, ... }` |
| `chat-models.zhipu` | 智谱模型窗口 | `{ "glm-4.6": 200000, ... }` |
| `chat-models.minimax` | MiniMax 模型窗口 | `{ "MiniMax-M3": 1000000, ... }` |
| `chat-models.baichuan` | 百川模型窗口 | ... |
| `chat-models.spark` | 讯飞星火模型窗口 | ... |
| `chat-models.stepfun` | 阶跃星辰模型窗口 | ... |
| `chat-models.xiaomi` | 小米模型窗口 | ... |
| `chat-models.yi` | 零一万物模型窗口 | ... |
| `chat-models.siliconflow` | 硅基流动模型窗口 | ... |
| `chat-models.local` | 本地 Ollama 模型窗口 | ... |

**为什么这么拆？**
- 单 provider 编辑不影响其他 provider（diff 友好）
- 单一 dataId 体量小（200B-1KB），Nacos 控制台编辑流畅
- 上线新模型只需新建/修改对应 provider 的 dataId，无需触动其他条目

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
- 多 dataId **并行拉取**（4 个 prompts + 17 个 models ≈ 5s 内完成）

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

## 5. 上传流程（运维）

### 5.1 一键打包 + 上传

```bash
cd D:/APP/chat
NACOS_SERVER=39.106.125.131:8848 bash tools/nacos-sync/pack-config.sh --upload
```

脚本会：
1. 清理 `dist/nacos-config/` 旧文件
2. 扫描 `assets/prompts/`，按 category 拆分为 4 个 JSON
3. 扫描 `assets/model_context_window/`，按 provider 拆分为 15 个 JSON + 1 个 index
4. 通过 Nacos OpenAPI 全部上传

### 5.2 仅打包（手动上传用）

```bash
./tools/nacos-sync/pack-config.sh
```

生成的 20 个文件在 `dist/nacos-config/`：
- `chat-prompts.agent.json` / `.analysis.json` / `.chat.json` / `.scheduler.json`
- `chat-models.index.json`
- `chat-models.{provider}.json` × 15

### 5.3 手动上传单个 dataId

```bash
SERVER=39.106.125.131:8848
curl -X POST "http://$SERVER/nacos/v1/cs/configs" \
  --data-urlencode "dataId=chat-prompts.chat" \
  --data-urlencode "group=DEFAULT_GROUP" \
  --data-urlencode "tenant=" \
  --data-urlencode "content@D:/APP/chat/dist/nacos-config/chat-prompts.chat.json"
```

## 6. 添加新的可配置资源

按下面 4 步走：

1. **新增 dataId 常量** → `infra/config/ConfigKeys.kt`
2. **复用 `RemoteTextLoader.loadAll(dataIds, assetPathFor)` 并行拉取** → 在自己的 Loader 中调用
3. **定义 Nacos 端 JSON 格式** → 更新本文档第 2 节
4. **扩展 `pack-config.sh`** → 让运维脚本能打包新资源

无需新增 HTTP / 缓存 / 兜底逻辑，复用现有基础设施。
