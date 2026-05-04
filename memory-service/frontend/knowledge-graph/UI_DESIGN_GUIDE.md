# 知识图谱 UI 美化设计指南

## 一、当前UI缺陷分析

### 1.1 视觉层面
- **色彩层次不足**：现有莫兰迪色系较为单调，缺少渐变和光影层次
- **像素风格不彻底**：虽然使用了方角节点，但整体像素感不够统一
- **阴影处理粗糙**：使用简单的位移阴影，缺少多层次光影效果
- **字体选择普通**：缺乏具有设计感的字体搭配

### 1.2 动画层面
- **过渡不够平滑**：hover/click 动画生硬
- **缺少呼吸感**：元素缺少微妙的持续性动画（如脉动、光晕）
- **加载动画单调**：仅有简单的 spinner，缺少创意
- **节点入场动画单一**：缺少弹性效果

### 1.3 细节层面
- **边角处理**：可加入更精致的像素角装饰
- **边框质感**：可增加像素点阵边框效果
- **节点内部**：可加入像素纹理或渐变

---

## 二、设计方向

### 2.1 色彩体系（莫兰迪色系 + 像素风）

```css
:root {
  /* 主色调 - 柔和灰调 */
  --primary-bg: #F5F3EF;           /* 米白背景 */
  --secondary-bg: #E8E4DD;        /* 暖灰背景 */
  --card-bg: #FAFAF8;              /* 卡片白 */
  --card-bg-hover: #FFFFFF;         /* 卡片悬停 */

  /* 文字色 - 低饱和度 */
  --text-primary: #4A4A4A;         /* 主文字 */
  --text-secondary: #7A7A72;       /* 次要文字 */
  --text-muted: #A8A89E;           /* 弱化文字 */

  /* 边框色 - 像素感 */
  --pixel-border: #5C5C52;         /* 深像素边 */
  --pixel-border-light: #C8C4BC;   /* 浅像素边 */
  --pixel-shadow: rgba(74, 74, 74, 0.25);

  /* 莫兰迪节点色 - 低饱和度 */
  --node-person: #9CAF88;          /* 灰绿 - 人物 */
  --node-event: #D4C8B0;           /* 灰褐 - 事件 */
  --node-activity: #C8A8A0;        /* 灰粉 - 活动 */
  --node-personality: #A8A8C0;     /* 灰紫 - 性格 */
  --node-hobby: #E0C0B0;           /* 奶茶 - 爱好 */
  --node-emotion: #A09080;        /* 灰棕 - 情感 */
  --node-location: #88B0A0;        /* 青灰 - 地点 */
  --node-item: #B0A088;            /* 土黄 - 物品 */
  --node-memory: #A8B5A0;          /* 灰绿 - 记忆 */
  --node-entity: #8EAFC2;          /* 灰蓝 - 实体 */

  /* 强调色 - 像素蓝 */
  --accent-blue: #7A8FA6;
  --accent-blue-light: #A8B8C8;

  /* 状态色 */
  --success: #8FA68A;
  --warning: #C8A878;
  --error: #C89898;
}
```

### 2.2 字体系统

```css
/* 标题字体 - 等宽像素感 */
@import url('https://fonts.googleapis.com/css2?family=Noto+Sans+SC:wght@300;400;500;600;700&display=swap');
@import url('https://fonts.googleapis.com/css2?family=ZCOOL+XiaoWei&display=swap');

:root {
  --font-display: 'ZCOOL XiaoWei', 'Noto Sans SC', sans-serif;
  --font-body: 'Noto Sans SC', -apple-system, sans-serif;
  --font-mono: 'JetBrains Mono', 'Fira Code', monospace;

  /* 字号系统 */
  --text-xs: 10px;
  --text-sm: 12px;
  --text-base: 14px;
  --text-lg: 16px;
  --text-xl: 20px;
  --text-2xl: 24px;
}
```

### 2.3 阴影系统（像素风格多层阴影）

```css
/* 像素风格阴影 - 模拟方块投影 */
:root {
  /* 基础阴影 */
  --shadow-sm: 2px 2px 0 var(--pixel-shadow);
  --shadow-md: 4px 4px 0 var(--pixel-shadow);
  --shadow-lg: 6px 6px 0 var(--pixel-shadow);

  /* 悬停阴影 - 上浮效果 */
  --shadow-hover: 3px 3px 0 var(--pixel-shadow);
  --shadow-hover-lift: 4px 4px 8px rgba(74, 74, 74, 0.3);

  /* 内阴影 - 凹陷效果 */
  --shadow-inset: inset 2px 2px 4px rgba(74, 74, 74, 0.2);

  /* 节点发光 */
  --glow-soft: 0 0 12px rgba(156, 175, 136, 0.4);
  --glow-active: 0 0 16px rgba(156, 175, 136, 0.6);
}
```

---

## 三、组件样式规范

### 3.1 卡片组件

```css
.pixel-card {
  background: var(--card-bg);
  border: 2px solid var(--pixel-border-light);
  box-shadow: var(--shadow-sm);
  transition: all 0.2s ease;

  /* 像素角装饰 */
  position: relative;
}

.pixel-card::before {
  content: '';
  position: absolute;
  top: -2px;
  left: -2px;
  width: 6px;
  height: 6px;
  background: var(--pixel-border);
}

.pixel-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--shadow-md);
  border-color: var(--pixel-border);
}
```

### 3.2 按钮组件

```css
.btn {
  font-family: var(--font-body);
  font-weight: 500;
  padding: 8px 16px;
  border: 2px solid transparent;
  cursor: pointer;
  transition: all 0.15s ease;

  /* 像素风格 */
  box-shadow: var(--shadow-sm);
}

.btn-primary {
  background: var(--node-person);
  color: white;
  border-color: var(--pixel-border);
}

.btn-primary:hover {
  transform: translateY(-1px);
  box-shadow: var(--shadow-md);
}

.btn-primary:active {
  transform: translateY(1px);
  box-shadow: none;
}

.btn-secondary {
  background: var(--card-bg);
  color: var(--text-primary);
  border-color: var(--pixel-border-light);
}

.btn-secondary:hover {
  background: var(--secondary-bg);
  border-color: var(--pixel-border);
}
```

### 3.3 侧边栏样式

```css
.sidebar {
  background: var(--secondary-bg);
  border-right: 3px solid var(--pixel-border-light);

  /* 平滑过渡 */
  transition: transform 0.3s cubic-bezier(0.4, 0, 0.2, 1),
              width 0.3s cubic-bezier(0.4, 0, 0.2, 1);
}

.sidebar-title {
  font-family: var(--font-display);
  font-weight: 500;
  color: var(--text-primary);
  letter-spacing: 2px;
}

/* 用户列表项 */
.user-item {
  padding: 12px 16px;
  margin: 4px 8px;
  background: var(--card-bg);
  border: 2px solid transparent;
  box-shadow: 2px 2px 0 rgba(74, 74, 74, 0.1);

  transition: all 0.2s ease;
}

.user-item:hover {
  transform: translateX(4px);
  box-shadow: 3px 3px 0 rgba(74, 74, 74, 0.15);
  border-color: var(--pixel-border-light);
}

.user-item.active {
  background: var(--node-person);
  color: white;
  border-color: var(--pixel-border);
  box-shadow: var(--shadow-sm);
}
```

### 3.4 头部样式

```css
.header {
  background: linear-gradient(180deg, var(--card-bg) 0%, var(--secondary-bg) 100%);
  border-bottom: 3px solid var(--pixel-border-light);
  box-shadow: 0 2px 8px rgba(74, 74, 74, 0.1);
}

.header-title {
  font-family: var(--font-display);
  font-size: var(--text-2xl);
  color: var(--text-primary);
  letter-spacing: 4px;
}
```

### 3.5 节点样式（D3 SVG）

```css
/* 节点主体 - 像素风格方块 */
.node-body {
  transition: all 0.2s ease;
}

/* 节点悬停 - 发光效果 */
.node:hover .node-body {
  filter: brightness(1.1);
  stroke-width: 4px;
}

/* 节点标签 */
.node-label {
  font-family: var(--font-body);
  font-weight: 600;
  fill: white;
  text-shadow: 1px 1px 2px rgba(0, 0, 0, 0.3);
  pointer-events: none;
}
```

---

## 四、动画规范

### 4.1 过渡曲线

```css
:root {
  /* 缓动函数 */
  --ease-out-expo: cubic-bezier(0.16, 1, 0.3, 1);
  --ease-out-back: cubic-bezier(0.34, 1.56, 0.64, 1);
  --ease-in-out-smooth: cubic-bezier(0.45, 0, 0.55, 1);

  /* 动画时长 */
  --duration-fast: 150ms;
  --duration-normal: 250ms;
  --duration-slow: 400ms;
}
```

### 4.2 微交互动画

```css
/* 悬停上浮 */
.interactive:hover {
  transform: translateY(-2px);
  transition: transform var(--duration-normal) var(--ease-out-expo);
}

/* 点击下压 */
.interactive:active {
  transform: translateY(1px);
  transition: transform var(--duration-fast);
}

/* 卡片悬停 */
.card-hover {
  transition: all var(--duration-normal) var(--ease-out-expo);
}

.card-hover:hover {
  transform: translateY(-4px);
  box-shadow: var(--shadow-lg);
}

/* 边框高亮 */
.border-hover {
  transition: border-color var(--duration-fast);
}

.border-hover:hover {
  border-color: var(--pixel-border);
}
```

### 4.3 入场动画

```css
/* 淡入上移 */
@keyframes fadeInUp {
  from {
    opacity: 0;
    transform: translateY(12px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

/* 弹性缩放 */
@keyframes bounceIn {
  0% {
    opacity: 0;
    transform: scale(0.8);
  }
  60% {
    transform: scale(1.05);
  }
  100% {
    opacity: 1;
    transform: scale(1);
  }
}

/* 节点脉动 */
@keyframes nodePulse {
  0%, 100% {
    filter: brightness(1);
  }
  50% {
    filter: brightness(1.15);
  }
}

/* 加载旋转像素 */
@keyframes pixelSpin {
  0% { transform: rotate(0deg); }
  100% { transform: rotate(360deg); }
}
```

### 4.4 侧边栏切换动画

```css
.sidebar {
  transition: transform 0.35s var(--ease-out-expo),
              opacity 0.25s ease;
}

.sidebar.closing {
  opacity: 0.8;
}

/* 平滑宽度变化 */
.sidebar {
  transition: transform 0.3s var(--ease-out-expo),
              width 0.3s var(--ease-out-expo);
}
```

---

## 五、细节装饰

### 5.1 像素角标

```css
/* 左上角像素装饰 */
.pixel-corner-tl {
  position: relative;
}

.pixel-corner-tl::before {
  content: '';
  position: absolute;
  top: 0;
  left: 0;
  width: 8px;
  height: 8px;
  background: var(--pixel-border);
  clip-path: polygon(0 0, 100% 0, 0 100%);
}

/* 右下角像素装饰 */
.pixel-corner-br {
  position: relative;
}

.pixel-corner-br::after {
  content: '';
  position: absolute;
  bottom: 0;
  right: 0;
  width: 8px;
  height: 8px;
  background: var(--pixel-border);
  clip-path: polygon(100% 0, 100% 100%, 0 100%);
}
```

### 5.2 纹理叠加

```css
/* 噪点纹理 - 纸质感 */
.paper-texture {
  position: relative;
}

.paper-texture::after {
  content: '';
  position: absolute;
  inset: 0;
  background-image: url("data:image/svg+xml,%3Csvg viewBox='0 0 200 200' xmlns='http://www.w3.org/2000/svg'%3E%3Cfilter id='noise'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.65' numOctaves='3' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23noise)'/%3E%3C/svg%3E");
  opacity: 0.03;
  pointer-events: none;
}
```

---

## 六、实施优先级

### P0 - 基础样式升级
1. CSS变量定义（色彩、字体、阴影）
2. 卡片和按钮组件样式
3. 侧边栏过渡动画
4. 头部样式

### P1 - 交互增强
5. 节点hover效果增强
6. 边栏收起/展开动画优化
7. 列表项悬停效果

### P2 - 细节打磨
8. 像素角标装饰
9. 纸质感纹理
10. 加载动画创意化
11. 入场动画优化

---

## 七、文件修改清单

| 文件 | 修改内容 |
|------|---------|
| `src/App.css` | 完整重写，定义所有CSS变量和组件样式 |
| `src/App.jsx` | 仅修改内联样式引用，添加CSS类名，保持交互逻辑不变 |
