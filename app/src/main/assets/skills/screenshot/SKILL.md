---
name: 屏幕截图
description: 需要获取当前屏幕画面（如 JPEG 文件路径）时使用。两类典型情境：1) 用户显式要求截屏；2) 多步任务中需要确认 UI 当前状态以决定下一步动作（操作后的验证、定位元素位置、检测弹窗等）。截图后若要理解图像内容，再加载 image_understanding
metadata:
  domain: local
  priority: 7
  tools: [captureScreen]
---

# 屏幕截图

## 能力

- `captureScreen(quality)`：截取当前屏幕（包含状态栏与导航栏），保存为 JPEG，返回本地路径

## 何时使用

- 用户原话包含"截屏"、"截图"、"看屏幕"
- 你需要确认当前 UI 状态但当前对话尚无截图（如设备操控的"验证"环节）

## 调用规范

- `quality` 默认 60 即可满足视觉分析；用户明确"高清"再传 80~90
- 截图后若用户问"图里有什么/写了啥"，加载 `image_understanding` 进行视觉分析
- **不要主动连续截图**：一次任务内除非 UI 已改变（点击/输入后），否则复用上次截图路径

## 典型链路

```
用户："帮我截个屏"
→ captureScreen(quality=60)
→ finish（直接回复路径，UI 会自动渲染图片卡片）

用户："看看屏幕上有啥"
→ captureScreen()
→ load_skill("image_understanding")
→ analyzeImage(imagePath=<上一步路径>, question="描述当前屏幕内容")
→ finish
```
