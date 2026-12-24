# 小布识屏 17.8.2 实况图片（含缩略图直存）机制逆向研究

> 调研日期：2026-12-24
> 样本：`oppo/小布识屏-17.8.2(1708002).apk`、`oppo/new/oplus-framework.jar`、`DirectService.db`（ColorOS 17）
> 工具：`dexsql`（`query` / `query-cache` / `decode` smali 反汇编）、SQLite
> 包名确认：小布识屏 APK 自身包名即 **`com.coloros.colordirectservice`**（`DirectService.db` 中 `小布识屏-com.coloros.colordirectservice` 可证；`SpecificViewExtractHelper.SUPPORTED_PACKAGES` 白名单也是 `com.coloros.colordirectservice` 与 `com.oplus.gleanerservice`）。

---

## 1. 为什么小布能在缩略图上保存 Live Photo（核心结论）

小布把「**哪些 View 是实况候选**」「**MP4 URL 从哪来、配给谁**」「**封面从哪来**」拆成了三层解耦流程，因此**不要求页面上存在正在播放的 `TextureView`**：

### 1.1 候选判定 `AnimationUtils.checkAnimation`（类 `Lcom/oplus/infocollection/collection/common/a;->s(...)`）

小布对每个提取出的图片候选节点 `x26`（来自 ViewExtract 节点树，**包含普通缩略图 `ImageView`**）调用 `s(viewClassName, behaviorClassName, shortName, width, height, rectM, rectL, rectE, uniqueId, idEntry, true)`：

- 查表 `b[shortName]` 得到 `AnimationAdaptRule`（字段：`version`、`viewClassName`、`behaviorClassName`、`assistCoverViewClassNames`、`heightList`、`widthList`、`idRegular`、`idRegularClassName`、`livePhotoVersion`）。
- 以下三项满足**任意一项（OR）**即判定为实况图片候选（smali 分支 `:label_002f` / `:label_0053` / `:label_0072` 顺序短路跳到同一 `:label_00cd`）：
  1. `rule.viewClassName` 包含该节点的精确类名（`Intrinsics.areEqual`）。DB 中 `viewClassName` 直接包含大量 `ImageView` 类，例如：
     - 小红书：`NoteXYImageView`（实为 `SimpleDraweeView` 子类）、`CommentSinglePictureView`（实为 `ConstraintLayout` 容器）、`XYImageView`、`ImEmojiImageView` 等；
     - 抖音：`SmartImageView`、`CoverImageView`（均为 `SimpleDraweeView` 子类）、`RemoteImageView`、`ImEmojiImageView`、`PhotoDraweeView` 等；
     - 快手：`KwaiImageView`、`SmartImageView` 等。
  2. `rule.behaviorClassName` 包含节点的 `behaviorClassName`（即 `AssistStructure.ViewNode.getClassName()` / `View.getAccessibilityClassName()`，如 `"android.view.TextureView"` / `"android.view.SurfaceView"`）。
  3. 若 `widthList` / `heightList` 非空，则 `ViewNode.getWidth()` 和 `getHeight()` 命中 `(widthList[i], heightList[i])` 或 `(heightList[i], widthList[i])`（横竖可互换）。注意此处宽高是 **View 尺寸**（`AssistStructure$ViewNode.getWidth/getHeight`），不是图片像素尺寸。

命中后，候选不会立刻丢掉普通原图资格，而是带上配对到的视频 URL 进入下载与封装队列。

### 1.2 MP4 URL 来源与「配给谁」

- `getAnimationUrl`（`common/a.l`）与 `gerUrlList`（`common/a.k`）通过 `SmartAnalysis.retrieveInfoV4(pkg, stamp, ...)` 发起识别：
  - `livePhotoVersion == 1`（小红书、快手）：传给 `retrieveInfoV4` 的 `ruleTags` 为 **`emptyList()`**；
  - `livePhotoVersion != 1`（抖音等 `livePhotoVersion=2`）：`ruleTags = ["livephoto", "gif"]`；
  - 超时时间 `type==2` 为 1000ms，其余 5000ms。
- `SmartAnalysis.retrieveInfo` → `RuleManager.getRule...`（Room 表 `rule`，预置文件为 **`assets/rule_default.db`**，云端规则存于同一 Room 库）查出 `Rule.data`（JSON 数组），拼成 `rule_param`（`RuleParamUtil.getFormatRuleParam*`：`{"cmd_type":..., "package_name":..., "stamp":..., "rule_param":[...]}`），调 `OplusFavoriteHelper.startCrawl(callback, ruleParam)`。
- `startCrawl` 走 `OplusWindowManager.directFindCmd` → `IOplusWindowImpl.directFindCmd`（跨进程 Binder 到目标 App 窗口）→ **目标 App 进程内** `android.view.OplusDirectViewDump.findFavorite` → `IOplusFavoriteManager.processCrawl(view, cb, ruleJson)` → **Anteater 规则引擎**（`oplus-framework.jar` 内置包 **`cn.teddymobile.free.anteater`**，`OplusFavoriteEngine` TAG 为 `AnteaterFavorite`）。
- **Anteater 反射规则格式**（`ReflectionRule.loadFromJSON` → `view_hierarchy` + `attribute_hierarchy`；节点 `ObjectNode`）：
  - 字段路径键：`field_name`、`class_name`、`field_index`、`parent_field_count`、`field_name_obfuscated`（字段名混淆时按类型/索引定位字段）、`class_name_obfuscated`、`leaf`（子节点递归）、`alias`（输出键名）、`capture_pattern`（正则提取）、`alias_fill_list`、`method:`、`foreach`（遍历 List/数组）、`view_to_rect`（**把 View 输出为屏幕 `Rect`**，对应 JSON 的 `rect`/`rectList`）；
  - 输出 JSON（`extraRaw`）包含 `animationUrls`（URL 字符串）、`animationUrlsList`、`current`/`total`、`first`/`last`、`rectList`（`{"rect":...}` 列表）、`skey`、`rect_align`（`"sequential"` / `"reverse"`）等结构。
  - 小布侧解析在 `common/a` 的 `w/y/z/C` 与回调类 `Lhl;`（`parseAnimationUrlEntriesFromExtraRaw`），统一生成 **`List<AnimationUrlEntry(url, rect, skey)>`（`Lxk;`）**。
- **配对方式**（`common/a.K` `selectAnimationUrl` + `p`）：
  1. 在 `AnimationUrlEntry` 列表中找 `rect` 与目标候选矩形 **四边差值均 ≤ 5px**（`p(Rect,Rect)` 容差 5）且通过 `isVideoAnimationUrl`（`n(version, url)`）的项；
  2. `s()` 依次尝试候选的三个矩形（`x26.m` initialVisibleBounds、`x26.l` visibleBounds、`x26.e` boundsOnScreen）；若都找不到且允许兜底，再用缓存的同 `index`+类名+`skey` 节点的矩形匹配一次。
  - `isVideoAnimationUrl`（`common/a.n`）经 `H(livePhotoVersion)` 归一化 scheme：
    - `scheme <= 1`：`url.toLowerCase().contains(".mp4")`（`o()`）；
    - `scheme == 2`：`url.length() > 0 && !url.startsWith("@FAIL:")`；
    - 其它 scheme：退回 `.mp4` 判定。

> **关键点**：因为 MP4 URL 来自对目标 View 链的模型反射并附带了该 View 的 `rect`（`view_to_rect`），小布只需要按 `rect` 容差 5px 匹配，就能把某张缩略图的模型视频 URL 准确配回这张缩略图本身，不需要播放器正在播放。

### 1.3 封面来源与预取

- `common/a.g`（`collectCoverViewNodesRecursive`）从 `AssistStructure` 中按 `assistCoverViewClassNames` 收集封面节点（带 `extraClassName`）；
- `common/a.D`（`prefetchLiveCoverUris`）用 `ViewImageLoadUtils`（`com.oplus.infocollection.collection.extract.utils`）**按 View 的 `uniqueId` 通过 ViewExtract 拉取封面 `Uri` 与 `Bitmap`** 并写入 `ConcurrentHashMap<Integer, Uri>` 预取缓存；若缩略图本身就是 `viewClassName` 中的封面图（如 `NoteXYImageView`），其图片源 URI / 内存 Bitmap 即可直接做封面。
- 另 `common/a` 有 `idRegular` / `idRegularClassName`（`h` / `i` / `j` / `m` 方法）从页面文本或 contentDescription 解析当前序号（如小红书 `^(\d+)/\d+$` 匹配页码 `"3/9"`、`"图片,第(\d+)张.*"` 匹配 `ImageGalleryView`），用于无 `rect` 时按序号索引 `urls[currentIndex]` 兜底。
- 小布保存的封面一般是**原图**而非屏幕缩略图位图（模型原图字段或 ViewExtract 原图加载）。

### 1.4 下载、队列与封装

- **`LivePhotoProcessScheduler`**（`com.oplus.supertext.core.utils.LivePhotoProcessScheduler`）：按优先级队列并发受控处理，去重 `urlHash`，重复入队时把已有任务提到队首（`bump queued to head`）；更新 `ImageItem` 的 `livePhotoFilePath` / `videoPath` / `isLivePhoto` / `livePhotoProcessStatus`。
- 小布封装类是 `OLIVE.JpegOLiveWriter`（类 `Lcc6;` 等），同时写入：
  - `GCamera:MotionPhoto` 系列与 `GCamera:MicroVideo` / `GCamera:MicroVideoOffset` / `GCamera:MicroVideoVersion`；
  - OPPO 私有命名空间 `OpCamera:MotionPhotoEnable`、`OpCamera:MotionPhotoOwner`、`OpCamera:MotionPhotoVideoStart`、`OpCamera:MotionPhotoVideoEnd`、`OpCamera:OLivePhotoVersion`、`OpCamera:VideoLength`；
  - `Container:Directory`（`Item:Mime` / `Item:Semantic` / `Item:Length` / `Item:Padding`）；
  - 同时支持 MPF（多图格式 `writeMpfInfo`）段处理。

---

## 2. 背景图片不被误框的机制（解决“背景节点被标出来”）

小布在两处过滤被遮挡的背景图：

1. **`ViewExtractArranger`（`Lcom/oplus/infocollection/collection/extract/c` 及 `extract/e.r`）**：
   - 对每个父节点的 `childRects`（先序即绘制顺序，列表末尾为后画的上层子项）**从末尾往前遍历**（`for (int i = size-1; i >= 0; i--)`，即从最上层往下层走），用 `android.graphics.Region`（`UNION` / `INTERSECT` + `RegionIterator` 面积统计）累计已经被上层子项覆盖的区域；若当前子项与上层覆盖区域的交集面积 **超过其自身面积的一半（>50%）**，则标记 `wg0.h = true`（视为被覆盖/依赖项）。
2. **`ImageOcclusionUtils`（`extract/c` 中的 `b(Bitmap, x26, wg0, v26, Boolean)`，`collectCoveredBitmapRegions` / `evaluateTransparentRatios`）**：
   - 结合 `ImageView.ScaleType` / `imageMatrix` 把屏幕交集映射回原图 `Bitmap` 像素区域，评估覆盖位图的不透明/有效比例（缓存比例阈值 `0.8f`（`0x3f4ccccd`）判定有效覆盖）；
   - `downloadableAnimationUrl`（`extract/c.a`）只保留 `http` / `https` 开头的可下载 URL，非 HTTP 直接丢弃并打日志（非 HTTP 的 `content://`/`file://` 在另一条本地源路径处理）。

---

## 3. 移植到 HyperPortal（Android HyperOS）的取舍

> **完整实现细节、目标 App 精确模型字段链、小红书本地缓存切片格式、网络/TUN 超时调优与踩坑记录**已统一整理到：
> **`docs/全屏识别_Live图提取与MotionPhoto封装实现手册.md`**（以该手册和当前代码为准）。
> 本节仅保留小布机制与 HyperPortal 实现的对应关系概览。

我们在目标 App 进程内已有直接 Java `View` 引用（`ScreenRecViewCollector`），无需跨进程 `AssistStructure` / `OplusDirect` / `Anteater` 服务（HyperOS 没有 ColorOS 的 `com.coloros.favorite` 与规则服务端）：

| 小布机制 | HyperPortal 落地方式（当前实现） |
|---|---|
| `viewClassName` 精确匹配包含缩略图 `ImageView` | `ScreenRecViewCollector` 对可见 `ImageView` 使用 `LivePhotoRules.Rule` 三选一 OR（精确 `clsName in viewClassNames` / `behaviorClassName` / `widthList`+`heightList`）标为 Live 候选 |
| 容器类 `viewClassName`（如 `CommentSinglePictureView`） | 作为 `standaloneAllowed=false` 锚点，只 IoU 合并进其内部可见图片框，**绝不单独再画一个重叠框** |
| `assistCoverViewClassNames` 封面配对 | 支持 `alpha=0`（自动播放中封面淡出）的封面作 `coverView` 源；只合并进同矩形框，**封面引用自身绝不独立产生图片框** |
| 按 `(url, rect)` 配回缩略图（Anteater `view_to_rect`） | 以缩略图所在 item 根 View（`cardRoot`）+ 自身 tag/字段为 Phase 0 作用域收集 `ModelHit`（MP4 与封面 URL 成组，共享 URL 的模型先合并成组）；抖音只采 `VideoUrlModel` 字段（不采封面 `UrlModel`）；按 URL token/hex ID、`adapterPosition`、`idRegular` 页码唯一匹配归属；**普通 `ImageView` 缩略图 `allowBroadSearch=false`，禁止全局 URL 兜底乱配**；只有真实 `TextureView`/`SurfaceView` 播放器锚点才允许广搜 Activity/Fragment |
| 小红书本地视频获取 | 除模型 URL 外，直接读小红书自己进程内可读的 `rescache/live_photo_netcache/preload` 缓存（解析同名 `-map` 的 `total_file_size`/`entry_physical_pos` 切片，过完整 ISO BMFF box 校验），本地命中时零网络毫秒返回 |
| 原图封面 | 模型高清封面 URL 优先（小红书 URL 做 `w/1920/format/jpg/q/92` 升级）+ 本地原图文件；长边 `<700px` 时用 `MediaMetadataRetriever` 从已验证 MP4 抽第 0 帧兜底，绝不用 `312x312` 小图标盖过原图 |
| `url` 判定 `n()` 与下载 | `livePhotoVersion<=1` 必须含 `.mp4`；`>=2` 放宽非 `@FAIL:` URL 但仍硬排除图片特征（`douyinpic`、`~tplv-`、`imageview2`、`.image`、图片扩展名）。下载保留原 scheme，连接/读取超时按 TUN 代理链路调为 3s/6s，可信模型最多 3 个镜像 URL 并发竞速取首个完整 MP4；所有读取统一过 `isCompleteMp4`（box 链精确平铺且含 `moov`+`mdat`） |
| 背景遮挡过滤与窗口绑定 | **遍历根严格用 `activity.getWindow().getDecorView()`**（不用同属 Activity Context 的 Dialog 浮层窗口）；`walk` 先序 `drawOrder` 记录后绘制的遮挡源，按未裁剪屏幕矩形 `rawRect` 用 `Region` 统计覆盖面积，**>45% 被覆盖则剔除**，并剔除短边 `<160px` 的裁剪残条；重叠去重保留更大候选并把 Live 引用合并过去 |
| 实况角标与保存 | `isLivePhoto` 显示 `实况`，`MotionPhotoMuxer` 同时写入 `GCamera:MotionPhoto` + `MicroVideo` + `Container:Directory`，以 `image/jpeg` + `MVIMG_` 前缀存入相册（已验证可被小米相册识别并播放） |

### 后续排查入口

- 日志 tag：`HyperPortal/ViewCol`（`wins`、`boxes`、`liveCand`、`skipImg` 遮挡/裁剪原因）、`DragSharePoC`（`screenrec-live mp4 found kind=xhs-preload-cache|model-local|model-curi|card-file|model-race|file|path|url`、miss 时的 `local-only miss` / `models` / `rejectedUrls`、`payload ready`）、`PortalFileProvider`（`deliverViewImage ok ... live=true` 或 `fallback static`）。
- 完整排障步骤与二进制验证注意事项见 `docs/全屏识别_Live图提取与MotionPhoto封装实现手册.md` §8。
