# SettingsActivity 拆分设计文档

## 背景

SettingsActivity.kt 当前有 1000+ 行代码，承担了过多职责，包括：
- 模型配置（主模型、意图识别、情感识别、行程解析、图片生成）
- 语音配置（豆包语音、TTS、实时语音、唤醒词）
- 数据管理（清除聊天、清除日志）
- 其他设置（模型参数、用户头像、API Key 等）

这导致代码难以维护和测试。

## 目标

将 SettingsActivity 按职责拆分为多个 Helper 类，保持 Activity 作为入口，但逻辑分散到独立的管理类中。

## 设计原则

1. **最小修改原则** - Activity 对外接口不变，仅内部实现重构
2. **单一职责** - 每个 Helper 只负责一类配置
3. **依赖注入** - Helper 通过构造函数接收依赖，便于测试
4. **生命周期感知** - Helper 持有 Activity 引用，可访问 Context 和 lifecycleScope

## 架构

```
SettingsActivity
    ├── ModelConfigHelper      # 模型配置管理
    ├── VoiceConfigHelper      # 语音配置管理
    ├── DataManagementHelper   # 数据管理
    └── SettingsHelper         # 其他设置项
```

## 文件结构

```
ui/settings/
├── SettingsActivity.kt              # 主 Activity（精简后 ~200 行）
├── helpers/
│   ├── ModelConfigHelper.kt         # 模型配置 (~300 行)
│   ├── VoiceConfigHelper.kt         # 语音配置 (~200 行)
│   ├── DataManagementHelper.kt      # 数据管理 (~100 行)
│   └── SettingsHelper.kt            # 其他设置 (~200 行)
└── ModernDialogHelper.kt            # 现有弹窗工具类（不变）
```

## 详细设计

### 1. ModelConfigHelper

**职责**：管理所有 LLM 模型的配置弹窗和状态

**依赖**：
- `Activity` 引用
- `PreferencesStorage`
- `SecureStorage`
- `Binding` 引用

**状态变量**：
```kotlin
private var currentProvider: String = "openai"
private var currentBaseUrl: String = ""
private var currentModelId: String = ""
private var intentProvider: String = "openai"
private var intentBaseUrl: String = ""
private var intentModelId: String = ""
// ... 其他模型状态
```

**方法**：
```kotlin
class ModelConfigHelper(
    private val activity: SettingsActivity,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val binding: ActivitySettingsBinding
) {
    fun loadSettings() { ... }
    fun showProviderSelectionDialog() { ... }
    fun showModelConfigDialog() { ... }
    fun showIntentLLMConfigDialog() { ... }
    fun showEmotionLLMConfigDialog() { ... }
    fun showItineraryLLMConfigDialog() { ... }
    fun showImageGenConfigDialog() { ... }

    private fun getDefaultBaseUrl(provider: String): String { ... }
    private fun getDefaultModelId(provider: String): String { ... }
    private fun getProviderDisplayName(provider: String): String { ... }
}
```

---

### 2. VoiceConfigHelper

**职责**：管理所有语音相关配置

**依赖**：
- `Activity` 引用
- `PreferencesStorage`
- `SecureStorage`
- `WakeWordFloatingManager`
- `Binding` 引用

**方法**：
```kotlin
class VoiceConfigHelper(
    private val activity: SettingsActivity,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val wakeWordFloatingManager: WakeWordFloatingManager,
    private val binding: ActivitySettingsBinding
) {
    fun loadSettings() { ... }
    fun showDoubaoConfigDialog() { ... }
    fun showDoubaoTTSConfigDialog() { ... }
    fun showRealtimeVoiceConfigDialog() { ... }

    private fun loadWakeWordSettings() { ... }
    private fun updateWakeWordStatus(enabled: Boolean) { ... }
    private fun loadDoubaoSettings() { ... }
    private fun loadRealtimeVoiceSettings() { ... }
}
```

---

### 3. DataManagementHelper

**职责**：管理数据清除操作

**依赖**：
- `Activity` 引用
- `ChatDatabase`
- `MessageDao`
- `SessionDao`
- `RoleManager`
- `Binding` 引用

**方法**：
```kotlin
class DataManagementHelper(
    private val activity: SettingsActivity,
    private val chatDatabase: ChatDatabase,
    private val messageDao: MessageDao,
    private val sessionDao: SessionDao,
    private val roleManager: RoleManager
) {
    fun showClearChatDialog() { ... }
    fun showClearLogsDialog() { ... }

    private fun showClearChatSelectionDialog(sessionItems: List<SessionItem>) { ... }
    private fun showConfirmClearChat(item: SessionItem) { ... }
}

private data class SessionItem(
    val session: SessionEntity,
    val roleName: String
)
```

---

### 4. SettingsHelper

**职责**：管理其他杂项设置

**依赖**：
- `Activity` 引用
- `PreferencesStorage`
- `SecureStorage`
- `Binding` 引用

**方法**：
```kotlin
class SettingsHelper(
    private val activity: SettingsActivity,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val binding: ActivitySettingsBinding
) {
    fun loadSettings() { ... }
    fun showModelParamsDialog() { ... }
    fun showMaxRecursionsDialog() { ... }
    fun showMemoryApiUrlDialog() { ... }
    fun showArkApiKeyConfigDialog() { ... }
    fun handleAvatarSelected(uri: Uri) { ... }

    private fun updateParamsSummary() { ... }
    private fun updateMaxRecursionsDisplay() { ... }
    private fun loadUserAvatar() { ... }
    private fun loadMemoryApiUrlSettings() { ... }
}
```

---

### 5. SettingsActivity（重构后）

**职责**：作为入口，协调各 Helper，处理生命周期

```kotlin
@AndroidEntryPoint
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    @Inject lateinit var preferencesStorage: PreferencesStorage
    @Inject lateinit var secureStorage: SecureStorage
    @Inject lateinit var chatDatabase: ChatDatabase
    @Inject lateinit var messageDao: MessageDao
    @Inject lateinit var sessionDao: SessionDao
    @Inject lateinit var roleManager: RoleManager
    @Inject lateinit var wakeWordFloatingManager: WakeWordFloatingManager

    private lateinit var modelConfigHelper: ModelConfigHelper
    private lateinit var voiceConfigHelper: VoiceConfigHelper
    private lateinit var dataManagementHelper: DataManagementHelper
    private lateinit var settingsHelper: SettingsHelper

    private val avatarPickerLauncher = registerForActivityResult(...)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initHelpers()
        setupToolbar()
        loadAllSettings()
        setupListeners()
    }

    private fun initHelpers() {
        modelConfigHelper = ModelConfigHelper(this, preferencesStorage, secureStorage, binding)
        voiceConfigHelper = VoiceConfigHelper(this, preferencesStorage, secureStorage, wakeWordFloatingManager, binding)
        dataManagementHelper = DataManagementHelper(this, chatDatabase, messageDao, sessionDao, roleManager)
        settingsHelper = SettingsHelper(this, preferencesStorage, secureStorage, binding)
    }

    private fun loadAllSettings() {
        modelConfigHelper.loadSettings()
        voiceConfigHelper.loadSettings()
        settingsHelper.loadSettings()
    }

    private fun setupListeners() {
        // 模型配置
        binding.btnSelectProvider.setOnClickListener { modelConfigHelper.showProviderSelectionDialog() }
        binding.btnConfigParams.setOnClickListener { settingsHelper.showModelParamsDialog() }
        // ... 其他监听器
    }
}
```

## 实现步骤

1. 创建 `helpers` 目录
2. 创建 `ModelConfigHelper.kt`，迁移模型配置相关代码
3. 创建 `VoiceConfigHelper.kt`，迁移语音配置相关代码
4. 创建 `DataManagementHelper.kt`，迁移数据管理相关代码
5. 创建 `SettingsHelper.kt`，迁移其他设置相关代码
6. 重构 `SettingsActivity.kt`，使用 Helper 类
7. 编译验证，确保无错误

## 风险与注意事项

1. **Context 使用** - Helper 中使用 Activity 引用时注意内存泄漏，避免持有 Activity 的静态引用
2. **生命周期** - Dialog 显示时检查 `isFinishing` 和 `isDestroyed`
3. **协程作用域** - Helper 使用 `activity.lifecycleScope` 启动协程
4. **测试** - 重构后需要手动测试所有设置项功能
