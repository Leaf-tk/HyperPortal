## HyperPortal 0.2.8

本版本新增内置智能识别目标与双侧边缘触发模式，将 AES 基础包升级至 5.1.9，修复超级岛首次拖拽不显示应用条的问题，并在 AES 应用进程侧支持将拖拽纯文本直贴到目标输入框（保留未命中时的窗口级分享回退）。

### 智能识别目标

- 新增内置智能识别目标（`builtin:smart`）与 `smart_rules.json` 规则集（`SmartActionMatcher`、`SmartRuleStore`、`AndroidSmartPackageProbe`），支持从拖拽文本匹配并直达对应应用/操作。
- 固定智能识别目标在常驻列表中的位置并遵循用户自定义排序。

### 双侧边缘触发模式（#17）

- 触发位置新增「双侧（边缘）」模式，在单次拖拽内由 `DualEdgeTrigger` 管理左右边缘迟滞状态与跨边切换；新增 `DragMotionCoordinates` 与 `PortalDragStatePolicy`，防止旧应用进程广播覆盖双侧状态。
- `ColorOSDockBar`、`GlowView` 与 3D 任务倾斜支持左侧镜像布局；跨屏稀疏跳变时先归零进度再倾斜，避免角度瞬切。
- 新增 `DragMotionCoordinatesTest`、`DualEdgeTriggerTest`、`PortalDragStatePolicyTest` 与 `tests/test_drag_trigger.py`。

### 超级岛首次拖拽修复（#19）

- `TransferDockNativeIsland` 在 `ACTION_DRAG_STARTED` 时按当前窗口补齐摘要监听（`attachCurrent`），提前命中 `installed` 缓存并校验 `ownerType`，修复升级/热重载后首次拖拽不显示应用条的问题。
- `TopIslandAppBarController` 移除 `expansionAttempted` 一次性锁定，允许悬停期间在失败/超时后按悬停时长重试，并避免重复刷 warn 日志。

### AES 5.1.9 与应用进程侧纯文本直贴

- 将 AES 基础包与 smali 补丁更新至 `ContentCatcherOS4.apk`（5.1.9）。
- 统一源/目标窗口 `PortalDragListener`，将 `suppressChildDragTargets()` 限定在当前源窗口，修复曾发起过拖拽的窗口在后续拖入时误拦截子 View 的问题；源窗口 `ACTION_DROP` 仍固定返回 `false` 以保留原生飞回动画。
- 目标窗口在子 View 未消费纯文本拖放时，通过支持回溯穿透空透明容器的 `findDropEditableTarget()` 精确命中普通可编辑 `EditText` / `TextView` 或非密码 Compose `EditableText` 节点并直接插入；未命中输入框时返回 `false`，完整保留 `system_server` 的纯文本 `ACTION_SEND` 窗口级分享回退（微信聊天页自身消费并直发，维持原样）。

### 安装包与版本信息

- `HyperPortal.apk`：主应用与 LSPosed 模块（版本 `0.2.8`，versionCode `22`），云端 R8 构建并保留 mapping。
- `AES-patched.apk`：ContentCatcher 的 AES Hook（基础版本 `5.1.9`，versionCode `1000000060`），保持未混淆。

更新后请自行让新模块在目标进程生效；更新 AES Hook 后，请手动彻底关闭并重新打开目标应用。

**Full Changelog**: https://github.com/Leaf-tk/HyperPortal/compare/v0.2.7...v0.2.8
