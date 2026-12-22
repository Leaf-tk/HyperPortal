## HyperPortal 0.2.9

本版本为中转站纯文本条目新增编辑能力，打通文本分词页的编辑模式与确认保存流程，并沉淀了后续「灵感球触发」与「TaplusEnhance 兼容」调研文档。

### 中转站文本编辑与分词页确认

- 中转站纯文本卡片操作菜单新增「编辑」（置于「复制」前，含 legacy 弹窗回退），点击后以卡片为中心拉起 `TextSegmentationActivity` 并收起中转站。
- 新增 `TransferDockContract.ACTION_UPDATE_TEXT` 与 `TransferDockManager.updateText(id, newText)`（仅限文本条目，写盘失败自动回滚）；SystemUI 侧通过 `isTrustedStatusCaller` 校验调用方后后台落盘并刷新侧边栏与超级岛中转站。
- `TextSegmentationActivity` 实现真正的编辑模式（`BasicTextField` + `imePadding()` + `adjustResize`）：从中转站点「编辑」进入时直接打开编辑态，点左上角编辑图标可在编辑与分词词块视图间切换并按需重新分词；纯标点/emoji 等无法分词时不再误关闭页面。
- 将右上角「分享」右侧原本无响应的「更多」按钮替换为**「完成」**按钮：中转站编辑模式下携带 `setShareIdentityEnabled(true)` 广播回写原条目并关闭；普通分词模式下编辑态点击确认并切回词块视图，否则关闭页面。

### 文档

- 新增 `docs/灵感球触发与TaplusEnhance兼容调研.md`，记录 Issue #20 中侧滑停顿灵感球触发与系统传送门 / `TaplusEnhance` 兼容路线调研。

### 安装包与版本信息

- `HyperPortal.apk`：主应用与 LSPosed 模块（版本 `0.2.9`，versionCode `23`），云端 R8 构建并保留 mapping。
- `AES-patched.apk`：ContentCatcher 的 AES Hook（基础版本 `5.1.9`，versionCode `1000000060`，本版无变更），保持未混淆。

更新后请自行让新模块在目标进程生效（中转站更新需重启 SystemUI）。

**Full Changelog**: https://github.com/Leaf-tk/HyperPortal/compare/v0.2.8...v0.2.9
