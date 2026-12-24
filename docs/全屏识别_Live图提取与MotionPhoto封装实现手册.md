# 全屏识别 Live 图（实况照片）提取与 Motion Photo 封装实现手册

> 更新日期：2026-12-24
> 对应代码基线：commit `7c311388`（`fix(screenrec): use XHS local MP4 cache, TUN-aware downloads, and fix image dedupe`）
> 关联文档：
> - `docs/OPPO_17.8.2_小布识屏实况缩略图机制研究.md`（小布 17.8.2 逆向细节：规则匹配、Anteater 引擎、矩形配对、遮挡算法）
> - `docs/OPPO_17.5.8_实况图片与GIF提取新增机制研究.md`（ColorOS 17.5.8 实况/GIF 早期机制）
> - `docs/全屏识别_小布识屏机制拆解与HyperOS移植可行性报告.md`（全屏识别整体框架）

---

## 0. 适用范围与硬约束

1. **只改全屏识别（ScreenRecognition）链路**：相关代码仅在
   - `aes/src/dev/dragshare/catcher/ScreenRecViewCollector.java`
   - `aes/src/dev/dragshare/catcher/ScreenRecLivePhoto.java`
   - `aes/src/dev/dragshare/catcher/Bridge.java` 中 `screenrec-*` 命名的独立方法（`resolveScreenRecImageOnBg`、`resolveScreenRecLiveCoverOnBg` 等）
   - `bridge/src/main/java/com/github/leaf/hyperportal/screenrec/` 与 `PortalFileProvider` 的 `deliverViewImage` 分支。
   - **严禁改动单指拖拽主流程**（`preExtract` / `extractContentColorOS` / `updateSystemShadow` / 拖拽 `OnDragListener`）。
2. **严禁全屏兜底截屏**：不允许 `MediaProjection` / 截屏整屏切图当作原图或封面来源。
3. **严禁自动操作真机触控与自动重启**：不执行 `input tap/swipe/draganddrop`、`monkey`、`adb reboot`、`killall system_server`、`deploy.py --soft-reboot`。安装后只提示用户测试并被动拉取 `adb logcat`。
4. **`aes/` 下是纯 Java（`javac` + `d8`）**：不能使用 Kotlin、AndroidX 或 `bridge/` 模块的类；只能依赖 Android SDK 与 `aes/src/` 下的 Java 类（`PortalLog` 映射到 logcat tag `DragSharePoC` / `DragShare`）。
5. **普通构建不开 R8**：`python tools/build.py all`。本环境 PowerShell 带有 `NoDefaultCurrentDirectoryInExePath`，会导致 `build.py` 内部 `shell=True` 调裸名 `gradlew.bat` 失败；调用时用 `env -u NoDefaultCurrentDirectoryInExePath python tools/build.py all` 或先清掉该环境变量。
6. **单元测试门禁**：`.\gradlew.bat :bridge:testDebugUnitTest` 必须全绿（`MotionPhotoMuxerTest`、`LivePhotoRulesTest` 已纳入 `bridge/build.gradle.kts` 的 `testDebugUnitTest` Java srcDir）。注意 `build.gradle.kts` 中对 `compileDebugUnitTestJavaWithJavac` 的 `source`/`classpath` 追加必须放在 `afterEvaluate` 里，否则配置阶段 `classpath` 尚未初始化会 NPE。

---

## 1. 端到端架构与数据流

```
[第三方 App 进程 (小红书 / 抖音 / 快手)]
  ScreenRecViewCollector.collect()                     (主线程，预算 ~120ms)
    ├─ 严格以 resumed Activity 的 getWindow().getDecorView() 为遍历根
    ├─ walk(): 采集普通 ImageView / Telegram / 自定义 Canvas Bitmap 候选
    │          + Live 候选（规则匹配缩略图 ImageView / TextureView / SurfaceView / 锚点容器）
    │          + assistCover 引用（含 alpha=0 淡出封面，仅用于配对）
    │          + drawSeq 先序绘制序号 & 上层遮挡源 OccluderRef
    ├─ mergeLiveCandidates(): IoU > 0.6 绑定封面，同位置合并成一个 ImageCandidate
    ├─ filterOccludedCandidates(): 按未裁剪 rawRect 算上层覆盖面积（>45% 剔除，残条剔除）
    ├─ filterAndDedupeImages(): 重叠 >60% 保留【更大面积】候选，Live 引用 mergeLiveFrom 到大图
    └─ deliverOriginalImages() (DELIVER_EXECUTOR 后台线程，按 index 回填到对应框位)
         ├─ 排序：Live 候选优先投递，普通原图随后；投递总预算 MAX_ORIGINALS_DEADLINE_MS = 36s
         └─ 对每个候选调 Bridge.resolveScreenRecImageOnBg(..., liveView, coverView,
               livePhotoVersion, activity, deadlineMs, adapterPosition, currentPageIndex, allowBroadSearch)
                │
                ▼
         ScreenRecLivePhoto.findMp4(...)  (全部后台线程执行)
           ① 模型本地路径 File/Path / content:// Uri 直读
           ② XHS 本地预加载缓存直读 (rescache/live_photo_netcache/preload + -map 切片)
           ③ 可信模型镜像 URL 并发竞速下载 (最多 3 路并发，首个完整 MP4 胜出)
           ④ (仅 allowBroadSearch 的真实播放器面锚点) 广搜对象图 → 本地文件 → 网络 URL
                │
                ├─ 拿到 MP4 ──► resolveScreenRecLiveCoverOnBg() 选高清封面（原图 URL / 本地文件 / MP4 第 0 帧）
                │               返回 ScreenRecImagePayload { mp4Bytes 或 mp4File, coverBytes, ... }
                │
                └─ 拿不到 MP4 ► 立即回退 resolveScreenRecImageOnBgInternal() 走原静态原图 / GIF 原管道
                               （绝不用别的模型的视频硬凑成假实况，绝不丢普通原图）
                │
                ▼
         通过 ContentProvider call("deliverViewImage") 传递：
           原有 extras + Bundle extras: view_image_video_pfd (MP4 PFD), view_image_is_live (boolean)

[HyperPortal 进程 (com.github.leaf.hyperportal)]
  PortalFileProvider.handleDeliverViewImage()           (Binder 线程直接执行合成，严禁主线程)
    ├─ 若 live=true：读取 cover PFD 字节 + video PFD 字节（MP4）
    │     MotionPhotoMuxer.mux(coverJpeg, mp4Bytes, 0L)
    │     非 JPEG 封面由 coverToJpegBytes() 转 JPEG quality=95；isMp4() 校验 ISO BMFF ftyp box
    │     成功 → 写 sessionDir/MVIMG_<idx>.jpg，mime="image/jpeg"，isLivePhoto=true
    │     失败/视频非 MP4 → 打日志 "fallback static"，按静态图存原文件，绝不丢图
    └─ 写回 ScreenCaptureSessionStore.OriginalImage(isLivePhoto: Boolean = false, mime, file, ...)

[UI 与保存]
  ScreenRecognitionActivity.kt: orig.isLivePhoto → canvasView 角标 "实况"（优先级：实况 > GIF/动图 > 原图）
  ScreenRecCanvasView.kt:       绘制高亮 "实况" 角标
  ScreenRecActionExecutor.kt:
    saveImageFileToGallery(): MediaStore.Images.Media (Pictures/HyperPortal)
                              MIME="image/jpeg", 文件名 MVIMG_HyperPortal_<timestamp>.jpg
                              Toast "已保存实况照片到相册"
    分享/复制:                直接以 image/jpeg 发送该 Motion Photo JPEG（staging 文件名也带 MVIMG_ 前缀）
```

### IPC 契约常量（`ScreenRecognitionContract.kt`）
- `EXTRA_VIEW_IMAGE_VIDEO_PFD = "view_image_video_pfd"`
- `EXTRA_VIEW_IMAGE_IS_LIVE = "view_image_is_live"`
- 图像缓存与文件输出：`ScreenCaptureSessionStore` 内 `MVIMG_<index>.jpg`；`ScreenRecFileProvider.stageFile(..., prefix)` 支持自定义前缀。
- **会话有效期对齐**：`ScreenCaptureSessionStore.STALE_MS = 45_000L`（原来 20s 会在大图多候选慢下载时让后续投递报 `invalid session token`），后台 `MAX_ORIGINALS_DEADLINE_MS = 36_000L`（低于 45s）。

---

## 2. 规则库与 `LivePhotoRules`

- 来源：`DirectService.db`（ColorOS 17），`SELECT ... FROM scene_rule WHERE scene='liveExtraction'`，共 **34 条**，覆盖 5 个包：
  - `com.xingin.xhs`（小红书）
  - `com.ss.android.ugc.aweme`（抖音）、`com.ss.android.ugc.aweme.lite`（抖音极速版）
  - `com.smile.gifmaker`（快手）、`com.kuaishou.nebula`（快手极速版）
- 生成器：`python tools/gen_live_rules.py` → 生成纯 Java（零 Android 依赖，便于 JVM 单测）`aes/src/dev/dragshare/catcher/LivePhotoRules.java`。
  - DB 字段为 JSON 数组字符串；兼容 `".*"` 通配 activity、`null`/`""`/`*` activity。
  - 分隔符选择：CSV 存类名/数字列表，`~` 分隔 `idRegular` 正则（因为正则里可能含英文逗号如 `"图片,第(\d+)张.*"`）。
  - 每条 `Rule` 字段：`packageName`、`activityName`、`behaviorClassNames`、`viewClassNames`（合并 `viewClassName` + `viewClassNameV2`）、`assistCoverViewClassNames`、`livePhotoVersion`、`widthList`、`heightList`、`idRegular`、`idRegularClassName`。

### 采集器候选匹配语义（对齐小布 `AnimationUtils.s()` 三选一 OR）
对可见 `ImageView`（已排除黑名单/壁纸/过小图标）：
- 命中当前 Activity（或 Activity 未知时的保守回退）规则之一即标为 Live 候选：
  1. 精确运行时类名 `clsName` 在 `viewClassNames` 中（**包含 `NoteXYImageView`、`RemoteImageView`、`CoverImageView`、`SmartImageView` 等缩略图 `ImageView`**）；
  2. `behaviorClassName` 命中（`view.getAccessibilityClassName()` 为 `"android.view.TextureView"` / `"android.view.SurfaceView"`）；
  3. View 宽高命中 `(widthList[i], heightList[i])` 或互换（如小红书 `widthList=[1080,1440], heightList=[1440,1080]`）。
- 对 `viewClassNames` 里的**非 `ImageView` 容器类**（例如 `CommentSinglePictureView`，实际是 `ConstraintLayout`）：
  - 作为 `standaloneAllowed = false` 的锚点，**只允许 IoU 合并进它内部已有的可见图片框**，绝不单独生成 Live 框。
- `assistCoverViewClassNames` 封面引用：
  - 在 `visibility == VISIBLE` 检查**之后、`alpha` 检查之前**采集，因此自动播放时 `alpha=0` 淡出的封面也能被配对；
  - 仅作 `coverView` 引用配对，**绝不单独产生图片框**（删除了早期从 `bestCover` 单独 `add` 一个 `ImageCandidate` 的分支——它是 `312x294`、`drawable=null` 幻影框的来源之一）。

### Activity 名解析
- `activity` 优先级：`Bridge.warmUp` 跟踪的 resumed Activity → `resolveActivityFromContext(root.getContext())` → `findActivityByDecorView(root)`（遍历 `ActivityThread.mActivities` 匹配 `decorView == root` 或 resumed 状态）→ `extractActivityFromContextChain`。
- 若仍拿不到 `activityName`：回退到包内规则时，`viewClassNames` 匹配仍需严格（不能跨页乱放容器锚点）；当前代码 `findBestRootForActivity` 已强绑定 `activity`，所以 `activityName` 正常非空（日志 `act=` 字段可核对）。

---

## 3. 已实测核实的目标 App 模型链与本地缓存（版本锚定）

以下字段名和类型均通过从手机拉取当前安装 APK（`adb shell pm path` + `adb pull` 到 `.analysis/`，`.analysis/` 已在 `.gitignore`）用 `dexsql` 建缓存后查询 `fields` / `methods` / `classes` 并反汇编验证：

- **小红书 `com.xingin.xhs`**：版本 `9.49.1`（versionCode `9491800`）
- **抖音 `com.ss.android.ugc.aweme`**：版本 `40.6.0`（versionCode `40060100`）

> 注意：`ScreenRecLivePhoto` 是注入在**目标 App 进程内**运行的，因此 `ctx.getExternalFilesDir(null)` 直接就是 `/storage/emulated/0/Android/data/<目标包名>/files`，读它自己的外置私有目录**不需要任何权限、不需要 root**。

### 3.1 小红书笔记大图 Live Photo 模型（`NoteImage` / `LivePhotoInfo`）

类与字段（未混淆，字段名稳定）：
- `com.xingin.note.model.NoteDataItem`：字段 `imagesList`（`List<NoteImage>`）、`imageList`。
- `com.xingin.arch.model.note.media.image.NoteImage`（部分页面对应子类）：
  - `livePhoto` → `LivePhotoInfo`
  - 封面字段：`urlSizeLarge`、`original`、`originImg`、`url`、`urlMultiLevel`（`high` / `medium`）
  - 身份标识：`fileId`（String）、`index`（int）
- `com.xingin.arch.model.note.media.image.LivePhotoInfo`：
  - `media`（`VideoMedia`）→ `stream`（`VideoStream`）→ `h264` / `h265` / `h266`（`List<VideoStreamItem>`）
  - `VideoStreamItem`：`url`（String）与 **`backupUrls`**（`List<String>`，注意驼峰）
  - `LivePhotoInfo.image`（封面/首帧信息）：`firstFrame`、`thumbnail`、`originGifUrl`
  - 另 `NoteImage.originImg` 存在时也可作为封面候选。
- 典型 URL 形态：
  - 模型给出的是 **`http://` 明文链接**，例如 `http://sns-video-ak.xhscdn.com/stream/1/12/16/<hex_id>_16.mp4`（实测该域名同样支持 `https://` 且无需签名参数即可 200，但代码不强制改写原始 scheme，直接按原 URL 下载）。

### 3.2 小红书评论 Live Photo 模型（`CommentPictureInfo`）

反汇编 `com.xingin.comment.consumer.list.view.CommentSinglePictureView` 与 `com.xingin.entities.CommentPictureInfo` 证实：

- `CommentSinglePictureView` 字段 `e` 的类型是 **`com.xingin.entities.CommentPictureInfo`**（字段名混淆为 `e`）。
- `CommentPictureInfo` 的关键字段（Gson `@SerializedName` 已核对）：
  - `picUrl`（方法 `o()` 返回它，是封面 URL）、`originalPicUrl`、`original`、`url`
  - `fileId`（身份标识）
  - `videoInfo`（String，JSON 字符串）：
    - 内部结构为 `stream.h265[]` / `stream.h264[]`，每项含 `url` 和 **`backup_urls`（下划线，不是驼峰 `backupUrls`！）** 镜像列表。
    - 实测一条评论实况 `videoInfo` 里解析出 6 个 MP4 URL（1 条 `url` + 5 条 `backup_urls`），形如 `https://sns-video-zl.xhscdn.com/stream/1/12/16/..._16.mp4` 及 `sns-video-ak` 等镜像。
  - `animatedUrl`（getter `e()`）：**这是动图/GIF 贴纸 URL，不一定是实况 MP4**；只有 `livePhotoVersion<=1` 且含 `.mp4` 时才会被 `addModelMp4` 接受。
  - 小红书官方判断评论图是否为实况的方法 `CommentPictureInfo.u()`（smali 已核对）逻辑是：
    `!TextUtils.isEmpty(videoInfo) || localMediaTypePart2 == MediaType.LIVE_PHOTO`。
  - `localBaseMediaBean`（类型 `com.xingin.entities.BaseMediaBean`）：
    - 封面：`originalUrl`、`url`
    - 子字段 `livePhotoData`（类型 `com.xingin.entities.CommentLivePhotoData`）：
      - `livePhotoSwitch`（boolean）
      - `videoUrl`（String，可能为空，为空时用上面的 `videoInfo`）
      - `localVideoPath` / `localPath`（String，本地缓存路径）
      - `localContentUri`（String，`content://` Uri）

### 3.3 小红书本地 Live Photo 预加载缓存（`live_photo_netcache`，重要！）

这是本轮在无 root 读取权限约束下找到的**最快、最可靠的 MP4 来源**（零网络、不受代理影响，几毫秒返回）。

- **目录位置**（`ctx.getExternalFilesDir(null)` 拼接）：
  - `/storage/emulated/0/Android/data/com.xingin.xhs/files/rescache/live_photo_netcache/preload/`
  - 兜底候选目录：`ctx.getCacheDir()/live_photo_netcache/preload`（实测主缓存位于 `externalFilesDir` 下）。
- **文件命名映射**：
  - URL：`http(s)://<host>/stream/1/12/16/01eb2ca75b6f0a5e01006003a2a66ddbbf_16.mp4`
  - 取 URL 的 path 去掉开头 `/`、去掉结尾 `.mp4`，把剩余 `/` 全部替换成 `_`：
    缓存文件名 = `stream_1_12_16_01eb2ca75b6f0a5e01006003a2a66ddbbf_16`
  - 若完整名未命中，再用 URL 中的 24~40 位十六进制 ID（如 `01eb2ca...`）在目录文件名里做子串匹配兜底（排除 `-map` 文件）。
- **同名 `-map` 元数据文件**（文本 key-value，每行 `key: value`）真实样本：
  ```text
  total_file_size: 301074
  entry_physical_pos: 1048576
  entry_physical_size: 1048576
  cache_file_size: 301074
  entry_logical_pos: 0
  entry_data_amount: 301074
  log_record: 1
  ```
- **关键特性（必须理解否则会拿到坏文件）**：
  - 数据文件是按块**预分配 1MB（`1048576` 字节）**的稀疏/填充文件，**文件本身长度 `ls -l` 常常是 1048576，而后半截全是 0**！
  - 必须读取 `-map` 并满足**全部**条件才读取：
    1. `cache_file_size >= total_file_size`（预加载已下完整段，而不是只预载了部分）；
    2. `entry_logical_pos == 0`（数据从文件头开始连续）且 `entry_data_amount >= total_file_size`；
    3. `entry_physical_pos >= 0` 且 `entry_physical_pos + total_file_size <= dataFile.length()`（越界保护）。
  - 然后从 `entry_physical_pos` 偏移处精确截取 `total_file_size` 字节（用 `RandomAccessFile.seek`），最后必须过 **`isCompleteMp4` ISO BMFF 全 box 链校验**。
- **实测验证过的 box 结构（faststart MP4）**：
  - `ftyp(28)` + `moov(2405)` + `free(8)` + `mdat(298633)` = **301074** 字节，末尾精确落在 `total_file_size` 上（`moov` 在 `mdat` 前面）。
  - 因此完整前缀截取天然就是合法可播放的 MP4。
- **注意其它目录的干扰**：
  - `files/live_photo_cache/` 下面存的是 `.jpg` 封面图（如 `<hash>.jpg`、`<hash>_upload.jpg`），不是 MP4，不要去那里找视频。
  - 在 PowerShell 中通过 `adb shell ... | python` 传二进制会被 PowerShell 文本编码插入 `\r` 破坏字节偏移；如需在 PC 上验证二进制切片，用 `... | base64` 传输后 `base64.b64decode` 解码。

### 3.4 抖音 Live Photo 模型（`40.6.0`）

- **播放器 View 实际情况与 DB 差异**：
  - DB 里抖音 `behaviorClassName` 写的是 `android.view.SurfaceView` 或 `android.view.TextureView`，但实测 40.6.0 的 `com.ss.ttvideoengine.KeepSurfaceTextureView`（以及 `com.ss.android.ugc.aweme.live.view.KeepSurfaceTextureView` 等）继承的是 **`TextureView`**！
  - 因此采集器识别播放器锚点时**同时直接判断 `view instanceof TextureView || view instanceof SurfaceView`**，不只靠 `getAccessibilityClassName()` 字符串。
  - `KeepSurfaceTextureView` 自身的自定义字段只有 `SurfaceTexture` / `Surface` 相关对象，**没有视频模型字段**！视频模型在它上层的容器、ViewModel、Fragment、`Aweme` 列表或 `ImageUrlStruct` 里。
- **图文/实况模型结构**：
  - `com.ss.ugc.aweme.ImageUrlStruct`（字段名未混淆）：
    - `uri`（String，图片唯一 ID，常用于和缩略图加载 URL 匹配）
    - 封面 URL 列表：`urlList`、`watermarkFreeDownloadUrlList`（无水印原图！）、`downloadUrlList`（`List<String>`）
    - 视频字段：`video`（类型 `com.ss.android.ugc.aweme.model.Video`，**不是 String！**）
  - `com.ss.android.ugc.aweme.model.Video`（字段名被混淆为 `a`/`b`/`d` 等）：
    - **播放地址字段的类型是 `com.ss.android.ugc.aweme.feed.model.VideoUrlModel`**（类简单名 `VideoUrlModel` / `PlayAddrModel`）；`VideoUrlModel` 内含 `urlList`（`List<String>`）等字符串列表。
    - **封面字段的类型是 `com.ss.android.ugc.aweme.base.model.UrlModel`**（类简单名 `UrlModel`）——这类字段有 30 个（`cover` 等），**里面装的全是 `.image` / `~tplv-` 静态封面图 URL**！
    - 另 `bitRate`（列表元素含 `playAddr` → `VideoUrlModel`）与 `mDashVideoModelString`（JSON 字符串）也包含视频流地址。
  - 页面容器线索：
    - `com.ss.android.ugc.aweme.detail.page.flow.FlowPageActivity` / `com.bytedance.ies.ugc.aweme.photos.detail.flow.page.FlowPageActivity`（图文流大图页，内部有 `images` 列表 / `SlidesDetailParams` 等）。
    - 抖音部分页面还会有 3 列缩略图条：`RemoteImageView` 尺寸 `406x540`（= 1220 屏宽 / 3 列再扣间距）——这就是为什么规则匹配到 `RemoteImageView` 时背景会一次冒出 7~8 个同尺寸小框，必须依靠遮挡/主窗口去重与来源日志判断哪个是真前景。

---

## 4. MP4 查找与配对算法（`ScreenRecLivePhoto.findMp4`）

### 4.1 后台执行预算与对象遍历约束
- 全部反射与 IO 都在后台 `DELIVER_EXECUTOR`（及其派生的 IO 线程池）执行，主线程 `ScreenRecViewCollector` **只做 View 引用保存与轻量位置计算**。
- `Bridge.resolveScreenRecImageOnBg` 实况分支给 `findMp4` 的 `liveDeadline`：
  `Math.max(now + 1200, min(deadlineMs, now + 9000))`（单候选最多 9s 找 MP4 预算），整个会话投递总预算 `36s`，单候选传入 `Math.min(now + 11500, sessionDeadline)` 给 `Bridge`。
- 通用对象图 BFS（仅用于播放器面广搜兜底，不用于普通缩略图）：
  - 深度 ≤ 5、对象节点数 ≤ 400、字符串处理内部步数 `MAX_INLINE_OPS` ≤ 12000、每类反射字段上限 48 个；
  - 时间预算 `WALK_BUDGET_MS = 150ms`（分 Phase 1 卡片局部 60ms + Phase 2 广搜剩余预算）；
  - **字符串/URL 在 `scanValue` 里直接内联打分消费，不占 400 个对象节点配额**（早期把 String 也计入 `visited` 导致 2ms 内 400 名额被字符串吃光、`urls=0`）；
  - **禁止调用任意无参 getter**：早期 BFS 反射调用任意 getter 导致单次 `walkMs = 9552`（9.5 秒！）卡死会话。现在**只读 `Field`**（`setAccessible(true)` 缓存到字段计划 `FieldPlan`），仅保留极少量白名单安全 getter（如 Fresco `getSourceUri`）；`Lazy` 只读 backing field `_value`（**绝不调用 `getValue()`**，避免触发未初始化的 lazy 在主线程/后台做耗时初始化），`LiveData` 只读 `mData` 字段（不调 `getValue()`），`ViewModelLazy` 读 `cached`。

### 4.2 模型分组（`ModelHit`）与防串片策略
`ModelHit` 把一个内容模型的 MP4 URL 组、封面 URL 组、本地路径组、身份标识**绑在一起**：
- `mp4Urls`、`coverUrls`、`localPaths`、`contentUris`
- `identity`（`fileId` / `uri`）、`listIndex`（列表下标）、`noteIndex`、`identityMatched`。

**识别模型的 4 条路径（`tryCollectModelHit`）**：
1. `CommentPictureInfo`（按完整类名匹配）：走 §3.2 的字段链。
2. 小红书 `NoteImage`（有 `livePhoto` 字段）或 `LivePhotoInfo`（有 `media` 字段）：走 §3.1 的 `media.stream.h264/h265/h266` + 封面字段 + `fileId`。
3. 抖音 `ImageUrlStruct`（有非 String 的 `video` 字段，且有 `urlList` 或 `uri`）：调 `collectVideoMp4Urls` 只采 **`VideoUrlModel`** 字段（绝不采 `UrlModel` 封面字段），封面从 `urlList` / `watermarkFreeDownloadUrlList` / `downloadUrlList` 收集，`identity = uri`。
   - 裸 `Video` 对象（非 View、含 `VideoUrlModel` 字段）也可独立成为候选（但裸 `Video` 自己没封面字段时，封面只能由调用方 View/其它路径提供）。
4. **字段签名兜底（抗混淆）**：非 View、非 `com.facebook.*` 对象，若含 String 字段 `videoInfo` 或对象字段 `livePhoto`，尝试解析 `videoInfo` JSON 或 `livePhoto` 流 URL；只有**同时拿到了非空 `mp4Urls` 和封面 URL** 才登记为 `ModelHit`（保证候选封面和视频来自同一模型对象）。

**URL 过滤规则（`addModelMp4` / `scoreVideoUrl` / `looksLikeImageUrl`）**：
- `livePhotoVersion <= 1`（小红书/快手）：URL 必须包含 `.mp4`（对齐小布 `o()`）。
- `livePhotoVersion >= 2`（抖音）：接受非 `.mp4` 的视频流 URL（小布 `n()` 只要求非空且不以 `@FAIL:` 开头），**但必须额外过 `looksLikeImageUrl` 图片特征排除**：
  - 路径以 `.jpg/.jpeg/.png/.webp/.gif/.heic/.heif/.avif` 结尾（无 `.mp4` 时）；
  - 含 `douyinpic.com`、`~tplv-`、`imageview2`、`.image`、`sns-webpic`、`sns-note-`、`sns-avatar`、`/avatar/`、`watermark_image`。
  - `scoreVideoUrl` 即使对 `livePhotoVersion >= 2` 的放宽打分（≥30 分提升到 55 分），前置的图片特征过滤也必须先 `return 0`（早期没做前置过滤，导致 `douyinpic.com~tplv` 封面 URL 被打到 55 分当成视频下载）。

**模型合并与选择（`mergeOverlappingModelHits` / `selectModelHit`）**：
- 不同深度的遍历可能先后撞到同一个模型或其子对象（如先撞到 `LivePhotoInfo`，外层又撞到 `NoteImage`），它们的 `mp4Urls` 有交集：
  - `mergeOverlappingModelHits` 按 **MP4 URL 集合有交集** 合并成同一个模型组（合并 `coverUrls`/`localPaths`/`contentUris`，取非空 `identity`）。
  - 修掉了早期的致命误判：`count = s.modelHits.size()` 当 `count=1`（就一个模型组，里面有 4 个镜像 URL）时，旧代码却打日志 `ambiguous card models count=1 skipping cross-model mp4` 拒绝使用。现在判断歧义用的是**合并后的模型组数**（并且组间不共享任何 MP4 URL）。
- **可信度 `trusted` 判定（防止把同一段视频贴给多张图）**：
  - Phase 0 卡片作用域（`findCardRoot`：向上最多 8 层找到 `RecyclerView`/`ViewPager`/`AbsListView` 的**直接子 View**即 item 根 View）内收集模型，种子只包括 `liveView`、`coverView` 自身 tag/自定义字段与 `cardRoot` 的 tag/自定义字段（不扫整个卡片子树以防扫进内嵌的其它播放器）；
  - 可信条件（满足其一）：
    1. `identityMatched`：模型 `identity`/`coverUrls` 提取出的路径段 token 或 24~40 位 hex ID 与该缩略图 `viewTokens` 集合相交（**精确集合相等匹配**，不再用宽松的子串 `contains`；提取 token 时自动剥掉 URL 的 `~tplv...` 后缀）；
    2. 合并后的模型组只有 **1 组**（`!ambiguousModels`，说明卡片作用域里只有一个视频来源）；
    3. 按 `adapterPosition`（`ViewHolder.getAdapterPosition()` 反射读取）或 `noteIndex == currentPageIndex`（`currentPageIndex` 由 `idRegular` 正则从 `idRegularClassName` 对应 View 的文本/contentDescription 中解析，如 `"3/9"` → 3，1-based 转 0-based）唯一命中。
  - Phase 0b（仅当 Phase 0 未找到可信模型且卡片内模型组 >1 或为空时）：从 Activity / Fragment 根字段（`Activity` 字段 + 反射 `getSupportFragmentManager().getFragments()` 的 Fragment 字段）收集模型，**但只接受 `identityMatched`（token/hex ID 精确匹配）的模型**——绝不在 Activity 全局模型里按 `adapterPosition` 或“只有一个全局模型”去猜缩略图归属（大图页的 Activity 模型列表索引和缩略图位置常常不一致）。

### 4.3 MP4 读取四级优先级（命中即返回，附带 `coverUrls` 供封面步骤使用）
1. **模型本地来源**：
   - `localPaths` → `File` 读取；
   - `contentUris` → `ContentResolver.openInputStream` 读取（硬超时上限 1200ms）；
   - 卡片 tag 中直接持有的 `File` 对象（最多试 8 个，`kind=card-file`）。
2. **小红书预加载缓存**（`tryXhsPreloadCache`，`kind=xhs-preload-cache`）：
   - 用可信模型的 MP4 URL（广搜播放器面可补最多 4 个已发现的 `.mp4` URL）去 `preload` 目录按 §3.3 规则找 `-map` 切片读取，整个缓存探测预算 **80ms**。
3. **可信模型镜像 URL 并发竞速下载**（`raceDownloadMp4`，`kind=model-race`）：
   - 从 `bestHit.mp4Urls` 按 `scoreVideoUrl` 排序取前 **4** 条候选，过滤掉冷却中的 host 后最多取 **3** 条并发下载；
   - 用 `ExecutorCompletionService` 提交到专用有界线程池 `sRacePool`（core=4, max=10, 队列 32，守护线程 `hp-live-io-*`）；
   - **谁先返回通过 `isCompleteMp4` 校验的完整 MP4 就立即采用谁**，其余任务 `cancel(true)` 并对所有未完成的 `HttpURLConnection` 调用 `disconnect()`；
   - 竞速总预算 `min(5600ms, effectiveDeadline - now)`。
4. **广搜兜底（仅 `allowBroadSearch == true`）**：
   - 只有 `liveView` 是 `TextureView` / `SurfaceView`（真实播放器面锚点）时 `allowBroadSearch = true`；
   - 普通 `ImageView` 缩略图（包括规则 `viewClassName` 命中的缩略图）`allowBroadSearch = false`：走完上述 1–3 步还没拿到可信 MP4，立即打印 `local-only miss` 返回 `null`，交由静态原图管道处理——**绝不下载页面上其它模型的视频 URL**（杜绝“3 张不同图片保存下来视频字节数完全一样”的串片事故）。
   - 广搜分支顺序：Phase 1 视图局部 BFS（60ms）→ Phase 2 Activity/Fragment 广搜 BFS（剩余 150ms 预算）→ 本地 `File`/路径探测（`MAX_LOCAL_FILE_PROBES = 40`）→ URL 打分排序网络下载（最多 `MAX_URL_DOWNLOADS = 3` 个，单个上限 `PER_DOWNLOAD_TIMEOUT_MS = 3000ms` 走单 URL race）。

### 4.4 网络下载细节（针对本机 TUN / VPN 代理链路调优）

**实测网络环境（务必牢记）**：
- 测试手机开着 fake-ip TUN 代理：
  - 接口 `tun0`（`172.19.0.1/30`），路由表只有 `172.19.0.0/30 dev tun0` 等少量路由（其余由 VPN 框架按 UID 接管）；
  - DNS 返回 `198.18.9.x`（fake-ip 段）；
  - 因此 **Java `HttpURLConnection` 的 `connectTimeout` 只覆盖到本地 tun 的瞬时连接，真正耗时在代理出站的 TLS 握手和首字节等待上**。
- 实测 `sns-video-ak.xhscdn.com` 一个 **295KB** 的 MP4 在手机上的 `curl` 计时：
  - `time_namelookup ≈ 0.001s`、`time_connect ≈ 0.001s`（本地 fake-ip 立即握手）
  - `time_appconnect`（TLS 完成）**≈ 0.70s**
  - `time_starttransfer`（首字节 TTFB）**≈ 1.1s**
  - `time_total`（下完 295KB）**≈ 2.5 ~ 4.4s**（波动较大）。

**代码中的对应参数与铁律**：
- `downloadMp4Connected`：
  - `connectTimeout = min(3000, max(800, budget))`（通常 3s）；
  - `readTimeout = min(6000, max(1500, budget))`（通常 6s，留足首字节 1.1~2.5s + 下载余量）；
  - `setUseCaches(false)`、`setInstanceFollowRedirects(true)`、`User-Agent: Mozilla/5.0`；
  - **保留原始 URL scheme（`http://` 不再强行改成 `https://`）**（小布虽然全转 `https`，但小布是 ColorOS 原生网络栈；我们实测在代理链路上不应额外引入协议切换的不确定性，HTTP/HTTPS 都会校验响应体）；
  - 流式读取边读边检查前 12~16 字节的 `ftyp` 魔数（`isMp4` 还会排除 `heic/heix/hevc/hevx/mif1/msf1/avif` 等静态图品牌），上限 `MAX_VIDEO_BYTES = 15MB`，下限 `MIN_VIDEO_BYTES = 64KB`；
  - 下完后必须过 `isCompleteMp4`（见下）。
- `isCompleteMp4(data, length)`（ISO BMFF 结构完整性校验）：
  - 遍历顶层 box（支持 32 位 size、64 位扩展 size `size==1`、延伸到末尾 `size==0`），每个 box 必须 `size >= headerSize` 且 `pos + size <= len`，最终 `pos == len` 且**同时存在 `moov` 和 `mdat`**；
  - 这能同时拦截：1MB 预分配尾部全是 0 的缓存残片、下载被中途取消的半截文件、伪装成 `.mp4` 的其它内容。
- **域名冷却（`sFailedHostUntil`）**：
  - **只在收到 HTTP 403 / 404 / 410 时**冷却该 host 30 秒；
  - **自己超时主动 `disconnect()` 造成的 `SocketException: Socket closed` 绝不冷却域名**！（上一轮教训：1.2s 超时主动掐断连接 → 报 `Socket closed` → 把三个视频域名拉黑 120 秒 → 之后两分钟内所有请求根本不发直接失败，小红书大图因此彻底坏掉）。
- 封面下载（`Bridge.downloadScreenRecImageTight`）：
  - 同样用 `ScreenRecLivePhoto.runHardTimeout(timeoutMs + 300, ...)` 在 `sIoPool`（固定 4 线程）中执行并在超时后 `conn.disconnect()`，防止 `HttpURLConnection` 的 DNS 解析或内部重试突破 `setReadTimeout`（早期无硬超时时单张图卡过 **17.1 秒、33 秒**）；
  - 超时参数：`connectTimeout = min(2500, max(800, timeoutMs))`，`readTimeout = min(5000, max(1500, timeoutMs))`；高清封面调用处 `timeoutMs = 2600`（硬上限 2900ms，超时只丢这一张远端封面，立刻走 MP4 抽帧兜底，不会拖死会话）。

---

## 5. 封面（静图）解析策略（`Bridge.resolveScreenRecLiveCoverOnBg`）

拿到确认合法的 MP4 后，封面按以下顺序选最优（绝不用 `312x312` 占位图标盖过高清大图）：

1. **本地文件封面**：`findFileCandidate(coverTarget)` → `payloadFromFileCandidate`（本地磁盘原图缓存）。
2. **高清封面 URL 候选列表排序**：
   - 来源：模型 `coverUrls`（`model.coverUrls`）+ `findRemoteImageUrl(coverTarget)`（含 Fresco `SimpleDraweeView.getController().getImageRequest().getSourceUri()`、Drawable `URLDrawable` 等）；
   - 排序分三档：
     1. 经过 `upgradeXhsCoverUrl` 升级的小红书高清 URL（把 URL 中的 `/w/<数字>/h/<数字>` 或 `w/<数字>` 尺寸段替换/升级为 `w/1920/format/jpg/q/92` 大图变体）；
     2. 非小缩略图 URL（`!isTinyThumbCoverUrl(u)`，排除 `/w/360`、`/h/360`、小尺寸 `imageView2` 等）；
     3. 其余 URL 兜底。
   - 最多下载前 **3** 个候选（若已有本地封面且宽高都 ≥900px 则提前停止下载）。
3. **清晰度门槛**：远端/本地封面长边 ≥ **700px** 才直接采用；否则优先尝试用 **`extractFirstFrameFromMp4(ctx, mp4)`（`MediaMetadataRetriever.getFrameAtTime(0, OPTION_CLOSEST_SYNC)`）从已验证的 MP4 里抽取原生分辨率第 0 帧**作为封面（`src="mp4-frame"`，JPEG）——封面和视频画面天然一一对应，分辨率就是视频分辨率。
   - 若 MP4 抽帧也失败且没有远端图，才退回内存 `fastBitmap` / `extractCustomBitmap`。
4. **注意与 `livePhotoVersion` 缩略图模型的联动**：
   - 若缩略图模型只给了 `ImageUrlStruct` 的封面 URL（可能是 `douyinpic.com` 带 `~tplv` 压缩参数的图），下载回来的封面宽度够 700 以上即可用；若只拿到小缩略图，MP4 第 0 帧兜底保证最终 Motion Photo 清晰。

---

## 6. Motion Photo 封装、存储、UI 与保存细节

### 6.1 `MotionPhotoMuxer`（`bridge/src/main/java/com/github/leaf/hyperportal/screenrec/MotionPhotoMuxer.kt`）
纯 Kotlin 字节数组操作（JPEG 段解析不依赖 Android `BitmapFactory`，因此 JVM 单测可直接覆盖真实编解码与二进制结构）：

- 公开入口：
  - `isJpeg(data)`、`isMp4(bytes, length)`（校验 ISO BMFF `ftyp` box）
  - `coverToJpegBytes(coverBytes)`：若已是 JPEG 原样返回，否则 `BitmapFactory` 解码后以 `JPEG_QUALITY = 95` 压缩为 JPEG。
  - `mux(coverJpeg, mp4, presentationTimestampUs = 0L)`：输出单个 Motion Photo JPEG 字节数组。
- JPEG 段处理：
  - 校验开头 `FF D8`（SOI）；解析 marker 段（正确处理 `FF` 填充字节、独立 marker 如 `D8`/`D9`/`01`/`D0-D7` 无长度字段、`SOS (FF DA)` 后扫描数据直到下一个非 `00`/`RSTn` 的真实 marker 以支持渐进式 JPEG 多扫描段）。
  - 找到 `EOI (FF D9)` 结束位置，忽略原 JPEG 尾部无关数据后再拼接 `mp4`。
- XMP 注入与合并：
  - 标准 XMP APP1 header：`"http://ns.adobe.com/xap/1.0/\0"` + UTF-8 XML，段长 = `payload + 2`，若单段超过 65533 字节上限则拒绝（本场景 XML < 4KB）。
  - 插入位置：SOI 之后、保留的 APP0（JFIF）和 EXIF APP1（`Exif\0\0`）之后、SOS 之前。
  - 若原图已有 XMP APP1：合并而非粗暴丢弃（保留原 XMP 中不冲突的自定义属性/子元素如 `CreatorTool` 等），合并结果过 `isWellFormedXml`（JAXP `DocumentBuilderFactory` 解析校验）；一旦合并结果格式不合法或缺少关键 Motion Photo 字段，回退到 `buildCleanXmp` 干净重建（保证输出永远合法）。
- 写入的 XMP 字段（同时兼容 Google Motion Photo v1 与旧版 MicroVideo，确保小米相册识别）：
  - 根属性（在 `rdf:Description` 上声明 `xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"`、`xmlns:Container="http://ns.google.com/photos/1.0/container/"`、`xmlns:Item="http://ns.google.com/photos/1.0/container/item/"`）：
    - `GCamera:MotionPhoto="1"`
    - `GCamera:MotionPhotoVersion="1"`
    - `GCamera:MotionPhotoPresentationTimestampUs="<presentationTimestampUs>"`（默认 `"0"`）
    - `GCamera:MicroVideo="1"`
    - `GCamera:MicroVideoVersion="1"`
    - `GCamera:MicroVideoOffset="<mp4Bytes.size>"`（**严格等于尾部拼接的 MP4 字节长度**）
  - `Container:Directory`（`rdf:Seq`）：
    - Item 1：`Item:Mime="image/jpeg"`、`Item:Semantic="Primary"`
    - Item 2：`Item:Mime="video/mp4"`、`Item:Semantic="MotionPhoto"`、`Item:Length="<mp4Bytes.size>"`
  - 文件尾部：紧跟 `FF D9` 之后原样拼接 `mp4Bytes`（不重编码、不改 box）。

### 6.2 存储、角标与保存
- `OriginalImage` 新增字段 `isLivePhoto: Boolean = false`；合成成功后的文件扩展名是 `.jpg`、MIME 恒为 `image/jpeg`，`isGif`/`isAnimated` 保持 `false`（不冒用 GIF 分支）。
- `ScreenRecCanvasView` 角标：`isLivePhoto` 为 true 时绘制 `"实况"`（优先级高于 `"GIF"` / `"动图"` / `"原图"`）。
- 保存到相册（`ScreenRecActionExecutor.saveImageFileToGallery`）：
  - `ContentValues`：`MIME_TYPE = "image/jpeg"`、`DISPLAY_NAME = "MVIMG_HyperPortal_<System.currentTimeMillis()>.jpg"`、`RELATIVE_PATH = Environment.DIRECTORY_PICTURES + "/HyperPortal"`；
  - 写完后 Toast `"已保存实况照片到相册"`；
  - `MVIMG_` 前缀 + XMP 中的 `GCamera:MotionPhoto`/`MicroVideo` 双重标识，使 HyperOS Gallery（`com.miui.gallery`）能直接识别为动态照片并播放。
- 分享/复制：直接通过 FileProvider staging 传该 Motion Photo JPEG，MIME 为 `image/jpeg`（普通 App 收到静图帧，支持实况的接收端可解析尾部视频）。

---

## 7. 踩坑与回归历史（血泪教训，严禁再犯）

下面每一条都来自真机 logcat 或 smali/字段实证，后续维护者修改相关代码前务必逐条对照：

| # | 现象（真机表现） | 根因（代码级原因） | 修复与必须遵守的不变量 |
|---|---|---|---|
| 1 | 抖音框出 7 个 `406x540` 背景缩略图框 + 一堆 `312x294` 空图框 | ① `assistCover` 封面引用在合并循环里单独新建了一个 `ImageCandidate`；② 仅因类名在 `viewClassName` 里就把所有 `RemoteImageView` 当 Live 并广搜全局 MP4 | **只有图片本体候选才能成框**；容器锚点和 `assistCover` 只许合并进已有框，绝不独立成框 |
| 2 | 小红书大图页只框出评论区九宫格的 3 个小缩略图，主图不见了 | `isWindowOwnedByActivity` 把同属该 Activity Context 的 **`Dialog` 浮层窗口**也算作 Activity 窗口并优先选了 focused 的它 | **遍历根严格只用 `activity.getWindow().getDecorView()`**，不要在多个同 Activity 窗口里按面积/focus 猜 |
| 3 | 大图明明采集到了，结果框里显示的却是小缩略图 | `filterAndDedupeImages` 在重叠 >60% 时写了 `if (cArea < eArea) result.set(j, c)`，**用更小的候选替换更大的候选** | 重叠去重永远**保留面积更大的候选**（`cArea > eArea` 时替换槽位），并通过 `mergeLiveFrom` 把被替换者的 `liveView`/`coverView`/`livePhotoVersion`/`adapterPosition` 等 Live 引用迁到存活的大图上 |
| 4 | 顶部只露出一条 132px 高的背景残片被框出来；或大图被误当壁纸删掉 | 遮挡覆盖率拿 `clipToSafe` 裁剪后的残片面积当分母；普通壁纸过滤 `areaRatio >= 0.82` 在非 viewer 类名时生效 | 遮挡分母用未做安全区裁剪的屏幕原始矩形 `rawRect`（遮挡源也按屏幕边界裁剪而非 `safeTop` 裁剪），阈值 `OCCLUSION_DROP_RATIO = 0.45f`；额外剔除可见短边 `<160px` 或可见面积 `<35%` 原始面积的残条；有 Live 规则命中的页面不做壁纸面积过滤 |
| 5 | 3 张完全不同的图保存下来视频字节数完全一样（如三次 `mp4Bytes=84271`、封面 `272644`） | 普通缩略图本地没找到 MP4 后回退抓全局 `s.urls` 下载页面第一个高分视频 URL；以及把 1 个模型的多个镜像 URL 误算成多个模型（`ambiguous count=1`） | **普通 `ImageView` 缩略图严禁使用全局 URL 兜底**（`allowBroadSearch=false`）；模型歧义按“合并共享 URL 后的模型组数”计算，多个组时必须有 token/`adapterPosition`/`idRegular` 唯一匹配才选 |
| 6 | 下载卡 17 秒甚至 33 秒，导致后续所有图片 `budget exhausted` 或会话失效 | `HttpURLConnection` 的 DNS/内部重试不受 `setReadTimeout` 限制，主投递线程裸跑下载无硬墙钟超时 | **所有网络下载一律走 `runHardTimeout` 线程池限时并在超时后 `conn.disconnect()`**；`STALE_MS` 必须大于 `MAX_ORIGINALS_DEADLINE_MS`（当前 45s vs 36s） |
| 7 | 小红书 `http://sns-video-ak...` 下载全部失败、几秒后变成所有候选瞬间 `dl fail` | ① 代理链路 TTFB 就有 1.1s，而代码设了 `readTimeout=1200ms` + 硬超时 1400ms，每次都在首字节到达前自断；② 自断产生的 `SocketException: Socket closed` 被当成服务器故障把 3 个视频域名全部冷却 120s | **TUN 链路 connect ≥3s、read ≥6s，用多镜像并发竞速取最快者**；**只有 HTTP 403/404/410 才冷却域名，自己取消连接绝不冷却**；不强行把 URL 改 scheme |
| 8 | 抖音 MP4 下载回来的全是图片（日志 `dl not ftyp ...~tplv-...image`），封面/视频全错 | `findUrlModelFields` 匹配所有简单名以 `UrlModel` 结尾的字段，把 `Video` 里 30 个 `base.model.UrlModel` 封面字段（如 `cover`）也采了；且 `livePhotoVersion=2` 打分把图片 URL 放宽到 55 分 | **抖音只采简单名为 `VideoUrlModel` / `PlayAddrModel` 的字段**；所有视频 URL 入口统一先过 `looksLikeImageUrl` 硬排除（`douyinpic`、`~tplv-`、`imageview2`、`.image` 等） |
| 9 | 反射扫描卡 9.5 秒（`walkMs=9552`），或 2ms 就耗尽 400 节点导致 `urls=0` | ① BFS 调用了任意对象的 `get*` 无参方法（碰到播放器 native 方法或懒加载 getter）；② String 也占用 `visited` 的 400 个对象名额 | **只读 Field，不调任意 getter**（仅白名单安全 getter 例外）；`Lazy`/`LiveData` 只读底层字段不触发计算；**字符串即时消费不占对象节点配额** |
| 10 | 保存的实况封面模糊（如 360x480）或与视频不对应（封面是图标 312x312） | 优先取了 View 上当前显示的 Fresco 缩略图 Bitmap 或首个小图 URL | 模型高清封面 URL 优先（小红书做 `w/1920/format/jpg/q/92` 升级）；长边 <700px 时**直接用 `MediaMetadataRetriever` 抽已验证 MP4 的第 0 帧**，保证同源高清 |
| 11 | 缩略图明明在 DB `viewClassName` 里，却没有 `liveCand` | 旧版 `ScreenRecViewCollector` 只允许 `ImageView` 走静态分支，或反过来用 `behaviorClassName` 一刀切排除了 `ImageView` 缩略图 | 严格按小布三选一 OR（精确 `viewClassNames` / `behaviorClassNames` / `widthList`+`heightList`）标记缩略图 Live 候选，非播放器容器的 `viewClassNames` 类只合并不独框 |
| 12 | PowerShell 跑 `build.py all` 报 `'gradlew.bat' 不是内部或外部命令` | `tools/build.py` 用 `subprocess.run(..., shell=True)` 调裸名 `gradlew.bat`，被环境的 `NoDefaultCurrentDirectoryInExePath` 阻止搜索当前目录 | 不改构建脚本，执行时 `env -u NoDefaultCurrentDirectoryInExePath python tools/build.py all`（或在 PowerShell 先 `Remove-Item Env:NoDefaultCurrentDirectoryInExePath`） |

---

## 8. 构建、测试、部署与日志排障手册

### 8.1 验证与部署命令（PowerShell / Git Bash 通用要点）
```bash
# 1. AES 纯 Java 快速静态编译检查（不开 Android Studio，10 秒内出结果）
#    （包含 aes/src 和 shared/src/main/java 下所有 .java，classpath 为 Android SDK android.jar）

# 2. JVM 单元测试（MotionPhotoMuxer + LivePhotoRules + 其它既有测试）
./gradlew.bat :bridge:testDebugUnitTest --console=plain

# 3. 全量构建（不开 R8）
env -u NoDefaultCurrentDirectoryInExePath python tools/build.py all

# 4. 提交 Git（规则 8）后安装并刷新 LSPosed 路径（规则 7：绝不重启）
git add -A && git commit -m "..."
python tools/deploy.py --install all --refresh-lsp
```

**每次改完 AES `classes2.dex` 安装后，必须提醒用户把目标 App（小红书/抖音/快手）从最近任务划掉彻底重开**，否则旧进程里运行的还是旧 `Bridge` 类。

### 8.2 日志 Tag 与过滤命令

| Logcat Tag | 代码位置 / Logger | 关键内容 |
|---|---|---|
| `HyperPortal/ViewCol` | `ScreenRecViewCollector`（`Log` / `PortalLog`） | `wins`（所有窗口根信息：宽x高、focused、所属 Activity 类名）、`view snapshot pkg=... act=... images=... liveRules=... liveCand=... occluded=...`、`boxes ...`（最终投递的每个框的 `index`、类名、屏幕矩形 `l,t,r,b`、`#S` 表示 `isLiveCandidate`、`#SB` 表示 `liveCandidate && allowBroadSearch`、`ap=` adapterPosition、`url=` 远端图 URL 摘要）、`skipImg`（被跳过图片原因：`wallpaper` / `occludedBy:<类名>` / `sliverOrBarCropped` / `small` 等）、`deliverOriginalImages done ...` |
| `DragSharePoC`（部分旧日志在 `DragShare`） | `Bridge` / `ScreenRecLivePhoto`（`PortalLog`） | `Bridge loaded in <pkg>`（确认 AES `classes2.dex` 已在该进程加载）、`screenrec-live mp4 found kind=... v=... size=... src=... walkMs=...`（`kind` 取值见下）、`screenrec-live model ...`、网络诊断 `screenrec-live http code=...` / `dl not ftyp` / `dl incomplete-mp4` / `dl err ...`、`screenrec-live local-only miss ...`（缩略图可信模型缺失）、`screenrec-live fallback static (mp4=false)`、`screenrec-live payload ready coverMime=... cover=WxH src=... mp4Bytes=...` |
| `PortalFileProvider` | `PortalFileProvider` | `deliverViewImage ok ... live=true ...`（合成成功、最终文件大小、mime）、`live mux unavailable, fallback static` / `invalid mp4` / `rejected invalid session token`（会话过期或 token 不匹配） |
| `HyperPortal/ScreenRec`、`HyperPortal/ScreenRecAct` | 会话存储、Activity、ActionExecutor | 会话建立/过期、原图回调更新 UI、保存相册成功/失败 |

`kind=` 常见取值含义：
- `model-local` / `model-curi`：命中模型自带的本机文件路径 / `content://` Uri；
- `card-file`：命中卡片 View/tag 里直接持有的本地 `File`；
- `xhs-preload-cache`：**命中小红书本地 `live_photo_netcache` 预加载缓存切片（最快、最稳）**；
- `model-race`：可信模型的多镜像 URL 并发竞速下载成功（`src` 里会带 `race(urls=N,costMs=...)` 耗时）；
- `bytes` / `file` / `path` / `url#...`：仅 `allowBroadSearch=true` 的广搜兜底路径命中。

推荐拉取历史缓冲（不要用 `adb logcat -t 30000` 不带 tag 过滤——刷屏严重的手机上 3 万行可能只覆盖两三分钟，会漏掉测试时段）：
```bash
adb logcat -d -v time \
  DragSharePoC:V DragShare:V \
  'HyperPortal/ViewCol:V' 'HyperPortal/ScreenRec:V' 'HyperPortal/ScreenRecAct:V' \
  PortalFileProvider:V '*:S'
```
Windows PowerShell 下注意参数引号（单引号包带斜杠的 tag 更稳），或用仓库自带 `python tools/deploy.py --logs` 实时被动监听。

### 8.3 离线逆向工具链备忘
- `dexsql` 路径：`C:\Users\liu\AppData\Local\DexSQL\0.1.1\dexsql.exe`
  - 首次查询某个大 APK 先用 `dexsql cache --input <apk> --cache-file <dir>/cache.dxc2`（小红书/抖音约 40~60 秒）建立缓存，之后 `query-cache --cache-file <...>/cache.dxc2 --sql "..."` 毫秒级出结果。
  - 常用表列名：`classes(class_descriptor, superclass_descriptor, ...)`、`fields(class_descriptor, name, type_descriptor, access_flags, ...)`、`methods(class_descriptor, name, descriptor, ...)`、`method_strings(method_class, method_name, value)`、`method_calls(caller_class, caller_method, callee_class, callee_name, ...)`（具体列名可先 `SELECT * FROM <表> LIMIT 1` 确认；`query-cache` 的 SQLite 不支持 `LIKE`，复杂 `LIKE` 用 `dexsql query --input <apk>` 直连查询）。
  - 对**单个类有多个同名重载方法**时，`dexsql decode --method "Lcls;->name(...)..."` 有时会报 `Method not found`；稳妥做法是先 `query` 查出该方法的 `file_id` 和 `method_idx`，再用 `dexsql decode --input <apk> --file-id <fid> --method-idx <midx>` 精确反汇编 smali。

---

## 9. 当前验证状态与已知边界（截至 commit `7c311388`）

### 已通过的验证
- `javac --release 11` 全量编译 `aes/src` + `shared/src/main/java`：通过（exit 0）。
- `./gradlew.bat :bridge:testDebugUnitTest`：BUILD SUCCESSFUL（含 `MotionPhotoMuxerTest` 5 项、`LivePhotoRulesTest` 含 `widthList`/`heightList`/`idRegular` 断言等全部测试通过）。
- `python tools/build.py all`（无 R8）：`dist/HyperPortal.apk` 与 `dist/ContentCatcher-patched.apk` 构建并签名校验成功。
- `python tools/deploy.py --install all --refresh-lsp`：两个 APK 均已原地安装成功，`lspctl` 路径刷新成功。

### 已经用户实测确认过的能力（历史版本上验证过）
- Motion Photo 封装格式本身**有效**：在小红书大图成功拿到 MP4 的轮次（commit `928c367`），用户确认“小红书大图确实能保存”，且小米相册能识别为动态照片并播放。`MotionPhotoMuxer` 不需要改格式。
- 规则与采集基础链路能拿到小红书真实 MP4 URL（`sns-video-ak/zl/alos.xhscdn.com` 的 `..._16.mp4` 链接，文件本身有效、仅几百 KB），只是被上一轮 1.2s 超时自断 + 域名误冷却打断；本地缓存切片方案本轮刚加上，待用户重开 App 后复测确认命中率。

### 已知边界与后续观察点（不要当成已解决而盲目收尾）
1. **小红书预加载缓存完整性依赖**：
   - `preload` 文件若 `cache_file_size < total_file_size`（只预载了一部分，例如 1MB 预分配里只下了前几百 KB 但 `cache_file_size` 字段也未写满）会安全跳过并走模型 URL 竞速下载；
   - 若目标实况流还没被小红书预加载进 `live_photo_netcache`，本地缓存自然没有，必须走网络竞速（预计 2.5~4.5s）。
2. **抖音多图页缩略图配对的残余风险**：
   - 如果缩略图 View 的 Fresco `SourceUri` 是带签名动态变换后的 CDN 地址、而模型 `uri` 是另一套 ID，token/hex 匹配可能失败，此时普通 `ImageView` 缩略图会安全降级为 `原图`（不会贴错视频，但也不会标 `实况`）；
   - 若复测看到抖音缩略图 `local-only miss ... trusted=false` 频繁出现，下一步应在日志里对比打印 `viewTokens` 样本与候选模型的 `identity`/`coverUrls` 样本，补齐该页面的 ID 映射字段（如 `ImageUrlStruct` 里的其它 ID 字段），**绝不能为了命中率重新放开全局 URL 乱配**。
3. **快手（`com.smile.gifmaker` / `com.kuaishou.nebula`）尚未做真机模型验证**：
   - 规则表包含快手 34 条中的对应页面规则，`KwaiImageView` / `SmartImageView` / `CoverImageView` / `TextureViewProxy` 等按通用规则匹配与广搜/兜底提取；
   - 快手的模型字段链与视频 URL 形态尚未逆向核对，若快手实测不识别，需按 §8.3 流程拉取设备快手 APK 查其 LivePhoto 模型类字段后补专用 `tryCollectModelHit` 分支。
