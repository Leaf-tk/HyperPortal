## HyperPortal 0.2.6

本版本合并了三个社区 PR，新增双开应用拖拽与跨用户暂存授权、小窗打开目标应用、微信/QQ 动图原图保留和 QQ 聊天原图分辨率优先，并优化了动图源探测的主线程开销。

### 双开应用与跨用户暂存

- 双开应用拖拽由主用户可见的 SystemUI 承载：广播共享真实发送者身份，接收器跨用户监听，system_server 校验来源 UID 与包名后按目标用户授权暂存 URI。
- 修复双开应用拖拽时顶部超级岛或目标应用不显示，以及暂存文件因用户路由与授权失败而退回预览图。
- 隔离目标列表与岛任务，重建时保留已有目标，并兼容岛插件热重载。

### 小窗打开目标应用

- 设置页新增“小窗打开目标应用”开关（默认关闭）。开启后使用 HyperOS/MIUI 小窗 ActivityOptions 打开目标应用；系统不支持或拒绝时回退普通启动。

### 微信 / QQ 动图与 QQ 原图

- 放宽静态缩略图、文件名和 content URI 的动图源探测，保留微信与 QQ 的 GIF/WebP 原始字节；新增微信表情 XML 的 md5、QQ 原图路径等来源。
- QQ 聊天图片按像素面积优先（同面积比编码字节数）选择最优编码源并直接复制原图字节，取不到时使用无损 PNG。
- QQ 聊天行从容器回退提取时，只选择触点下最上层的图片，避免误取聊天背景或其他图片。

### 性能

- 动图源探测改为主线程只捕获轻量 AnimatedProbeSeed，实际对象图遍历移到 staging worker，并加入节点数、操作数与时间硬预算，避免长按主线程的反射扫描。

### 安装包与版本信息

- `HyperPortal.apk`：主应用与 LSPosed 模块（版本 `0.2.6`，versionCode `20`），云端 R8 构建并保留 mapping。
- `AES-patched.apk`：ContentCatcher 的 AES Hook（versionCode `1000000058`），保持未混淆。

更新后请自行让新模块在目标进程生效；更新 AES Hook 后，请手动彻底关闭并重新打开目标应用。

**Full Changelog**: https://github.com/Leaf-tk/HyperPortal/compare/v0.2.5...v0.2.6
