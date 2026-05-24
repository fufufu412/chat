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

---

## 整体架构

应用采用 **MVVM + Clean Architecture** 三层架构：

```
┌─────────────────────────────────────────────────────────────┐
│                      UI Layer (Presentation)                 │
│  Activity / Fragment / ViewModel / Compose / ViewBinding    │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                     Core Layer (Domain)                      │
│  Agent / ChatCoordinator / SessionManager / MessageManager / │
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

---

## 目录结构

```
com.example.chat/
├── core/                        # 核心业务逻辑层
│   ├── agent/                    # Agent 执行体系
│   │   ├── BaseAgent.kt          # Agent 抽象基类（标识、生命周期、日志）
│   │   ├── model/
│   │   │   ├── AgentModels.kt    # AgentInput/Output/ReActStep/AgentAction/PlanResult
│   │   │   ├── AgentConfig.kt    # 最大步数、超时配置
│   │   │   ├── SubAgentTask.kt   # 子代理任务
│   │   │   ├── SubAgentResult.kt # 子代理执行结果
│   │   │   ├── TerminationPolicy.kt # 终止策略 + TerminationDetector
│   │   │   └── AgentCallback.kt  # 回调接口（onThought/onAction/onObservation/onFinish）
│   │   │
│   │   ├── orchestrator/         # 主编排器（TAO 循环）
│   │   │   ├── OrchestratorAgent.kt      # Think-Action-Observe 循环，任务分解
│   │   │   ├── OrchestratorPlanner.kt    # 规划器，调用 LLM 生成计划
│   │   │   ├── OrchestratorPromptBuilder.kt # Prompt 构建
│   │   │   └── OrchestratorOutputParser.kt  # 输出解析
│   │   │
│   │   ├── sub/                 # 子代理（ReAct 执行器）
│   │   │   ├── SubAgent.kt              # 独立 ReAct 循环，执行工具调用
│   │   │   ├── SubAgentPlanner.kt       # 子代理规划器
│   │   │   ├── SubAgentPromptBuilder.kt  # 子代理 Prompt 构建
│   │   │   ├── SubAgentOutputParser.kt   # 子代理输出解析
│   │   │   ├── SubAgentSpawner.kt       # 子代理工厂，并行执行支持
│   │   │   └── SubAgentResult.kt       # 执行结果数据类
│   │   │
│   │   ├── tool/                # 工具执行层
│   │   │   ├── ToolExecutor.kt         # 统一执行器（LOCAL + MCP）
│   │   │   ├── ToolRegistry.kt         # 工具定义注册表
│   │   │   ├── ToolCircuitBreaker.kt   # 熔断器（按会话隔离）
│   │   │   └── ToolExecuteResult.kt   # 执行结果
│   │   │
│   │   ├── skill/               # Skill 系统
│   │   │   ├── Skill.kt                # Skill 接口
│   │   │   ├── SkillMetadata.kt        # Skill 元数据
│   │   │   ├── AgentSkillLoader.kt     # 从 assets/skills/ 加载 Skill 文件
│   │   │   └── McpSkillGenerator.kt    # 为 MCP 服务器动态生成 Skill
│   │   │
│   │   ├── parser/              # 输出解析工具
│   │   │   └── MarkdownActionParser.kt # Markdown 格式解析（## Thought / ## Action）
│   │   │
│   │   └── infra/               # Agent 基础设施
│   │       ├── AgentLLMCaller.kt       # 共享 LLM 调用器
│   │       ├── AgentSummarizer.kt     # 结果润色器（角色风格）
│   │       ├── ContextCompressor.kt   # 上下文压缩（三层结构）
│   │       └── AgentReviewer.kt        # 规则审查器
│   │
│   ├── chat/                    # 聊天协调模块
│   │   ├── ChatOrchestrator.kt        # 高层编排，统一管理消息/会话/情绪
│   │   ├── ChatCoordinator.kt         # 协调器接口
│   │   ├── DefaultChatCoordinator.kt  # 单一路径响应生成
│   │   ├── ReActChatCoordinator.kt   # 双轨路由（FastPath vs TAO 循环）
│   │   ├── IntentProcessorFactory.kt # 意图处理器工厂
│   │   ├── IntentProcessor.kt        # 意图处理器接口
│   │   ├── ChatIntentProcessor.kt     # CHAT 意图处理（含情感/知识图谱）
│   │   └── NonChatIntentProcessor.kt  # 非 CHAT 意图处理
│   │
│   ├── emotion/                 # 情感分析模块
│   │   ├── analyzer/
│   │   │   ├── EmotionAnalyzer.kt      # LLM 驱动的情感分析（使用 Prompt Runtime）
│   │   │   └── EmotionContextBuilder.kt # 情感上下文构建
│   │   ├── behavior/
│   │   │   ├── BehaviorStateMachine.kt   # 行为状态机（非对称阻尼机制）
│   │   │   ├── BehaviorParams.kt        # 行为参数（连续值）
│   │   │   ├── BehaviorParamsCalculator.kt # 参数计算器
│   │   │   ├── BotBehaviorState.kt     # 行为状态枚举
│   │   │   └── BehaviorTransitionRules.kt # 状态转换规则
│   │   ├── manager/
│   │   │   ├── BotEmotionManager.kt    # Bot 情感状态管理（时间衰减）
│   │   │   ├── BotEmotionHistory.kt   # Bot 情感历史
│   │   │   ├── UserEmotionHistory.kt  # 用户情感历史
│   │   │   └── EmpathyModule.kt        # 共情模块
│   │   ├── model/
│   │   │   ├── EmotionType.kt         # 28种细粒度情感分类
│   │   │   ├── EmotionResult.kt       # 情感分析结果
│   │   │   ├── BotEmotionState.kt     # Bot 情感状态
│   │   │   ├── BotMood.kt             # Bot 情绪模型
│   │   │   └── UserEmotionState.kt    # 用户情感状态
│   │   ├── sticker/
│   │   │   ├── StickerEmotionMapping.kt # 表情与情感映射
│   │   │   └── StickerSelector.kt      # 贴纸选择器（关键词40% + 情绪60%）
│   │   └── strategy/
│   │       ├── EmotionResponseStrategy.kt # 情感响应策略
│   │       └── RegulationStrategy.kt    # 情感调节策略
│   │
│   ├── intent/                  # 意图识别模块
│   │   ├── IntentType.kt              # 意图类型枚举
│   │   ├── IntentRecognizer.kt        # 基于正则的轻量级识别器
│   │   ├── IntentLLMRecognizer.kt     # 基于 LLM 的意图识别
│   │   └── model/
│   │       ├── Entity.kt              # 实体数据结构
│   │       ├── IntentResult.kt        # 识别结果
│   │       └── UserInput.kt           # 用户输入封装
│   │
│   ├── prompt/                  # Prompt Runtime 模块
│   │   ├── PromptRuntime.kt          # 统一入口门面
│   │   ├── ReActPromptRuntime.kt     # ReAct 专用运行时
│   │   ├── PromptTemplate.kt         # 模板数据模型
│   │   ├── PromptTemplateLoader.kt   # 模板加载器（assets/prompts/）
│   │   ├── PromptTemplateEngine.kt   # 模板渲染引擎（支持条件/循环）
│   │   ├── PromptVariableResolver.kt  # 变量解析器
│   │   ├── PromptRenderCache.kt       # 渲染缓存（静态 + 动态两级）
│   │   └── PromptCategory.kt          # 模板分类枚举
│   │
│   ├── memory/                  # 记忆模块
│   │   ├── ChatMemory.kt             # 滑动窗口对话记忆接口
│   │   ├── SlidingWindowMemory.kt   # 滑动窗口实现（10条/会话，LRU 淘汰）
│   │   ├── ContextManager.kt         # 上下文管理器（协调短/长期记忆）
│   │   ├── MemoryApiClient.kt        # V2 Memory API 客户端
│   │   ├── KnowledgeGraphExtractor.kt # 知识图谱提取
│   │   ├── ToolContextManager.kt     # 工具执行记录管理
│   │   └── model/
│   │       ├── MemoryFragment.kt     # 记忆片段
│   │       ├── AddMemoryModels.kt    # 添加记忆模型
│   │       └── SearchModels.kt       # 搜索模型
│   │
│   ├── message/                 # 消息管理模块
│   │   ├── MessageManager.kt         # 消息管理器接口
│   │   ├── DefaultMessageManager.kt  # 默认实现：持久化、格式转换
│   │   ├── MessageContextBuilder.kt  # 消息上下文构建器接口
│   │   └── DefaultMessageContextBuilder.kt # 默认实现
│   │
│   ├── mcp/                    # MCP 控制器模块
│   │   └── MCPController.kt         # MCP 调用控制器
│   │
│   ├── media/                   # 媒体管理模块
│   │   ├── MediaManager.kt           # 媒体管理器接口
│   │   └── DefaultMediaManager.kt    # 默认实现：ASR/TTS
│   │
│   ├── session/                 # 会话管理模块
│   │   ├── SessionManager.kt         # 会话管理器接口
│   │   └── DefaultSessionManager.kt  # 默认实现
│   │
│   ├── personality/             # 人格模块
│   │   ├── PersonalityPromptBuilder.kt
│   │   ├── PersonalityProfileBuilder.kt
│   │   ├── PersonalityParser.kt
│   │   ├── PersonalityExamples.kt
│   │   ├── RolePersonalityConfig.kt
│   │   ├── RoleTemplates.kt
│   │   ├── TraitDescriptor.kt
│   │   └── model/
│   │       ├── Personality.kt, PersonalityProfile.kt, PersonalityTrait.kt
│   │       ├── Background.kt, EmotionalProfile.kt, Interest.kt, Value.kt
│   │       ├── Quirk.kt, SpeechPatterns.kt, BehaviorGuidelines.kt
│   │       └── ConversationExample.kt
│   │
│   ├── protocol/                # 协议模块
│   │   ├── MessageProtocol.kt
│   │   ├── MCPServerConfig.kt
│   │   ├── MCPManager.kt
│   │   ├── MCPModels.kt
│   │   ├── MCPTransport.kt
│   │   ├── MCPUtils.kt
│   │   ├── ChatCompletionRequest.kt
│   │   ├── ToolDefinition.kt
│   │   └── mcpapps/
│   │       ├── MCPAppsBridge.kt      # JavaScript Bridge（JSON-RPC 2.0）
│   │       ├── MCPAppsConfig.kt      # WebView 安全配置 + JS Runtime 注入
│   │       ├── MCPAppsMessage.kt     # JSON-RPC 消息数据模型
│   │       ├── MCPAppsRenderer.kt    # WebView 渲染管理器（内嵌/全屏）
│   │       ├── MCPAppsUICache.kt     # LRU UI 资源缓存 (8MB, 10min TTL)
│   │       └── MCPAppFullscreenDialog.kt # 全屏对话框
│   │
│   ├── response/                # 响应生成模块
│   │   ├── ResponseModels.kt        # Response/ResponseMetadata/ResponseToolCall
│   │   ├── GenerationRequest.kt      # 生成请求
│   │   ├── LocationInfo.kt
│   │   ├── DefaultResponseGenerator.kt # 策略模式分发
│   │   ├── MessageBuilder.kt
│   │   ├── ToolExecutionHandler.kt   # 工具执行处理器（递归执行）
│   │   ├── ImageResponseGenerator.kt
│   │   ├── ImagePromptEnhancer.kt
│   │   ├── ReferenceImageConfig.kt
│   │   └── strategy/
│   │       ├── ResponseStrategy.kt, ToolAwareStrategy.kt
│   │       ├── StrategyResult.kt, ResponseStrategyFactory.kt
│   │       ├── ChatStrategy.kt, ImageGenerateStrategy.kt
│   │       ├── VoiceInputStrategy.kt, SystemCommandStrategy.kt
│   │       ├── RoleSwitchStrategy.kt, ModelSwitchStrategy.kt
│   │
│   ├── role/
│   │   ├── RoleManager.kt, PersistentRoleManager.kt
│   │   ├── BotRole.kt, ModelConfig.kt, SkillRouter.kt, SpeakingStyle.kt
│   │
│   ├── task/
│   │   ├── TaskRuleManager.kt, DefaultTaskRuleManager.kt
│   │
│   └── wakeword/
│       ├── WakeWordConfig.kt, PresetKeyword.kt
│
├── di/                          # Hilt 依赖注入模块
│   ├── AppModule.kt
│   ├── PromptModule.kt
│   └── SchedulerModule.kt
│
├── infra/                       # 基础设施层
│   ├── asr/
│   │   ├── ASRService.kt, DoubaoASRService.kt, AndroidASRService.kt
│   │
│   ├── cache/
│   │   ├── MemoryCache.kt, BitmapCache.kt, FileDiskCache.kt
│   │   ├── ContactCache.kt, LocationCache.kt
│   │
│   ├── image/
│   │   └── DoubaoImageService.kt
│   │
│   ├── llm/                     # LLM 连接器
│   │   ├── LLMConnector.kt           # LLM 接口
│   │   ├── LLMProviderFactory.kt     # Provider 工厂
│   │   ├── DefaultLLMConnector.kt     # 默认 HTTP 实现
│   │   ├── SharedHttpClient.kt       # 全局单例 OkHttpClient
│   │   └── providers/
│   │       ├── DoubaoProvider.kt     # 豆包（/responses 端点，完整实现）
│   │       ├── OpenAIProvider.kt    # OpenAI 兼容
│   │       ├── QwenProvider.kt       # 千问（支持图片）
│   │       ├── DeepSeekProvider.kt   # DeepSeek
│   │       ├── AnthropicProvider.kt  # Anthropic（占位）
│   │       ├── LocalProvider.kt      # 本地 Ollama/vLLM
│   │       └── DoubaoModels.kt       # 豆包专用数据模型
│   │
│   ├── localtool/               # 本地工具集（Android 工具）
│   │   ├── anno/
│   │   │   ├── ToolParam.kt          # 工具参数注解
│   │   │   └── DangerousOp.kt        # 危险操作注解
│   │   ├── core/
│   │   │   ├── LocalToolCenter.kt     # 工具中心（统一入口）
│   │   │   ├── LocalToolProvider.kt   # 工具提供者（JSON 加载）
│   │   │   ├── ToolInvoker.kt         # 反射调用器（支持 suspend 函数）
│   │   │   ├── cache/
│   │   │   │   └── MethodCacheRegistry.kt # 方法反射缓存
│   │   │   └── registry/
│   │   │       └── LocalToolRegistry.kt  # 工具注册表
│   │   ├── security/
│   │   │   ├── SecurityValidator.kt    # URL/Intent/包名/Shell 安全验证
│   │   │   ├── ToolAuthorization.kt    # 工具授权管理
│   │   │   ├── DangerousOperation.kt   # 危险操作枚举
│   │   │   └── UITreeSecurityFilter.kt # UI 树数据脱敏
│   │   └── tools/
│   │       ├── AppTool.kt, DeviceTool.kt, NetworkTool.kt
│   │       ├── SystemTool.kt, ScheduleTool.kt, NewsTool.kt
│   │       ├── ScreenshotTool.kt, VisionTool.kt, LocationTool.kt
│   │       ├── ShellTool.kt           # Shizuku Shell 执行
│   │       └── AccessibilityTool.kt   # UI 树获取 + 手势操控（替代 UITreeTool）
│   │
│   ├── location/
│   │   └── LocationManager.kt
│   │
│   ├── logging/
│   │   └── ChatLogger.kt
│   │
│   ├── notification/
│   │   ├── NotificationHelper.kt, ReminderScheduler.kt
│   │   ├── ReminderReceiver.kt, TaskTriggerReceiver.kt, BootReceiver.kt
│   │
│   ├── scheduler/               # 调度引擎
│   │   ├── EventEngine.kt, EventBus.kt, TriggerDispatcher.kt
│   │   ├── TimeTriggerHandler.kt, LocationTriggerHandler.kt
│   │   ├── ItineraryParser.kt, IcsParser.kt, ScheduleValidator.kt
│   │   ├── AIAgentItineraryGenerator.kt, DailyItineraryScheduler.kt
│   │   ├── ItineraryTaskExecutor.kt, PhotoPromptBuilder.kt, PhotoWorker.kt
│   │   ├── ItineraryDao.kt
│   │   └── model/
│   │       ├── Trigger.kt, Action.kt, ScheduleItem.kt, Events.kt
│   │
│   ├── security/
│   │   └── HookDetector.kt
│   │
│   ├── service/                 # 后台服务
│   │   ├── ChatBackgroundService.kt, VoiceAssistantService.kt
│   │   ├── ScreenCaptureService.kt, BackgroundTaskExecutor.kt
│   │   ├── ServiceManager.kt
│   │   └── accessibility/
│   │       ├── UITreeAccessibilityService.kt # Android 无障碍服务
│   │       └── UIElement.kt               # UI 元素数据结构
│   │
│   ├── realtime/
│   │   ├── RealtimeVoiceService.kt, DoubaoRealtimeVoiceService.kt
│   │   ├── RealtimeProtocol.kt, RealtimeVoiceConfig.kt
│   │
│   ├── speaker/
│   │   ├── SpeakerService.kt, SherpaSpeakerService.kt
│   │
│   ├── storage/                 # 持久化存储
│   │   ├── ChatDatabase.kt, MessageDao.kt, SessionDao.kt
│   │   ├── RoleDao.kt, TaskRuleDao.kt
│   │   ├── KnowledgeGraphDatabase.kt, KnowledgeGraphEntity.kt
│   │   ├── KnowledgeGraphDao.kt, EntityDao.kt, KnowledgeEntityDao.kt
│   │   ├── KnowledgeRelationDao.kt, KnowledgeEventDao.kt, KnowledgeFactDao.kt
│   │   ├── KgSessionMetaDao.kt, EmbeddingDao.kt, EntityAliasDao.kt
│   │   ├── EntityTagDao.kt, ItineraryDao.kt, CalendarEventDao.kt
│   │   ├── ConversationExampleDao.kt
│   │   ├── PreferencesStorage.kt, SecureStorage.kt, SecureBytes.kt
│   │
│   ├── tts/
│   │   ├── TTSService.kt, DoubaoTTSService.kt
│   │   ├── TtsEmotionMapper.kt, TTSAudioRecorder.kt
│   │
│   ├── utils/
│   │   └── SecureLog.kt
│   │
│   ├── vad/
│   │   ├── VadService.kt, SherpaVadService.kt
│   │
│   ├── wakeword/
│   │   ├── WakeWordService.kt, SherpaWakeWordService.kt
│   │   └── SherpaModelManager.kt
│   │
│   └── worker/
│       ├── ScheduleWorker.kt, TaskWorker.kt, PhotoWorker.kt
│       └── DailyItineraryGeneratorWorker.kt
│
└── ui/                          # UI 层
    ├── aiitinerary/
    │   └── AIDailyItineraryActivity.kt
    ├── calendar/
    │   ├── CalendarActivity.kt, ReminderManagementActivity.kt
    │   ├── adapter/
    │   │   ├── CalendarMonthPagerAdapter.kt, DaysAdapter.kt, ReminderListAdapter.kt
    │   ├── model/
    │   │   └── DayItem.kt
    │   └── widget/
    │       └── WheelTimePicker.kt
    ├── chat/
    │   ├── ChatActivity.kt, ChatViewModel.kt
    │   ├── ChatUiState.kt, ChatUiEvent.kt
    │   ├── adapter/
    │   │   ├── ChatMessageAdapter.kt, EmojiStickerAdapter.kt, ImagePreviewAdapter.kt
    │   ├── emoji/
    │   │   └── EmojiSticker.kt
    │   ├── player/
    │   │   └── AudioPlayerController.kt
    │   └── widget/
    │       └── LiveIslandView.kt
    ├── components/
    │   ├── ModernDialogHelper.kt, MCPAppFullscreenDialog.kt
    │   ├── RoleSelectorDialog.kt, AuthDialogHelper.kt
    │   ├── CameraManager.kt, VoiceRecordingOverlay.kt, ViewExtensions.kt
    ├── dialog/
    │   └── PermissionRequestDialog.kt
    ├── floating/
    │   ├── FloatingChatManager.kt, FloatingAIPanelManager.kt
    │   ├── FloatingChatUiState.kt, SidebarManager.kt, MinimizedViewManager.kt
    │   ├── VoiceInputManager.kt, ScreenShareManager.kt, ImagePickerManager.kt
    │   ├── TimelineItem.kt
    │   ├── adapter/
    │   │   ├── TimelineAdapter.kt, SidebarAdapter.kt
    │   ├── animation/
    │   │   └── FloatingChatAnimations.kt
    │   ├── auth/
    │   │   ├── ScreenCaptureAuthActivity.kt, DeviceControlAuthActivity.kt
    │   ├── model/
    │   │   └── FloatingChatUiState.kt
    │   └── submanagers/
    │       ├── VoiceSubManager.kt, ScreenShareSubManager.kt, MinimizedSubManager.kt
    │       ├── DragSubManager.kt, TimelineSubManager.kt
    │       ├── AnimationSubManager.kt, ImagePickerSubManager.kt
    ├── itinerary/
    │   ├── ItineraryActivity.kt, ItineraryViewModel.kt
    │   ├── adapter/
    │   │   └── ItineraryAdapter.kt
    │   └── fragment/
    │       └── ItineraryListFragment.kt
    ├── log/
    │   ├── MessageLogActivity.kt, LogPagerAdapter.kt
    │   ├── LogContentFragment.kt, ToolCallsFragment.kt
    ├── mcp/
    │   └── MCPManagerActivity.kt
    ├── moments/
    │   ├── MomentsActivity.kt, PublishMomentsActivity.kt
    │   ├── MomentsAdapter.kt, MomentsImageAdapter.kt
    │   ├── PublishMediaAdapter.kt, PublishMediaGridAdapter.kt
    │   ├── PublishMediaListAdapter.kt, CommentsAdapter.kt
    │   └── MomentsModels.kt
    ├── official/
    │   ├── fitness/
    │   │   ├── FitnessAccountChatActivity.kt, FitnessService.kt
    │   │   ├── FitnessData.kt, components/
    │   │   │   ├── HealthDashboard.kt, TodayStepsCard.kt
    │   │   │   ├── HealthAdviceCard.kt, LoadingPermissionView.kt
    │   │   │   └── theme/, FitnessTheme.kt, FitnessTypography.kt
    │   └── news/
    │       ├── OfficialAccountChatActivity.kt, NewsService.kt
    │       ├── components/
    │       │   ├── NewsCard.kt, CategoryCard.kt, NewsDashboard.kt
    │       │   └── theme/, NewsTheme.kt, NewsTypography.kt
    ├── role/
    │   ├── RoleConfigActivity.kt, common/
    │   │   ├── ContactListItem.kt, ContactsAdapter.kt, SidebarView.kt
    │   ├── config/
    │   │   └── RolePersonalityConfigActivity.kt, ReferenceImageAdapter.kt
    │   └── tab/
    │       ├── ContactsFragment.kt, MeFragment.kt, MessageFragment.kt
    │       ├── MessageListFragment.kt, MomentsFragment.kt
    │       ├── MCPAppLauncherFragment.kt
    │       ├── MCPAppShortcut.kt, MCPAppShortcutAdapter.kt, MCPAppShortcutRepo.kt
    ├── settings/
    │   ├── SettingsActivity.kt, device/
    │   │   ├── DeviceInfoActivity.kt, InstalledAppsActivity.kt, InstalledAppAdapter.kt
    │   └── helpers/
    │       ├── ProviderAdapter.kt, VoiceConfigHelper.kt, ModelConfigHelper.kt
    │       ├── DataManagementHelper.kt, SettingsHelper.kt
    ├── speaker/
    │   ├── SpeakerRegistrationActivity.kt, SpeakerAdapter.kt
    ├── splash/
    │   ├── SplashActivity.kt, initializer/
    │   │   ├── AppInitializer.kt, MCPInitializer.kt, LocationInitializer.kt
    │   │   ├── MemoryPreloader.kt, PermissionHandler.kt, InitStateHub.kt
    ├── task/
    │   ├── TaskRuleListActivity.kt, TaskRuleListAdapter.kt
    ├── user/
    │   └── UserProfileActivity.kt
    ├── voicecall/
    │   ├── VoiceCallActivity.kt, VoiceCallViewModel.kt
    ├── wakeword/
    │   ├── WakeWordManageActivity.kt, WakeWordFloatingManager.kt
    │   └── adapter/
    │       └── WakeWordListAdapter.kt
    └── widget/
        └── MikuOrbView.kt
```

---

## Agent 执行体系架构

### 核心组件

Agent 系统采用**两层架构**：主编排器（OrchestratorAgent）负责任务分解，子代理（SubAgent）负责具体执行。

```
┌─────────────────────────────────────────────────────────────────┐
│                      OrchestratorAgent                          │
│                   (Think-Action-Observe 循环)                    │
│                                                                  │
│  ┌─────────────┐  ┌──────────────┐  ┌────────────────────────┐  │
│  │  Context    │  │  Orchestrator │  │  Termination           │  │
│  │  Compressor │→│  Planner      │→│  Detector               │  │
│  │  (三层压缩) │  │  (LLM 规划)   │  │  (动态终止检测)         │  │
│  └─────────────┘  └──────────────┘  └────────────────────────┘  │
│                            │                                    │
│                            ▼                                    │
│                   ┌────────────────┐                             │
│                   │  AgentAction   │                             │
│                   │  spawn_agent   │                             │
│                   │  spawn_parallel│                             │
│                   │  finish        │                             │
│                   └────────────────┘                             │
└────────────────────────────────┬────────────────────────────────┘
                                 │
                    ┌────────────┴────────────┐
                    ▼                         ▼
         ┌──────────────────┐    ┌──────────────────┐
         │  SubAgent (TAO)  │    │  SubAgent (TAO)  │  ← 并行执行
         │  skill: device   │    │  skill: mcp_xxx  │
         │  _a11y_agent      │    │                  │
         └────────┬─────────┘    └────────┬─────────┘
                  │                       │
                  ▼                       ▼
         ┌─────────────────────────────────────────────┐
         │              ToolExecutor                    │
         │  ┌──────────┐  ┌──────────┐  ┌──────────┐ │
         │  │ Local    │  │  MCP     │  │ Circuit  │ │
         │  │ Tools   │  │  Tools   │  │ Breaker  │ │
         │  └──────────┘  └──────────┘  └──────────┘ │
         └─────────────────────────────────────────────┘
```

### 关键特性

**上下文压缩（ContextCompressor）**：
- 三层结构：`summaryLine` → `condensedSteps` → `recentSteps`
- 无 LLM 调用，规则驱动压缩
- 支持跨轮次续接（`subAgentStepsCache`）

**熔断保护（ToolCircuitBreaker）**：
- 工具级熔断，按会话隔离
- 状态流转：CLOSED → OPEN → HALF_OPEN → CLOSED/OPEN
- 连续 3 次失败触发熔断，30 秒冷却

**Skill 系统**：
- `AgentSkillLoader` 从 `assets/skills/` 加载 Skill 文件（.md）
- `McpSkillGenerator` 为每个 MCP 服务器动态生成 Skill
- 支持 `device_control_a11y_agent` 和 `device_control_vision_agent` 两种模式

**渐进式信息披露**：
- 编排器层面：只看 Skill 的 `capabilitySummary`，不看具体工具参数
- 子代理层面：注入精确的工具定义和参数 schema

---

## 聊天协调流程

### 双轨路由（ReActChatCoordinator）

```
用户消息
    │
    ▼
意图识别（IntentRecognizer / IntentLLMRecognizer）
    │
    ▼
路由判断（shouldUseFastPath）
    │
    ├─── FastPath ──→ ResponseGenerator.generateAndLog()
    │    条件：IMAGE_GENERATE/ROLE_SWITCH/MODEL_SWITCH/SYSTEM_COMMAND/VOICE_INPUT
    │          或 CHAT + confidence > 0.8
    │
    └─── ReAct ─────→ OrchestratorAgent.run()
                      条件：TOOL_CALL/UNKNOWN 或 CHAT + confidence ≤ 0.8
```

### 消息处理流程

```
用户输入
    │
    ▼
1. 构建消息内容（含引用消息）
    │
    ▼
2. 处理图片（Base64 编码）
    │
    ▼
3. 存入短期记忆（SlidingWindowMemory）
    │
    ▼
4. 意图识别
    │
    ▼
5. 预处理（情感分析、知识图谱存储/检索）
    │
    ▼
6. 获取角色（RoleManager）
    │
    ▼
7. 构建 GenerationRequest
    │
    ▼
8. 生成响应（策略模式）
    │
    ▼
9. 工具调用处理（如有）
    │
    ▼
10. 返回 Result<Response>
```

---

## MCP Apps 子系统

### 架构总览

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
│  └────────────┬───────────────────────────────────────────────────┘  │
│               │                                                      │
│     ┌─────────┼─────────┐                                           │
│     ▼         ▼         ▼                                           │
│  ┌──────┐ ┌──────┐ ┌──────────┐                                     │
│  │Bridge│ │Config│ │UICache   │                                     │
│  │JSON- │ │CSP   │ │LRU 8MB  │                                     │
│  │RPC   │ │安全  │ │10min TTL│                                     │
│  └──────┘ └──────┘ └──────────┘                                     │
│                                                                      │
└──────────────────────────────────────────────────────────────────────┘
```

### 通信协议（JSON-RPC 2.0）

**Guest → Host（App 调用 Kotlin）**：

| 方法 | 说明 |
|------|------|
| `ui/initialize` | SDK 初始化，返回能力声明和上下文 |
| `tools/call` | App 内调用 MCP 工具 |
| `ui/message` | App 发送自定义消息 |
| `ui/open-link` | 请求打开外部链接 |
| `notifications/message` | 发送通知消息 |

**Host → Guest（Kotlin 推送给 App）**：

| 方法 | 说明 |
|------|------|
| `ui/notifications/tool-input` | 工具调用开始，推送参数 |
| `ui/notifications/tool-result` | 工具执行结果 |
| `ui/resource-teardown` | 资源销毁通知 |
| `ui/notifications/initialized` | UI 初始化完成 |
| `ui/notifications/host-context-changed` | Host 上下文变化 |

---

## Prompt Runtime

### 核心架构

```
┌─────────────────────────────────────────────────────────────┐
│                     PromptRuntime (门面)                     │
│  - 统一入口，整合所有组件                                      │
│  - 提供场景化的渲染方法                                        │
└─────────────────────────────────────────────────────────────┘
                              │
        ┌─────────────────────┼─────────────────────┐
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

### 模板分类

| 分类 | 说明 | 模板示例 |
|------|------|----------|
| `INTENT` | 意图识别 | `intent_recognition.json` |
| `EMOTION` | 情感分析 | `emotion_analysis.json` |
| `CHAT` | 聊天对话 | `chat_system.json`（主模板，组合子模板） |
| `IMAGE` | 图片生成 | `image_enhance.json` |
| `MEMORY` | 记忆相关 | `chat_memory_hints.json` |
| `PERSONALITY` | 人格设定 | `chat_core_identity.json` |
| `SCHEDULER` | 日程调度 | `scheduler_ai_daily_generate.json` |

### 模板文件结构

```
assets/prompts/
├── agent/                    # Agent 相关模板
│   ├── orchestrator_system_template.json
│   ├── react_summarize_template.json
│   └── react_system_template.json
│
├── analysis/                # 分析类模板
│   ├── emotion_analysis_template.json
│   ├── image_enhance_template.json
│   └── intent_recognition_template.json
│
├── chat/                    # 聊天子模板（组合式）
│   ├── chat_behavior_params_template.json
│   ├── chat_core_identity_template.json
│   ├── chat_examples_template.json
│   ├── chat_location_time_template.json
│   ├── chat_memory_hints_template.json
│   ├── chat_pronoun_guidance_template.json
│   ├── chat_simple_template.json
│   ├── chat_style_guidance_template.json
│   ├── chat_system_template.json        # 主模板
│   └── chat_tool_context_template.json
│
├── scheduler/               # 日程调度模板
│   ├── scheduler_ai_daily_generate_template.json
│   ├── scheduler_ai_reminder_template.json
│   ├── scheduler_selfie_prompt_template.json
│   └── scheduler_user_reminder_template.json
│
└── tools/                   # 工具定义（不作为 prompt 加载）
    ├── app_tools.json, device_tools.json
    ├── info_tools.json, schedule_tools.json, screen_tools.json
```

### 缓存策略

**两级缓存架构**：

- **静态缓存**（跨会话共享）：
  - 模板：`chat_style_guidance`、`chat_pronoun_guidance`
  - Key：templateId

- **动态缓存**（会话级隔离）：
  - Key：templateId + contextHash
  - LRU 淘汰（最大 100 条）
  - 会话切换时自动清空

---

## 情感智能系统

### 28 种情感分类

**正向情感**：JOY, EXCITEMENT, CONTENTMENT, AFFECTION, GRATITUDE, HOPE, PRIDE, SERENITY, AMUSEMENT

**负向情感（悲伤类）**：SADNESS, GRIEF, LONELINESS, DISAPPOINTMENT, MELANCHOLY

**负向情感（愤怒类）**：ANGER, FRUSTRATION, ANNOYANCE, RESENTMENT

**负向情感（恐惧类）**：FEAR, ANXIETY, WORRY, INSECURITY, OVERWHELMED

**负向情感（其他）**：DISGUST, ENVY, SHAME, GUILT, EMBARRASSMENT, EXHAUSTION

**中性情感**：SURPRISE, CONFUSION, CURIOSITY, NEUTRAL

**特殊情感**：IRONY, SARCASM, LOVE

### 行为状态机

非对称阻尼机制模拟真实情绪变化：

```
用户消息 → EmotionAnalyzer.analyze() → BotEmotionManager.updateOnUserMessage()
                                                      │
                                                      ▼
                                            BehaviorStateMachine.updateParams()
                                                      │
                    ┌─────────────────────────────────┼─────────────────────────────────┐
                    ▼                                 ▼                                 ▼
           负面触发快                              恢复慢                           状态转换
      ACTIVATION_FACTOR=0.7              RECOVERY_FACTOR=0.25                  │
                                                                      被骂 → 立刻生气
                                                                      被安抚 → 慢慢恢复
```

### Bot 情感衰减机制

- **时间衰减**：每 30 分钟检查，愤怒衰减最慢（10%/h），快乐最快（30%/h）
- **轮次衰减**：每轮对话负面-5%，正面-8%

---

## 记忆系统

### 短期记忆（SlidingWindowMemory）

- 每会话保留最近 10 条消息
- 全局最多 500 条消息
- LRU 缓存，允许 GC 回收
- 支持持久化到本地存储

### 长期记忆（知识图谱）

- 通过 V2 API 与后端记忆服务通信
- 批量写入：积累 6 条消息时发送
- 检索缓存：5 分钟 TTL

### 协作模式

```
┌─────────────────────────────────────────────────────────┐
│                    ContextManager                        │
│  (协调短期记忆 + 长期记忆的统一入口)                       │
├─────────────────────────────────────────────────────────┤
│  ┌──────────────────┐    批量写入    ┌────────────────┐ │
│  │ SlidingWindowMemory │ ──────────→ │ MemoryApiClient │ │
│  │    (短期记忆)       │   积累 6 条   │  addMemoryBatch│ │
│  └──────────────────┘              └────────────────┘ │
│           ↑                                    ↓          │
│           │         检索召回           ┌────────────────┐ │
│           └─────────────────────────── │ MemoryApiClient │ │
│                   查询请求              │  searchMemories │ │
│                                        └────────────────┘ │
└─────────────────────────────────────────────────────────┘
```

---

## 本地工具系统

### 工具分类

| 类型 | 工具 | 说明 |
|------|------|------|
| 设备控制 | DeviceTool | 设备信息、音量、屏幕等 |
| 系统操作 | SystemTool | 截图、弹窗、设置等 |
| 网络管理 | NetworkTool | WiFi、流量、热点 |
| 应用管理 | AppTool | 安装、卸载、启动 |
| 定时任务 | ScheduleTool | 提醒、闹钟 |
| 无障碍 | AccessibilityTool | UI 树获取、手势操控 |
| Shell | ShellTool | Shizuku Shell 执行 |
| 其他 | NewsTool, ScreenshotTool, VisionTool, LocationTool | - |

### 工具执行流程

```
Agent 工具调用请求
        │
        ▼
ToolExecutor.execute()
        │
        ├── 熔断检查（circuitBreaker.canCall）
        │
        ├── 判断工具类型
        │     │
        │     ├── Local Tool → LocalToolCenter.callByMethodNameSuspend()
        │     │                      │
        │     │                      ▼
        │     │              ToolInvoker.invokeSuspend()
        │     │                      │
        │     │                      ▼
        │     │              Suspend 函数反射调用
        │     │
        │     └── MCP Tool → MCPManager.invokeTool()
        │
        └── 记录成功/失败到熔断器
```

### AccessibilityTool 核心功能

替代原 UITreeTool，提供 UI 树获取和手势操控：

| 方法 | 功能 |
|------|------|
| `getUITree()` | 获取当前屏幕 UI 树结构 |
| `a11yTap(x, y)` | 无障碍点击 |
| `a11yLongPress(x, y, duration)` | 无障碍长按 |
| `a11ySwipe(x1, y1, x2, y2, duration)` | 无障碍滑动 |
| `a11yInputText(text)` | 无障碍输入文本 |
| `globalAction(action)` | 全局动作（back/home/recent 等） |
| `clickByText(text, index)` | 按文本查找并点击元素 |
| `waitForElement(text, timeout)` | 等待元素出现 |
| `scrollToFind(text, direction, maxScrolls)` | 滚动查找元素 |
| `getCurrentPageInfo()` | 获取当前页面基本信息 |

---

## LLM Provider 架构

### Provider 层次

```
LLMConnector (接口)
    │
    ├── DoubaoProvider（独立实现，/responses 端点）
    │
    └── OpenAICompatibleProvider（抽象基类）
            ├── OpenAIProvider
            ├── DeepSeekProvider
            ├── QwenProvider（扩展图片支持）
            ├── LocalProvider
            └── AnthropicProvider（占位）
```

### SharedHttpClient

全局单例 OkHttpClient，所有 Provider 复用同一连接池：

```kotlin
object SharedHttpClient {
    val instance = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}
```

---

## 构建与运行

```bash
# Debug 构建
./gradlew assembleDebug

# Release 构建
./gradlew assembleRelease
```

---

## 开发指南

### 添加新的意图类型

1. 在 `IntentType.kt` 添加新枚举值
2. 在 `ReActChatCoordinator` 添加路由判断（如需走 ReAct 循环）
3. 创建对应的 `XxxStrategy` 实现 `ResponseStrategy`
4. 在 `ResponseStrategyFactory` 注册策略

### 添加新的 Agent Skill

1. 在 `assets/skills/` 创建 `.md` 文件
2. 定义 YAML frontmatter 元数据：
   ```yaml
   ---
   id: my_skill
   name: 技能名称
   domain: local
   triggerKeywords: [关键词1, 关键词2]
   priority: 10
   toolNames: [tool1, tool2]
   ---
   ```
3. 编写 Skill 正文内容

### 添加新的本地工具

1. 在 `infra/localtool/tools/` 创建工具类
2. 使用 `@ToolMethod` 注解标记公共方法
3. 在 `LocalToolRegistry.registerDefaultTools()` 注册工具实例

### 添加新的 Prompt 模板

1. 在 `assets/prompts/` 创建 `.json` 文件
2. 定义模板结构：
   ```json
   {
     "id": "my_template",
     "category": "CHAT",
     "template": "内容...",
     "variables": [
       {"name": "var1", "type": "STRING", "required": true}
     ]
   }
   ```
3. 调用 `promptRuntime.reload()` 热更新

---

## 许可证

MIT License