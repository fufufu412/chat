# ChatApp

一款基于 Android 的智能聊天应用，集成了多种 AI 能力、情感识别、MCP 协议支持等功能。

## 技术栈

- **语言**: Kotlin
- **UI**: Jetpack Compose + XML ViewBinding
- **架构**: MVVM + Clean Architecture + Hilt 依赖注入
- **最低 SDK**: 26 (Android 8.0)
- **目标 SDK**: 35

## 项目结构

```
com.example.chat/
├── core/                    # 核心业务逻辑
│   ├── emotion/             # 情感分析模块
│   │   ├── EmotionAnalyzer      # LLM驱动的情感分析
│   │   ├── BotEmotionManager    # 机器人情感状态管理
│   │   ├── UserEmotionState     # 用户情感状态追踪
│   │   └── StickerEmotionMapping # 表情与情感映射
│   ├── intent/              # 意图识别模块
│   │   ├── IntentRecognizer     # 意图识别接口
│   │   └── IntentLLMRecognizer  # 基于LLM的意图识别
│   ├── memory/              # 记忆模块
│   │   ├── ChatMemory          # 滑动窗口对话记忆
│   │   └── KnowledgeGraphExtractor # 知识图谱提取
│   ├── personality/         # 人格模块
│   │   ├── PersonalityPromptBuilder  # 个性化Prompt构建
│   │   └── SpeakingStyleGuide       # 说话风格指南
│   ├── protocol/           # 消息协议
│   │   └── MessageProtocol       # IPC消息、ChatCompletion协议
│   ├── response/           # 响应生成模块
│   ├── role/               # 角色管理
│   │   └── RoleManager          # 角色切换与管理
│   └── task/               # 任务模块
│       ├── TaskRuleManager      # 任务规则管理
│       └── TaskExecutor         # 任务执行器
├── di/                     # Hilt 依赖注入模块
├── infra/                  # 基础设施层
│   ├── androidtool/        # Android工具集
│   │   ├── AndroidToolCenter    # 工具中心
│   │   ├── AppTool             # 应用工具
│   │   ├── DeviceTool          # 设备控制工具
│   │   ├── NetworkTool         # 网络工具
│   │   ├── SystemTool          # 系统工具
│   │   └── SecurityValidator   # 安全验证
│   ├── asr/                # 语音识别 (ASR)
│   ├── cache/              # 缓存模块
│   │   ├── MemoryCache         # 内存缓存
│   │   └── ContactCache        # 联系人缓存
│   ├── image/              # 图像生成服务
│   ├── llm/                # LLM 连接器
│   │   ├── LLMConnector           # LLM接口
│   │   └── providers/           # 多Provider支持
│   │       ├── OpenAIProvider     # OpenAI GPT
│   │       ├── DoubaoProvider     # 豆包/火山引擎
│   │       ├── QwenProvider       # 阿里千问
│   │       ├── DeepSeekProvider   # DeepSeek
│   │       ├── AnthropicProvider  # Anthropic Claude
│   │       └── LocalProvider      # 本地Ollama/vLLM
│   ├── location/           # 位置服务
│   ├── logging/            # 日志模块
│   ├── mcp/                # MCP (Model Context Protocol)
│   ├── notification/       # 通知与提醒
│   │   ├── ReminderScheduler    # 提醒调度
│   │   ├── ReminderReceiver     # 提醒接收
│   │   └── BootReceiver         # 开机广播
│   ├── scheduler/          # 调度引擎
│   │   ├── EventBus             # 事件总线
│   │   ├── TriggerDispatcher     # 触发调度器
│   │   ├── TimeTriggerHandler   # 时间触发
│   │   └── LocationTriggerHandler# 位置触发
│   ├── service/            # 后台服务
│   ├── storage/            # 持久化存储
│   │   ├── KnowledgeGraphDatabase # 知识图谱数据库
│   │   ├── MessageDao           # 消息DAO
│   │   └── PreferencesStorage   # 偏好设置
│   ├── tts/                # 语音合成 (TTS)
│   └── worker/             # 后台Worker
└── ui/                     # UI层
    ├── calendar/           # 日历与提醒管理
    ├── chat/               # 聊天界面
    │   ├── DeskPetView         # 桌面宠物视图
    │   └── EmojiStickerAdapter # 表情贴纸
    ├── log/                # 日志查看
    ├── mcp/                # MCP管理界面
    ├── moments/            # 朋友圈功能
    ├── official/           # 公众号聊天
    ├── role/               # 角色配置
    ├── settings/           # 设置页面
    │   ├── EntityListFragment   # 知识图谱实体
    │   ├── FactListFragment     # 事实列表
    │   └── RelationListFragment # 关系列表
    ├── task/               # 任务规则
    └── user/               # 用户资料
```

## 核心功能

### AI 对话引擎
- 支持多种 LLM Provider（OpenAI、豆包、千问、DeepSeek、Anthropic、本地模型）
- Tool Calling / Function Calling 工具调用
- 对话上下文窗口管理（滑动窗口记忆）
- 角色/Robot 切换

### 情感智能
- 28种细粒度情感分类
- 多标签情感检测
- 情感原因分析
- 中文语境感知（反讽、委婉表达）
- 情感调节策略推荐
- 表情贴纸与情感映射

### MCP 协议支持
- MCP Server 配置与管理
- 工具调用与结果回传
- IPC 消息协议

### 意图识别
- 基于规则 + LLM 的混合意图识别
- 多种意图类型自动分类

### 记忆系统
- 滑动窗口短期记忆
- 知识图谱长期记忆
- 实体、关系、事实管理

### 任务与调度
- 时间触发任务
- 位置触发任务
- ics日历解析
- AI 行程规划生成
- 每日6点自动生成行程

### 设备工具
- 应用管理（安装、卸载、启动）
- 系统工具（截图、弹窗、设置）
- 网络工具（WiFi、流量、热点）
- 设备控制（音量、屏幕、飞行模式）
- 安全授权与危险操作确认

### ASR / TTS
- 豆包语音识别
- 豆包语音合成

## 构建

```bash
./gradlew assembleDebug
```

## 权限

应用需要以下权限：
- 网络访问
- 位置权限
- 存储权限
- 通知权限
- 辅助功能权限