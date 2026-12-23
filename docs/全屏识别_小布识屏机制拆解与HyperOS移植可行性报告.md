# 全屏识别：小布识屏与 Flyme Aicy 识屏机制拆解及 HyperOS 移植实现方案

> 日期：2026-12-23  
> 调研样本：  
> - ColorOS 17：`oppo/小布识屏-17.8.2(1708002).apk`、`oppo/new/oplus-framework.jar`、`oppo/oplus-services.jar`  
> - Flyme：`flyme/Aicy识屏-12.2.34(12002034).apk`、`flyme/framework.jar`、`flyme/services.jar`  
> - HyperOS 4：`xiaomi/framework.jar`、`xiaomi/services.jar`、`xiaomi/miui-services.jar`、`xiaomi/传送门_5.1.5.apk`  
> - 真机实测：`com.xiaomi.aicr` V2（设备 `67108759`，型号 `25113PN0EC` / `pudding`）  
> - Google App：`com.google.android.googlequicksearchbox` 端侧 Lens 分包（`split_lens_ondevice_engine_feature_module.apk`、`split_lens_ondevice_engine_play_ml_module.apk`）  
> 分析工具：`dexsql`（MCP）+ 真机日志测量 + 本地源码核查  
> 范围：纯技术调研、菜单对照与实现方案设计，未修改任何源码、Smali、Manifest 或构建脚本。

---

## 0. 摘要（TL;DR）与核心结论

**总体结论：高可行性。最终方案选定「HyperOS 原生 `com.xiaomi.aicr` V2 主引擎 + 小布外围浅模糊视觉 + Flyme 免长按多段划选交互 + 独立去传送门化选择菜单」。**

综合对 ColorOS 17 小布识屏、Flyme Aicy 识屏、Google 圈定即搜以及 HyperOS 4 真机实测的全面拆解，核心结论如下：

1. **小布识屏「文字纯 OCR，仅图片抓原图」**：全屏识屏界面（`CollectInfoActivity` + `SuperTextView`）中的可划选文字 **100% 来自视觉 OCR**（`ViewExtractRunner` 从不调用 `AssistStructure$ViewNode.getText()`）；Framework 层 `OplusViewExtractManager` 仅用于提取原图、实况图和 URL。`AssistStructure.getText()` 仅出现在闪记/文案大师/旧链路中。
2. **真机 `com.xiaomi.aicr` V2 实测仅 ~215ms**：在 `25113PN0EC` 上连续 5 次实测耗时 **209–234ms**（`bind+plugin` 8–25ms、`setImage` 3ms、`text_detected` ~87ms、`text_recognized` ~107ms），配合 **0ms 冻结图 + AGSL 扫光** 已接近“秒出”体感，且 **`AicrV2ResultReader` 解析的 Parcel 协议里已经包含行级多边形、逐字坐标和内置 NER 实体**（当前读取后被丢弃），无需新增 SO 或重型模型。
3. **跨厂优缺点融合**：对比 Flyme Aicy 识屏的 `FindContentCanvas` 拦截方案与 Google 圈定即搜的 LOTS v8 / GOCR 端侧引擎后，不建议在 Android 17 上为省 ~200ms 跨进程 Hook `Canvas.drawText`，也不必逆向提取 Google 私有 `.so`；最优解是复用 `com.xiaomi.aicr` V2 作为主引擎，并**完整复刻 Flyme 的免长按多段累加划选交互（`Lme1` 算法）+ 小布的外围浅模糊视觉（`RenderNode` + `RenderEffect.createBlurEffect` + `clipOutPath`）**。
4. **三大显式入口 & 交互彻底解耦**：
   - 必须提供三大入口：**① App Shortcut（含公开可调起的快捷指令入口）**、**② 可添加的桌面快捷方式（Pinned Shortcut）**、**③ 快捷设置磁贴（QS Tile）**。
   - **交互不接入现有传送门**：全屏识别拥有独立的浮层胶囊菜单与底部多段预览条，绝不拉起现有传送门拖拽栏。
5. **严守 `AGENTS.md` Rule 2 架构边界**：单指长按拖拽提取（`Bridge.java`）保持 100% 语义树提取，失败时绝不降级截屏；全屏识别仅由用户显式入口触发，进程链路与 UI 宿主完全隔离，退出即删除临时截图并释放 `Bitmap`。

---

## 1. ColorOS 17 小布识屏（`v17.8.2`）机制拆解

样本基础信息（`dexsql get_manifest`）：

| 属性 | 值 |
| :--- | :--- |
| 包名 | `com.coloros.colordirectservice` |
| 版本 | `17.8.2`（`versionCode=1708002`） |
| SDK | `minSdkVersion=29` / `targetSdkVersion=37` / `compileSdkVersion=36` |
| Application | `com.coloros.colordirectservice.DirectApplication` |
| 组件规模 | 67 Activity、1 activity-alias、20 Service、36 Provider、7 Receiver |
| 核心权限 | `READ_FRAME_BUFFER`、`SYSTEM_ALERT_WINDOW`、`SYSTEM_OVERLAY_WINDOW`、`INTERACT_ACROSS_USERS_FULL`、`REAL_GET_TASKS`、`QUERY_ALL_PACKAGES`、多项 `com.oplus.permission.safe.*` |
| 原生库（21 个） | 含 `libSlpBase.so` / `libSlpCws.so` / `libSlpParticiple.so` / `libcws.so`（本地分词）、`libCutoutEffect.so` / `libimage-crop.so`（抠图裁剪特效）、`libaiunit_sdk_core.so`（AIUnit 桥）等 |

### 1.1 整体五层架构

```mermaid
flowchart TD
    subgraph L1["1. 系统输入与预截屏层 (oplus-services.jar)"]
        SDM["OplusScreenDirectManager<br/>全局触摸监听 / 双指长按 / 大面积按压"]
        SC1["ScreenCaptureInternal.captureDisplay()<br/>排除自身与浮窗层, 零弹窗抓帧"]
    end

    subgraph L2["2. 系统框架直取层 (oplus-framework.jar)"]
        OSC["OplusScreenCapture<br/>captureDisplay / captureLayers"]
        VEM["OplusViewExtractManager<br/>AssistStructure / BitmapCaptureCanvas / Compose反射"]
        DWD["OplusDirectWindowDump -> OplusDirectViewDump<br/>OplusDirectFindCmds"]
    end

    subgraph L3["3. 小布识屏调度层 (com.coloros.colordirectservice)"]
        IES["InvokeEntranceService<br/>(SIDEBAR / SYSTEM_UI / CONTROL_CENTER / STYLUS / TRIGGER)"]
        CAM["ColorAppServicesManagerClient<br/>registerGestureCallBack + PFD 回传握手"]
        ARR["OcrExtractArranger & ViewExtractArranger<br/>双通道并行调度与遮挡融合"]
    end

    subgraph L4["4. AI 与视觉能力服务层"]
        AIU["com.oplus.aiunit (AIUnitService)<br/>ocr_predetection / ocr_detection / ocr_ar<br/>image_layout_analysis / ocr_text_classify_super"]
        OCRS["com.coloros.ocrservice<br/>旧版兼容 (IOcrEngine / IDetEngine / IClassifyEngine)"]
        QR["com.coloros.ocrscanner<br/>RemoteBarCodeService"]
        CUT["CutoutActivity (云端 Matting)<br/>+ libCutoutEffect.so / libimage-crop.so"]
        NLP["ColorOSAiService<br/>libSlpCws / libcws / TextCNN_Attention.ncnn"]
    end

    subgraph L5["5. 全屏冻结交互层 & 传送门联动"]
        ACT["CollectInfoActivity (BaseCollectionActivity)<br/>CollectAnimWindow + pass0.fs 极光着色器"]
        STV["SuperTextView / CircleViewLayout / QrMaskView<br/>FocusMenuView (31 项菜单类型)"]
        PORTAL["View.startDragAndDrop()<br/>/.OplusDragAndDrop/com.coloros.colordirectservice"]
    end

    SDM --> SC1
    SDM -->|"bindServiceAsUser"| CAM
    SC1 -.->|"PFD 异步写图"| CAM
    IES --> ARR
    CAM --> ARR
    OSC --> ARR
    VEM --> ARR
    DWD --> ARR
    ARR --> AIU
    ARR --> OCRS
    ARR --> QR
    ARR --> NLP
    ARR --> ACT
    ACT --> STV
    STV --> CUT
    STV --> PORTAL
```

### 1.2 触发机制、零延迟预截屏与 PFD 跨进程回传

核实自 `oplus-services.jar`（`OplusScreenDirectManager`）与 `小布识屏.apk`（`ColorAppServicesManagerClient`）：

1. **手势监听与防冲突**：`OplusScreenDirectManager` 通过 `onInputEventCall(InputEvent)` / `onTouch(MotionEvent)` 监听全局指针事件，支持双指长按、单指长按与大面积按压，并借助 `OplusScreenDragUtil.isDragState()` 避开单手模式。
2. **多入口汇总（`TriggerType`）**：枚举包含 `SIDEBAR`、`SYSTEM_UI`（含截屏编辑器联动）、`CONTROL_CENTER`、`STYLUS`、`TRIGGER`，统一汇入 `InvokeEntranceService` 或 `ColorAppServicesManagerClient`。
3. **触发即预截屏 + 图层排除**：
   - `startDirectService(int pressType)` 在 `pressType == 1` 时，**在 `bindServiceAsUser()` 之前**即调用 `screenCaptureByScreenCapture()`，将抓帧耗时隐藏在拉起服务的过程中。
   - 通过 `OplusWindowManager.getVisibleWindowInfo(0)` 枚举窗口，经 `isExcludeLayers()` 与 `isCaptureBlackListLayers()` 构造 `excludeLayers` 数组，排除小布自身、权限弹窗、侧边栏（`OplusOSEdgeFloatBar` / `ColorOSEdgePanel`）、小窗/PIP（`windowingMode == 100` / `2`）及系统栏（`type == 2019` / `2024`）。
   - 调用 `ScreenCaptureInternal.captureDisplay(DisplayCaptureArgs)` 直接取得 `ScreenshotHardwareBuffer`，完全绕开 `MediaProjection` 弹窗授权；同时检查 `containsSecureLayers()`。
4. **绕过 Binder 1MB 限制的 PFD 回传握手**：

```mermaid
sequenceDiagram
    autonumber
    participant Sys as "system_server (OplusScreenDirectManager)"
    participant Client as "ColorAppServicesManagerClient"
    participant UI as "CollectInfoActivity / Arranger"

    Sys->>Sys: 1. startDirectService(1)<br/>screenCaptureByScreenCapture() 预抓帧缓存到 mBitmap
    Sys->>Client: 2. bindServiceAsUser()<br/>Intent 携带 action_type_press, 触摸点坐标, support_screen_capture=true
    Client->>Client: 3. registerGestureCallBack(callback)<br/>创建本地临时文件与 ParcelFileDescriptor
    Client-->>Sys: 4. IScreenDirectGestureCallBack.onSetScreenshotFileDescriptor(Bundle{"parcel_file_descriptor"})
    Sys->>Sys: 5. writeBitmapToParcelFileDescriptor(pfd)<br/>异步线程写入截图并关闭 fd
    Client->>UI: 6. 唤醒 BlockingQueue 并传递截图路径
```

### 1.3 双通道内容提取引擎（含“文字纯 OCR”实证澄清）

小布识屏并行运行**视觉识别**与**原图/节点直取**两条通道，但二者的职责边界非常明确：

> [!IMPORTANT]
> **二次实证澄清（“小布文字是不是纯 OCR？”）：是。**  
> 对 `ViewExtractRunner` 的字节码核查表明，全屏识屏主链路**从不调用 `AssistStructure$ViewNode.getText()`**。`CollectInfoActivity` + `SuperTextView` 上可供划选的文字 **100% 来自视觉 OCR**（AIUnit / OCRService），`ViewExtractManager` 与 `ViewExtractRunner` 仅负责提取**高清原图、实况图、URL 与图片遮挡框**。`AssistStructure.getText()` 仅用于闪记、文案大师及部分旧版辅助流程。

#### 通道 A：视觉截屏 + 外部 AI/视觉服务
- **AIUnit 平台调用**：绑定 `com.oplus.aiunit.core.AIUnitService`（大图经 `ShareMemoryHolder` 共享内存传递），兼容旧版 `com.coloros.ocrservice`。
- **核心算子**：`ocr_predetection` / `ocr_detection` / `ocr_ar`（端侧多边形 OCR，辅以 `OcrCloudClient` 云端增强）、`image_layout_analysis`（自动框出可点选图片区域）、`ocr_text_classify_super`（文本意图分类）。
- **二维码**：绑定 `com.coloros.ocrscanner` 的 `RemoteBarCodeService`。
- **主体抠图**：`CutoutActivity` 请求云端 Matting 接口，配合本地 `libCutoutEffect.so` / `libimage-crop.so` 渲染描边特效。
- **本地分词与文本分类**：内置 `ColorOSAiService`，加载 `libSlpCws.so` / `libcws.so` 与 `assets/TextCNN_Attention.ncnn.{bin,param}`。

#### 通道 B：Framework 级原图/实况图直取（`oplus-framework.jar`）

| 组件 | 所在位置 | 核心职责 |
| :--- | :--- | :--- |
| `OplusViewExtractManager` | `oplus-framework.jar` | 在目标应用进程内提取 View 树、硬件快照、`SurfaceView`/`TextureView` 与子视图位图 |
| `AccessibilityHelper` | `oplus-framework.jar` | 辅助采集节点层级与 `boundsInWindow` JSON |
| `BitmapCaptureCanvas` | `oplus-framework.jar` | 自定义 `Canvas` 子类，拦截绘制流程中的原始 `Bitmap` |
| `RenderNodeSnapshotUtil` | `oplus-framework.jar` | 对 `RenderNode` 做局部快照 |
| `ComposeVisibleImageExtractHelper` | `oplus-framework.jar` | 反射 Jetpack Compose 语义节点与 `Painter`，提取可见图片与 URL |
| `RecyclerViewExtractHelper` / `MiniProgramExtraHelper` / `SpecificViewExtractHelper` / `RefPipeline` | `oplus-framework.jar` | 列表、小程序与规则化反射提取管线 |
| `ViewExtractRunner` / `ViewExtractArranger` | `小布识屏.apk` | 结合 `ImageCheckUtils` / `ImageOcclusionUtils` 做遮挡判断，将树内高清原图/实况图与版面分析截图框融合（**不提取 View 文本**） |
| `OplusDirectWindowDump` / `OplusDirectViewDump` | `oplus-services.jar` / `oplus-framework.jar` | 传统补充链路（`OplusDirectFindCmds`） |

### 1.4 全屏冻结交互与外围浅模糊视觉

- **宿主窗口**：`com.coloros.directui.ui.CollectInfoActivity`（继承 `BaseCollectionActivity`），注册息屏/导航监听以自动收起。
- **极光与涂抹动效**：`CollectAnimWindow`（`TextureView`）+ `assets/circle/shaders/pass0.fs`（GLES 3.20 SDF 四色极光：青 `#0FC0F7`、蓝 `#4A85FF`、紫 `#C25CFF`、黄 `#FFC21A`）+ `assets/collectPaint/shaders/*`。
- **外围浅模糊实现（核心可借鉴视觉）**：实证自 `SuperTextView.onDraw` 与辅助类 `Lvf5`：
  1. 使用硬件加速的 `android.graphics.RenderNode` 挂载 `RenderEffect.createBlurEffect(radiusX, radiusY, Shader.TileMode.CLAMP)` 录制冻结截图底图；
  2. 将已识别的文字区域与图片区域合并为 `contentPath`；
  3. 绘制模糊层前执行 `canvas.clipOutPath(contentPath)`（反向裁剪），使**文字和图片主体保持 100% 锐利清晰，仅对外部非内容区域施加柔和浅模糊**，视觉聚焦感极强。
- **交互与拖拽**：支持 `ScreenSelectType`（`TAP` 点选 / `CIRCLE` 自由圈选），选区菜单见 §4；选中后通过 `View.startDragAndDrop` 拖入内容传送门。

---

## 2. Flyme Aicy 识屏（`v12.2.34`）机制与划选交互拆解

样本：`flyme/Aicy识屏-12.2.34(12002034).apk`（`com.meizu.picker`）、`flyme/framework.jar`、`flyme/services.jar`。

### 2.1 Framework 级双通道与两阶段渐进渲染

Flyme 之所以给用户“几乎秒出文字”的体感，核心不在 OCR 更快，而在**绘制层直接截取文字 + 两阶段渐进渲染**：

```mermaid
flowchart LR
    subgraph FW["flyme/framework.jar (com.meizu.internal.picker.*)"]
        SS["ScanScreen"] --> FCC["FindContentCanvas extends Canvas<br/>覆写 drawText / drawTextRun / drawPosText / drawBitmap<br/>+ tryAddBitmapFromShader (BitmapShader)"]
        SS --> WVP["WebViewInfoPicker"]
        FCC --> PI["PageInfo<br/>(mTextList, mImageList, mWebList, mScreenshotUri)"]
        WVP --> PI
    end

    subgraph APP["Aicy识屏.apk (com.meizu.picker)"]
        P1["阶段 1: Lf8.p0(PageInfo)<br/>立刻渲染 mTextList & mImageList (接近 0ms)"]
        P2["阶段 2: 常驻 AlphaMe OCR (Lfp0)<br/>异步补全图片内文字与未命中区域"]
    end

    PI --> P1
    PI -.-> P2
```

- **阶段 1**：`Lf8.p0(PageInfo)` 收到系统收集的 `mTextList` 与 `mImageList` 后立刻可交互，因此普通文字页面几乎无等待；
- **阶段 2**：后台异步调起常驻的 `AlphaMe` OCR（`Lfp0`），把图片中、自绘 Canvas 中未捕获的文字补齐合并。

### 2.2 OPPO 小布 vs Flyme Aicy 方案对比

| 维度 | OPPO 小布识屏 (`v17.8.2`) | Flyme Aicy 识屏 (`v12.2.34`) | 对 `ohmyAES` 的选型结论 |
| :--- | :--- | :--- | :--- |
| **文字提取机制** | 100% 视觉 OCR（AIUnit） | `FindContentCanvas` 拦截绘制树（阶段 1）+ 常驻 `AlphaMe` OCR 补漏（阶段 2） | 不照搬 `FindContentCanvas`；直接走 HyperOS `com.xiaomi.aicr` V2（实测 ~215ms，无跨进程 Canvas Hook 风险） |
| **图片提取机制** | `OplusViewExtractManager` 抓原图/实况图 + 版面分析 | `FindContentCanvas.drawBitmap` / `BitmapShader` | Phase 1 用自由框选裁剪；Phase 2 复用已注入的 AES `Bridge.java` 采集可见图片 Rect 与原图 |
| **首屏出字速度** | 受 OCR 耗时影响 | 文本页几乎 0ms（两阶段渐进） | `aicr` V2 仅 ~0.21s，配合 0ms 冻结图 + 扫光动效已足够跟手 |
| **Android 17 兼容与维护成本** | 独立服务，耦合 OPPO `AIUnit` | 深度改造 `framework.jar`，HWUI/Skia/Compose/WebView 极易因版本升级失效 | 避免侵入式 Hook `Canvas.drawText`，维护成本低得多 |
| **文字选择交互** | 传统点选/划选 + 圆形光环 | **免长按直划 + 多段不连续累加自动拼接 + 反划取消 + 空白吸附 + 放大镜** | **完整复刻 Flyme 交互** |
| **视觉聚焦效果** | **`RenderNode` + `RenderEffect.createBlurEffect` + `clipOutPath` 外围浅模糊** | 常规高亮覆盖 | **完整复刻小布外围浅模糊** |

### 2.3 Flyme 免长按多段划选核心算法（实证自 `PickerTextSelectorView` / `Lme1`）

从 `Aicy识屏.apk` 的 `PickerTextSelectorView` 及其父类 `Lme1`（`TextSlideSelectorView`）反编译核实的完整数据结构与状态机如下，可直接用 Kotlin 精确复刻：

1. **三层数据模型**
   - 行对象 `Lx20`：记录行包围盒、`yRange` 以及 `G: boolean`（`isParagraphEnd`，仅段尾在拼接输出时插 `\n`）；
   - 字符格 `Lw91`：每个字符持有独立包围盒与选中态字段 `j: boolean`（`selected`）；
   - 游标 `Lw91$b(lineIdx, charIdx, wasSelected)`：记录某次命中在文本矩阵中的二维索引及手势开始时是否已选中。

2. **五游标状态机**
   - `h`（`anchor`）：`ACTION_DOWN` 命中的起点游标；
   - `i`（`second`）：`ACTION_MOVE` 离开起点后命中的第二个游标（用于判定本次是“选中”还是“取消”）；
   - `j`（`current`）：当前手指所在的游标；
   - `k`（`maxReached`）与 `l`（`minReached`）：**本次手势**滑动过程中触达的最大/最小游标边界。

3. **六条核心交互规则**
   - **免长按直划**：`onTouchEvent` 的 `ACTION_DOWN` 命中 `r(MotionEvent)` 后立刻置 `g = true` 捕获手势，无需长按等待；若检测到多指（`pointerCount >= 2`），立刻放弃捕获并透传给上层 `ZoomLayout` 做双指缩放/平移。
   - **多段不连续划选自动拼接**：`ACTION_UP` 时**保留所有 `Lw91.j` 标志位**，仅重置五游标；下一次滑动只更新本次手势的 `[minReached, maxReached]` 范围，不会覆盖此前已选中的文本块。
   - **自动按阅读顺序输出**：`getSelectedText()` 按 `lines -> chars` 阅读顺序遍历全部 `selected == true` 字符，且仅在 `Lx20.G == true`（段尾）时插入 `\n`。
   - **反划取消**：若起点与第二个字原本都处于选中态（`h.c && i.c`），本次手势进入取消模式，滑动区间统一置 `selected = false`。
   - **空白区边缘吸附**：滑动中若 `hitTestChar == null`，依据手指 `y` 坐标相对于锚点行上下边缘的位置，自动吸附到下方目标行行尾字（`y > anchor.bottom`）或上方目标行行首字（`y < anchor.top`），避免划出文字边界时选区突然中断。
   - **细节打磨**：划选过程联动系统 `android.widget.Magnifier` 放大镜；在空白区域短按（`< 100ms`）清空全部选区。

---

## 3. OCR 引擎延迟实测与 Google 圈定即搜（LOTS v8 / GOCR）拆解

### 3.1 真机 `com.xiaomi.aicr` V2 性能基准

在真机 `67108759`（型号 `25113PN0EC`，代号 `pudding`）上通过 `logcat` 连续采集 5 次完整拖拽 OCR 链路耗时：

| 阶段 | 实测耗时范围 | 说明 |
| :--- | :--- | :--- |
| `bind + plugin V2` | **8 – 25 ms** | 复用已打通的 `AicrOcrClient` + `AicrAccessHook` |
| `setImage` | **3 ms** | 图像输入传入 AICR |
| `text_detected` | **~87 ms** | 文本行检测 |
| `text_recognized` | **~107 ms** | 文本内容识别 |
| **AICR V2 总耗时** | **209 – 234 ms** | **约 0.21 秒完成全流程识别** |
| `TextSegmentationActivity Displayed` | +82 – 99 ms | 独立 Activity 启动渲染耗时 |
| 端到端 `drop -> Displayed` | **~361 ms** | 含进程拉起与首帧呈现 |

> [!TIP]
> 现有 `PortalSystemUiModule.java:1940-1949` 的 `scaleForOcr()` 上限为 4MP（`4 * 1024 * 1024`，长边 4096）。全屏截图送入 OCR 时，建议单独将长边限制在 **1600 – 1920 px**（同时保存缩放比 `scaleX/scaleY` 用于坐标还原），可在几乎不损失识别率的前提下进一步压低内存占用与检测耗时。

### 3.2 Google App 圈定即搜（`com.google.android.googlequicksearchbox`）OCR 引擎拆解

为验证圈定即搜为何极快，已从设备拉取并分析其 Play Feature Delivery 动态分包：

- `split_lens_ondevice_engine_feature_module.apk`（19 MB）：含 `liblens_ondevice_engine.so`（18.85 MB）。
- `split_lens_ondevice_engine_play_ml_module.apk`（68 MB）：含 `liblens_ondevice_engine_play_ml.so`（18.98 MB）及 `assets/lens_ondevice_text_stack_multiscript_omni/` 模型目录。

**核心模型资产（LOTS v8 / GOCR / Aksara，全 int8 量化 TFLite）：**

| 组件 | 体积 | 作用 |
| :--- | :--- | :--- |
| `detector` | 1.99 MB | 文本行检测 |
| `script_detector` | 647 KB | 语种/文字脚本分类 |
| `han` 识别器 + FST LM | 2.3 MB + 1.2 MB | 中文/CJK 字符识别与语言模型校正 |
| `latin` 识别器 | 1.63 MB | 拉丁字母高速识别 |
| `layout_sort` | 362 KB | 版面阅读顺序重排 |
| `mobile_one_stage_object_detector`（同包） | 9.08 MB | 圈选/主体检测 |
| `barhopper_v3`（同包） | 0.83 MB | 条码/二维码解码 |

**极速成因**：
1. 极轻量 int8 量化模型（中文全栈合计不足 8 MB）；
2. GPU / NNAPI / Hexagon / XNNPACK 硬件加速代理；
3. `tflite_interpreter_pool_min_size` 预热解释器池，省去冷加载开销；
4. 进程内 C++ MediaPipe 流水线零跨进程拷贝；
5. 依托常驻 `VoiceInteractionService` 保持引擎热态。

**为何不直接提取/复用其私有 `.so`**：
- `liblens_ondevice_engine*.so` 仅导出 3–6 个极简 JNI 注册符号；
- 内部由混淆的函数指针注册表与私有 `PageLayoutProto` 驱动，且不暴露任何公开 Binder Service；
- 强行劫持极易随 Google App 更新崩溃且涉及体积与兼容性问题。若未来有跨平台非 HyperOS 诉求，正规同源替代品为 **Google ML Kit Text Recognition v2 Chinese**（依赖 GMS 且需增加 APK 体积）。

### 3.3 引擎选型结论

**直接选用 HyperOS 原生 `com.xiaomi.aicr` V2 作为主引擎**：实测 ~215ms 已足够快、**零 APK 体积膨胀**、天然支持离线端侧运行，并且 Parcel 协议已返回**逐字坐标 + 置信度 + NER 实体**，是当前性价比最高且最稳定的方案。

---

## 4. 小布识屏 vs Flyme Aicy 识屏选择菜单对照与独立菜单设计

根据用户明确要求：**“交互不要现有的传送门，看看小布和 flyme 的选择菜单里有哪些”**，以下为从两款 APK 资源与源码中完整提取的菜单项对照。

### 4.1 文字选中菜单对照

| 分类 | Flyme Aicy 识屏（`res/Si.xml` + `btn_txt_*`） | 小布识屏（`FocusMenuType` 31 项 / `FocusMenuSecondType` 8 项） |
| :--- | :--- | :--- |
| **主栏高频动作** | `AI 搜索`、`解释`、`复制`、`全选`（全选态切`全不选`）、`翻译` | `复制`、`分词`、`翻译`、`搜索`、`分享`、`保存/笔记`（`ActionNotes`） |
| **折叠 / 扩展** | `分享`、`百科` | `批注`（`ANNOTATION`） |
| **AI / 厂商生态** | （合并至 `AI 搜索`、`解释`） | `问小布`（`ASK_XIAOBU`）、`小布记忆`（`AI_MEMORY`） |
| **实体动态项** | `搜索`、`查看地图`、`导航`、`查看详情` | 网址（`WEBSITE`）、电话（`PHONE` -> 二级：拨号/发短信/存号）、邮箱（`EMAIL` -> 二级：发邮件/存邮箱）、地址导航（`NAVIGATION`）、日程/智能日程（`SCHEDULE` / `SMART_SCHEDULE`）、快递（`EXPRESS_DELIVERY`）、航班（`SCHEDULED_FLIGHT`）、火车（`TRAIN`）、书名/音视频（`BOOK_TITLE` / `AUDIO_AND_VIDEO`）、口令/应用直达（`COMMAND_DIRECT` / `APP_DIRECT`） |

### 4.2 图片 / 框选区域菜单对照

| 分类 | Flyme Aicy 识屏（`res/zO.xml` `menu_image_select`） | 小布识屏（`FocusMenuType` / `FocusMenuLiveType` / `menu.action.*`） |
| :--- | :--- | :--- |
| **保存与通用** | `保存`、`分享` | `保存`（`ActionGallery`）、`分享`（`ActionShare`）、`存入笔记`（`ActionNotes`） |
| **快捷社交直达** | `微信`、`QQ` | （交由传送门或系统分享） |
| **编辑与二创** | `编辑`、`贴纸`、`提取滤镜` | `批注`（`ANNOTATION`）、`AI 妙绘`（`AI_PAINTING_CHART` / `AI_PAINTING_STYLE`） |
| **识图 / 购物 / 扫码** | `搜图`、`淘宝`、`搜同款` | `识图/搜同款`（`IDENTIFY_PICTURES` / `ActionRecognizePic`）、`扫码`（`IDENTIFY_CODE`） |
| **AI 图像处理** | — | `AI 抠图`（`AI_CUTOUT`）、`超清画质`（`ULTRA_HD_PIXELS`）、`问小布`、`小布记忆` |
| **实况图专项** | — | `实况识别`（`LIVE_RECOGNITION`）、`恢复选区`（`RESTORE_SELECTION`） |

### 4.3 HyperPortal 全屏识别独立菜单方案（不接入现有传送门）

融合两家高频实用项，剔除厂商绑定私有云项，采用 **Flyme 风格浮层胶囊菜单 + 底部可折叠多段选区预览条**（预览条支持查看已自动拼接的多段文本、单段/一键清空）：

| 触发上下文 | 菜单项（主栏） | 更多 / 动态项 | 底层实现 |
| :--- | :--- | :--- | :--- |
| **文字选中** | `复制`、`分词`、`全选 / 全不选`、`搜索`、`分享` | `翻译`（外跳翻译 App / 网页）；命中实体时在上方或左侧动态展开直达条 | 剪贴板、`TextSegmentationActivity`（`cppjieba`）、浏览器/默认搜索、系统 ShareSheet、`SmartActionMatcher` + AICR NER（打开链接 / 拨号 / 发短信 / 发邮件 / 地图导航 / 查快递 / 应用直达） |
| **图片 / 自由框选** | `保存`、`复制图片`、`分享`、`识图/搜同款`、`识别框内文字` | — | `MediaStore` 写入相册、剪贴板图片 URI、系统 ShareSheet、外跳扫一扫/淘宝/Google Lens、裁剪区域单跑 `AicrOcrClient` |
| **二维码原位浮标** | `打开链接`、`复制内容`、`分享` | — | `QrCodeScanner`（ZXing 补充角点坐标） |

> 明确边界：上述菜单全部由 `ScreenRecognitionActivity` 内部自闭环执行，**绝不触发 `Bridge.java`、SystemUI 底部传送门栏或中转站拖拽会话**。

---

## 5. HyperOS 4 底层能力实证与 `ohmyAES` 现有资产对标

| 能力模块 | HyperOS 4 系统能力（实证） | `ohmyAES` 现有可复用资产 | Phase 1 选型与缺口 |
| :--- | :--- | :--- | :--- |
| **显式触发入口** | 支持 App Shortcuts、Pinned Shortcut（`ShortcutManager`）与 QS `TileService`（API 34+ `startActivityAndCollapse(PendingIntent)`） | `ui/SettingsPage.kt`、`ui/MainActivity.kt` | **Phase 1 首选三大入口**：App Shortcut、可添加桌面快捷方式、QS 快捷磁贴。系统双指长按（`MiuiLaunchAiFingerGestureManager`）留作 Phase 2 可选开关 |
| **无弹窗系统级截屏** | `framework.jar` / `services.jar` 同源存在 `android.window.ScreenCaptureInternal` 与 `WindowManagerService.captureDisplay(int, CaptureArgs, ScreenCaptureListener)`（已由 `传送门_5.1.5.apk` `DisplayCaptureUtils.getHardwareBufferForX()` 印证）；支持 `setExcludeOrIncludeLayerNames`、`setExcludeLayers`、`setFrameScale`、`setSecureContentPolicy` | `system/PortalSystemModule.java` 已注入 `system`（`system_server`）并持有 `sWms` | **直接可用**。新增受鉴权的内部截屏桥，排除 HyperPortal 自身触发层，检查 `containsSecureLayers()` |
| **端侧 OCR + 逐字坐标 + NER 实体** | `com.xiaomi.aicr` V2 `IVisionService`（真机实测 **209–234ms**） | `ocr/AicrOcrClient.java`、`system/AicrAccessHook.java`、`ocr/AicrV2ResultReader.java` | **现成红利！** `AicrV2ResultReader` 已读取逐字 `location`/置信度与 NER 实体数组，只需扩展 `AicrOcrResult.java` 保留即可 |
| **文本分词（大爆炸）** | — | `bigbang/TextSegmentationActivity.kt` + `bigbang/TextSegmenter.kt`（`cppjieba` JNI） | **直接复用**（仅作为文字菜单「分词」动作目标） |
| **二维码识别** | — | `util/QrCodeScanner.java`（离线 ZXing） | **小改即用**。新增 `scanWithBounds()` 返回角点与包围盒 |
| **智能意图直达** | — | `smart/SmartActionMatcher.java` + `smart/SmartRuleStore.java` | **直接复用**，与 AICR V2 内置 NER 实体互补 |
| **扫描极光 / 外围浅模糊** | 支持 AGSL `RuntimeShader`、`RenderNode`、`RenderEffect.createBlurEffect`、`Canvas.clipOutPath` | `util/MiuixBlurEffect.kt`、AGSL `GlowView` 写法参考 | **直接实现**。须遵守 Rule 5：时间 uniform 用 `(SystemClock.uptimeMillis() % 60000) / 1000.0f` |
| **独立选区菜单** | — | 无（本次新建，不耦合现有传送门） | **Phase 1 新建** `ScreenRecMenuOverlay.kt` + `ScreenRecActionExecutor.kt` |
| **自动图片框 + 高清原图直取** | 无 OPPO 同名框架改造 | 已有 AES `Bridge.java`（View/Compose 穿透 + 动图寻源） | **缺口 A（Phase 2）**：Phase 1 先提供自由框选裁剪，Phase 2 复用 AES 采集当前窗口可见图片 Rect 与原图 |
| **主体 AI 抠图 / 原位翻译** | 待排查 `com.xiaomi.aicr` / 相册是否开放本地分割接口 | 暂无 | **缺口 B（Phase 3）**：优先调研 `com.xiaomi.aicr`，否则评估 ML Kit 或轻量端侧 ONNX / 外部翻译 |

---

## 6. HyperPortal 全屏识别详细实现计划（Flyme 交互 + 小布视觉）

### 6.1 端到端数据流

```mermaid
sequenceDiagram
    autonumber
    actor User as 用户
    participant Entry as "三大入口 (Shortcut / 桌面快捷方式 / QS 磁贴)"
    participant Trig as "ScreenRecognitionTriggerActivity (透明中转)"
    participant Sys as "system_server (PortalSystemModule)"
    participant Rec as "ScreenRecognitionActivity (HyperPortal 进程)"
    participant AICR as "com.xiaomi.aicr (V2 OCR ~215ms)"

    User->>Entry: 点击 Shortcut / 桌面图标 / 快捷设置磁贴
    alt 来自 QS 磁贴
        Entry->>Trig: startActivityAndCollapse(PendingIntent) + EXTRA_FROM_QS_TILE=true
        Trig->>Trig: 延迟 ~350ms 等待控制中心收起完成
    else 来自 Shortcut / 桌面快捷方式 / 外部指令
        Entry->>Trig: 直接拉起透明无动画中转 Activity
    end
    Trig->>Sys: 发起内部截屏请求 (校验调用方 UID/包名)
    Sys->>Sys: 后台线程 captureDisplay(excludeLayers)<br/>检查 containsSecureLayers()
    alt 命中 FLAG_SECURE / 安全层
        Sys-->>User: 返回 RESULT_SECURE_BLOCKED 并 Toast 提示
        Trig->>Trig: finish()
    else 正常画面
        Sys->>Rec: 写入一次性临时文件并拉起 ScreenRecognitionActivity
        Trig->>Trig: finish()
        Rec->>Rec: 0ms 冻结展示截图 + 启动 AGSL 极光扫光
        par 后台并发识别 (零主线程阻塞)
            Rec->>AICR: AicrOcrClient (长边 1600-1920px, 保留逐字坐标与 NER)
        and
            Rec->>Rec: QrCodeScanner.scanWithBounds()
        end
        Rec->>User: 叠加小布外围浅模糊 (RenderNode+clipOutPath)<br/>+ Flyme 免长按多段划选 / 自由框选 / 二维码浮标
        User->>Rec: 划选文字 / 圈选图片 / 点击实体或浮标
        Rec->>User: 独立浮层胶囊菜单 & 底部拼接预览条<br/>(复制 / 分词 / 搜索 / 翻译 / 分享 / 实体直达 / 保存 / 复制图 / 识图)
        Rec->>Rec: onDestroy() 立即删除临时图并 recycle Bitmap
    end
```

### 6.2 三大入口实现规格

1. **App Shortcut（兼外部快捷指令入口）**
   - 新增 `bridge/src/main/res/xml/shortcuts.xml`，挂载到 `MainActivity` 的 `<meta-data android:name="android.app.shortcuts" android:resource="@xml/shortcuts" />`；
   - 快捷项指向导出的透明无动画 `ScreenRecognitionTriggerActivity`（`action = com.github.leaf.hyperportal.ACTION_START_SCREEN_RECOGNITION`），因此长按桌面图标即可点击，也可被 Tasker、快捷指令、第三方手势工具直接调起。
2. **可添加的桌面快捷方式（Pinned Shortcut）**
   - 在 `bridge/src/main/java/com/github/leaf/hyperportal/ui/SettingsPage.kt` 增加「全屏识别」设置分区与「添加到桌面快捷方式」按钮；
   - 新增 `ScreenRecognitionShortcutHelper.kt`，调用 `ShortcutManager.isRequestPinShortcutSupported()` 与 `requestPinShortcut()`，目标指向同一 `ScreenRecognitionTriggerActivity`；
   - **HyperOS 避坑**：小米桌面默认可能关闭应用的「桌面快捷方式」权限导致请求静默无弹窗；需在调用后给出清晰引导提示，必要时提供跳转应用权限详情页入口。
3. **快捷设置磁贴（QS Tile）**
   - 新增 `bridge/src/main/java/com/github/leaf/hyperportal/screenrec/ScreenRecognitionTileService.kt`（继承 `TileService`，声明 `android.permission.BIND_QUICK_SETTINGS_TILE` 与 `ACTION_QS_TILE`）；
   - 定位为一次性动作触发磁贴（非开关态），点击时使用 API 34+ 的 `startActivityAndCollapse(PendingIntent)` 拉起 `ScreenRecognitionTriggerActivity` 并附带 `EXTRA_FROM_QS_TILE = true`；
   - `ScreenRecognitionTriggerActivity` 检测到该标志时延迟 **320–380ms**（默认 `350ms`）再向 `system_server` 请求截屏，确保控制中心收起动画完全结束，**绝不截到控制中心面板**。

### 6.3 无弹窗截屏桥与安全边界（`PortalSystemModule.java`）

- 新增内部截屏动作（如 `com.github.leaf.hyperportal.ACTION_CAPTURE_SCREEN_FOR_RECOGNITION`），**严格校验调用方包名/UID 仅允许 HyperPortal 自身**，防止任意三方 App 越权触发系统截屏；
- 在后台线程调用 `ScreenCaptureInternal$DisplayCaptureArgs$Builder` + `WindowManagerService.captureDisplay(...)`，将 `com.github.leaf.hyperportal` 自身透明触发窗口加入排除列表；
- 强制检查 `ScreenshotHardwareBuffer.containsSecureLayers()`：命中受保护页面（银行、支付、密码输入等 `FLAG_SECURE`）时立即返回 `RESULT_SECURE_BLOCKED` 并提示用户，绝不绕过安全策略或展示黑屏；
- 截图写入 HyperPortal 私有缓存目录的一次性临时文件（或 PFD），`ScreenRecognitionActivity` 完成解码后及 `onDestroy()` 时立即删除并 `recycle()` 内存 `Bitmap`；
- 与 `Bridge.java` 单指长按拖拽零耦合，严守 `AGENTS.md` Rule 2。

### 6.4 OCR 与二维码数据结构升级

- **`ocr/AicrOcrResult.java`**：
  - 新增 `CharBox(String text, float[] polygon, float[] box, float confidence)`；
  - 新增 `Entity(String text, int type, int lineId, int start, int end, float[] polygon, float[] box)`；
  - 在 `Line` 中补充 `lineId`、`paragraphIndex`、`List<CharBox> chars`；
  - 在 `AicrOcrResult` 中补充 `List<Entity> entities`；
  - **保留原有构造方法兼容现有调用方**（如单指长按拖拽 OCR）。
- **`ocr/AicrV2ResultReader.java`**：保留原本读取后被丢弃的逐字 `location`/字符/置信度与 NER 实体数组，装配进扩展后的 `AicrOcrResult`。
- **`ocr/AicrOcrClient.java`**：新增全屏识屏重载方法，将截图按长边 **1600–1920px** 等比降采样后送入 AICR，并附带 `scaleX/scaleY` 供 UI 坐标反算至全屏原始像素。
- **`util/QrCodeScanner.java`**：新增 `scanWithBounds(Bitmap)`，返回 `List<QrHit>`（含解码文本、`RectF bounds`、`ResultPoint[] points`），供全屏视图绘制原位扫码浮标。

### 6.5 融合 UI 与交互层（新增 `screenrec` 包）

目录：`bridge/src/main/java/com/github/leaf/hyperportal/screenrec/`

| 文件 | 职责 |
| :--- | :--- |
| `ScreenRecognitionContract.kt` | 统一定义 Action、Extra（如 `EXTRA_FROM_QS_TILE`、临时截图路径）、状态码（成功 / `RESULT_SECURE_BLOCKED` / 失败） |
| `ScreenRecognitionTriggerActivity.kt` | 透明无动画中转入口，承接 Shortcut / Pinned Shortcut / QS 磁贴 / 外部快捷指令，处理磁贴延迟收起与向 `system_server` 发起抓帧 |
| `ScreenRecognitionTileService.kt` | 快捷设置磁贴服务（`startActivityAndCollapse(PendingIntent)`） |
| `ScreenRecognitionShortcutHelper.kt` | 检测 `isRequestPinShortcutSupported()`、调用 `requestPinShortcut()`、提供 HyperOS 权限引导 |
| `ScreenRecognitionActivity.kt` | 全屏冻结交互宿主（edge-to-edge、`LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`、`excludeFromRecents="true"`、息屏监听自动关闭、退出即清缓存与 `recycle()`） |
| `ScreenRecCanvasView.kt` | 核心绘制与手势视图：<br/>1. 冻结底图 + **小布外围浅模糊**（硬件 `RenderNode` + `RenderEffect.createBlurEffect` + `Canvas.clipOutPath(contentPath)`）+ 识别中 AGSL 极光扫光（严格 `% 60000`）；<br/>2. **Flyme `Lme1` 免长按多段划选状态机**（五游标 `[anchor, second, current, maxReached, minReached]`、多段不连续累加自动拼接、反划取消、空白区上下边缘吸附、系统 `Magnifier` 放大镜、双指缩放平移透传、空白短按清空）；<br/>3. 实体下划线高亮 + 二维码原位浮标 + 空白处/切换态自由框选裁剪局部图片 |
| `ScreenRecMenuOverlay.kt` | 独立浮层胶囊菜单 + 底部可折叠多段选区预览条（支持查看拼接全文、清空选区；完全不接入传送门） |
| `ScreenRecActionExecutor.kt` | 执行文字与图片动作：复制、打开 `TextSegmentationActivity`（大爆炸分词）、搜索、外跳翻译、分享、`SmartActionMatcher` 实体直达、保存相册（`MediaStore`）、复制图片到剪贴板、框选区二次 OCR、二维码动作 |

### 6.6 改动文件清单与分阶段里程碑

| 阶段 | 新增 / 修改文件 | 交付目标 |
| :--- | :--- | :--- |
| **Phase 1（MVP）** | **新增**：`screenrec/*`（上述 8 个文件）、`bridge/src/main/res/xml/shortcuts.xml`<br/>**修改**：`bridge/src/main/AndroidManifest.xml`（注册 Trigger/Activity/TileService/Shortcuts meta-data）、`system/PortalSystemModule.java`（受鉴权截屏桥）、`ocr/AicrOcrResult.java`、`ocr/AicrV2ResultReader.java`、`ocr/AicrOcrClient.java`、`util/QrCodeScanner.java`、`ui/SettingsPage.kt`（添加桌面快捷方式按钮）、`bridge/proguard-rules.pro`（Rule 9 keep 规则） | 三大入口全部可用、无弹窗系统截屏（含 `FLAG_SECURE` 拦截）、AICR V2 ~215ms 逐字与实体解析、小布外围浅模糊、Flyme 免长按多段划选、自由框选裁剪、二维码浮标、独立去传送门化菜单 |
| **Phase 2（原图直取对齐）** | `aes/src/dev/dragshare/catcher/Bridge.java`（仅增加独立查询指令，不改动长按拖拽）、`ScreenRecognitionActivity.kt`、`ScreenRecCanvasView.kt`、`PortalSystemModule.java`（可选双指长按开关） | 采集当前窗口可见 `ImageView` / Compose 图片 Rect 与原图/动图引用，支持点选原图；可选接管系统双指长按手势（`MiuiLaunchAiFingerGestureManager`） |
| **Phase 3（AI 扩展）** | 按需扩展 `screenrec/` | 端侧主体抠图（优先验证 `com.xiaomi.aicr` 是否开放本地分割接口）、全屏原位译文覆盖层 |

### 6.7 验证计划与真机测试清单

严格遵守 `AGENTS.md` Rule 1（不注入模拟触控）与 Rule 7（不自动重启设备）：编译安装后由人工在真机验证，AI 仅通过 `python tools/deploy.py --logs` 被动监听日志。

- **入口验收**：长按桌面图标的 App Shortcut、设置页添加到桌面后的 Pinned Shortcut、控制中心 QS 磁贴均可稳定触发；外部快捷指令通过 `ACTION_START_SCREEN_RECOGNITION` 可直接调起。
- **QS 磁贴防误截**：从控制中心点击磁贴，截屏结果中不包含控制中心面板或下拉动画残影。
- **安全与隐私**：在银行/支付等 `FLAG_SECURE` 页面触发时明确拦截并提示；退出后确认私有缓存目录内无残留截图文件。
- **OCR 速度与坐标对齐**：全屏图降采样至 1600–1920px 后日志验证 `aicr` V2 耗时稳定在 200ms 级，识别框与冻结图文字像素级对齐（含刘海屏/挖孔屏状态栏偏移）。
- **交互验收**：
  - 小布外围浅模糊：文字和图片主体边缘清晰锐利，外部区域柔和模糊；扫光 AGSL 长时间运行不消失/无 NaN；
  - Flyme 划选：直接滑动即选中（无需长按）；划完第一段再划第二段自动按阅读顺序拼接；反划已选文字可取消；划出边界自动吸附首尾字；双指可缩放平移；短按空白清空；放大镜跟随正常；
  - 独立菜单：文字/图片/二维码各项动作均正常执行，且全程不触发底部传送门栏或中转站拖拽。
- **发布构建验证**：执行 `python tools/build.py bridge --r8`，确认 `bridge/proguard-rules.pro` 覆盖全部新增组件与反射入口。

---

## 7. 关键风险、约束与避坑清单

1. **严守 `AGENTS.md` Rule 2（不污染长按拖拽）**：`Bridge.java` 单指长按拖拽路径绝不调用截屏或 OCR；全屏识别仅由显式独立入口拉起。
2. **绝不阻塞 `com.android.systemui` 主线程**：截屏、缩放、AICR Binder 调用、ZXing 解码、UI 渲染全部在后台线程与 HyperPortal 进程内完成。
3. **QS 磁贴触发时序**：必须使用 API 34+ `startActivityAndCollapse(PendingIntent)`，并留出 ~350ms 延迟待控制中心收起后再抓帧，否则极易截到半收起的控制中心面板。
4. **HyperOS「桌面快捷方式」权限默认关闭**：`ShortcutManager.requestPinShortcut()` 在未授权桌面快捷方式权限时可能静默无反馈，必须在设置页给出明确的状态提示与权限页跳转引导。
5. **`system_server` 截屏桥调用方鉴权**：内部截屏动作必须校验发送方 UID/包名仅限 HyperPortal 自身，杜绝任意三方 App 越权触发系统截屏；所有反射 Hook 包裹 `try-catch` 防止影响 `system_server` 稳定性。
6. **`FLAG_SECURE` 与临时文件生命周期**：命中 `containsSecureLayers()` 直接拒绝并提示；临时截图文件在解码后及 `onDestroy()` 时立即删除，`Bitmap` 及时 `recycle()`。
7. **AGSL Shader 精度（`AGENTS.md` Rule 5）**：扫光着色器时间 uniform 必须使用 `(SystemClock.uptimeMillis() % 60000) / 1000.0f`，防止长时间运行浮点精度崩坏。
8. **`RenderNode` + `RenderEffect.createBlurEffect` 生命周期**：依赖硬件加速画布；窗口尺寸变化或退出时需重建/释放模糊节点，避免显存泄漏。
9. **R8 混淆与打包体积（`AGENTS.md` Rule 9）**：Phase 1 零新增 `.so`/模型；新增 Activity、TileService 与反射类/字段需同步写入 `bridge/proguard-rules.pro`。

---

## 8. 补充材料需求清单

仅凭仓库现有文件与已完成调研，**Phase 1 全部设计与实现已无任何缺失**。若后续推进 Phase 2/3，可按需补充：

| 优先级 | 文件 | 用途 |
| :--- | :--- | :--- |
| **高** | 真机提取的 `com.xiaomi.aicr` APK | 排查除 OCR V2 外是否内置端侧**主体抠图/图像分割、版面分析、图像翻译**接口，评估零体积实现 Phase 3 |
| **中** | 真机提取的 `com.xiaomi.scanner` 或 `com.miui.gallery` APK | 核查系统「以图搜图 / 识物 / 相册抠图」的 Intent 跳转协议与参数 |
| **低（仅参考）** | OPPO `com.oplus.aiunit` 与 `com.coloros.ocrscanner` APK | 仅作 `image_layout_analysis` 参数对照，HyperOS 移植不强依赖 |

---

## 附录：核心逆向证据索引

| 来源文件 | 关键类 / 方法 / 资源 | 核实结论 |
| :--- | :--- | :--- |
| `oppo/oplus-services.jar` | `OplusScreenDirectManager.startDirectService(int)` / `screenCaptureByScreenCapture()` | `pressType == 1` 时在绑定服务前预截屏，排除自身/侧边栏/PIP/系统栏后调 `ScreenCaptureInternal.captureDisplay` |
| `oppo/new/oplus-framework.jar` | `OplusScreenCapture` / `android.view.viewextract.*` | Framework 级截屏与 View/Compose 原图提取通道 |
| `oppo/小布识屏-17.8.2(1708002).apk` | `ViewExtractRunner` | 不调用 `AssistStructure$ViewNode.getText()`，证实全屏识屏文字 100% 来自 OCR |
| `oppo/小布识屏-17.8.2(1708002).apk` | `SuperTextView.onDraw` / `Lvf5` | 硬件 `RenderNode` + `RenderEffect.createBlurEffect` + `Canvas.clipOutPath` 实现外围浅模糊 |
| `oppo/小布识屏-17.8.2(1708002).apk` | `FocusMenuView` / `FocusMenuType` (31) / `FocusMenuSecondType` (8) / `FocusMenuLiveType` (3) | 完整菜单分类：基础功能、AI 能力、场景实体二级菜单、实况图专项 |
| `oppo/小布识屏-17.8.2(1708002).apk` | `ColorAppServicesManagerClient` / `assets/circle/shaders/pass0.fs` | PFD 回传握手、GLES 3.20 SDF 四色极光着色器 |
| `flyme/framework.jar` | `com.meizu.internal.picker.ScanScreen` / `FindContentCanvas` / `WebViewInfoPicker` | 覆写 `drawText`/`drawTextRun`/`drawPosText`/`drawBitmap` + `tryAddBitmapFromShader` 组装 `PageInfo` |
| `flyme/Aicy识屏-12.2.34(12002034).apk` | `Lf8.p0(PageInfo)` / `Lfp0` | 两阶段渐进渲染：先渲染绘制树内容，再异步运行常驻 `AlphaMe` OCR |
| `flyme/Aicy识屏-12.2.34(12002034).apk` | `PickerTextSelectorView` / `Lme1` / `Lx20` / `Lw91` / `Lw91$b` | 免长按直划、五游标状态机、多段累加拼接、反划取消、空白区吸附、放大镜、双指缩放透传 |
| `flyme/Aicy识屏-12.2.34(12002034).apk` | `menu/picker_menu_text` (`res/Si.xml`) / `menu/menu_image_select` (`res/zO.xml`) | 文字菜单 7 项（AI 搜索/解释/复制/全选/翻译/分享/百科）+ 图片菜单 10 项（微信/QQ/编辑/保存/搜图/贴纸/淘宝/搜同款/分享/提取滤镜） |
| `xiaomi/miui-services.jar` | `MiuiLaunchAiFingerGestureManager` / `MiuiTwoFingerLongPressGesture` | HyperOS 4 原生双指长按手势管理器与 `pilferPointers()` |
| `xiaomi/传送门_5.1.5.apk` | `DisplayCaptureUtils.getHardwareBufferForX(Rect, Display)` | 印证 HyperOS 4 `IWindowManager.captureDisplay` 可用 |
| 真机 `25113PN0EC` (`67108759`) | `com.xiaomi.aicr` V2 `logcat`（5 次实测） | `bind+plugin` 8–25ms、`setImage` 3ms、`text_detected` ~87ms、`text_recognized` ~107ms，总耗时 **209–234ms** |
| `bridge/.../ocr/AicrV2ResultReader.java` | `readResult(Parcel)` | 已读取行级 `polygon`/`box`、逐字 `location`/置信度与 NER 实体数组（当前丢弃后两者） |
| Google App 动态分包 | `split_lens_ondevice_engine_{feature,play_ml}_module.apk` | LOTS v8 / GOCR / Aksara int8 TFLite 模型栈（检测 1.99MB、脚本 647KB、汉文 2.3MB+1.2MB FST、拉丁 1.63MB、排序 362KB、目标检测 9.08MB、扫码 0.83MB）及私有 JNI 不可直接复用结论 |
