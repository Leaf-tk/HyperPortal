# OPPO ColorOS 17.5.8「实况图片 / GIF 提取」新增机制研究

> 调研日期：2026-12-17
> 新样本：`oppo/new/framework.jar`、`oppo/new/oplus-framework.jar`、`oppo/new/内容传送门-17.5.8(17005008).apk`
> 旧对照：`oppo/framework.jar`、`oppo/oplus-framework.jar`、`oppo/内容传送门_17.4.2.apk`
> 工具：dexsql（DEX 类表 / 方法表 / 字符串 / 调用图 / 字段访问 + smali）、aapt2（资源）
> 结论限定：仅基于以上三个包的静态对比，不含真机日志；凡“疑似/推断”均已标注。

---

## 0. 结论摘要

**17.5.8 新增的不是“实况照片解码器”，也不是“GIF 解码器”。新增的是全屏 ViewExtract（`android.view.viewextract`）里一条面向 Compose 视图的可见图片提取路径，并且给每张提取结果多带了一个可选的 HTTP URL 字符串 `mAnimationUrl`。**

把这条链路叫“实况图片 / GIF 提取”，是因为它带出来的 URL 大概率指向动图（URL 里常有 `.gif`、`live`、`anim`、`motion`、`video` 等字样）；OPPO 本身并不验证这个 URL 指向什么，也不下载它。**它只是 URL 线索，不是已验证的动图字节。**

| # | 结论 | 关键证据 |
|---|---|---|
| 1 | 本轮与“实况图片 / GIF 提取”有关的新代码**全部在 `oplus-framework.jar` 的 `android.view.viewextract`** | 新增 116 个类中 72 个 descriptor 在该包；核心新类 `ComposeVisibleImageExtractHelper` 及同族 16 个嵌套类（另有 18 个 lambda、1 个接口合成，共 36 个 descriptor）、144 个方法 / 4558 条 opcode |
| 2 | 新入口是 `VisibleImageProcessRule.tryExtractComposeStaticImages(ViewInfo)` → `ComposeVisibleImageExtractHelper.extractVisibleStaticImages(View, List)` | `VisibleImageProcessRule` 从 72 个方法增到 80 个；新方法只有 Compose 这一套 |
| 3 | 新结果字段是 `ComposeVisibleImageExtractHelper$ExtractedImage.mAnimationUrl:String`，经 `ViewInfo.childAnimationUrls` 并到 `convertViewListToJson()` 的 **`childRects[i].animationUrls`** | 字段访问：`mAnimationUrl` 仅 `ExtractedImage.<init>` 写、`tryExtractImageFromMatch` 读；`childAnimationUrls` 只在 `tryExtractComposeStaticImages` 填、`convertViewListToJson` 写 JSON |
| 4 | URL 来源依赖 **Fresco** 的对象图：`DraweeHolder → getController() → DraweeController → ImageRequest → getSourceUri/getSourceFile/getUri` 或 `ImageRequest` 的字段枚举 | `tryFrescoFastPath` / `collectImageRequestUrls` / `pickUrlFromImageRequest`；`ImageRequest` 类名匹配 `imagepipeline.request.ImageRequest` |
| 5 | “是不是动图”只是 **URL 字符串打分**（`scoreAnimationUrl`），不是内容识别；无下载、无 `GIF87a` 魔数、无 `ImageDecoder`/`BitmapFactory` 调用、无 `com.motion.core.LivePhotoCore` 调用 | 分数表见 §4；全类没有 byte[] 读取/buffer；类静态字段全是 `URL_SCORE_*` 与反射预算常量 |
| 6 | 只有 **Compose 宿主（类名 `AndroidComposeView`）** 才走这条新路；普通 `ImageView`/`VideoView` 不走 | `isComposeHostView(View)`：simpleName==`AndroidComposeView` 或全名 contains `AndroidComposeView`；simpleName==`ComposeView` 明确返回 false |
| 7 | `framework.jar` 与 `内容传送门 17.5.8` 这两个包**找不到**和这套 `animationUrl` / `viewextract` 的接线 | 两个包的字符串、类、方法引用均无 `animationUrl`/`viewextract`/`livephoto`；内容传送门 apk 甚至从 2 个 dex 缩到 1 个（容易误判为“有大改”，实际主要是混淆重排） |
| 8 | “实况图片”没有独立的数据类型/解码实现；能对上的只有 `scoreAnimationUrl` 的 `live`/`motion` 关键词加分 | 新增字符串、类名、方法名全文搜 `livephoto|motionphoto|olive` 均 0 新增；`com.motion.core.*` 类与方法在旧包就有且本轮无修改 |

**一句话给移植：值得抄的是「在现有图像对象图里把真正的动画源 URL 找出来并排序」，而不是等一个现成的 GIF 文件。只靠 URL 打分无法保证动图，必须在我们自己的 staging worker 里下载并做魔数/解码校验。**

---

## 1. 样本、版本与统计口径

### 1.1 三个新包分别变了什么

| 包 | 旧（17.4.2） | 新（17.5.8） | 字节差 | 类数（旧→新） | 与本题有关的增量 |
|---|---:|---:|---:|---:|---|
| `framework.jar` | 52,148,827 | 52,263,163 | +114,336（+0.22%） | 38,870 → 38,932（+62） | **无**。没有 `android.view.viewextract` 类，也没有 livephoto/gif 新词；新增集中在 MediaTek boostfwk、insets animation 等系统杂项 |
| `oplus-framework.jar` | 12,277,787 | 12,528,691 | +250,904（+2.04%） | 8,154 → 8,266（+112） | **全部在这里**：`android.view.viewextract` 新增 72 个 descriptor，`ComposeVisibleImageExtractHelper` 家族 + `RefPipeline` 家族 + `VideoSeek` 家族 |
| `内容传送门-17.5.8(17005008).apk` | 17,964,398 | 17,939,910 | −24,488（−0.14%） | 10,268 → 7,188（−3,080） | 无明显新增：无 `livephoto`/`gif`/`animationUrl`/`viewextract` 字符串引用；类/字符串大改是混淆重排（旧 2 dex→新 1 dex） |

补充：

- 新 ContentPortal manifest：`package=com.oplus.contentportal`，`versionName=17.5.8`，`versionCode=17005008`，`targetSdkVersion=37`，`minSdkVersion=33`。
- `oplus-framework.jar` 的 116 个新增类里，72 个 descriptor 属 `android.view.viewextract`（11 个顶层类、39 个嵌套类、19 个 `$$ExternalSyntheticLambda`、3 个 `-IA`）；其余 44 个是 WiFi/模糊/动态帧率等无关类。
- `oplus-framework.jar` 新增的方法里，`ComposeVisibleImageExtractHelper` 一个类就占 **144 个方法 / 4,558 条 opcode**（含 16 个 ThreadLocal 的懒加载 lambda），是本次最大的新代码块。

> 读法：`类数` 的口径是每个 `classes*.dex` 的 `class_defs` 之和；`framework.jar` 6 个 dex、`oplus-framework.jar` 2 个 dex、旧 ContentPortal 2 个 dex、新 ContentPortal 1 个 dex。统计来自 dexsql 的 `dex_files` / `classes` 视图。

### 1.2 新样本 SHA-256（防拿错包）

```
B6F271332C013EB2714604FB7C6472A214537D409525F49512D8B7075DED0FAF  oppo/new/framework.jar
CE843A1AEEC63F813A735929D4195963874930539508CFD8F26B92DB5283DE20  oppo/new/oplus-framework.jar
A3D1C30A5A6A92E0ABEB5E99F5731704222326E87EC72E75527F0FD96BF1BBEF  oppo/new/内容传送门-17.5.8(17005008).apk
```

### 1.3 不相关的“同轮新增”先排除

`oplus-framework.jar` 同一轮还新加了 `RefGraphWalk` / `RefRuntime` / `RefSteps` / `RefStepsIf` / `RefPipeline` / `RefPipelineHelper`、`VideoControlHelper`、`VideoSeekInfo`、`VideoSeekRules`、`VideoSeekRunner` 等一大票类。它们**不是**本题的实况/GIF 提取，容易混：

- `SpecificViewExtractHelper.process` 的 `specific_type` 从旧 7 个分支增到 9 个，只新增了 `7 -> RefPipelineHelper.process` 和 `9 -> VideoControlHelper.process`。
- `RefPipeline` 是 JSON 解释执行的反射流水线；其唯一内嵌规则是与 **视频进度 seek** 有关的三段 JSON（快手 `KuaweiPlayerKitView`、小红书 `VideoItemPlayerView`、抖音 `com.ss.android.ugc.aweme.video.PlayerManager`），步骤是在播放器对象上 `getCurrentPosition` / `seekTo` / `isPlaying`，返回 `{"seeked":true}`。
- `VideoSeekRules` / `VideoSeekRunner` / `VideoControlHelper` 只是这套“视频 seek”的配套；没有读取图片字节、没有 `animationUrl`，和 GIF 无关。

后面 §7 单独列表。

---

## 2. 新数据模型：`ExtractedImage.mAnimationUrl`

`android.view.viewextract.ComposeVisibleImageExtractHelper$ExtractedImage` 是新类（整个 `ComposeVisibleImageExtractHelper` 家族都是 17.5.8 新加的）。它的字段（dexsql `class_fields`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `mBitmap` | `Bitmap` | 从 Compose 语义树/Painter 抽到的可见静态图 |
| `mBoundsInView` | `Rect` | View 坐标下的 bounds |
| `mContentBoundsInView` | `Rect` | 实际内容 bounds（可空） |
| **`mAnimationUrl`** | **`String`** | **本次的主角；可为 null。** 由 `tryExtractImageFromMatch` 从 `LAST_ANIMATION_URL` ThreadLocal 读出后传入 `<init>(Bitmap,Rect,Rect,String)` |

辅助数据类 `ComposeVisibleImageExtractHelper$UrlCandidate`：

```java
final String mUrl;   // normalize 后的 URL
final String mPath;  // 不是路径：是“它是从哪个字段/方法扫描来的”诊断串，如 "…~ImageRequest->getSourceUri()"
final int    mScore; // scoreAnimationUrl(url) + 来源额外分
```

`mPath` 的用途是日志（`animationUrl from Painter score=... path=...`），不参与业务。

---

## 3. 端到端数据流（17.5.8 新增）

```
（系统上层，不在本次三个包内）发起 ViewExtract
        │
        ▼
OplusViewExtractManager → SpecificViewExtractHelper.process(...)
        │  specific_type=6 → VisibleImageProcessRule.process(...)
        ▼
VisibleImageProcessRule.extractBitmap(ViewInfo, boolean)                    （旧方法，方法体有改）
        └── tryExtractComposeStaticImages(ViewInfo)                          ★ 17.5.8 新增方法
              ├─ ComposeVisibleImageExtractHelper.isComposeHostView(view)   ★ 新类，门禁
              ├─ ComposeVisibleImageExtractHelper.extractVisibleStaticImages(view, null)
              │     ├─ ComposeReflection.resolve(view) → getSemanticsOwner → getUnmergedRootSemanticsNode
              │     ├─ collectSortedImageCandidates(...)  (semantics + Painter 候选)
              │     ├─ extractImagesFromCandidates(...) → tryExtractImageFromMatch(...)
              │     │      ├─ extractBitmapFromSemanticsNode(...) → 得到 mBitmap
              │     │      ├─ 读 LAST_ANIMATION_URL（ThreadLocal）→ mAnimationUrl
              │     │      └─ new ExtractedImage(mBitmap, mBoundsInView, mContentBoundsInView, mAnimationUrl)
              │     └─ 返回 List<ExtractedImage>
              ├─ childBitmaps.add(mBitmap) / childBoundsRects / childVisibleRects
              └─ childAnimationUrls.add(mAnimationUrl)                        ★ 新增 ArrayList
        ▼
VisibleImageProcessRule.convertViewListToJson(...)   （旧方法，方法体有改）
        └─ 对 childRects[i] 且 childAnimationUrls[i] 非空时：
              obj.put("animationUrls", childAnimationUrls.get(i))              ★ ← 唯一对外出口
```

### 3.1 `VisibleImageProcessRule` 的接线（全部是新字段/新方法）

**`VisibleImageProcessRule$ViewInfo` 新增字段**（旧 33 → 新 38 个字段；另有 `containsTextureOrSurfaceView` 被删）：

- `childAnimationUrls:Ljava/util/ArrayList;` ← 与 `childBitmaps` / `childBoundsRects` / `childVisibleRects` **同下标对齐**
- `coverageThresholdOverride:D`
- `maxBitmapPixels:J`
- `minBitmapWidthOverride:I`
- `minBitmapHeightOverride:I`
- `propagatesCoveringRegion:Z`

**`VisibleImageProcessRule$ViewRuleResult` 新增字段**：`extractOverrideRules:Ljava/util/ArrayList;`、`maxBitmapPixels:J`。并新增嵌套类 `$ViewRuleResult$ExtractOverrideRule`（`id/name/minWidth/minHeight/coverageThreshold`）——这是“按 id/name 覆写某个 view 的抽出阈值”的通用机制，不是 GIF 专属。

**`tryExtractComposeStaticImages(ViewInfo)` 的关键片段**（smali 语义还原）：

```java
if (view == null) return false;
if (!ComposeVisibleImageExtractHelper.isComposeHostView(view)) return false;
List<ExtractedImage> l = ComposeVisibleImageExtractHelper.extractVisibleStaticImages(view, null);
if (l == null || l.isEmpty()) return false;
v.ensureChildExtractLists();                       // 新: childAnimationUrls 初始化为 ArrayList
v.childBitmaps.clear(); v.childBoundsRects.clear(); v.childVisibleRects.clear();
v.childAnimationUrls.clear();                      // ★
for (ExtractedImage e : l) {
    v.childBitmaps.add(e.mBitmap);
    v.childBoundsRects.add(e.mContentBoundsInView != null ? e.mContentBoundsInView : e.mBoundsInView);
    v.childVisibleRects.add(intersect(e.mBoundsInView, v.visibleBounds)); // 空则回收、continue
    v.childAnimationUrls.add(e.mAnimationUrl);     // ★ 可为 null
    ...
}
```

**`convertViewListToJson` 的新 JSON 字段**（smali 原样）：

```java
ArrayList<String> urls = v.childAnimationUrls;
if (urls != null && idx < urls.size()) {
    String u = urls.get(idx);
    if (u != null && !u.isEmpty()) child.put("animationUrls", u); // ★ 注意字段名是复数，值是单个 String
}
```

该 JSON 是 `ViewExtract` 返回给调用方的 `result` 之一。**三个包里只看到 produce，没看到 consume**（详见 §6）。

### 3.2 `ComposeVisibleImageExtractHelper` 是什么

这是一个纯粹的反射工具类（无 binder、无 socket），新加进 `android.view.viewextract`，总 144 个方法。它做两件事，互为前提：

1. **Compose 可见图**：拿 `AndroidComposeView` 的 `SemanticsOwner → UnmergedRootSemanticsNode`，遍历 semantics 树得到 `SemanticsMatch`，再用反射的 `LayoutNode → Owner → ... → Painter` 路径取示意图。
   - 入口：`public static extractVisibleStaticImages(View, List<String>) : List<ExtractedImage>`
   - 预算：`MAX_EXTRACT_SEMANTICS_NODES=256`、`MAX_EXTRACT_IMAGES=32`、`MAX_EXTRACT_TIMEOUT_MS=300`、`MAX_BITMAP_DIMENSION=4096`
   - `ComposeReflection.resolve(View)` 用 `Class.forName`/`getDeclaredField`/`getDeclaredMethod` 拿 Compose 内部未公开 API（不依赖 compose 编译期）。
   - 没有调 `View.draw` / 没有全屏截图；对命中语义节点才走局部 `Bitmap`（`Bitmap.createBitmap`/`copy`），这是既有 OPPO ViewExtract 的“语义取图”路线。
2. **顺手取 animation URL**：就是在上面每一步能拿到一个“真实 bitmap 候选”时，从同一个对象图里尝试抓 URL。下一节是它的全部逻辑。

**关键门禁 `isComposeHostView(View)`：**

```java
String simple = view.getClass().getSimpleName();  // 必须恰好 "AndroidComposeView"
String full   = view.getClass().getName();
return "AndroidComposeView".equals(simple)
        || (full != null && !full.isEmpty() && full.contains("AndroidComposeView"));
// 注意: simpleName == "ComposeView" 明确 return false（不等，也不看 full）
```

所以只认 `AndroidComposeView` 这一实现类（很多页面最外层是 `ComposeView`，它本身不会命中，真正命中其子节点 `AndroidComposeView`）。普通 View/ImageView 不走这里——这是“部分”的第一个来源。

---

## 4. `animationUrl` 的全部获取与排序逻辑

全部在 `ComposeVisibleImageExtractHelper`（`android.view.viewextract`）。按调用关系倒着读更清楚。

### 4.1 入口：`findBestAnimationUrlFast` → `tryFrescoFastPath`

```text
findBestAnimationUrlFast(Object root, String sourceName)  // sourceName 仅日志（"Painter"/类名）
   └─ tryFrescoFastPath(root, new IdentityHashMap(), sourceName)
        ├─ findDraweeHolderForFastPath(root)              // 对象图里找类名含 DraweeHolder 的对象（深度受限）
        ├─ invokeNoArg(holder, "getController")           // 拿不到就 findFirstFrescoType(holder,2,"DraweeController")
        ├─ resolveImageRequestFromController(controller)  // 在 controller 的对象图里找 ImageRequest
        └─ pickUrlFromImageRequest(imageRequest, path)
              └─ collectImageRequestUrls(req, out, path) → pickBestUrl(out)
```

`isImageRequestClass(String)`：类名含 `imagepipeline.request.ImageRequest`（Fresco 的 `ImageRequest`）。**这套路径只认 Fresco；Glide / Coil / 其余自绘 loader 不会自动命中。** 这是“部分”的第二个来源。

### 4.2 `collectImageRequestUrls`：从一个 `ImageRequest` 里挖 URL

源码级还原（`code_units=320`）：

```java
// 1) 先调 3 个无参 getter，返回值是 Uri 或 CharSequence 才要
for (String name : {"getSourceUri", "getSourceFile", "getUri"})
    maybeAddUrlCandidate(out, stringifyUrl(invokeNoArg(req,name)), path+"->"+name+"()", 110);

// 2) 遍历 req 的整条类继承链（直到 Object）的 declared fields
for (Field f : allDeclaredFields(req.getClass())) {
    Object v = f.get(req);
    if (v instanceof List)            // 最多前 8 个
        collectUrlsFromList((List)v, out, path+"."+f.getName(), 120);   // index 0 再加 40
    else if (v instanceof Object[])   // 最多前 8 个
        // 仅 CharSequence/Uri 元素；index 0 再加 30，其余 0；额外分 120
    else if (v instanceof CharSequence || v instanceof Uri)
        maybeAddUrlCandidate(out, stringifyUrl(v), path+"."+f.getName(), 90);
    // 其它类型一律不递归
}
```

来源分（`extra`）来自类里 `static final int` 的 `class_static_values`：

| 常量 | 值 | 用在哪 |
|---|---:|---|
| `URL_SCORE_SOURCE_URI_METHOD` | 110 | 上述 3 个 getter（`getSourceUri` / `getSourceFile` / `getUri`） |
| `URL_SCORE_IMAGE_REQUEST_COLLECTION` | 120 | `List` / `Object[]` 字段里的元素 |
| `URL_SCORE_ANIMATION_URL_FIELD` | 90 | 普通的 `CharSequence`/`Uri` 字段 |
| `URL_SCORE_FIRST_INDEX_BONUS` | 40 | List 的第 0 个元素额外加（`collectUrlsFromList` 里的 `0x28`） |
| `URL_SCORE_FIRST_VARIANT_EXTRA` | 30 | Object[] 的第 0 个元素额外加（`0x1e`） |
| `URL_SCORE_GIF_EXTENSION` | 50 | `scoreAnimationUrl`：URL 小写后 contains `.gif` |
| `URL_SCORE_WEBP_HEIF_EXTENSION` | 35 | contains `.webp` / `.heif` / `.heic` |
| `URL_SCORE_ANIM_KEYWORD` | 20 | contains `live` / `anim` / `gif` / `video` / `motion` 任一 |
| `URL_SCORE_STATIC_IMAGE_PENALTY` | −5 | contains `jpeg` / `.jpg` / `.png` 任一 |
| `URL_SCORE_BASE` | 10 | 所有非空 URL 的起评分 |
| `URL_SCORE_MIN_ACCEPT` | 10 | `score + extra < 10` 的直接丢弃 |
| `MAX_URL_CANDIDATES` / `MAX_URL_STRING_LENGTH` | 8 / 2048 | 候选上限 / 归一化长度上限 |

### 4.3 `scoreAnimationUrl(String)` 原样（smali 逐条还原）

```java
private static int scoreAnimationUrl(String s) {
    if (s == null || s.isEmpty()) return 0;
    String u = s.toLowerCase();
    int score = 10;                                              // URL_SCORE_BASE
    if (u.contains(".gif")) score += 50;                          // URL_SCORE_GIF_EXTENSION
    if (u.contains(".webp") || u.contains(".heif") || u.contains(".heic")) score += 35; // ...
    if (u.contains("live") || u.contains("anim") || u.contains("gif")
            || u.contains("video") || u.contains("motion")) score += 20;   // URL_SCORE_ANIM_KEYWORD
    if (u.contains("jpeg") || u.contains(".jpg") || u.contains(".png")) score -= 5;   // STATIC_IMAGE_PENALTY
    return score;
}
```

**注意：它从不解析 URL，只是 `String.toLowerCase().contains` 整串子串匹配**——域名、query 里的字也算。例如 `...?from=live` 会 +20。

### 4.4 `maybeAddUrlCandidate` 的归一化与门槛

`normalizeHttpUrl(String)`（140 code units）会：`trim()`；长度必须 `8..2048`；含空格且不以 `http` 开头直接丢弃；接受 `http://`、`https://`，以及把 `//host...` 补成 `https://host...`；其它 `scheme://host.tld` 也通过（要求 `://` 后有非空且不以 `/` 开头、含 `.`）。

然后：

```java
int total = scoreAnimationUrl(url) + extra;   // extra = 上表来源分
if (total < 10) return;                        // 绝大多数 URL 本来就 ≥10（base）
out.add(new UrlCandidate(url, path, total));
```

`pickBestUrl(List)` 只做一次 `for`：返回 `mScore` 最大（`>`，并列取先出现）的 `UrlCandidate`；**没有阈值断言、没有二次验证、没有 HEAD 请求**。

**这意味着它更像“从很多普通 URL 里挑最像动图的那个”，而不是“判定它是动图”**：任何合法 HTTP URL 的 base 都有 10；一条普通字段 URL 加 90 就是 100。只有相对排序能起筛选作用。这也解释了为什么只能“部分”命中：能中主要靠 `.gif` / 关键词 / 命名 hint 把正确的 URL 顶上去，而不是靠鉴定。

### 4.5 Painter 侧的触发：`maybeCapturePainterAnimationUrl`

- `acceptPainterBitmapCandidate(BitmapCandidate c, Object painter, String path)` 接受一个 Painter 子类位图候选时，**先**把 `LAST_BITMAP_PATH`、`LAST_BITMAP_OWNED` 写入 ThreadLocal，**再** `maybeCapturePainterAnimationUrl(painter, c.mPath)`。
- `maybeCapturePainterAnimationUrl` 的守卫（逐条）：
  1. `LAST_ANIMATION_URL.get()` 非空 → 直接 return（一张图只抓第一次）；
  2. `!looksLikeFrescoBitmapPath(path) && LAST_ACTUAL_IMAGE_BOUNDS.get() == null` → return；
  3. `findBestAnimationUrlFast(painter, "Painter")` 非空且 url 非空 → `LAST_ANIMATION_URL.set(url)`、`LAST_ANIMATION_URL_PATH.set(path)`，日志 `animationUrl from Painter score=<mScore> url=<mUrl> path=<mPath>`。
- 这组 `LAST_*` 是 **ThreadLocal**（类 `<clinit>` 里 `ThreadLocal.withInitial(...)`），每次 `tryExtractImageFromMatch` 开头 `clearExtractTrace()` 清空；最后 `tryExtractImageFromMatch` 读取 `LAST_ANIMATION_URL.get()` 塞进 `ExtractedImage.mAnimationUrl`。
- `tryFrescoFastPath` 在 `findBestAnimationUrlFast` 中唯一调用；它一开始就 `new IdentityHashMap`，每次从 root 重新找 DraweeHolder。注意 `findBestAnimationUrlFast(Object, String)` 的 `String` 是 `shortTypeName(root.getClass().getName())` 或 `"Painter"`，只是日志/path 前缀，不影响匹配。

### 4.6 在 `Bitmap` 前先看 URL 的边界

`tryExtractImageFromMatch` 的流程：

1. `clearExtractTrace()`；
2. `extractBitmapFromSemanticsNode(node, paths)` → 得到 `Bitmap`；若不是有用位图就 `recycleOwnedExtractSource` 并返回 null；
3. `bitmap.copy(config,false)` 后再次 `isUsefulExtractBitmap`，否则回收；
4. `LAST_ANIMATION_URL.get()` 读成 `String`（可能 null）；
5. `new ExtractedImage(copy, boundsInView, contentBoundsInView, animationUrl)`。

也就是说：**必须先能抽出静态图，才会带 URL**；抽不到 `Bitmap` 时 URL 也没意义（因为 `ExtractedImage` 不会返回）。`mAnimationUrl` 不参与 `isUsefulExtractBitmap`、不影响是否接受该图。

---

## 5. 为什么是「部分」— 命中面与失败点（可逐条对照）

| 条件 | 后果 |
|---|---|
| 目标 view 不是 `AndroidComposeView`（普通 ImageView、RecyclerView 传统行、SurfaceView 视频、WebView…） | `tryExtractComposeStaticImages` 开头就 `isComposeHostView` false，直接返回；无新路径 |
| 是 `ComposeView` 这个外层类（simpleName == `ComposeView`） | `isComposeHostView` 对 `ComposeView` **明确 return false**；只有内部 `AndroidComposeView` 才为 true |
| 页面不是用 Fresco 载图（Glide/Coil/自己解码） | `tryFrescoFastPath` 找 `DraweeHolder` 失败 → `frescoFast miss controller` / `ImageRequest` 失败 → 返回 null，`mAnimationUrl`=null |
| 是 Fresco 但 ImageRequest 的 URL 不在 `getSourceUri`/`getSourceFile`/`getUri` 或任何 field 的 List/array/string 里 | collect 不到。UI 显示普通 URL 一般会在 field 里，能拿到 |
| URL 恰好是静态图且名字朴素 | base 10 + 字段 90（或 getter 110）仍过；但如果列表里同时有 `.gif`/含 `anim` 的 URL，后者排序赢 → 静态图输；只一个 URL 时会被选中，误报为 animationUrl |
| URL 是 `.gif` | score 10+50+20=80，再加字段分 → 必排前；但**这只是字符串，不保证 HTTP 200/仍是 GIF** |
| “实况照片”是 HEIC/JPEG 里的 MotionPhoto 容器（`Camera:MotionPhoto`、`GCamera:MotionPhoto`、`OpCamera:OLivePhotoVersion`） | **本轮没有读这些 XMP、没有 `com.motion.core.*` 调用、没有 MP4 抽帧。** 只能寄望其预览 URL 恰好含 `live`/`motion`/`video` 词（score +20），或某个 field 被扫到 |
| 同一张图多个 URL | `pickBestUrl` 只按 score 取第一个最大，不做可达性/Content-Type 检查，没有重试 |

“实况图片”在代码里的唯一痕迹是 `scoreAnimationUrl` 的关键词 `live` / `motion`。全库全文/全类名搜索：`livephoto`、`motionphoto`、`olive` 新增 0；`com.motion.core.LivePhotoCore` / `com.oplus.media.OplusHeifWriter` 都在旧包里且未改。结论：**OPPO 17.5.8 没有把“实况照片”当作结构化数据类型处理；它与普通 GIF 共用同一条 `animationUrl` URL 评分通道。**

---

## 6. `内容传送门 17.5.8` 与 `framework.jar`：为什么说不是它们

- `内容传送门 17.5.8` 的 `classes.dex`（仅 1 个，8,519,636 B）字符串池里 `value LIKE '%livephoto%'`、`'%motionphoto%'`、`'%animationurl%'`、`'%viewextract%'` 全是 0 条；`class` descriptor 里无任何 `android/view/viewextract` / `com/oplus/viewextract` 的类；`method_used_types` 也没有。
- `内容传送门 17.5.8` 相对 17.4.2 的 class 总数 10,268→7,188（删 3,080），这是混淆重打包导致的（类名全变、2 dex 合 1 dex），不要读成“砍了功能”。
- `framework.jar` 6 个 dex 里完全不存在 `android.view.viewextract`（该类整个只在 `oplus-framework.jar` 的 classes.dex），也无任何 `com.motion.core.LivePhotoCore` 新调用。新增 `android.app`/`mediatek` 的东西都是系统无关；`framework.jar` 里没有与本题相关的类/字符串差。
- 所以：**如果 17.5.8 的“内容传送门真的能拖出实况/GIF”，消费者一定在别处**（SystemUI、exsystemservice、OplusViewExtractManagerService 等，这次未提供）。三包里只看到 ViewExtract 的产出端（JSON 的 `childRects[].animationUrls`），看不到谁解析它。**不要把它当“内容传送门 APK 自己实现的”证据。**

> 如果要把这条结论写进任何对外文案：应写“对这三个文件静态可见的是 `android.view.viewextract` 的 `animationUrl` 产出能力”。“内容传送门用它”目前是未证实的环节。

---

## 7. 同轮新增的 `android.view.viewextract` 引擎全图（防止看漏/看混）

按 `SpecificViewExtractHelper.process` 的 `specific_type` 路由（值→实现），17.5.8 的样子：

| specific_type | 实现 | 17.5.8 变化 | 和本题关系 |
|---:|---|---|---|
| 0 | `WebViewExtractHelper` | 旧有 | 无 |
| 1 | `RecyclerViewExtractHelper` | 旧有 | 无 |
| 3 | `ViewControlHelper` | 旧有 | 无 |
| 4 | `ViewMonitorHelper` | 旧有 | 无 |
| 5 | `MiniProgramExtraHelper` | 旧有 | 无 |
| **6** | `VisibleImageProcessRule` | **旧类，方法体改：+ Compose 抽出 / animationUrl** | **★ 本题核心** |
| **7** | `RefPipelineHelper` | **新增** | ❌ 不是 GIF：JSON 反射流水线；规则全是视频 seek（快手/小红书/抖音 PlayerManager） |
| 8 | `AccessibilityHelper` | 旧有 | 无 |
| **9** | `VideoControlHelper` | **新增** | ❌ 不是 GIF：视频进度控制/seek 配套 |

新增的 `android.view.viewextract` 类（72 descriptor）按用途分：

- **Compose 可见图 + animationUrl**：`ComposeVisibleImageExtractHelper` 及 16 个 `$xxx`、18 个 `$$ExternalSyntheticLambda`、`-IA`（接口合成）；`VisibleImageProcessRule$ViewRuleResult$ExtractOverrideRule`。
- **反射规则流水线（视频 seek）**：`RefGraphWalk`、`RefRuntime`、`RefSteps`、`RefStepsIf`、`RefPipeline`、`RefPipelineHelper` 及各自嵌套/lambda。
- **视频 seek**：`VideoSeekInfo`、`VideoSeekRules`、`VideoSeekRules$Tuning`、`VideoSeekRunner`、`VideoSeekRunner$SeekAttempt`、`VideoControlHelper`、`VideoControlHelper$PollTask`。
- `OplusViewRootBurstTracker`（性能监控）等无关。

> 要把 `RefPipeline` 那套当“OPPO 万能规则提取”的前车之鉴：它可以不写 Java、靠 JSON 反射走 Player/Activity/View 对象图并 `call` 任意方法。但它只支持 `VideoSeek` 这几个常量规则，而且只能 `{"return":{"seeked":true}}` 这类 boolean，不产出内容。别把它写成“OPPO 用 JSON 规则做 GIF 提取”。

---

## 8. 对 ohmyAES / HyperPortal 的移植参考

### 8.1 当前 `Bridge.java` 对应物（仓库 main）

- `Bridge.AnimatedProbeHint`：只有 `candidatePaths` / `candidateUris` / `candidateBytes` / `hashes` / `drawableGeometry`，**没有 URL 候选**。
- `Bridge.shouldProbeAnimated(View)` 的入口只认 `ImageView`、`tencent.image` drawable、WeChat/QQ emoji/Sticker 名字；对普通 Compose host 不探。
- `Bridge.attachAnimatedSource(View,Bundle)` → `AnimatedProbeSeed`（主线程只存 root/package/geometry）→ staging worker `expandAnimatedProbeHint`（depth 4/预算 240 节点，OPPO 是 depth 8/600）→ `resolveAnimatedSource`（候选路径/URI/字节/md5/geometry）→ `isAnimatedHead` 魔数。
- `isAnimatedHead` 只认证 `GIF87a/89a`、QQ mangled GIF、animated WebP（VP8X ANIM）。它**不信任 URL**——这点与 OPPO 的 URL 字符串打分相反，应该保留我们的字节验证。

### 8.2 可以照抄的三件事

| OPPO 机制 | HyperPortal 落地建议 | 可行性 |
|---|---|---:|
| `collectImageRequestUrls` 的 **3 个 getter + 全字段 = URL 候选** | 给 `AnimatedProbeHint` 加 `ArrayList<String> candidateUrls`，在 `expandAnimatedProbeHint` 的 BFS 里对 `isImageRequestClass` 的对象做同款 `getSourceUri/getSourceFile/getUri` + declared fields 扫描（list/array 各前 8，string Uri 才收） | **高**（纯反射，主流程已有边界） |
| 打分表（§4.3/4.4） | 复制为 `scoreAnimationUrlForProbe(String)`：`base 10; .gif +50; .webp/.heif/.heic +35; live/anim/gif/video/motion +20; .png/.jpg/jpeg −5; 凭来源加 90/110/120/+40/+30`。**仅用作排序/挑选，不能当“是动图”的判决** | 高 |
| `URL candidate` 只在 staging worker 解析/下载 | 用 `AnimatedProbeHint.candidateUrls` 存字符串，绝不在 `preExtract()` / `attachAnimatedSource()` 网络；到 staging worker 的 `resolveAnimatedSource` 再去做（`HttpURLConnection` connect 1.2s、read 2s、≤32MB，读完 `isAnimatedHead` 才算）| 中高。**wip/douyin-gif-probe 的 `resolveAnimatedUrl` 就是这条；但必须先 score 过滤 + 同域限制；它会把任何 200 GIF 当 candidate，别直接无上限重试** |

### 8.3 不要照抄的地方

1. **不要拿 URL 分数替代 `isAnimatedHead` 字节验真**：OPPO 没有下载/没有 `GIF87a` 验证；它只是“排序”。我们最后必须走 `resolveAnimatedSource` 的 byte 分支，拿到 `byte[]`/`ParcelFileDescriptor` 才算动图。
2. **“实况照片”不会因此被支持**：HEIC/JPEG 的 MotionPhoto/OLivePhoto 是容器（`com.motion.core.LivePhotoCore` 在旧包），OPPO 新代码没动。若要做，是另一项目（抽 MP4、写 sidecar、相册 media store 字段），不是 `animationUrl` 能给。
3. **不要在主线程反射全图**：OPPO 的 `collectImageRequestUrls` 等也是 `ComposeVisibleImageExtractHelper.extractVisibleStaticImages` 里 300ms 超时硬限；我们的 `AnimatedProbeSeed` 架构已经是主线程快照 + worker 走图，应继续照这个。
4. **不要全局 ThreadLocal**：OPPO 用 16 个 `ThreadLocal.withInitial(...)`（其中 `LAST_*` 十余个）是单线程串行 extract 的权衡；我们的并发 staging worker 多，应该把枚举 object 当局部变量传（或者每个 task 自己 new list），别复制 ThreadLocal。

### 8.4 建议的落点 / 优先级（若下一轮动手）

- 先给 `AnimatedProbeHint` 加 `candidateUrls` 与 `URL_SCORE_*` 打分（表照 §4）；只加新字段不影响旧逻辑。
- 在 `expandAnimatedProbeHint` / `AnimatedClassPlan` 的 `getAnimatedClassPlan` 上补：对对象图里 `isImageRequestClass` 的类，用同样的 `findMethod(type,"getSourceUri"/"getSourceFile"/"getUri")` 读返回值；再扫 `getDeclaredFields()` 的 `String/CharSequence/Uri` / `List` / `Object[]`（限制 8）。这和我们已有“getURL/getUrl...”的 `ANIMATED_ACCESSOR_NAMES` 可以合并。
- `resolveAnimatedSource` 的现有优先级：bytes→paths→uris→hashes→geometry；在最后加一个 url 候选+HTTP 下载（可参照 wip 的 1.2s/2s/32MB 预算），下载后先 `isAnimatedHead(data)`，不合法消耗后继续下一个；不要仅凭 score 接受。
- 对 `shouldProbeAnimated`：`com.ss.android.ugc.aweme(.lite)` 的 `ImageView` 是 wip 分支已加（当前 main 无）；是否加 `AndroidComposeView` 是另一件事——我们不走 Compose 语义树，暂时只用 URL 字段扫描就有机会，不要贸然全量扫 Compose。

---

## 9. 可复查的 dexsql 步骤（按本会话的数据集）

本会话打开过 dataset-6（新三包，`file_id` 0-5=framework、6-7=oplus-framework、8=ContentPortal）和 dataset-7（旧三包，0-5=framework、6-7=oplus-framework、8-9=ContentPortal）。关键查询：

```sql
-- 新类规模
SELECT COUNT(*) FROM classes WHERE file_id=6 AND descriptor LIKE 'Landroid/view/viewextract/ComposeVisibleImageExtractHelper%';
-- 144 methods / 4558 opcode
SELECT COUNT(*), SUM(opcode_count) FROM methods
 WHERE file_id=6 AND class_descriptor='Landroid/view/viewextract/ComposeVisibleImageExtractHelper;';

-- 静态分值常量
SELECT cf.field_name, sv.value_i64
  FROM class_fields cf JOIN class_static_values sv
    ON sv.file_id=cf.file_id AND sv.class_idx=cf.class_idx AND sv.field_idx=cf.field_idx
 WHERE cf.file_id=6
   AND cf.class_descriptor='Landroid/view/viewextract/ComposeVisibleImageExtractHelper;'
   AND cf.field_name LIKE 'URL_SCORE%';

-- 哪里引用 animationUrls
SELECT method_class, method_name, value FROM method_strings
 WHERE file_id=6 AND value LIKE '%animationUrl%';
-- → 仅 VisibleImageProcessRule.convertViewListToJson 的 "animationUrls"（另有 0 个 contentportal 命中）

-- 关键方法 smali（dexsql decode）
--   ComposeVisibleImageExtractHelper->scoreAnimationUrl(Ljava/lang/String;)I
--   ComposeVisibleImageExtractHelper->tryFrescoFastPath(...)
--   ComposeVisibleImageExtractHelper->collectImageRequestUrls(...)
--   VisibleImageProcessRule->tryExtractComposeStaticImages(...)
--   VisibleImageProcessRule->convertViewListToJson(...)
```

另：`aapt2 dump resources` 新 ContentPortal 的 string 资源里也没有“实况/动图/GIF”新增（搜到的 `gif` 仅旧的 `jpg,jpeg,png,gif,...` 类型串）；`dexsql query_resources contains=实况` 也是 0。

---

## 10. 现场日志验证点（真机时）

如果要在 17.5.8 机器上确认是这条链路（未做，仅列日志字面量）：

- tag `ComposeVisImgExtract`：`extractVisibleStaticImages count=<results>/<candidates> nodes=<n>`、`tryExtractComposeStaticImages added=<n> for <class>`、`tryExtractComposeStaticImages empty for <class>`。
- tag `ComposeVisImgExtract`（diag）: `animationUrl from Painter score=<int> url=<url> path=<path>`——出现即命中；`frescoFast holder=...`、`frescoFast miss controller`、`frescoFast miss ImageRequest`、`frescoFast miss url from ImageRequest`。
- `VisibleImageProcessRule` tag `VisibleImageProcessRule`：`compose child boundsOnScreen=... visibleBounds=... animationUrl=...`、`convertViewListToJson() - ...ms, extracted=..., skipped=..., errors=..., len=...`。
- 在 ViewExtract 返回的 JSON 里找 `childRects[].animationUrls`（单数 URL 字符串，字段名是复数）。

---

## 11. 未证实 / 待补齐

1. **谁消费 `animationUrls`**：三个包里没有 `animationUrl` 的读取代码（除上面的 produce）。`ViewExtract` 的调用方在 `OplusActivityTaskManagerServiceEnhance.requestViewExtractData` 等（不在本次包内）。要确认“内容传送门真的把它下载/展示/存相册”，需要 SystemUI/exsystemservice/settings 等新包或日志。
2. **“实况图片”实际指的格式**：三包无 `LivePhoto` 新增；只能确认同一条 `animationUrl` 通道支持含 `live` 关键词的 URL。是否把 JPEG→MP4 的 MotionPhoto 走 `com.motion.core.LivePhotoCore`，不是本轮 17.5.8 新增代码。
3. **是否有资源开关/配置控制**：`ComposeVisibleImageExtractHelper.DEBUG` 只读 `persist.sys.assert.panic`（系统 log 开关）；`isComposeHostView` 无开关。无白名单包名在 helper 内（`isFollowableAppGraphClass` 仅判断“可跟的 app 图类”，不是包名白名单）。`VisibleImageProcessRule$ExtractOverrideRule` 的规则数据从 Bundle 来（上层可传），三包没有具体数据。
4. **`mAnimationUrl` 与 `mBounds` 是 1:1 对齐**：`tryExtractComposeStaticImages` 对每个 `ExtractedImage` 都 add 一个元素（null 也 add），故 index 一致。若未来有人改 `childAnimationUrls` 只在非空时 add，就会错位；这是坑，要记得。

---

### 附：本文所有“分数/常量”的原始 smali 对照

`scoreAnimationUrl` 的字节码（节选，`dexsql decode ... smali`）：`const/16 v1, 0xa` → 10；`const-string ".gif"` → `add-int/lit8 v1, 50`；`.webp`/`.heif`/`.heic` → `add-int/lit8 0x23`；`live`/`anim`/`gif`/`video`/`motion` → `add-int/lit8 0x14`；`jpeg`/`.jpg`/`.png` → `add-int/lit8 -0x5`，`if-eqz` 早退 0。`maybeAddUrlCandidate`：`scoreAnimationUrl(v0) + v6`，`if-lt v1, 0xa: return`。`collectImageRequestUrls`：getter 用 `0x6e`；list 用 `0x78`（`collectUrlsFromList` 第 0 个 `0x28`）；array 用 `0x78`（第 0 个 `0x1e`）；字段 `0x5a`。

---

## 12. 实现记录（2026-12-17）

按 §8.2 的三条可照抄项在 ohmyAES 的 AES hook 里落地（不抄 §8.3 的部分）：

- `CaptureTiming.java`：新增 OPPO 数值原样的 `URL_SCORE_*` 常量（10/50/35/20/5/90/120/110/40/30/10）与纯 Java 的 `scoreAnimationUrl(String)`、`normalizeAnimationUrlCandidate(String)`、`MAX_URL_CANDIDATES=8`、`MAX_URL_STRING_LENGTH=2048`；不依赖 Android，可直接单测。
- `Bridge.java`：`AnimatedProbeHint.candidateUrls` 改成 `ArrayList<AnimatedUrlCandidate>`（`mUrl/mPath/mScore`）。`expandAnimatedProbeHint` 走对象图时从 String、Uri、java.net.URL、getter 返回值、ImageRequest 的普通字段/List/Object[] 字段收 URL；`getSourceUri/getSourceFile/getUri` 给 110 分，`ImageRequest` 的 list/array 给 120 分（首项 +40/+30），普通字段 90 分。`addAnimationUrlCandidate` 做归一化、去重并保留更高分。预算仍只有 Douyin/lite（`com.ss.android.ugc.aweme(.lite)`）提到 600 节点/深度 8。
- `resolveAnimatedHintOnBg`：URL 候选排在所有本地候选（bytes→paths→uris→hashes→geometry）之后，按 `mScore` 降序，最多 3 次、5 秒窗口；`resolveAnimatedUrl` 在 staging worker 里 `HttpURLConnection`（connect 1200ms/read 2000ms，整包 32MiB 上限，`getContentLengthLong` 预检），读完必须 `isAnimatedHead(data)` 才返回 `ResolvedAnimation`。URL 分数从不单独当结果。
- 测试：`tests/java/dev/dragshare/catcher/CaptureTimingTest.java` 新增 `testAnimationUrlScoring()`（分值、大小写/关键词、normalize、常量值）；`python -m unittest tests.test_capture_timing -v` 通过；`python tools/build.py aes` 通过；全量 `python -m unittest discover -s tests -p 'test_*.py' -v` 通过（10 tests OK）。
- 未落地项（按 §8.3 的取舍）：不复制 OPPO 的 Compose 语义树/`ComposeVisibleImageExtractHelper`（那是另一套 ViewExtract 大工程，Bridge 无 AndroidComposeView 访问路径）；不引入 LivePhoto 容器解析（本包无相关新代码）；不把 URL 分数当动图判决。

### 12.1 首次真机测试（23:34）——实际拿到的是 HEIF 图片序列，不是 GIF

安装后在抖音 `FlowPageActivity` 的 `RemoteImageView` 上长按拖拽，日志拿到 4 个候选：

- 3 个 `score=155`：`...tplv-p14lwwcsbr-sticker-v2:q86.heif?...sc=sticker_heif...`，`via=getter.getSourceUri`
- 1 个 `score=115`：同 URL 的 `...q86.jpeg...`（HEIF 的静态预览）

下载第一个验证：HTTP 200，`Content-Length:119181`，`Content-Type:image/heif`，头 24B 为
`00000018 66747970 6d736631 00000000 6d736631 68657663` = `ftyp` major brand `msf1`, compatible `msf1/hevc`。
`ffprobe`：HEVC 300x300，10 fps，44 帧，4.4s（HEIF image sequence / 动图，安卓 `AnimatedImageDrawable` 类）。
**抖音这次“GIF”真实编码是 HEIF 图片序列，不是 GIF89a。**

第一次实现只扩了 `isAnimatedHead` 的 GIF/WebP 判断，所以 3 个 .heif 下载完 `isAnimatedHead(data)==false` → 3 次尝试全灭 →
落回 `dragBitmap.compress(PNG)`，日志 `async stage finished ... mime=image/png`；相册拿到的自然是静态 PNG 且文件名叫 `.gif`。
**补丁**：`CaptureTiming.isAnimatedHeifSequenceHead(byte[])`（检查 `ftyp` 的 major/compatible brand 为 `msf1` 或 `avis`），
`Bridge.isAnimatedHead` / `isAnimatedDescriptor` 增加该分支，`sniffAnimatedBytesMime` 返回 `image/heif`；
另在 `PortalSystemUiModule.saveImageToGallery` 中按 `resolveStagingMime` 的 refinedExt 纠正 displayName 后缀（`.gif`→`.heif`）。

### 12.2 第二次真机（23:39）——HEIF 文件能被 Android ImageDecoder 认，但小米相册不播

把最新保存的 `/sdcard/Pictures/HyperPortal/drag_20119705_1.heif`（42,173 B）adb pull 到本机复核：

- 头 24B 同前：`00000018 66747970 6d736631 00000000 6d736631 68657663`（`ftyp msf1hevc`）
- `ffprobe`：hevc 240×240，`r_frame_rate=25/2`，`nb_frames=13`，`duration=1.04s`，`handler_name=HEIF/ImageSequence/PictureHandler`；
  不是损坏文件，是完整的 HEIF image sequence（13 帧）
- 在设备上用 `android.graphics.ImageDecoder`：`info animated=true`，`decodeDrawable` 返回
  `android.graphics.drawable.AnimatedImageDrawable`；`BitmapFactory` 只能拿 240×240 首帧
- 小米相册（5.4.3.12-1116-cn）日志：`hyper_image_rs ... ImageOptions { ..., enable_gif: true }`，随后
  `SkHeifDecoder onGetPixels` 单帧解码，`SpecialTypeManager normalSpecialTypes {1026, 0}` 未把 HEIF 序列表成动图。
  **结论：Android 框架能认 animated=true，但小米相册的图片查看器只按静态 HEIF 预览，不会自动播 HEIF 图片序列。**

**落地**：不能只把原 HEIF 字节交给“保存”。新增 `AnimatedGifWriter.java`（纯 Java，无 Android 依赖）把 HEIF
序列的 13 帧转成标准 GIF89a（6×6×6 调色板、透明索引 255、disposal=2、每帧 80ms、NETSCAPE 无限循环）；
`Bridge.heifSequenceToGif(ctx, bytes)` 在 staging worker 用 `MediaMetadataRetriever`（`METADATA_KEY_VIDEO_FRAME_COUNT=13`，
`getFrameAtIndex(i, BitmapParams ARGB_8888)`）解码出帧，`convertHeifSequenceToGif` 只在 `res.mime=="image/heif"` 时返回
`ResolvedAnimation(null, gif,"image/gif")`（因此最终 staged MIME/文件名都是 image/gif，走普通 GIF 保存路径）。
Host 验证：对 pull 出来的 13 帧跑 `AnimatedGifWriter` 输出 104,907 B GIF89a，Pillow 读 `n_frames=13`、每帧 80ms、
`loop=0` 全部可 seek；`tests/test_gif_writer.py` 新增通过。

### 12.3 第三次真机（23:49）——转 GIF 没跑完，还是 PNG；根因是 MediaMetadataRetriever 每次 binder 3 秒

23:49 保存出来的 `drag_20747187_1.gif` 拉下来 `ffprobe` 是 **codec png 325×325、91934 B**，并不是 GIF。
日志显示 `animated-url try score=155 ...` 之后才是 `MediaMetadataRetriever: MAX_METADATA_RESOURCE`，随后
`PerfMonitor binderTransact: time=3424ms interface=android.media.IMediaMetadataRetriever code=9` 连发多次
（3424/3377/…ms）。上一版 `heifSequenceToGif` 先 4 次 `extractMetadata` 再 13 次 `getFrameAtIndex`，每次 binder
往返 3.2-3.4s，总 40s+，staging 没结束就落回 `dragBitmap` PNG —— “转 GIF 也动不了”不是转码格式无效，是转码没跑完。

设备上直接量到（app_process + `MediaDataSource` 内存源）：`setDataSource(MediaDataSource)` 2ms，
`extractMetadata(VIDEO_FRAME_COUNT)` 0ms，**`getFramesAtIndex(0,13,BitmapParams ARGB_8888)` 一次 63ms 返回 13 张 240×240**；
而 `getFrameAtIndex(1)` 单次 3205ms。`setDataSource(ctx,Uri.fromFile(tmp))` 的 metadata 也每次 3s+。

**补丁**：`Bridge.ByteArrayMediaDataSource`（内存 `android.media.MediaDataSource`）+ 一次 `getFramesAtIndex(0,count,params)`
（不再逐帧 getFrameAtIndex、不再写临时文件/读 Context Uri；width/height 从第一张 Bitmap 取）；`heifSequenceToGif` 只留
一次 bulk decode。已重新 build + install AES 待复测。

### 12.4 第四次真机（23:53）——GIF 能动了但画质差：固定 6×6×6 调色板；借鉴 HyperHalo 的 adaptive median-cut

`drag_20976875_1.gif`（105,822B）ffprobe 为 GIF 240×240 13帧，动画正常。画质差的根因是 `AnimatedGifWriter` 初版用了
固定 6×6×6（216 色）cube palette（PSNR 26.18 dB）。按 GPL-3.0 的 SednaMi/HyperHalo `Gif89Encoder.kt` 的
RGB555 histogram → weighted median-cut 255色自适应调色板重写后，逐帧 PSNR 35.28 dB（+9.1dB），13帧文件约 248KB。
详见 `docs/HyperHalo_动图提取方案研究与借鉴.md`。
