## HyperPortal 0.3.1

本版本为**全屏识别 (Beta)** 新增**背部轻敲（两下 / 三下）**零新增作用域唤醒与 **View/Canvas 文本提取优先**管线，接入端侧 AICR `INerService` 并完善高精度智能操作建议与 `https://` App Links 解析，同时新增触发振动与关闭 OCR 开关，并将 **Miuix Glass 文本分词**中的「词典」替换为「存入中转站」。

### 全屏识别 (Beta)

- **背部轻敲手势唤醒**：在 `system_server` 内直接拦截原生 `ShortCutActionsUtils.triggerFunction`（仅需现有 `system` 作用域，无需新增 `com.miui.securitycore`），支持独立接管「背部轻敲两下 / 三下」触发全屏识别；保留系统原生防误触、游戏模式/水下模式/儿童空间/锁屏/灭屏保护与 600ms 防抖。
- **View / Canvas 文本提取优先**：增强 `ScreenRecViewCollector` 对 View 与自绘 Canvas 文本及逐字坐标的采集，识别时优先采用原生文本，减少对 OCR 的依赖。
- **实用开关与稳定性**：在「全屏识别 (Beta)」页新增「启用全屏 OCR 识别」（可关闭以仅使用 View / Canvas 纯提取）与「触发时振动反馈」开关；修复空截屏等异常退出场景下的未初始化崩溃。

### 智能操作建议优化

- **端侧 AICR 实体识别**：新增 `AicrNerClient` 直连系统 `com.xiaomi.aicr.plugin.INerService`（`extractForScreenRecognition`），异步无损更新实体建议，并移除易在试卷/正文场景误报的正则地址兜底。
- **App Links 解析修复**：为无 scheme 域名（如 `github.com/...`）补充 `http://` → `https://` 升级探测，修复仅声明 `https://` 的 Android App Links（如 GitHub 客户端）无法匹配直达选项的问题。
- **高精度本地规则**：融合 ShortX 链接直达规则与 Tier-1 高精度匹配（邮箱、手机号与常用服务热线、含晚间时段的严格日程、快递单号、国内航班、列车车次）。

### Miuix Glass 文本分词

- 将 Miuix Glass 底部抽屉操作栏的「词典」按钮替换为「存入中转站」（图标为 `MiuixIcons.Symbol.Import`），通过 `TransferDockContract.ACTION_SAVE_TRANSFER_DOCK` 复用 SystemUI 中转站写入与原生提示反馈（经典锤子样式保持不变）。

### 安装包与版本信息

- `HyperPortal.apk`：主应用与 LSPosed 模块（版本 `0.3.1`，versionCode `25`），云端 R8 构建并保留 mapping。
- `AES-patched.apk`：ContentCatcher 的 AES Hook（基础版本 `5.1.9`，versionCode `1000000062`，包含全屏识别 View / Canvas 文本采集增强），保持未混淆。

更新后请重新启动系统框架使 `system_server` 新钩子（含背部轻敲接管）生效；更新 AES Hook 后，请手动彻底关闭并重新打开目标应用。

**Full Changelog**: https://github.com/Leaf-tk/HyperPortal/compare/v0.3.0...v0.3.1
