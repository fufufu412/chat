# ChatApp

一款基于 Android 的智能聊天应用，集成了多种 AI 能力、情感识别、MCP 协议支持、实时语音通话等功能。

## 功能亮点

- 🤖 **多模型支持**: OpenAI、豆包、千问、DeepSeek、Anthropic、本地模型
- 📞 **实时语音通话**: 类似豆包的打电话功能，支持实时语音对话
- 💭 **情感智能**: 28种细粒度情感分类，共情响应生成
- 🔧 **MCP 协议**: 支持 MCP Server 工具调用
- 🧠 **智能记忆**: 滑动窗口短期记忆 + 知识图谱长期记忆
- 📅 **智能调度**: 时间/位置触发任务，AI 行程规划
- 🛠️ **设备控制**: 应用管理、系统工具、网络工具等

## 技术栈

- **语言**: Kotlin
- **UI**: Jetpack Compose + XML ViewBinding
- **架构**: MVVM + Clean Architecture + Hilt 依赖注入
- **最低 SDK**: 26 (Android 8.0)
- **目标 SDK**: 35

## 项目结构

```
com.example.chat/
├── core/                        # 核心业务逻辑层
│   ├── chat/                    # 聊天协调模块
│   │   ├── ChatCoordinator          # 聊天协调器接口
│   │   ├── DefaultChatCoordinator   # 默认实现：协调各Manager处理消息流程
│   │   ├── IntentProcessorFactory   # 意图处理器工厂
│   │   ├── IntentProcessor          # 意图处理器接口
│   │   ├── ChatIntentProcessor      # CHAT意图处理器
│   │   └── NonChatIntentProcessor   # 非CHAT意图处理器
│   │
│   ├── emotion/                 # 情感分析模块
│   │   ├── EmotionAnalyzer          # LLM驱动的情感分析
│   │   ├── EmotionType              # 28种细粒度情感分类
│   │   ├── EmotionResult            # 情感分析结果
│   │   ├── BotEmotionManager        # 机器人情感状态管理
│   │   ├── BotEmotionState          # 机器人情感状态模型
│   │   ├── BotMood                  # 机器人情绪模型
│   │   ├── UserEmotionState         # 用户情感状态追踪
│   │   ├── UserEmotionHistory       # 用户情感历史
│   │   ├── EmotionContextBuilder    # 情感上下文构建
│   │   ├── EmotionResponseStrategy  # 情感响应策略
│   │   ├── EmpathyModule            # 共情模块
│   │   ├── RegulationStrategy       # 情感调节策略
│   │   ├── EmotionMatcher           # 情感匹配器
│   │   └── StickerEmotionMapping    # 表情与情感映射
│   │
│   ├── intent/                  # 意图识别模块
│   │   ├── IntentType               # 意图类型枚举
│   │   │   ├── CHAT                 # 普通聊天
│   │   │   ├── IMAGE_GENERATE       # 图片生成
│   │   │   ├── VOICE_INPUT          # 语音输入
│   │   │   ├── SYSTEM_COMMAND       # 系统命令
│   │   │   ├── MCP_INVOKE           # MCP工具调用
│   │   │   ├── ROLE_SWITCH          # 角色切换
│   │   │   ├── MODEL_SWITCH         # 模型切换
│   │   │   └── DEVICE_CONTROL       # 设备控制
│   │   ├── IntentRecognizer         # 意图识别接口
│   │   └── IntentLLMRecognizer      # 基于LLM的意图识别
│   │
│   ├── memory/                  # 记忆模块
│   │   ├── ChatMemory               # 滑动窗口对话记忆
│   │   ├── SlidingWindowMemory      # 滑动窗口记忆实现
│   │   ├── ContextManager           # 上下文管理器
│   │   ├── MemoryApiClient          # 记忆API客户端
│   │   ├── KnowledgeGraphExtractor  # 知识图谱提取
│   │   └── model/                   # 记忆模型
│   │       ├── MemoryFragment       # 记忆片段
│   │       ├── AddMemoryModels      # 添加记忆模型
│   │       └── SearchModels         # 搜索模型
│   │
│   ├── message/                 # 消息管理模块
│   │   ├── MessageManager            # 消息管理器接口
│   │   ├── DefaultMessageManager     # 默认实现：消息持久化、格式转换
│   │   ├── MessageContextBuilder     # 消息上下文构建器接口
│   │   └── DefaultMessageContextBuilder # 默认实现：构建用户消息
│   │
│   ├── media/                   # 媒体管理模块
│   │   ├── MediaManager             # 媒体管理器接口
│   │   └── DefaultMediaManager      # 默认实现：ASR录音、TTS语音合成
│   │
│   ├── session/                 # 会话管理模块
│   │   ├── SessionManager           # 会话管理器接口
│   │   └── DefaultSessionManager    # 默认实现：会话创建、切换、消息观察
│   │
│   ├── personality/             # 人格模块
│   │   ├── PersonalityPromptBuilder # 个性化Prompt构建
│   │   ├── PersonalityProfileBuilder# 人格档案构建器
│   │   ├── PersonalityTemplates     # 人格模板
│   │   ├── RoleTemplates            # 角色模板
│   │   ├── BehaviorGuidelinesManager# 行为准则管理
│   │   ├── EmotionKeywordMapper     # 情感关键词映射
│   │   ├── SpeakingStyleGuide       # 说话风格指南
│   │   └── model/                   # 人格模型
│   │       ├── Personality          # 人格核心
│   │       ├── PersonalityProfile   # 人格档案
│   │       ├── PersonalityTrait     # 人格特质
│   │       ├── Background           # 背景故事
│   │       ├── EmotionalProfile     # 情感档案
│   │       ├── Interest             # 兴趣爱好
│   │       ├── Value                # 价值观
│   │       ├── Quirk                # 怪癖特点
│   │       ├── SpeechPatterns       # 语言模式
│   │       ├── BehaviorGuidelines   # 行为准则
│   │       └── ConversationExample  # 对话示例
│   │
│   ├── protocol/                # 协议模块
│   │   ├── MessageProtocol          # IPC消息协议
│   │   ├── MCPServerConfig          # MCP服务器配置
│   │   ├── MCPManager               # MCP管理器
│   │   ├── ChatCompletionRequest    # 聊天完成请求
│   │   ├── ChatCompletionResponse   # 聊天完成响应
│   │   └── ToolDefinition           # 工具定义
│   │
│   ├── response/                # 响应生成模块
│   │   ├── ResponseGenerator        # 响应生成器接口
│   │   ├── DefaultResponseGenerator # 默认实现：策略模式分发
│   │   ├── ToolExecutionHandler     # 工具执行处理器
│   │   ├── MessageBuilder           # 消息构建器
│   │   ├── ImageResponseGenerator   # 图片响应生成器
│   │   ├── ResponseModels           # 响应模型
│   │   │   ├── Response             # 响应密封类
│   │   │   ├── ResponseMetadata     # 响应元数据
│   │   │   ├── GenerationRequest    # 生成请求
│   │   │   ├── GenerationConstraints# 生成约束
│   │   │   └── ResponseToolCall     # 工具调用
│   │   └── strategy/               # 策略模式实现
│   │       ├── ResponseStrategy     # 策略接口
│   │       ├── ToolAwareStrategy    # 工具感知策略
│   │       ├── StrategyResult       # 策略执行结果
│   │       ├── ResponseStrategyFactory # 策略工厂
│   │       ├── ChatStrategy         # CHAT意图策略
│   │       ├── McpInvokeStrategy    # MCP_INVOKE意图策略
│   │       ├── DeviceControlStrategy# DEVICE_CONTROL意图策略
│   │       ├── ImageGenerateStrategy# IMAGE_GENERATE意图策略
│   │       ├── VoiceInputStrategy   # VOICE_INPUT意图策略
│   │       ├── SystemCommandStrategy# SYSTEM_COMMAND意图策略
│   │       ├── RoleSwitchStrategy   # ROLE_SWITCH意图策略
│   │       └── ModelSwitchStrategy  # MODEL_SWITCH意图策略
│   │
│   ├── role/                    # 角色管理模块
│   │   ├── RoleManager              # 角色管理器接口
│   │   ├── PersistentRoleManager    # 持久化角色管理器
│   │   ├── BotRole                  # 机器人角色模型
│   │   └── ModelConfig              # 模型配置
│   │
│   └── task/                    # 任务模块
│       ├── TaskRuleManager          # 任务规则管理
│       └── TaskExecutor             # 任务执行器
│
├── di/                          # Hilt 依赖注入模块
│   └── AppModule                   # 应用模块绑定
│
├── infra/                       # 基础设施层
│   ├── androidtool/             # Android工具集
│   │   ├── AndroidToolCenter        # 工具中心（单例）
│   │   ├── DeviceControlToolProvider# 设备控制工具提供者
│   │   ├── AppTool                 # 应用工具（安装、卸载、启动）
│   │   ├── DeviceTool              # 设备控制工具
│   │   ├── NetworkTool             # 网络工具（WiFi、流量、热点）
│   │   ├── SystemTool              # 系统工具（截图、弹窗、设置）
│   │   ├── MediaTool               # 媒体工具
│   │   ├── ContactTool             # 联系人工具
│   │   └── SecurityValidator       # 安全验证
│   │
│   ├── asr/                     # 语音识别 (ASR)
│   │   └── ASRService              # 豆包语音识别服务
│   │
│   ├── cache/                   # 缓存模块
│   │   ├── MemoryCache             # 内存缓存
│   │   └── ContactCache            # 联系人缓存
│   │
│   ├── image/                   # 图像生成服务
│   │   └── ImageGenerationService  # 图片生成服务
│   │
│   ├── llm/                     # LLM 连接器
│   │   ├── LLMConnector            # LLM接口
│   │   ├── LLMProviderFactory      # Provider工厂
│   │   ├── ChatCompletionRequest   # 请求模型
│   │   └── providers/              # 多Provider支持
│   │       ├── OpenAIProvider      # OpenAI GPT
│   │       ├── DoubaoProvider      # 豆包/火山引擎
│   │       ├── QwenProvider        # 阿里千问
│   │       ├── DeepSeekProvider    # DeepSeek
│   │       ├── AnthropicProvider   # Anthropic Claude
│   │       └── LocalProvider       # 本地Ollama/vLLM
│   │
│   ├── location/                # 位置服务
│   │   └── LocationService         # 位置服务
│   │
│   ├── logging/                 # 日志模块
│   │   ├── ChatLogger              # 聊天日志记录器
│   │   ├── HttpLogEntry            # HTTP日志条目
│   │   └── LogDatabase             # 日志数据库
│   │
│   ├── notification/            # 通知与提醒
│   │   ├── NotificationHelper       # 通知助手
│   │   ├── ReminderScheduler        # 提醒调度
│   │   ├── ReminderReceiver         # 提醒接收
│   │   └── BootReceiver             # 开机广播
│   │
│   ├── scheduler/               # 调度引擎
│   │   ├── EventBus                # 事件总线
│   │   ├── TriggerDispatcher       # 触发调度器
│   │   ├── TimeTriggerHandler      # 时间触发
│   │   └── LocationTriggerHandler  # 位置触发
│   │
│   ├── service/                 # 后台服务
│   │   └── ChatBackgroundService   # 聊天后台服务
│   │
│   ├── storage/                 # 持久化存储
│   │   ├── AppDatabase             # Room数据库
│   │   ├── MessageDao              # 消息DAO
│   │   ├── SessionDao              # 会话DAO
│   │   ├── KnowledgeGraphDatabase  # 知识图谱数据库
│   │   ├── PreferencesStorage      # 偏好设置
│   │   └── SecureStorage           # 安全存储（API Key等）
│   │
│   ├── realtime/               # 实时语音服务
│   │   ├── RealtimeVoiceService   # 实时语音服务接口
│   │   ├── DoubaoRealtimeVoiceService # 豆包实时语音实现
│   │   ├── RealtimeProtocol       # 实时语音协议
│   │   ├── RealtimeVoiceConfig    # 实时语音配置
│   │   └── RealtimeState          # 实时语音状态
│   │
│   ├── tts/                     # 语音合成 (TTS)
│   │   ├── TTSService              # TTS服务接口
│   │   └── DoubaoTTSService        # 豆包语音合成服务
│   │
│   └── worker/                  # 后台Worker
│       ├── ScheduleWorker          # 调度Worker
│       ├── TaskWorker              # 任务Worker
│       └── PhotoWorker             # 拍照Worker
│
└── ui/                          # UI层
    ├── calendar/                # 日历与提醒管理
    │   ├── ItineraryActivity       # 行程管理
    │   ├── AIDailyItineraryActivity # AI每日行程生成
    │   ├── ReminderManagementActivity # 提醒管理
    │   ├── ItineraryViewModel      # 行程ViewModel
    │   ├── CalendarMonthPagerAdapter # 日历月视图适配器
    │   ├── WheelTimePicker         # 滚轮时间选择器
    │   ├── DaysAdapter             # 日期适配器
    │   └── RoleSelectorDialog      # 角色选择对话框
    │
    ├── chat/                    # 聊天界面
    │   ├── ChatActivity            # 主聊天界面
    │   ├── ChatViewModel           # 聊天ViewModel（精简后）
    │   ├── ChatUiState             # 聊天UI状态
    │   ├── ChatUiEvent             # 聊天UI事件
    │   ├── ChatMessageAdapter       # 消息适配器
    │   ├── ChatUiMessage           # UI消息模型
    │   ├── LiveIslandView          # 灵动岛视图（iOS风格）
    │   ├── DeskPetView             # 桌面宠物视图
    │   ├── EmojiStickerAdapter     # 表情贴纸适配器
    │   ├── EmojiSticker            # 表情贴纸模型
    │   ├── VoiceRecordingOverlay   # 录音覆盖层
    │   ├── QuotedMessage           # 引用消息模型
    │   └── ToolCallInfo            # 工具调用信息
    │
    ├── voicecall/               # 实时语音通话
    │   └── VoiceCallActivity       # 语音通话界面（类似豆包打电话）
    │
    ├── components/              # 通用UI组件
    │   ├── VoiceRecordingOverlay   # 语音录制覆盖层（Compose）
    │   ├── CameraManager           # 相机管理器
    │   └── ViewExtensions          # 视图扩展（动画等）
    │
    ├── log/                     # 日志查看
    │   ├── MessageLogActivity      # 消息日志界面
    │   └── LogDetailFragment       # 日志详情
    │
    ├── mcp/                     # MCP管理界面
    │   ├── MCPManagerActivity      # MCP管理
    │   └── MCPServerConfigFragment # 服务器配置
    │
    ├── moments/                 # 朋友圈功能
    │   ├── MomentsActivity         # 朋友圈界面
    │   ├── PublishMomentsActivity  # 发布朋友圈
    │   ├── MomentsAdapter          # 朋友圈列表适配器
    │   ├── MomentsImageAdapter     # 图片适配器
    │   ├── CommentsAdapter         # 评论适配器
    │   ├── PublishMediaAdapter     # 发布媒体适配器
    │   └── MomentsModels           # 朋友圈数据模型
    │
    ├── official/                # 公众号聊天
    │   ├── OfficialAccountChatActivity # 公众号聊天界面
    │   ├── NewsService             # 新闻服务
    │   └── NewsData                # 新闻数据模型
    │
    ├── role/                    # 角色配置
    │   ├── RoleConfigActivity      # 角色配置界面
    │   └── RoleListAdapter         # 角色列表适配器
    │
    ├── settings/                # 设置页面
    │   ├── SettingsActivity        # 设置主界面
    │   ├── DeviceInfoActivity      # 设备信息
    │   ├── InstalledAppsActivity   # 已安装应用
    │   ├── InstalledAppAdapter     # 已安装应用适配器
    │   ├── ProviderAdapter         # LLM Provider适配器
    │   ├── EntityListFragment      # 知识图谱实体
    │   ├── FactListFragment        # 事实列表
    │   └── RelationListFragment    # 关系列表
    │
    ├── task/                    # 任务规则
    │   ├── TaskRuleListActivity    # 任务规则列表
    │   └── TaskRuleListAdapter     # 任务规则适配器
    │
    └── user/                    # 用户资料
        └── UserProfileActivity     # 用户资料界面
```

## 架构设计

### 整体架构

应用采用 **MVVM + Clean Architecture** 架构，分为三层：

```
┌─────────────────────────────────────────────────────────────┐
│                      UI Layer (Presentation)                 │
│  Activity / Fragment / ViewModel / Compose / ViewBinding    │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                     Core Layer (Domain)                      │
│  ChatCoordinator / SessionManager / MessageManager /         │
│  MediaManager / ResponseGenerator / IntentProcessor          │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                   Infra Layer (Data)                         │
│  LLMProvider / MCPManager / Database / Storage / Service     │
└─────────────────────────────────────────────────────────────┘
```

### 核心模块依赖关系

```
                    ChatViewModel (精简后)
                           │
                           ▼
                    ChatCoordinator (协调器)
                           │
          ┌────────────────┼────────────────┐
          │                │                │
          ▼                ▼                ▼
   SessionManager    MessageManager    MediaManager
          │                │                │
          └────────────────┼────────────────┘
                           │
                           ▼
                  ResponseGenerator
                           │
          ┌────────────────┼────────────────┐
          │                │                │
          ▼                ▼                ▼
     ChatStrategy   McpInvokeStrategy  DeviceControlStrategy
          │                │                │
          └────────────────┼────────────────┘
                           │
                           ▼
                    LLMProvider
```

### 策略模式 - 响应生成

响应生成模块使用策略模式处理不同意图类型：

```kotlin
interface ResponseStrategy {
    val supportedIntent: IntentType
    suspend fun generate(request: GenerationRequest): StrategyResult
}

// 策略实现
class ChatStrategy : ResponseStrategy         // CHAT 意图
class McpInvokeStrategy : ToolAwareStrategy   // MCP_INVOKE 意图
class DeviceControlStrategy : ToolAwareStrategy // DEVICE_CONTROL 意图
class ImageGenerateStrategy : ResponseStrategy  // IMAGE_GENERATE 意图
// ... 其他策略
```

### 多轮 Function Calling 流程

```
用户消息 → 意图识别 → MCP_INVOKE/DEVICE_CONTROL
                              │
                              ▼
                    LLM 返回 Tool Calls
                              │
                              ▼
                    执行工具 (MCP/Android)
                              │
                              ▼
                    工具结果 → LLM
                              │
                    ┌─────────┴─────────┐
                    │                   │
                    ▼                   ▼
              更多 Tool Calls      最终文本响应
              (递归执行)
```

## 核心功能

### AI 对话引擎
- 支持多种 LLM Provider（OpenAI、豆包、千问、DeepSeek、Anthropic、本地模型）
- Tool Calling / Function Calling 工具调用
- 多轮 Function Calling 递归执行
- 对话上下文窗口管理（滑动窗口记忆）
- 角色/Robot 切换
- 灵动岛状态显示（iOS 风格）
- 消息引用回复
- 图片消息发送与识别
- 表情贴纸发送

### 实时语音通话
- 类似豆包的打电话功能
- 豆包实时语音对话服务（WebSocket）
- 实时语音识别（ASR）与合成（TTS）
- 多种语音音色选择（VV、小荷、云舟、小天）
- 静音/免提控制
- 通话记录保存
- 用户打断 AI 回复

### 情感智能
- 28种细粒度情感分类
- 多标签情感检测
- 情感原因分析
- 中文语境感知（反讽、委婉表达）
- 情感调节策略推荐
- 表情贴纸与情感映射
- 共情响应生成
- Bot 情感状态管理
- 用户情感历史追踪

### MCP 协议支持
- MCP Server 配置与管理
- 工具调用与结果回传
- IPC 消息协议
- 多服务器管理

### 意图识别
- 基于规则 + LLM 的混合意图识别
- 8种意图类型自动分类
- 实体提取与情感分析
- 关键词匹配与正则模式

### 记忆系统
- 滑动窗口短期记忆
- 知识图谱长期记忆
- 实体、关系、事实管理
- 记忆片段存储与检索
- 记忆 API 客户端

### 任务与调度
- 时间触发任务
- 位置触发任务
- ICS 日历解析
- AI 行程规划生成
- 每日自动生成行程
- 事件总线与触发调度器

### 设备工具
- 应用管理（安装、卸载、启动）
- 系统工具（截图、弹窗、设置）
- 网络工具（WiFi、流量、热点）
- 设备控制（音量、屏幕、飞行模式）
- 安全授权与危险操作确认
- 工具注册与调用机制

### ASR / TTS
- 豆包语音识别
- 豆包语音合成
- 后台语音播放
- 实时语音转文字

### 朋友圈功能
- 朋友圈发布（图片、文字）
- 点赞与评论
- 图片九宫格展示

### 日志系统
- 完整请求/响应日志记录
- 多轮对话日志关联
- 日志查看界面
- 敏感信息脱敏

## 构建

```bash
# Debug 构建
./gradlew assembleDebug

# Release 构建
./gradlew assembleRelease
```

## 配置

### API Key 配置

在设置页面配置以下 API Key：
- LLM Provider API Key（OpenAI、豆包、千问、DeepSeek 等）
- 图片生成 API Key（可选）
- 语音服务 API Key（ASR/TTS，可选）
- 实时语音服务配置（App ID、Access Token）

### MCP Server 配置

支持配置多个 MCP Server：
- 服务器名称
- 服务器 URL
- 启用/禁用工具

### 角色配置

- 自定义角色名称、头像、Prompt
- 配置角色的语音音色
- 选择使用的模型

## 权限

应用需要以下权限：
- 网络访问
- 麦克风权限（语音输入、实时通话）
- 相机权限（拍照发送）
- 位置权限
- 存储权限
- 通知权限
- 辅助功能权限（设备控制）
- 联系人读取（可选）
- 日程读取（可选）

## 开发指南

### 添加新的意图类型

1. 在 `IntentType.kt` 添加新枚举值
2. 创建对应的 `XxxStrategy` 实现 `ResponseStrategy`
3. 在 `ResponseStrategyFactory` 注册策略
4. 在 `IntentProcessorFactory` 添加处理器（如需要）

### 添加新的 LLM Provider

1. 在 `infra/llm/LLMConnector.kt` 创建新的 Provider 类
2. 实现 `LLMConnector` 接口
3. 在 `LLMProviderFactory` 注册 Provider

### 添加新的设备工具

1. 在 `infra/androidtool/` 创建工具类
2. 在 `DeviceControlToolProvider` 注册工具定义
3. 在 `AndroidToolCenter` 添加调用方法

### 添加新的情感类型

1. 在 `EmotionType.kt` 添加新枚举值
2. 更新 `EmotionAnalyzer` 的分析逻辑
3. 在 `EmotionResponseStrategy` 添加对应策略

## 关键模块说明

### ChatCoordinator（聊天协调器）

核心协调模块，负责协调各 Manager 处理消息流程：
- 接收用户输入
- 调用意图识别
- 分发到对应的处理器
- 协调响应生成

### RealtimeVoiceService（实时语音服务）

基于 WebSocket 的实时语音对话服务：
- 建立与豆包实时语音服务的连接
- 发送/接收音频流
- 处理 ASR 结果
- 播放 TTS 音频

### EmotionAnalyzer（情感分析器）

基于 LLM 的情感分析模块：
- 分析用户消息的情感
- 支持多标签情感检测
- 识别情感原因

### KnowledgeGraphExtractor（知识图谱提取）

从对话中提取知识：
- 实体识别
- 关系抽取
- 事实存储

## 许可证

MIT License
