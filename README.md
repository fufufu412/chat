# ChatApp

一款基于 Android 的智能聊天应用，集成了多种 AI 能力、情感识别、MCP 协议支持、实时语音通话等功能。

## 功能亮点

- 🤖 **多模型支持**: OpenAI、豆包、千问、DeepSeek、Anthropic、本地模型
- 📞 **实时语音通话**: 类似豆包的打电话功能，支持实时语音对话
- 💭 **情感智能**: 28种细粒度情感分类，共情响应生成，行为状态机
- 🔧 **MCP 协议**: 支持 MCP Server 工具调用（含本地工具与远程服务器）
- 🧩 **MCP Apps**: WebView 内嵌交互式 HTML UI，类"小程序"体验，快捷方式网格，全屏模式
- 🧠 **智能记忆**: 滑动窗口短期记忆 + 知识图谱长期记忆
- 📅 **智能调度**: 时间/位置触发任务，AI 自动生成每日行程
- 🛠️ **设备控制**: 应用管理、系统工具、网络工具、定时提醒等
- 🎙️ **语音唤醒**: Sherpa 唤醒词检测，支持自定义唤醒词绑定角色
- 🎤 **VAD 语音活动检测**: 实时语音活动检测，支持打断功能
- 🎭 **虚拟形象**: 桌面宠物视图，行为表情系统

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
│   ├── agent/                    # Agent 执行体系
│   │   ├── BaseAgent              # Agent 抽象基类（生命周期、日志）
│   │   ├── model/
│   │   │   ├── AgentModels         # AgentInput/Output/ReActStep/AgentAction
│   │   │   ├── AgentConfig         # Agent 配置（最大步数、超时）
│   │   │   └── AgentCallback       # 回调接口（onThought/onAction/onObservation/onFinish）
│   │   ├── executor/
│   │   │   ├── ToolExecutorAgent   # 工具执行Agent抽象基类
│   │   │   ├── LocalToolAgent      # 本地工具Agent（设备控制、截图、定位）
│   │   │   ├── McpToolAgent        # MCP服务Agent
│   │   │   └── AgentRegistry       # Agent注册中心（管理+派发）
│   │   ├── react/
│   │   │   ├── ReActAgent          # ReAct推理Agent（Thought-Action-Observation循环）
│   │   │   └── ReActPromptBuilder  # ReAct Prompt构建器
│   │   └── skill/
│   │       ├── Skill               # 技能接口定义
│   │       └── SkillRegistry       # 技能注册中心（转换为ToolDefinition）
│   │
│   ├── chat/                    # 聊天协调模块
│   │   ├── ChatOrchestrator        # 聊天业务编排器（统一管理消息/会话/情绪）
│   │   ├── ChatCoordinator         # 聊天协调器接口
│   │   ├── DefaultChatCoordinator # 默认实现：协调各Manager处理消息流程
│   │   ├── ReActChatCoordinator    # ReAct协调器（意图分流：FastPath vs ReAct循环）
│   │   ├── IntentProcessorFactory # 意图处理器工厂
│   │   ├── IntentProcessor        # 意图处理器接口
│   │   ├── ChatIntentProcessor    # CHAT意图处理器（含情感分析、行为状态管理）
│   │   └── NonChatIntentProcessor # 非CHAT意图处理器
│   │
│   ├── emotion/                 # 情感分析模块
│   │   ├── analyzer/
│   │   │   ├── EmotionAnalyzer       # LLM驱动的情感分析（已迁移到Prompt Runtime）
│   │   │   └── EmotionContextBuilder # 情感上下文构建
│   │   ├── behavior/
│   │   │   ├── BehaviorStateMachine  # 行为状态机（非对称阻尼机制）
│   │   │   ├── BehaviorTemplate      # 行为模板（基于人格特质动态生成）
│   │   │   ├── BehaviorParams        # 行为参数（连续值）
│   │   │   ├── BehaviorParamsCalculator # 参数计算器
│   │   │   ├── BotBehaviorState      # 行为状态枚举
│   │   │   └── BehaviorTransitionRules # 状态转换规则
│   │   ├── manager/
│   │   │   ├── BotEmotionManager     # Bot情感状态管理
│   │   │   ├── BotEmotionHistory     # Bot情感历史
│   │   │   ├── UserEmotionHistory    # 用户情感历史
│   │   │   └── EmpathyModule        # 共情模块
│   │   ├── model/
│   │   │   ├── EmotionType           # 28种细粒度情感分类
│   │   │   ├── EmotionResult         # 情感分析结果
│   │   │   ├── BotEmotionState       # Bot情感状态
│   │   │   ├── BotMood               # Bot情绪模型
│   │   │   └── UserEmotionState      # 用户情感状态
│   │   ├── sticker/
│   │   │   ├── StickerEmotionMapping # 表情与情感映射
│   │   │   └── StickerSelector       # 贴纸选择器
│   │   └── strategy/
│   │       ├── EmotionResponseStrategy # 情感响应策略
│   │       └── RegulationStrategy      # 情感调节策略
│   │
│   ├── intent/                  # 意图识别模块
│   │   ├── IntentType               # 意图类型枚举（CHAT/IMAGE_GENERATE/VOICE_INPUT/SYSTEM_COMMAND/TOOL_CALL/ROLE_SWITCH/MODEL_SWITCH/UNKNOWN）
│   │   ├── IntentRecognizer         # 基于正则匹配的轻量级意图识别器
│   │   ├── IntentLLMRecognizer      # 基于LLM的意图识别
│   │   └── model/
│   │       ├── Entity               # 实体数据结构（type/value/confidence）
│   │       ├── IntentResult         # 识别结果（intent/entities/sentiment/confidence）
│   │       └── UserInput            # 用户输入封装（text/audio/image/sessionId）
│   │
│   ├── prompt/                  # Prompt Runtime 模块
│   │   ├── PromptRuntime            # Prompt运行时门面（统一入口）
│   │   ├── PromptTemplate           # 模板数据模型
│   │   ├── PromptTemplateLoader     # 模板加载器（assets/prompts/）
│   │   ├── PromptTemplateEngine     # 模板渲染引擎
│   │   ├── PromptVariableResolver   # 变量解析器
│   │   ├── PromptRenderCache        # 会话级渲染缓存
│   │   ├── PromptCategory           # 模板分类枚举
│   │   └── RenderResult             # 渲染结果模型
│   │
│   ├── memory/                  # 记忆模块
│   │   ├── ChatMemory               # 滑动窗口对话记忆
│   │   ├── SlidingWindowMemory      # 滑动窗口记忆实现
│   │   ├── ContextManager           # 上下文管理器（含知识图谱检索）
│   │   ├── MemoryApiClient          # 记忆API客户端
│   │   ├── KnowledgeGraphExtractor   # 知识图谱提取
│   │   └── model/                   # 记忆模型
│   │       ├── MemoryFragment       # 记忆片段
│   │       ├── AddMemoryModels      # 添加记忆模型
│   │       └── SearchModels         # 搜索模型
│   │
│   ├── message/                 # 消息管理模块
│   │   ├── MessageManager           # 消息管理器接口
│   │   ├── DefaultMessageManager    # 默认实现：消息持久化、格式转换
│   │   ├── MessageContextBuilder     # 消息上下文构建器接口
│   │   └── DefaultMessageContextBuilder # 默认实现
│   │
│   ├── mcp/                    # MCP 控制器模块
│   │   └── MCPController            # MCP 调用控制器（本地工具调用入口）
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
│   │   ├── PersonalityPromptBuilder  # 个性化Prompt构建
│   │   ├── PersonalityProfileBuilder # 人格档案构建器
│   │   ├── PersonalityParser        # 人格解析器
│   │   ├── PersonalityExamples      # 对话示例管理
│   │   ├── RolePersonalityConfig    # 角色人格配置
│   │   ├── RoleTemplates            # 角色模板
│   │   ├── TraitDescriptor          # 特质描述符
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
│   │       ├── BehaviorGuidelines    # 行为准则
│   │       └── ConversationExample  # 对话示例
│   │
│   ├── protocol/                # 协议模块
│   │   ├── MessageProtocol          # IPC消息协议
│   │   ├── MCPServerConfig          # MCP服务器配置
│   │   ├── MCPManager               # MCP管理器（支持本地/远程工具）
│   │   ├── MCPModels                # MCP数据模型
│   │   ├── MCPTransport             # MCP传输层
│   │   ├── MCPUtils                  # MCP工具类
│   │   ├── ChatCompletionRequest    # 聊天完成请求
│   │   ├── ToolDefinition           # 工具定义
│   │   └── mcpapps/                # MCP Apps 子系统
│   │       ├── MCPAppsBridge         # JavaScript Bridge（JSON-RPC 2.0）
│   │       ├── MCPAppsConfig         # WebView 安全配置 + JS Runtime 注入
│   │       ├── MCPAppsMessage        # JSON-RPC 消息数据模型
│   │       ├── MCPAppsRenderer       # WebView 渲染管理器（内嵌/全屏）
│   │       └── MCPAppsUICache        # LRU UI 资源缓存 (8MB, 10min TTL)
│   │
│   ├── response/                # 响应生成模块
│   │   ├── ResponseModels           # 响应数据模型（Response/ResponseMetadata/ResponseToolCall）
│   │   ├── GenerationRequest        # 生成请求（intent/context/role/tools/emotionState等）
│   │   ├── LocationInfo             # 位置信息
│   │   ├── DefaultResponseGenerator # 默认实现：策略模式分发 + 多轮工具调用日志
│   │   ├── MessageBuilder           # 消息构建器（多模态消息/引用格式处理）
│   │   ├── ToolExecutionHandler    # 工具执行处理器（递归执行直到无工具调用）
│   │   ├── ImageResponseGenerator   # 图片响应生成器
│   │   ├── ImagePromptEnhancer      # 图片提示词增强
│   │   ├── ReferenceImageConfig     # 参考图配置
│   │   └── strategy/               # 策略模式实现
│   │       ├── ResponseStrategy     # 策略接口
│   │       ├── ToolAwareStrategy    # 工具感知策略接口
│   │       ├── StrategyResult       # 策略执行结果
│   │       ├── ResponseStrategyFactory # 策略工厂
│   │       ├── ChatStrategy         # CHAT意图策略
│   │       ├── ImageGenerateStrategy # IMAGE生成意图策略
│   │       ├── VoiceInputStrategy   # 语音输入策略
│   │       ├── SystemCommandStrategy # 系统命令策略
│   │       ├── RoleSwitchStrategy   # 角色切换策略
│   │       └── ModelSwitchStrategy  # 模型切换策略
│   │
│   ├── role/                    # 角色管理模块
│   │   ├── RoleManager             # 角色管理器接口
│   │   ├── PersistentRoleManager   # 持久化角色管理器
│   │   ├── BotRole                 # 机器人角色模型
│   │   ├── ModelConfig             # 模型配置
│   │   ├── SkillRouter             # 技能路由
│   │   └── SpeakingStyle           # 说话风格
│   │
│   ├── task/                    # 任务模块
│   │   ├── TaskRuleManager         # 任务规则管理
│   │   └── DefaultTaskRuleManager  # 默认实现
│   │
│   └── wakeword/                # 唤醒词模块
│       ├── WakeWordConfig         # 唤醒词配置
│       └── PresetKeyword          # 预设唤醒词
│
├── di/                          # Hilt 依赖注入模块
│   ├── AppModule                # 应用核心模块绑定
│   ├── PromptModule              # Prompt Runtime 模块
│   └── SchedulerModule          # 调度引擎模块
│
├── infra/                       # 基础设施层
│   ├── asr/                     # 语音识别 (ASR)
│   │   ├── ASRService             # ASR服务接口
│   │   ├── DoubaoASRService        # 豆包语音识别
│   │   └── AndroidASRService       # Android系统ASR
│   │
│   ├── cache/                   # 缓存模块
│   │   ├── MemoryCache            # 内存缓存
│   │   ├── BitmapCache            # 图片缓存
│   │   ├── FileDiskCache          # 文件磁盘缓存
│   │   ├── ContactCache           # 联系人缓存
│   │   └── LocationCache          # 位置缓存
│   │
│   ├── image/                   # 图像生成服务
│   │   └── DoubaoImageService     # 豆包图片生成服务
│   │
│   ├── llm/                     # LLM 连接器
│   │   ├── LLMConnector           # LLM接口
│   │   ├── LLMProviderFactory     # Provider工厂
│   │   ├── DefaultLLMConnector    # 默认实现
│   │   └── providers/             # 多Provider支持
│   │       ├── OpenAIProvider     # OpenAI GPT
│   │       ├── DoubaoProvider      # 豆包/火山引擎
│   │       ├── QwenProvider        # 阿里千问
│   │       ├── DeepSeekProvider   # DeepSeek
│   │       ├── AnthropicProvider  # Anthropic Claude
│   │       └── LocalProvider       # 本地Ollama/vLLM
│   │
│   ├── localtool/               # 本地工具集（Android工具）
│   │   ├── anno/                    # 注解定义
│   │   │   ├── ToolParam             # 工具参数注解
│   │   │   └── DangerousOp           # 危险操作注解
│   │   ├── core/                    # 核心实现
│   │   │   ├── LocalToolCenter        # 工具中心（统一入口）
│   │   │   ├── LocalToolProvider      # 工具提供者接口
│   │   │   ├── ToolInvoker            # 工具调用器（支持suspend函数）
│   │   │   ├── cache/                 # 方法缓存
│   │   │   │   └── MethodCacheRegistry # 反射方法缓存
│   │   │   └── registry/              # 工具注册
│   │   │       └── LocalToolRegistry   # 工具注册表
│   │   ├── security/                # 安全验证
│   │   │   ├── SecurityValidator      # 参数安全验证
│   │   │   ├── ToolAuthorization      # 工具授权管理
│   │   │   └── DangerousOperation     # 危险操作枚举
│   │   └── tools/                   # 具体工具实现
│   │       ├── AppTool                # 应用工具（安装、卸载、启动）
│   │       ├── DeviceTool             # 设备控制工具
│   │       ├── NetworkTool            # 网络工具（WiFi、流量、热点）
│   │       ├── SystemTool             # 系统工具（截图、弹窗、设置）
│   │       ├── ScheduleTool           # 定时工具（提醒、闹钟）
│   │       └── NewsTool               # 新闻工具（获取最新新闻）
│   │
│   ├── location/                # 位置服务
│   │   └── LocationManager        # 位置服务
│   │
│   ├── logging/                 # 日志模块
│   │   └── ChatLogger             # 聊天日志记录器
│   │
│   ├── notification/            # 通知与提醒
│   │   ├── NotificationHelper      # 通知助手
│   │   ├── ReminderScheduler      # 提醒调度
│   │   ├── ReminderReceiver       # 提醒接收
│   │   ├── TaskTriggerReceiver    # 任务触发接收
│   │   └── BootReceiver           # 开机广播
│   │
│   ├── scheduler/               # 调度引擎
│   │   ├── EventEngine            # 事件驱动引擎入口
│   │   ├── EventBus                # 事件总线
│   │   ├── TriggerDispatcher       # 触发调度器
│   │   ├── TimeTriggerHandler      # 时间触发处理器
│   │   ├── LocationTriggerHandler  # 位置触发处理器
│   │   ├── ItineraryParser        # 行程解析器
│   │   ├── IcsParser              # ICS日历解析
│   │   ├── ScheduleValidator      # 行程校验器
│   │   ├── AIAgentItineraryGenerator # AI自动生成行程
│   │   ├── DailyItineraryScheduler # 每日行程调度
│   │   ├── ItineraryTaskExecutor  # 行程任务执行器
│   │   ├── PhotoPromptBuilder     # 拍照提示词构建
│   │   ├── PhotoWorker            # 拍照Worker
│   │   ├── ItineraryDao           # 行程数据库访问
│   │   └── model/                 # 调度数据模型
│   │       ├── Trigger            # 触发器
│   │       ├── Action             # 执行动作
│   │       ├── ScheduleItem       # 日程项
│   │       └── Events             # 事件定义
│   │
│   ├── security/                # 安全检测模块
│   │   └── HookDetector             # Hook 检测（Xposed、Frida 等）
│   │
│   ├── service/                 # 后台服务
│   │   ├── ChatBackgroundService  # 聊天后台服务
│   │   ├── VoiceAssistantService  # 语音助手服务（唤醒词监听）
│   │   ├── ScreenCaptureService   # 屏幕捕获服务
│   │   ├── BackgroundTaskExecutor # 后台任务执行器（安全执行异步任务）
│   │   └── ServiceManager         # 服务管理器
│   │
│   ├── realtime/               # 实时语音服务
│   │   ├── RealtimeVoiceService   # 实时语音服务接口
│   │   ├── DoubaoRealtimeVoiceService # 豆包实时语音实现
│   │   ├── RealtimeProtocol       # 实时语音协议
│   │   └── RealtimeVoiceConfig    # 实时语音配置
│   │
│   ├── speaker/                 # 说话人识别服务
│   │   ├── SpeakerService         # 说话人识别接口
│   │   └── SherpaSpeakerService   # Sherpa说话人识别实现
│   │
│   ├── storage/                 # 持久化存储
│   │   ├── ChatDatabase           # Room数据库
│   │   ├── MessageDao             # 消息DAO
│   │   ├── SessionDao             # 会话DAO
│   │   ├── RoleDao                # 角色DAO
│   │   ├── TaskRuleDao            # 任务规则DAO
│   │   ├── KnowledgeGraphDatabase # 知识图谱数据库
│   │   ├── KnowledgeGraphEntity   # 知识图谱实体
│   │   ├── KnowledgeGraphDao      # 知识图谱DAO
│   │   ├── KnowledgeEntityDao     # 实体DAO
│   │   ├── KnowledgeRelationDao    # 关系DAO
│   │   ├── KnowledgeEventDao      # 事件DAO
│   │   ├── KnowledgeFactDao       # 事实DAO
│   │   ├── KgSessionMetaDao       # 会话元数据DAO
│   │   ├── EmbeddingDao           # 向量嵌入DAO
│   │   ├── EntityAliasDao        # 实体别名DAO
│   │   ├── EntityTagDao          # 实体标签DAO
│   │   ├── ItineraryDao          # 行程DAO
│   │   ├── CalendarEventDao      # 日历事件DAO
│   │   ├── ConversationExampleDao # 对话示例DAO
│   │   ├── PreferencesStorage    # 偏好设置
│   │   ├── SecureStorage          # 安全存储（API Key等）
│   │   └── SecureBytes             # 安全字节处理（内存加密）
│   │
│   ├── tts/                     # 语音合成 (TTS)
│   │   ├── TTSService             # TTS服务接口
│   │   ├── DoubaoTTSService       # 豆包语音合成服务
│   │   ├── TtsEmotionMapper       # 情感-音色映射
│   │   └── TTSAudioRecorder       # TTS 音频录制器
│   │
│   ├── utils/                   # 工具类
│   │   └── SecureLog              # 安全日志（敏感信息脱敏）
│   │
│   ├── vad/                     # 语音活动检测 (VAD)
│   │   ├── VadService             # VAD服务接口
│   │   └── SherpaVadService       # Sherpa VAD实现
│   │
│   ├── wakeword/                # 唤醒词服务
│   │   ├── WakeWordService        # 唤醒词服务接口
│   │   ├── SherpaWakeWordService  # Sherpa唤醒词实现
│   │   └── SherpaModelManager     # 模型管理
│   │
│   └── worker/                  # 后台Worker
│       ├── ScheduleWorker         # 调度Worker
│       ├── TaskWorker             # 任务Worker
│       ├── PhotoWorker            # 拍照Worker
│       └── DailyItineraryGeneratorWorker # 每日行程生成Worker
│
└── ui/                          # UI层
    ├── aiitinerary/             # AI每日行程生成
    │   └── AIDailyItineraryActivity # AI每日行程管理界面
    │
    ├── calendar/                # 日历与提醒管理
    │   ├── CalendarActivity       # 日历主界面
    │   ├── ReminderManagementActivity # 提醒管理
    │   ├── adapter/               # 适配器子目录
    │   │   ├── CalendarMonthPagerAdapter # 月份滑动适配器
    │   │   ├── DaysAdapter        # 日期网格适配器
    │   │   └── ReminderListAdapter # 提醒列表适配器
    │   ├── model/                 # 数据模型子目录
    │   │   └── DayItem            # 日期数据模型
    │   └── widget/                # 自定义组件子目录
    │       └── WheelTimePicker   # 滚轮时间选择器
    │
    ├── chat/                    # 聊天界面
    │   ├── ChatActivity           # 主聊天界面
    │   ├── ChatViewModel          # 聊天ViewModel
    │   ├── ChatUiState            # 聊天UI状态
    │   ├── ChatUiEvent            # 聊天UI事件
    │   ├── adapter/               # 适配器子目录
    │   │   ├── ChatMessageAdapter # 消息适配器（多类型支持）
    │   │   ├── EmojiStickerAdapter # 表情包适配器
    │   │   └── ImagePreviewAdapter # 图片预览适配器
    │   ├── emoji/                 # 表情贴纸子目录
    │   │   └── EmojiSticker       # 表情包数据模型与加载器
    │   ├── player/                # 音频播放子目录
    │   │   └── AudioPlayerController # 音频播放控制器（语音消息）
    │   └── widget/                # 自定义组件子目录
    │       └── LiveIslandView    # 灵动岛视图
    │
    ├── components/              # 通用UI组件
    │   ├── ModernDialogHelper     # 现代化弹窗工具类
    │   ├── MCPAppFullscreenDialog # MCP App 全屏对话框（骨架屏+WebView）
    │   ├── RoleSelectorDialog    # 角色选择器弹窗
    │   ├── AuthDialogHelper       # 授权对话框助手
    │   ├── CameraManager          # 相机管理器
    │   ├── VoiceRecordingOverlay  # 语音录制浮层（Compose）
    │   └── ViewExtensions         # 视图动画扩展
    │
    ├── dialog/                  # 对话框组件
    │   └── PermissionRequestDialog # 权限请求对话框
    │
    ├── floating/                 # 悬浮窗聊天（完整功能模块）
    │   ├── FloatingChatManager   # 悬浮窗生命周期与消息处理
    │   ├── FloatingAIPanelManager # AI执行面板（终端风格）
    │   ├── FloatingChatUiState    # UI状态
    │   ├── SidebarManager         # 侧边栏管理
    │   ├── MinimizedViewManager   # 最小化视图（头像气泡）
    │   ├── VoiceInputManager      # 语音输入管理
    │   ├── ScreenShareManager     # 屏幕共享管理
    │   ├── ImagePickerManager     # 图片选择管理
    │   ├── TimelineItem           # 时间线项数据模型
    │   ├── adapter/               # 适配器子目录
    │   │   ├── TimelineAdapter    # 时间线适配器
    │   │   └── SidebarAdapter     # 侧边栏适配器
    │   ├── animation/             # 动画子目录
    │   │   └── FloatingChatAnimations # 悬浮窗动画工具
    │   ├── auth/                  # 权限授权子目录
    │   │   ├── ScreenCaptureAuthActivity # 屏幕捕获授权
    │   │   └── DeviceControlAuthActivity # 设备控制授权
    │   ├── model/                 # 数据模型子目录
    │   │   └── FloatingChatUiState # 悬浮窗UI状态
    │   └── submanagers/           # 子管理器
    │       ├── VoiceSubManager     # 语音子管理器
    │       ├── ScreenShareSubManager # 屏幕共享子管理器
    │       ├── MinimizedSubManager  # 最小化子管理器
    │       ├── DragSubManager       # 拖拽子管理器
    │       ├── TimelineSubManager   # 时间线子管理器
    │       ├── AnimationSubManager  # 动画子管理器
    │       └── ImagePickerSubManager # 图片选择子管理器
    │
    ├── itinerary/                # 行程管理（独立界面）
    │   ├── ItineraryActivity      # 行程管理主界面（支持文本/文件/历史三种模式）
    │   ├── ItineraryViewModel     # 行程ViewModel
    │   ├── adapter/               # 适配器子目录
    │   │   └── ItineraryAdapter   # 行程列表适配器
    │   └── fragment/              # Fragment子目录
    │       └── ItineraryListFragment # 行程列表Fragment
    │
    ├── log/                     # 日志查看
    │   ├── MessageLogActivity     # 消息日志界面
    │   ├── LogPagerAdapter        # 日志分页适配器
    │   ├── LogContentFragment     # 日志内容Fragment
    │   └── ToolCallsFragment     # 工具调用日志Fragment
    │
    ├── mcp/                     # MCP管理界面
    │   └── MCPManagerActivity     # MCP管理
    │
    ├── moments/                 # 朋友圈功能
    │   ├── MomentsActivity        # 朋友圈界面
    │   ├── PublishMomentsActivity # 发布朋友圈
    │   ├── MomentsAdapter         # 朋友圈列表适配器
    │   ├── MomentsImageAdapter    # 图片适配器
    │   ├── PublishMediaAdapter   # 发布媒体适配器
    │   ├── PublishMediaGridAdapter # 九宫格适配器
    │   ├── PublishMediaListAdapter # 列表适配器
    │   ├── CommentsAdapter        # 评论适配器
    │   └── MomentsModels         # 朋友圈数据模型
    │
    ├── official/                # 公众号功能（按类型分组）
    │   ├── fitness/              # 运动健康公众号
    │   │   ├── FitnessAccountChatActivity # 运动健康聊天界面
    │   │   ├── FitnessService     # 运动数据服务（步数传感器）
    │   │   ├── FitnessData        # 运动数据结构
    │   │   ├── components/        # UI组件
    │   │   │   ├── HealthDashboard # 健康仪表板
    │   │   │   ├── TodayStepsCard  # 今日步数卡片
    │   │   │   ├── HealthAdviceCard # 健康建议卡片
    │   │   │   └── LoadingPermissionView # 加载与权限视图
    │   │   └── theme/             # 主题配置
    │   │       ├── FitnessTheme    # 健身主题配色
    │   │       └── FitnessTypography # 健身字体样式
    │   └── news/                 # 新闻公众号
    │       ├── OfficialAccountChatActivity # 新闻聊天界面
    │       ├── NewsService        # 新闻服务
    │       ├── components/        # UI组件
    │       │   ├── NewsCard        # 新闻卡片
    │       │   ├── CategoryCard    # 分类卡片
    │       │   └── NewsDashboard   # 新闻仪表板
    │       └── theme/             # 主题配置
    │           ├── NewsTheme       # 新闻主题配色
    │           └── NewsTypography  # 新闻字体样式
    │
    ├── role/                    # 角色配置（按功能分组）
    │   ├── RoleConfigActivity     # 角色配置主界面
    │   ├── common/               # 公共组件
    │   │   ├── ContactListItem   # 联系人列表项模型
    │   │   ├── ContactsAdapter    # 联系人列表适配器
    │   │   └── SidebarView        # 侧边栏快速索引视图
    │   ├── config/               # 配置相关
    │   │   └── RolePersonalityConfigActivity # 角色人格配置（底部弹窗）
    │   │   └── ReferenceImageAdapter # 参考图适配器
    │   └── tab/                  # Tab页面
    │       ├── ContactsFragment   # 联系人Tab
    │       ├── MeFragment         # "我" Tab
    │       ├── MessageFragment    # 消息Tab
    │       ├── MessageListFragment # 消息列表Fragment
    │       ├── MomentsFragment    # 朋友圈Tab
    │       ├── MCPAppLauncherFragment # MCP小程序快捷方式Tab
    │       ├── MCPAppShortcut      # 小程序快捷方式数据模型
    │       ├── MCPAppShortcutAdapter # 小程序快捷方式适配器
    │       └── MCPAppShortcutRepo  # 小程序快捷方式持久化
    │
    ├── settings/                # 设置页面（按功能分组）
    │   ├── SettingsActivity       # 设置主界面
    │   ├── device/               # 设备相关
    │   │   ├── DeviceInfoActivity # 设备信息
    │   │   ├── InstalledAppsActivity # 已安装应用
    │   │   └── InstalledAppAdapter   # 应用列表适配器
    │   └── helpers/              # 设置辅助类
    │       ├── ProviderAdapter    # AI Provider适配器
    │       ├── VoiceConfigHelper  # 语音配置管理
    │       ├── ModelConfigHelper   # 模型配置管理
    │       ├── DataManagementHelper # 数据管理
    │       └── SettingsHelper     # 其他设置
    │
    ├── speaker/                 # 说话人管理
    │   ├── SpeakerRegistrationActivity # 说话人注册
    │   └── SpeakerAdapter        # 说话人适配器
    │
    ├── splash/                  # 启动页
    │   ├── SplashActivity         # 启动页（初始化所有服务）
    │   └── initializer/           # 初始化器子目录
    │       ├── AppInitializer      # 应用初始化器（联系人、表情贴纸等）
    │       ├── MCPInitializer      # MCP 服务初始化
    │       ├── LocationInitializer # 位置服务初始化
    │       ├── MemoryPreloader     # 记忆预加载器
    │       ├── PermissionHandler   # 权限处理器
    │       └── InitStateHub        # 初始化状态中心（状态管理）
    │
    ├── task/                    # 任务规则
    │   ├── TaskRuleListActivity   # 任务规则列表
    │   └── TaskRuleListAdapter    # 任务规则适配器
    │
    ├── user/                    # 用户资料
    │   └── UserProfileActivity    # 用户资料界面
    │
    ├── voicecall/               # 语音通话
    │   ├── VoiceCallActivity      # 语音通话界面
    │   └── VoiceCallViewModel     # 语音通话ViewModel
    │
    ├── wakeword/                # 唤醒词管理
    │   ├── WakeWordManageActivity # 唤醒词管理主界面
    │   ├── WakeWordFloatingManager # 悬浮窗唤醒词管理
    │   └── adapter/              # 适配器子目录
    │       └── WakeWordListAdapter # 唤醒词列表适配器
    │
    └── widget/                  # 自定义组件
        └── MikuOrbView           # 虚拟形象/桌面宠物视图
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
│  EmotionAnalyzer / BehaviorStateMachine / PromptRuntime       │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                   Infra Layer (Data)                         │
│  LLMProvider / MCPManager / Database / Storage / Service     │
│  LocalToolCenter / WakeWordService / RealtimeVoiceService    │
└─────────────────────────────────────────────────────────────┘
```

### 核心模块依赖关系

```
                    ChatViewModel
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
     ChatStrategy   ImageGenerateStrategy  VoiceInputStrategy
          │                │                │
          └────────────────┼────────────────┘
                           │
                           ▼
                    LLMProvider
```

### Agent 执行体系架构

ReActAgent 通过 Thought-Action-Observation 循环实现复杂任务处理：

```
用户消息
    │
    ▼
ReActChatCoordinator（路由判断）
    │
    ├─→ FastPath：CHAT + 高confidence → DefaultResponseGenerator
    │
    └─→ ReAct循环：ReActAgent
              │
              ▼
         Thought（LLM推理）
              │
              ▼
         Action（派发给Agent）
              │
    ┌─────────┼─────────┐
    ▼         ▼         ▼
LocalToolAgent McpToolAgent Skill执行
    │         │         │
    └─────────┼─────────┘
              ▼
       Observation（结果观察）
              │
              ▼
         循环直到Finish或达到最大步数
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

### 行为状态机架构

情感系统包含行为状态机（BehaviorStateMachine），用于动态计算 Bot 的行为参数：

```
用户消息
    │
    ▼
EmotionAnalyzer.analyzeUserInput()
    │
    ▼
BotEmotionManager.updateOnUserMessage() → BotEmotionState
    │
    ▼
BehaviorStateMachine.updateParams()
    │
    ├─→ 非对称阻尼计算
    │   - 负面触发（生气）：快 (ACTIVATION_FACTOR=0.7)
    │   - 情绪恢复（安抚）：慢 (RECOVERY_FACTOR=0.25)
    │
    ▼
BehaviorParams（连续参数）
    ├─ warmth（热情度）
    ├─ coldness（冷淡度）
    ├─ playfulness（活泼度）
    ├─ melancholy（忧郁度）
    ├─ proactiveness（主动性）
    ├─ vulnerability（脆弱性）
    ├─ emojiFrequency（表情频率）
    ├─ responseDelayMs（回复延迟）
    └─ behaviorDescription（行为描述）
```

**状态转换规则**：
- 被骂 → 立刻生气（跳变，快）
- 被安抚 → 慢慢恢复（渐变，慢）
- 持续负面 → 进入 MELANCHOLY 状态
- 严重负面 → 进入 COLD_DISTANT 状态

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

### 语音唤醒与 VAD
- Sherpa 唤醒词检测模型
- 自定义唤醒词（绑定角色、选择音色、调整灵敏度）
- 语音活动检测（VAD）支持打断
- 说话人识别（Speaker Verification）
- 悬浮窗式唤醒词管理界面

### 情感智能
- 28种细粒度情感分类
- 多标签情感检测
- 情感原因分析
- 中文语境感知（反讽、委婉表达）
- 情感调节策略推荐
- 表情贴纸与情感映射
- 共情响应生成
- Bot 情感状态管理（自动时间衰减）
- 用户情感历史追踪
- **行为状态机**：非对称阻尼机制，动态计算行为参数

### MCP 协议支持

- MCP Server 配置与管理（HTTP Streamable / HTTP SSE / STDIO）
- 本地工具注册（LocalToolCenter）
- 远程服务器连接与工具调用
- 工具启用/禁用管理
- 分页工具列表获取
- 自动重连机制（5s 延迟，最多 3 次）

#### 传输协议

应用支持两种 MCP 传输协议，自动根据服务端能力协商：

| 传输类型 | 规范版本 | 说明 |
|---------|---------|------|
| HTTP Streamable | 2025-03-26 | 单一端点，`Mcp-Session-Id` header，POST 请求 + 可选 SSE 流 |
| HTTP SSE | 2024-11-05 | GET SSE 端点发现 + POST 到发现端点 |
| STDIO | — | 标准输入输出（本地子进程） |

#### MCP 工具执行流程

```
用户消息 → 意图识别 → LLM 返回 Tool Calls
                        │
                        ▼
              执行工具 (并行/串行)
                        │
          ┌─────────────┼─────────────┐
          ▼             ▼             ▼
    Remote MCP     Local Tool     MCP App
    (HTTP调用)     (反射调用)      (WebView)
          │             │             │
          └─────────────┼─────────────┘
                        ▼
              工具结果 → LLM (递归，最大 5 轮)
                        │
          ┌─────────────┴─────────────┐
          ▼                           ▼
    更多 Tool Calls              最终文本响应
    (递归执行)
```

### MCP Apps 子系统 (WebView 内嵌 UI)

MCP Apps 是本应用的核心创新功能之一，允许 MCP 服务端返回交互式 HTML UI，在 Android 端通过 WebView 内嵌渲染，实现类似"小程序"的用户体验。

#### 架构总览

```
┌──────────────────────────────────────────────────────────────────────┐
│                        MCP Apps 子系统架构                            │
├──────────────────────────────────────────────────────────────────────┤
│                                                                      │
│  ┌──────────────────┐        ┌──────────────────────────────────┐   │
│  │  ChatActivity    │        │  MCPAppFullscreenDialog          │   │
│  │  (内嵌气泡显示)   │ ────→ │  (全屏独立显示)                   │   │
│  └────────┬─────────┘        └────────────────┬─────────────────┘   │
│           │                                    │                     │
│           ▼                                    ▼                     │
│  ┌────────────────────────────────────────────────────────────────┐  │
│  │                    MCPAppsRenderer (渲染管理器)                 │  │
│  │  - WebView 生命周期管理 (最多 MAX_ACTIVE_WEBVIEWS=2)           │  │
│  │  - 内嵌/全屏 两种渲染模式                                       │  │
│  │  - 多实例支持 (按 instanceId 隔离)                              │  │
│  │  - 工具结果通知转发 (tool-input / tool-result)                  │  │
│  │  - 内存压力管理 (释放不活跃 WebView)                            │  │
│  └────────────┬───────────────────────────────────────────────────┘  │
│               │                                                      │
│     ┌─────────┼─────────┐                                           │
│     ▼         ▼         ▼                                           │
│  ┌──────┐ ┌──────┐ ┌──────────┐                                     │
│  │Bridge│ │Config│ │UICache   │                                     │
│  │JSON- │ │CSP   │ │LRU 8MB  │                                     │
│  │RPC   │ │安全  │ │10min TTL│                                     │
│  └──┬───┘ └──────┘ └──────────┘                                     │
│     │                                                               │
│     ▼                                                               │
│  ┌──────────────────────────────────────────────┐                   │
│  │           MCPManager (协议层)                 │                   │
│  │  - connectServer / invokeTool                 │                   │
│  │  - fetchUIResource / refreshUIResource        │                   │
│  │  - 连接状态管理 / 自动重连                     │                   │
│  └──────────────────────────────────────────────┘                   │
│                                                                      │
└──────────────────────────────────────────────────────────────────────┘
```

#### 通信协议 (JSON-RPC 2.0)

WebView 内的 JavaScript 应用通过 JSON-RPC 2.0 协议与 Kotlin 原生层通信，`MCPAppsBridge` 作为桥接层处理所有请求。

**Guest → Host (App 调用 Kotlin)**

| 方法 | 说明 |
|------|------|
| `ui/initialize` | SDK 初始化，Host 返回能力声明和上下文信息 |
| `tools/call` | App 内调用 MCP 工具 |
| `ui/message` | App 发送自定义消息 |
| `ui/open-link` | 请求打开外部链接（通过系统浏览器） |
| `ui/request-display-mode` | 请求显示模式（inline / app） |
| `ui/download-file` | 请求下载文件（暂不支持） |
| `ui/update-model-context` | 更新 LLM 模型上下文 |
| `notifications/message` | 发送通知消息 |
| `ui/notifications/initialized` | UI 初始化完成通知（无响应） |
| `ui/notifications/size-changed` | UI 尺寸变化通知（无响应，用于动态调整 WebView 高度） |
| `ui/notifications/sandbox-resource-ready` | 沙箱资源就绪通知（无响应） |
| `ui/notifications/tool-result` | App 确认已处理 tool-result（无响应） |

**Host → Guest (Kotlin 推送给 App)**

| 方法 | 说明 |
|------|------|
| `ui/notifications/tool-input` | 工具调用开始，推送参数给 App |
| `ui/notifications/tool-result` | 工具执行结果（成功时推送，失败时不推送） |
| `ui/resource-teardown` | 资源销毁通知（WebView 销毁前发送） |
| `ui/notifications/initialized` | UI 初始化完成通知 |
| `ui/notifications/host-context-changed` | Host 上下文变化通知 |

#### 内嵌渲染 (Embedded Rendering)

MCP App 的 UI 可以作为聊天消息的一部分，在 RecyclerView 气泡中内嵌显示。

**消息触发流程**：
1. LLM 返回 Tool Call，工具元数据中包含 `_meta.ui.resourceUri`（格式：`ui://server-id/resource-path`）
2. `DefaultChatCoordinator.handleMCPAppToolCalls()` 检测 MCP App 工具调用，过滤失败调用，只保留每个工具名**最后一次成功**的结果
3. 创建 `ChatUiMessage(type="MCP_APP", mcpAppUri=..., instanceId=messageId)` 插入聊天列表
4. `MCPAppMessageViewHolder` 渲染气泡：
   - 显示骨架屏闪烁动画（shimmer）
   - 调用 `MCPAppsRenderer.createEmbeddedWebView()` 加载 WebView
   - 加载完成后骨架屏淡出，WebView 淡入
   - 30 分钟 TTL 过期蒙版
   - 服务器断连时显示关闭状态蒙版

**内存优化**：
- 最多同时维护 2 个活跃 WebView（MAX_ACTIVE_WEBVIEWS=2）
- 超出限制时自动销毁最旧的 WebView
- 支持 `releaseInactiveWebViews()` 释放不在可见区域的 WebView
- 使用 `LAYER_TYPE_HARDWARE` 确保 GPU 合成，避免主线程阻塞影响渲染

#### 全屏渲染 (Fullscreen Rendering)

用户点击内嵌气泡的"全屏"按钮，或从快捷方式启动时，进入全屏模式。

**两种全屏路径**：

| 路径 | 说明 | 生命周期 |
|------|------|---------|
| 路径 A: Standalone | 从快捷方式或首次全屏，创建新的独立 WebView | 独立生命周期，关闭时销毁 |
| 路径 B: MovedFromActive | 从内嵌气泡点击全屏，移动已有 WebView 到 Dialog | 关闭时移回原气泡容器，保存嵌入尺寸和滚动位置 |

**平滑过渡动画**：
- 移入全屏：先设 alpha=0，移动容器，执行 JS 布局调整，等待下一帧后淡入（200ms）
- 退出全屏：先移回原容器，恢复嵌入尺寸和滚动位置，Dialog 内淡出（200ms），气泡内淡入
- 全屏模式支持缩放（双指手势，隐藏缩放控件）

#### 注入式 JavaScript Runtime

通过 `MCPAppsConfig.wrapHTMLContent()` 使用 **Jsoup** 安全地解析和注入 HTML：

**安全策略注入**：
```
- Content-Security-Policy meta 标签（default-src 'self'）
- 禁止文件访问（allowFileAccess=false）
- 禁止混合内容（MIXED_CONTENT_NEVER_ALLOW）
- 自定义 User-Agent: MCP-Apps-Android/1.0
- 独立 origin 隔离 localStorage（基于 instanceId hex 编码）
```

**Runtime API 注入**（在 `<head>` 中注入 `<script>`）：
- `MCPApps.callTool(toolName, args)` — 异步调用 MCP 工具（含 30s 超时）
- `MCPApps.sendMessage(type, data)` — 发送消息给 Host
- `MCPApps.openLink(url)` — 打开外部链接
- `MCPApps.log(message)` — 日志输出
- `window.postMessage` 拦截转发 — 将 SDK 的 postMessage 调用转发到原生 Bridge
- `mcp-apps-host-message` 自定义事件 — Host → Guest 消息桥接（避免 SDK 消息循环）

**Layout 优化**：
- 所有元素注入 `will-change: transform, opacity; transform: translateZ(0)` 触发 GPU 合成层
- 内嵌模式 `viewport: user-scalable=no`，全屏模式 `user-scalable=yes`
- `overflow: hidden` 禁用滚动（由 message 通知 Host 调整容器高度）

#### UI 资源缓存

`MCPAppsUICache` 提供 LRU 缓存机制：

| 特性 | 配置 |
|------|------|
| 缓存上限 | 8MB（按实际字节数计算） |
| 失效时间 | 10 分钟 |
| 并发控制 | Single Flight（`ConcurrentHashMap.getOrPut` 防穿透） |
| 按服务器清理 | `serverKeys` 映射，按 serverId 批量清除 |
| 刷新策略 | 跳过缓存直接重新加载，不取消旧 Deferred |

**缓存穿透控制**：使用 `ConcurrentHashMap.computeIfAbsent()` 保证同一 key 的并发请求只有一个真正执行网络请求，其他协程等待已有结果。

#### 工具执行通知机制

LLM 调用工具后，结果通过通知机制推送给 MCP App：

```
LLM Tool Call
     │
     ▼
DefaultChatCoordinator.ToolExecutionCallback
     ├─ onToolStart → MCPAppsRenderer.notifyToolInput()
     │   └─ 推送到所有同 serverId 的 WebView (ui/notifications/tool-input)
     │
     └─ onToolResult → MCPAppsRenderer.notifyToolResult()
         ├─ 成功 → 推送到同 serverId 的 WebView (ui/notifications/tool-result)
         ├─ 失败 → 不推送（等待重试或最终失败）
         └─ WebView 未创建 → 缓存到 pendingToolResults
```

**延迟补发机制**：如果工具结果到达时 WebView 尚未就绪，缓存结果，等待两个条件同时满足后补发：
1. **首帧绘制完成**（`postVisualStateCallback` 回调）
2. **SDK 初始化完成**（`ui/notifications/initialized` 通知）

通过 `webViewReadyStates` 追踪每个 WebView 的就绪状态，双重条件都满足后只发送最后一个成功的结果。

#### 小程序快捷方式系统

支持将 MCP App 工具添加到"小程序"快捷方式网格：

- **MCPAppLauncherFragment**：4 列网格布局，莫兰迪色系 UI
- **MCPAppShortcut**：数据模型（id, name, serverId, toolName, iconColor, iconUri）
- **MCPAppShortcutAdapter**：支持自定义图标（Glide 加载）和默认彩色圆形+首字母
- **MCPAppShortcutRepo**：通过 SharedPreferences + Gson 持久化
- **功能**：添加快捷方式、删除、修改名称、更换图标、长按编辑
- **启动流程**：调用 MCP 工具 → 获取 UI 资源 → 全屏 Dialog 显示
- **入场动画**：图标从底部交错滑入（各 50ms 延迟 + DecelerateInterpolator）

#### 安全设计

| 措施 | 说明 |
|------|------|
| CSP | Content-Security-Policy 限制脚本、样式、连接来源 |
| 文件访问 | 禁用 `allowFileAccess` 等所有文件 URL 访问 |
| 混合内容 | `MIXED_CONTENT_NEVER_ALLOW` 禁止 HTTP 混合 |
| 错误脱敏 | `sanitizeErrorMessage()` 移除 URL、token、IP、路径等敏感信息 |
| URL 验证 | `ui/open-link` 严格校验 `http://` 或 `https://` 前缀 |
| XSS 防护 | 错误页面使用 HTML 实体转义 |
| Origin 隔离 | 每个实例使用唯一 origin（`https://mcpapp-<hex>.internal/`），隔离 localStorage |

#### 依赖关系

```
ChatViewModel
    ├── MCPAppsRenderer (懒加载初始化)
    │   ├── MCPAppsBridge (JavaScript <-> Kotlin)
    │   ├── MCPAppsConfig (安全配置 + JS Runtime 注入)
    │   └── WebView (内嵌/全屏)
    │
    ├── MCPManager (@Singleton)
    │   ├── MCPTransport (HTTP Streamable / SSE)
    │   ├── MCPAppsUICache (LRU 缓存)
    │   └── Connect / Invoke / fetchUIResource
    │
    └── MCPAppFullscreenDialog
        └── 复用或创建 WebView
```

### 意图识别
- 基于规则 + LLM 的混合意图识别
- 8种意图类型自动分类
- 实体提取与情感分析
- 关键词匹配与正则模式

### 记忆系统
- 滑动窗口短期记忆
- 知识图谱长期记忆（实体、关系、事实、事件）
- 实体别名与标签管理
- 记忆片段存储与检索
- **启动时自动注入最近 3 轮历史对话到短期记忆**

### Prompt Runtime

Prompt Runtime 是统一的 Prompt 管理系统，提供模板化、可缓存、可维护的 Prompt 生成能力。

#### 核心架构

```
┌─────────────────────────────────────────────────────────────┐
│                     PromptRuntime (门面)                     │
│  - 统一入口，整合所有组件                                      │
│  - 提供场景化的渲染方法                                        │
└─────────────────────────────────────────────────────────────┘
                              │
        ┌─────────────────────┼─────────────────────┐
        │                     │                     │
        ▼                     ▼                     ▼
┌───────────────┐   ┌─────────────────┐   ┌─────────────────┐
│TemplateLoader │   │ TemplateEngine  │   │VariableResolver │
│ 模板加载器     │   │ 模板渲染引擎     │   │ 变量解析器       │
│               │   │                 │   │                 │
│ - assets加载  │   │ - 变量替换       │   │ - 意图上下文     │
│ - JSON/JSONL  │   │ - 条件渲染       │   │ - 情感上下文     │
│ - 分类索引    │   │ - 循环渲染       │   │ - 聊天上下文     │
│ - 热更新      │   │ - 默认值         │   │ - 位置上下文     │
└───────────────┘   └─────────────────┘   └─────────────────┘
                              │
                              ▼
                    ┌─────────────────┐
                    │  RenderCache    │
                    │  渲染缓存        │
                    │                 │
                    │ - 静态缓存(跨会话)│
                    │ - 动态缓存(会话级)│
                    │ - LRU 淘汰策略   │
                    └─────────────────┘
```

#### 模板文件结构

模板存放在 `assets/prompts/` 目录，支持两种格式：

```
assets/prompts/
├── intent_recognition.json    # 意图识别模板
├── emotion_analysis.json      # 情感分析模板
├── image_enhance.json         # 图片增强模板
├── chat_system.json           # 聊天系统主模板
├── chat_location_time.json    # 位置时间子模板
├── chat_core_identity.json    # 核心身份子模板
├── chat_behavior_params.json  # 行为参数子模板
├── chat_memory_hints.json     # 记忆线索子模板
├── chat_examples.json         # 对话示例子模板
├── chat_pronoun_guidance.json # 代词语义子模板（静态缓存）
├── chat_style_guidance.json   # 对话风格子模板（静态缓存）
└── chat_simple.json           # 简化聊天模板
```

#### 模板语法

支持类似 Mustache/Handlebars 的模板语法：

```json
{
  "id": "chat_location_time",
  "template": "【当前信息】\n时间：{{currentTime}}\n{{#if hasLocation}}位置：{{locationAddress}}{{/if}}",
  "variables": [
    { "name": "currentTime", "type": "STRING", "required": true },
    { "name": "hasLocation", "type": "BOOLEAN", "required": false, "defaultValue": "false" },
    { "name": "locationAddress", "type": "STRING", "required": false }
  ]
}
```

支持的语法：
- `{{variableName}}` - 简单变量替换
- `{{variableName|defaultValue}}` - 带默认值的变量
- `{{#if condition}}...{{/if}}` - 条件渲染
- `{{#each items}}...{{/each}}` - 循环渲染
- `{{=expression}}` - 表达式计算

#### 缓存策略

**静态缓存**：不依赖动态变量的模板，跨会话复用
- `chat_style_guidance` - 对话风格指导
- `chat_pronoun_guidance` - 代词语义说明

**动态缓存**：依赖运行时变量的模板，会话级缓存
- 基于变量哈希的渲染结果缓存
- LRU 淘汰策略（最大 100 条）
- 会话切换时自动清空

#### 使用示例

```kotlin
// 注入 PromptRuntime
@Inject lateinit var promptRuntime: PromptRuntime

// 初始化（应用启动时调用一次）
promptRuntime.initialize()

// 开始新会话
promptRuntime.startNewSession(sessionId)

// 渲染意图识别 Prompt
val result = promptRuntime.renderIntentPrompt(
    inputText = "帮我打开微信",
    availableTools = listOf("launchApp", "send_message")
)

// 渲染聊天系统 Prompt
val chatContext = ChatPromptContext(
    roleName = "小助手",
    currentTime = "2024年5月7日 14:30",
    hasLocation = true,
    locationAddress = "北京市海淀区"
)
val chatResult = promptRuntime.renderChatSystemPrompt(chatContext)

// 获取渲染结果
if (chatResult.success) {
    val systemPrompt = chatResult.result
    // 发送给 LLM...
}
```

#### 模板分类

| 分类 | 说明 | 模板示例 |
|------|------|----------|
| INTENT | 意图识别 | intent_recognition |
| EMOTION | 情感分析 | emotion_analysis |
| CHAT | 聊天对话 | chat_system, chat_simple |
| IMAGE | 图片生成 | image_enhance |
| MEMORY | 记忆相关 | chat_memory_hints |
| PERSONALITY | 人格设定 | chat_core_identity |
| SYSTEM | 系统指令 | - |

### 本地工具系统

LocalToolCenter 提供统一的 Android 工具访问入口：

```
┌─────────────────────────────────────────────────────────────┐
│                     LocalToolCenter                         │
│  - 统一入口                                                   │
│  - 安全验证                                                   │
│  - 授权回调                                                   │
└─────────────────────────────────────────────────────────────┘
                              │
        ┌─────────────────────┼─────────────────────┐
        │                     │                     │
        ▼                     ▼                     ▼
┌───────────────┐   ┌─────────────────┐   ┌─────────────────┐
│  LocalTool    │   │   ToolInvoker    │   │    Security     │
│   Registry    │   │   工具调用器      │   │    Validator    │
│               │   │                 │   │                 │
│ - DeviceTool  │   │ - 方法反射调用   │   │ - 参数安全检查   │
│ - SystemTool  │   │ - 授权检查       │   │ - 危险操作确认   │
│ - NetworkTool │   │ - 结果处理       │   │                 │
│ - AppTool     │   │                 │   │                 │
│ - ScheduleTool│   │                 │   │                 │
└───────────────┘   └─────────────────┘   └─────────────────┘
```

**支持的工具**：
- DeviceTool: 设备信息查询
- SystemTool: 系统操作（截图、亮度、音量等）
- NetworkTool: 网络状态、WiFi 信息
- AppTool: 应用安装、卸载、启动
- ScheduleTool: 定时提醒

### 事件驱动调度

EventEngine 负责行程的同步与管理：

```
用户输入行程 → ItineraryParser 解析 → ScheduleItem
                                              │
                                              ▼
                                     TriggerDispatcher 调度
                                              │
              ┌───────────────────────────────┼───────────────────────────────┐
              ▼                               ▼                               ▼
     TimeTriggerHandler              LocationTriggerHandler            ItineraryTaskExecutor
     (时间触发)                        (位置触发)                        (任务执行)
```

**AI 自动生成行程**：AIAgentItineraryGenerator 根据角色设定自动生成每日行程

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
- Android 系统 ASR 备选
- 豆包语音合成（情感-音色映射）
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
- 传输类型（HTTP Streamable / HTTP SSE）
- 认证 Token
- 启用/禁用工具

### 角色配置

- 自定义角色名称、头像、Prompt
- 配置角色的语音音色
- 选择使用的模型
- 配置人格特质（用于行为状态机）

## 权限

应用需要以下权限：
- 网络访问
- 麦克风权限（语音输入、实时通话、唤醒词检测）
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
2. 在 `ReActChatCoordinator` 添加路由判断（如需走 ReAct 循环）
3. 创建对应的 `XxxStrategy` 实现 `ResponseStrategy`
4. 在 `ResponseStrategyFactory` 注册策略

### 添加新的 Agent 类型

1. 在 `core/agent/executor/` 创建新 Agent 类，继承 `ToolExecutorAgent`
2. 实现 `execute()` 和 `getToolDefinitions()` 方法
3. 在 `AgentRegistry` 注册 Agent

### 添加新的 LLM Provider

1. 在 `infra/llm/` 创建新的 Provider 类
2. 实现 `LLMConnector` 接口
3. 在 `LLMProviderFactory` 注册 Provider

### 添加新的本地工具

1. 在 `infra/localtool/` 创建工具类（如 `CustomTool`）
2. 在工具类中添加 `@ToolMethod` 注解的方法
3. 在 `LocalToolRegistry` 注册工具
4. 工具会自动暴露给 MCP 系统

### 添加新的情感类型

1. 在 `EmotionType.kt` 添加新枚举值
2. 更新 `EmotionAnalyzer` 的分析逻辑
3. 在 `EmotionResponseStrategy` 添加对应策略

### 添加新的 Prompt 模板

1. 在 `assets/prompts/` 创建 `.json` 模板文件
2. 定义模板 ID、名称、分类、变量
3. 使用模板语法编写模板内容
4. 在 `PromptRuntime` 中添加模板 ID 常量（如需预定义）
5. 如是静态模板，添加到 `STATIC_TEMPLATES` 集合
6. 调用 `promptRuntime.reload()` 热更新模板

### 配置唤醒词

1. 进入"唤醒词管理"界面
2. 点击"添加"创建新唤醒词
3. 选择绑定的角色和 TTS 音色
4. 调整灵敏度
5. 启用后自动启动语音助手服务

## 关键模块说明

### ChatCoordinator（聊天协调器）

核心协调模块，负责协调各 Manager 处理消息流程：
- 接收用户输入
- 调用意图识别
- 分发到对应的处理器
- 协调响应生成

### ReActChatCoordinator（ReAct 协调器）

基于 ReAct 模式的聊天协调器，核心区别是增加了路由判断：
- **FastPath**：CHAT 意图 + 高 confidence → 直接走 DefaultResponseGenerator
- **ReAct 循环**：其他意图 → ReActAgent 执行 Thought-Action-Observation 循环

### ReActAgent（ReAct 推理 Agent）

核心推理 Agent，实现 Thought-Action-Observation 循环：
- 通过 AgentRegistry 派发工具调用
- 支持 LocalToolAgent（本地工具）和 McpToolAgent（远程 MCP 工具）
- 最大步数限制和超时控制
- 完整的推理日志记录（Thought/Action/Observation）

### AgentRegistry（Agent 注册中心）

管理所有 ToolExecutorAgent：
- 内置 Agent（LocalToolAgent、McpToolAgent）
- 动态注册支持
- 提供 `getAgent()` 和 `findAgentForTool()` 方法

### SessionManager（会话管理器）

会话生命周期管理：
- 会话创建与切换
- 角色绑定
- 消息持久化与观察
- **启动时自动注入历史对话**：从数据库加载最近 3 轮（6 条）消息到短期记忆，确保对话连续性

### PromptRuntime（Prompt 运行时）

统一的 Prompt 管理入口：
- 模板加载与渲染
- 变量解析与注入
- 会话级渲染缓存
- 静态模板预热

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
- **已迁移到 Prompt Runtime 架构**

### BehaviorStateMachine（行为状态机）

动态行为参数计算模块：
- 非对称阻尼机制（负面触发快、恢复慢）
- 基于 BotEmotionState 的连续参数计算
- 8种行为状态模板（Normal、Warm、Calm、Playful、Cold、Melancholy、Needy、Protective）

### FloatingChatManager（悬浮窗聊天管理器）

悬浮窗聊天的核心管理模块：
- 管理悬浮窗生命周期（显示/最小化/关闭）
- 复用 ChatCoordinator 处理消息流程
- 复用 MediaManager 处理 ASR/TTS
- 协调多个子管理器（面板、图片、语音、侧边栏）

### ItineraryActivity（行程管理界面）

独立行程管理界面，支持三种输入模式：
- 文本输入：自然语言描述行程
- 文件导入：ICS 日历文件
- 历史行程管理

### SplashActivity（启动页）

应用启动初始化页面：
- 预加载联系人、表情贴纸、唤醒词模型、定位服务、Prompt Runtime
- 检查并请求特殊权限（健身运动、精确闹钟、悬浮窗）
- 使用 CompletableDeferred 实现阻塞式权限请求
- 支持高德定位和系统定位兜底方案

### LocalToolCenter（本地工具中心）

统一的 Android 工具访问入口：
- 安全参数验证
- 危险操作授权确认
- 工具方法反射调用（suspend 函数支持）
- MCP 本地工具注册

### BackgroundTaskExecutor（后台任务执行器）

独立于 ViewModel 生命周期的后台任务执行器，确保任务在 Activity 进入后台时不会被取消。

**核心设计**：
- 使用 `SupervisorJob` + `Dispatchers.IO` 创建独立协程作用域
- 子任务失败不会影响其他任务
- 回调自动切换到主线程执行

**适用场景**：
- 意图识别
- 情感分析
- LLM 响应生成
- MCP 工具调用
- 消息持久化

**主要方法**：

| 方法 | 说明 |
|------|------|
| `executeInBackground()` | 通用后台任务执行 |
| `processMessageInBackground()` | 用户消息处理（含工具回调） |
| `processBotResponseInBackground()` | Bot 响应完整处理（分割、持久化、通知） |
| `saveMessageInBackground()` | 后台保存消息到数据库 |
| `cleanup()` | 清理资源（应用退出时调用） |

**后台通知机制**：

当 Activity 进入后台时，`processBotResponseInBackground()` 会：
1. 完成消息处理和持久化
2. 检查前台状态（通过 `isInForegroundSupplier`）
3. 若在后台，发送通知提醒用户
4. 回调 UI 更新（若前台则立即显示）

**使用示例**：

```kotlin
// 注入 BackgroundTaskExecutor
@Inject lateinit var backgroundTaskExecutor: BackgroundTaskExecutor

// 执行后台消息处理
backgroundTaskExecutor.processMessageInBackground(
    chatOrchestrator = chatOrchestrator,
    text = "帮我打开微信",
    imageUris = emptyList(),
    quotedMessage = null,
    sessionId = currentSessionId,
    toolCallback = toolCallback,
    onSuccess = { response -> updateUi(response) },
    onFailure = { error -> showError(error) }
)

// 执行通用后台任务
backgroundTaskExecutor.executeInBackground("sync-data") {
    // 耗时操作，即使 Activity 进入后台也会继续执行
    dataSyncService.syncAll()
}
```

**生命周期管理**：
- `@Singleton` 单例，应用级生命周期
- 在 `ChatApplication.onTerminate()` 或合适时机调用 `cleanup()` 清理资源

### MCPAppsRenderer（MCP Apps 渲染管理器）

MCP Apps 的 WebView 生命周期管理中心：

- **双模式渲染**：内嵌气泡（WRAP_CONTENT 高度自适应）和全屏 Dialog（MATCH_PARENT 撑满）
- **多实例支持**：按 `instanceId` 区分同一 App 的多个实例，支持同一 MCP 服务器的多个并发 WebView
- **内存优化**：最多 `MAX_ACTIVE_WEBVIEWS=2` 个活跃 WebView，超出时销毁最旧的，`releaseInactiveWebViews()` 释放不可见 WebView
- **平滑过渡**：内嵌↔全屏切换使用 alpha 动画（200ms），隐藏中间布局状态
- **延迟结果补发**：双重条件（首帧绘制 + SDK 初始化）满足后补发缓存的工具结果
- **全屏旋转**：支持 `RotationAngle(0/90/180/270)`，通过 JS 对 body 进行 CSS transform 旋转
- **GPU 合成**：所有 WebView 使用 `LAYER_TYPE_HARDWARE`，避免主线程阻塞影响渲染

### MCPAppsBridge（JavaScript 桥接）

WebView JavaScript 与 Kotlin 原生层的 JSON-RPC 2.0 通信桥接：

- **工具调用**：App 调用 `tools/call` → launcher 协程调用 `MCPManager.invokeTool()` → 返回结果
- **安全防护**：错误信息脱敏（移除 URL、token、IP、路径）、URL scheme 校验
- **并发控制**：正确传播 `CancellationException`，不捕获取消
- **双向推送**：Host→Guest 推送 tool-input/tool-result 通知，Guest→Host 推送 size-changed/initialized 通知

### MCPAppsConfig（WebView 安全配置）

使用 Jsoup 进行安全的 HTML DOM 操作与注入：

- **CSP 注入**：`default-src 'self'`，允许外部字体（Google Fonts），限制脚本和连接来源
- **安全配置**：禁用文件访问、混合内容、自动弹窗
- **Runtime 注入**：`MCPApps.callTool` / `sendMessage` / `openLink` 等 JS API
- **Origin 隔离**：基于 instanceId 生成唯一 origin（`https://mcpapp-<hex>.internal/`），隔离 localStorage
- **GPU 合成层优化**：注入 CSS 的 `will-change` 和 `translateZ(0)` 提示浏览器提前创建合成层

### MCPAppsUICache（UI 资源缓存）

LRU 内存缓存管理器：

- **按字节控制**：8MB 上限，基于实际 `text.toByteArray().size` 计算
- **TTL 过期**：10 分钟自动失效，ViewHolder 通过 `isExpired()` 查询状态并显示蒙版
- **Single Flight**：`ConcurrentHashMap.computeIfAbsent()` 保证同一 key 的并发请求不穿透
- **按服务器清理**：`serverKeys` 映射维护 serverId → key 关系，支持按服务器批量失效

### MCPAppLauncherFragment + 快捷方式系统

小程序启动器与快捷方式管理：

- **MCPAppLauncherFragment**：4 列网格布局，莫兰迪色系主题，支持入场交错滑入动画
- **MCPAppShortcut**：数据模型（id, name, serverId, toolName, iconColor, iconUri）
- **MCPAppShortcutAdapter**：支持自定义图标（Glide 圆形裁剪）和默认彩色圆形+首字母显示
- **MCPAppShortcutRepo**：通过 SharedPreferences + Gson 持久化到 `mcp_app_shortcuts`
- **启动流程**：`invokeTool()` → 获取 `_meta.ui.resourceUri` → `fetchUIResource()` → `MCPAppFullscreenDialog.show()`

## 许可证

MIT License