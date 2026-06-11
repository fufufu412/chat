# 环境设置界面密码保护功能实现计划

## 背景

用户希望在进入 `EnvConfigActivity`（环境变量配置界面）之前，增加一个密码验证弹窗，密码在本地加密保存。

## 现有架构

- **环境设置入口**：`SettingsActivity.kt:351` — `btnEnvConfig.setOnClickListener` 启动 `EnvConfigActivity`
- **加密存储**：`SecureStorage` 使用 `EncryptedSharedPreferences`（AES256_GCM），已有的基础设施可直接复用
- **弹窗组件**：`ModernDialogHelper` 提供统一风格的弹窗，包括 `showSingleInputDialog` 可复用

## 实现方案

### 总体思路

在 `SecureStorage` 中增加环境配置密码的存储/读取方法，在 `EnvConfigActivity.onCreate` 中拦截：先弹密码验证弹窗，验证通过才加载内容。

### 详细步骤

#### 1. SecureStorage 增加密码存储方法

文件：`SecureStorage.kt`

在 companion object 中增加 key，在类中增加三个方法：

```kotlin
// companion object
private const val KEY_ENV_CONFIG_PASSWORD = "env_config_password"

// 存储密码
fun storeEnvConfigPassword(password: String) {
    encryptedPrefs.edit().putString(KEY_ENV_CONFIG_PASSWORD, password).apply()
}

// 获取密码
fun getEnvConfigPassword(): String? =
    encryptedPrefs.getString(KEY_ENV_CONFIG_PASSWORD, null)
```

#### 2. EnvConfigActivity 增加密码验证拦截

文件：`EnvConfigActivity.kt`

修改 `onCreate`：
- 注入 `SecureStorage`
- 检查是否已设置密码
- 已设置 → 弹密码验证弹窗，验证通过后才调用 `loadContent()`
- 未设置 → 弹设置密码弹窗，设置后才进入界面

增加方法：
- `showPasswordVerifyDialog()` — 验证密码弹窗
- `showSetPasswordDialog()` — 首次设置密码弹窗

#### 3. 布局文件

复用已有的 `dialog_modern_single_input.xml` 布局（已有 ScrollView + 固定按钮结构），无需新建布局。

### 涉及文件

| 文件 | 修改内容 |
|------|----------|
| `SecureStorage.kt` | 增加 `storeEnvConfigPassword`、`getEnvConfigPassword` 方法 |
| `EnvConfigActivity.kt` | 注入 SecureStorage，onCreate 增加密码拦截逻辑 |

### 验证标准

- 首次进入环境设置界面，弹出"设置密码"弹窗
- 设置密码后自动进入环境设置界面
- 再次进入时弹出"输入密码"验证弹窗
- 密码正确才能进入，错误则提示
- 密码使用 AES256_GCM 加密存储（复用 SecureStorage）
