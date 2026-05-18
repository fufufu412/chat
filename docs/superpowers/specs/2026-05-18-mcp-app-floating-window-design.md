# MCP App 悬浮窗功能设计

## 概述

为 MCP App 消息的 WebView 添加悬浮窗模式，允许用户将 WebView 从聊天消息中"拖出"为可移动的悬浮窗，同时原消息位置显示模糊化蒙版。

## 需求

1. 交换放大按钮和关闭按钮位置
2. 在放大按钮左侧添加悬浮窗图标按钮
3. 点击悬浮窗按钮后，WebView 在聊天界面中悬浮显示
4. 悬浮窗默认靠左上方显示，用户可自行移动和调整大小
5. 原消息位置模糊化显示

## 方案选择

**选择方案 B：View 层级悬浮窗**

- 无需 `SYSTEM_ALERT_WINDOW` 权限
- 生命周期跟随 Activity，管理简单
- 模糊化效果实现自然
- 在聊天场景下，仅需在当前 Activity 内悬浮即可

## 详细设计

### 1. 按钮布局调整

**当前** (headerContainer 从左到右)：
```
[Chrome圆点] [应用名称] [关闭按钮] [放大按钮]
```

**调整后**：
```
[Chrome圆点] [应用名称] [悬浮窗按钮] [放大按钮] [关闭按钮]
```

### 2. 悬浮窗按钮

- 图标：`ic_float_window`（窗口+浮动箭头样式）
- 位置：放大按钮左侧
- 点击行为：将 WebView 从消息气泡移至悬浮窗

### 3. 悬浮窗组件：MCPAppFloatingView

#### 结构

```
MCPAppFloatingView (FrameLayout)
├── 标题栏 (LinearLayout, horizontal)
│   ├── Chrome 风格圆点
│   ├── 应用名称 (TextView)
│   ├── 还原按钮 (回到消息气泡)
│   └── 关闭按钮 (关闭悬浮窗)
├── WebView 容器 (FrameLayout)
│   └── WebView (从消息气泡移入)
└── 调整大小手柄 (View, 右下角)
```

#### 拖拽实现

- 标题栏 `setOnTouchListener` 处理 `ACTION_MOVE`
- 更新容器的 `x/y`（或 `translationX/Y`）
- 边界约束：不超出屏幕范围（留 8dp 边距）
- 惯性滚动：可选，暂不实现

#### 调整大小实现

- 右下角拖拽手柄 View
- `setOnTouchListener` 处理 `ACTION_MOVE`
- 更新容器的 `layoutParams.width/height`
- 最小尺寸：200x250dp
- 最大尺寸：屏幕宽高 - 32dp

#### 默认参数

- 位置：左上方，margin 16dp
- 尺寸：屏幕宽度 60% x 屏幕高度 50%
- 圆角：12dp
- 阴影：elevation 8dp
- 背景：白色，带圆角和阴影

### 4. 模糊化蒙版

当 WebView 进入悬浮模式时，原消息气泡区域显示：

- 半透明模糊背景（`RenderEffect.createBlurEffect()` API 31+）
- 降级方案：API < 31 时使用半透明灰色蒙版 + "已悬浮" 文字
- 居中显示"已悬浮"提示 + 还原按钮
- 点击还原按钮：将 WebView 从悬浮窗移回消息气泡

### 5. WebView 移动逻辑

关键点：WebView 不能被序列化/复制，只能移动父容器。

```
悬浮化：
1. 从消息气泡的 webViewContainer 中 removeView(webView)
2. 添加到 MCPAppFloatingView 的 webViewContainer
3. 在消息气泡中显示模糊化蒙版
4. 将 MCPAppFloatingView 添加到 ChatActivity 根布局

还原：
1. 从 MCPAppFloatingView 的 webViewContainer 中 removeView(webView)
2. 添加回消息气泡的 webViewContainer
3. 隐藏模糊化蒙版
4. 从 ChatActivity 根布局移除 MCPAppFloatingView
```

### 6. 状态管理

- 使用 `MCPAppFloatingManager` 单例管理所有悬浮窗状态
- 记录 `messageId → FloatingState` 映射
- Activity `onDestroy` 时自动还原所有悬浮 WebView
- RecyclerView 滚动/复用时正确处理悬浮状态

### 7. 文件修改清单

| 文件 | 操作 | 修改内容 |
|------|------|---------|
| `item_message_mcp_app.xml` | 修改 | 交换按钮顺序，添加 btnFloat |
| `MCPAppMessageViewHolder.kt` | 修改 | 悬浮窗按钮点击、模糊化蒙版、还原逻辑 |
| `MCPAppFloatingView.kt` | 新建 | 悬浮窗 View 组件（拖拽、调整大小） |
| `MCPAppFloatingManager.kt` | 新建 | 悬浮窗状态管理 |
| `ChatActivity.kt` | 修改 | 添加悬浮窗容器，生命周期管理 |
| `ic_float_window.xml` | 新建 | 悬浮窗图标 drawable |

### 8. 边界情况

- 同一条消息不能同时悬浮和全屏
- 悬浮状态下点击放大按钮：先还原再打开全屏
- Activity 旋转：还原所有悬浮窗（简化处理）
- 多条 MCP App 消息同时悬浮：支持，每条消息独立悬浮窗
