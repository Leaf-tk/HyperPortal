# 灵感球触发与 TaplusEnhance 兼容调研

本文记录 [Issue #20](https://github.com/Leaf-tk/HyperPortal/issues/20) 中两项后续待办的技术调研结果与方案评估（本次版本仅实现第 1 项「中转站文本编辑与分词完成确认」）。

---

## 1. 超级小爱「灵感球」手势触发调研

### 1.1 核心结论

**完全可行，且不违背「无全屏截图兜底」（AGENTS.md Rule 2）。**

早期误以为灵感球只是无坐标全局入口；实际在 HyperOS 4 上，侧边长滑停顿拉出的「灵感球」可以自由拖动到屏幕任意控件上松手，**具有精确的落点坐标 `(x, y)`**。

### 1.2 参考实现（`peacegm365/TaplusEnhance`）

已在 HyperOS 4 真机确认 `settings list global` 存在 `SideSlideHold=None` 与 `launcher_sidebar_feature_enabled=1`。`TaplusEnhance` 的实现链路分为三段：

1. **手势拦截（`system_server`，`HomeGestureHook.kt`）**
   - 桌面（`com.miui.home`）触发侧滑停顿（`SideSlideHold`）、导航条长按（`NavLongPress`）、导航条双击（`NavDoubleClick`）时，通过 `ActivityManagerService.startService` / `startServiceInPackage` 向 `com.miui.voiceassist / com.xiaomi.voiceassistant.VoiceService` 发送 Intent。
   - Intent 自带 `triggerType`、`voice_assist_function_key`（含 `_up` / `_cancel` 结束与取消信号）以及 `voice_assist_session`。
   - 直接在 `system_server` 拦截上述 `triggerType` 即可接管手势生命周期，**无需修改 `com.miui.home` 底层的 native / Rust 手势代码**。
   - 若要将选项挂入系统桌面手势设置列表，才需要额外增加 `com.miui.home` 作用域（`HomeGestureProvider.kt`）；也可以先仅在 HyperPortal 设置中提供接管开关，复用现有 `system` 作用域。

2. **悬浮球渲染（`XiaoAiIntentBall.kt` / `PortalIntentBall.kt`）**
   - 可通过 `createPackageContext("com.miui.voiceassist", CONTEXT_INCLUDE_CODE | CONTEXT_IGNORE_SECURITY)` 复用小爱原生的 `com.xiaomi.voiceassist.shaderanimation.mgl.intentionalball.IntentionalBallMglTextureView`（调用 `enterFromEdge` / `spawn` / `updateFingerPosition` / `release` / `destroy`，监听 `$a` 回调）。
   - 鉴于内部类与回调名可能随小爱版本变化，建议预留自绘极简悬浮球作为异常降级兜底。

3. **落点语义提取（`BallTouch.java`）**
   - 松手时拿到精确 `(x, y)`，校验目标 `Activity`、`FLAG_SECURE` 和时间戳（1.5s 内）后，在目标应用 UI 线程直接调用单指入口 `Interceptor.l(PointF(x, y), PointF(0, 0), decor)`，对应本项目的 `Bridge.handleAesLongPress(...)`。
   - 全程走 View / Compose 语义树提取，不依赖全屏截图或 OCR，能彻底避开第三方应用的长按冲突。

### 1.3 接入 HyperPortal 的交互限制与方案

Android 的 `View.startDragAndDrop()` 必须在**手指仍按住屏幕**时启动；灵感球松手时触摸已抬起，无法再发起一次原生系统拖拽。可选交互：

- **方案 A（推荐）**：侧滑拉出灵感球并拖到目标控件上松手 → AES 语义提取出内容后，直接弹出 HyperPortal 底部/侧边操作栏（应用目标、复制、分词、保存、进中转站），点击即执行。
- **方案 B**：拖动期间悬停即命中提取，并同时展开目标栏，继续拖动球体至目标图标松手投递（由悬浮窗自身托管命中与投递，不走 `startDragAndDrop`）。

> **说明**：长按电源键仍无落点坐标，不适合做精确控件提取，只适合作为无坐标快捷入口（如打开中转站面板或剪贴板分词）。

---

## 2. 系统传送门与 `TaplusEnhance` 兼容调研

### 2.1 冲突根因

当前 `ohmyAES` 通过重签并覆盖安装 `ContentCatcherOS4.apk`（`com.miui.contentcatcher`）注入 `Bridge.java`（见 `aes/patches/patch_aes_smali.py`），存在两层冲突：

1. **链路截断（影响系统原生传送门）**：
   - `Interceptor.l()` 被整体替换为 `Bridge.handleAesLongPress(...)`，不再回退原生长按处理。
   - `d/c.b` 的 `onContentCatched()` 被替换为 `Bridge.deliverContent(...)`；在 `Bridge.java` 中即便主开关关闭或命中黑名单，也直接 `return` 而未透传回原 `ContentCatcherManager.onContentCatched()`。
2. **包名与签名互斥（影响 `TaplusEnhance` 附加模块）**：
   - `TaplusEnhance` 是增强 `com.miui.contentcatcher` 的 LSPosed 模块，其可选附加模块（`tools/aes-framework/`）通过 Magisk / KernelSU 在框架层面加载 `/dev/taplus/client.jar`（且其中同样复用了本项目的 `Bridge.java`）。
   - 若用户同时安装两套各自替换 `com.miui.contentcatcher` 的方案，会因包名/签名/补丁互斥导致无法共存。

### 2.2 改进路线

- **短期（恢复系统原生传送门共存，低成本）**：
  - 将 `Interceptor.l()` 改为「未触发/未消费拖拽时调用原实现」。
  - 在 `Bridge.deliverContent()` 的禁用、黑名单、横屏屏蔽或未消费分支中透传回原 `ContentCatcherManager.onContentCatched()`。
  - 增加「兼容系统传送门」设置开关。
  - *局限*：仍无法与同样替换/劫持 `com.miui.contentcatcher` 的其他附加模块共存。

- **长期（免覆盖 AES APK，高成本但根治）**：
  - 调研不重打包覆盖 `ContentCatcherOS4.apk` 的客户端加载方式（例如参考 `TaplusEnhance` 的 `aes-framework` 框架叠加机制加载独立客户端 JAR，或直接评估兼容其加载入口）。
  - 可避免系统小版本升级 `ContentCatcher` 导致的 smali 补丁维护负担与包签名冲突。
