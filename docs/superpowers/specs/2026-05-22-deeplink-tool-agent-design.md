# DeepLink 工具与 Agent 设计

## 概述

在 `localtool/tools/` 下新增 `DeepLinkTool`，支持通过 DeepLink URI 打开第三方应用，内置常用模板和应用检测能力。在 `agent/executor/` 下新增 `DeepLinkAgent` 作为工具执行器注册到 `AgentRegistry`。

## 组件

### 1. DeepLinkTool

**位置**: `app/src/main/java/com/example/chat/infra/localtool/tools/DeepLinkTool.kt`

**内置模板**（来自参考文件）:

| 模板名 | URI | 包名 |
|--------|-----|------|
| meituan_food | imeituan://www.meituan.com/waimai/home | com.sankuai.meituan |
| meituan_search | imeituan://www.meituan.com/search?q={query} | com.sankuai.meituan |
| eleme_home | eleme://search | me.ele |
| amap_route | amap://route/plan?... | com.autonavi.minimap |
| amap_navi | amap://navi?... | com.autonavi.minimap |
| amap_search | amap://search?keyword={query}&... | com.autonavi.minimap |
| didi_call | diditaxi:// | com.sdu.didi.psnger |
| baidu_map_route | baidumap://map/direction?... | com.baidu.BaiduMap |
| weixin_scan | weixin://scanqrcode | com.tencent.mm |
| weixin_pay | weixin://pay | com.tencent.mm |
| alipay_scan | alipays://platformapi/startapp?appId=10000007 | com.eg.android.AlipayGphone |
| alipay_pay | alipays://platformapi/startapp?appId=20000056 | com.eg.android.AlipayGphone |
| alipay_transfer | alipays://platformapi/startapp?appId=20000200&... | com.eg.android.AlipayGphone |
| netease_search | orpheus://search?keyword={query} | com.netease.cloudmusic |
| qqmusic_search | qqmusic://qq.com/ui/search?key={query} | com.tencent.qqmusic |
| douyin_search | snssdk1128://search?keyword={query} | com.ss.android.ugc.aweme |
| bilibili_search | bilibili://search?keyword={query} | tv.danmaku.bili |
| bilibili_video | bilibili://video/{bvid} | tv.danmaku.bili |
| doubao_chat | doubao://chat?message={query} | com.larus.nova |
| tongyi_chat | tongyi://chat?message={query} | com.aliyun.aichat |
| web | {url} | null |
| tel | tel:{phone} | null |
| sms | sms:{phone}?body={message} | null |
| email | mailto:{email}?subject={subject}&body={body} | null |

**方法**:

- `openDeepLink(uri: String)` — 直接通过 URI 打开
- `openByTemplate(templateName: String, params: String)` — 通过模板名 + JSON 参数打开
- `checkAppInstalled(packageName: String)` — 检测应用是否已安装
- `listTemplates()` — 列出所有可用模板

### 2. DeepLinkAgent

**位置**: `app/src/main/java/com/example/chat/core/agent/executor/DeepLinkAgent.kt`

继承 `ToolExecutorAgent`，通过 `LocalToolCenter` 调用 `DeepLinkTool`。使用 `@Singleton` + `@Inject constructor` 让 Hilt 自动提供。

### 3. 注册改动

- `LocalToolRegistry.registerDefaultTools()` — 添加 `DeepLinkTool`
- `LocalToolCenter.inferToolClass()` — 添加方法名映射
- `AgentRegistry` 构造函数 — 注入 `DeepLinkAgent`
- `device_control_tools.json` — 添加 4 个工具定义
