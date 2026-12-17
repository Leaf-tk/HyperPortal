# HyperHalo 动图提取方案研究与借鉴

> 调研日期：2026-12-18
> 对象：<https://github.com/SednaMi/HyperHalo>，本地浅克隆 `227765c`（tag `v0.4.1`，2026-12-15）
> 协议：GPL-3.0（与 ohmyAES 的 GPL-3.0 兼容；若拷贝代码需保留版权/出处声明）
> 结论：**它能借鉴的核心不是 hook 框架，而是 `Gif89Encoder.kt` 的自适应调色板量化。**
> 当前 we 的“画质损失”来自自己写的固定 6×6×6 色 cube（216 色）——不是 GIF 格式的锅。

---

## 0. 结论摘要

| 问题 | 结论 |
|---|---|
| HyperHalo 对抖音怎么工作？ | **它确实是在抖音进程里 hook（LSPosed module）**；`AnimatedMediaExtractor` 在目标进程内直接拿 `View`/`Drawable`/Fresco `ImageRequest` 的对象图，因此可以摸到抖音的 `RemoteImageView → DraweeController → ImageRequest → Fresco disk cache`。不 hook（改从 ContentCatcher/SystemUI 一侧）拿不到这些对象。|
| 它的提取“通用”吗？ | 代码是“通用框架 + 少量 app 专用反射字段”：`detectContainerFormat`/`Gif89Encoder`/`extractGifFromFrescoBackend` 对 Fresco/Glide/Drawable 通用；但 Douyin 的 obfuscated 字段名（`LJFF`、`LIZIZ`、`LIZJ`、`LIZLLL`）硬编码在 `extractFromFrescoController` 里。不是一套纯通用规则。|
| 它的动图怎么“无损”？ | **Tier 1：能找到真正 GIF87a/GIF89a 的原始 bytes/文件就直接原样返回**（`AnimatedMediaExtractor` 顶部注释、`extractFromViewWithDiagnostics` Tier1）。找不到时才 Tier 2 转 GIF89a。HEIF 序列 / animated WebP 这类没有 GIF 原件，**它也是转码**，不是无损。|
| 它 HEIF 怎么转？ | `decodeHeifSequenceWithMmr`：`MediaMetadataRetriever.extractMetadata(VIDEO_FRAME_COUNT/DURATION)` → `getFrameAtIndex(i)`（逐帧！）→ `Gif89Encoder.encodeBitmaps(maxSide=300)`。**它这份实现同样会踩到这台机器 `getFrameAtIndex` 3.2s/次的慢路**（见 OPPO 文档 §12.3）；不要照抄取帧方式，我们的 `getFramesAtIndex` 批量 63ms 更好。|
| 最值得抄的 | **`Gif89Encoder.buildPalette/medianCut` 的自适应调色板 + RGB555 histogram nearest-color 映射**（`Gif89Encoder.kt` 253–597）。另外其 `hasTransparency/transparentIndex=255/disposal=2`、LZW 编码的细节可对照。|
| 不可直接抄的 | 它把 `MAX_ENCODE_SIDE=300`、`MAX_ENCODE_FRAMES=28` 写死并做重采样——对原图≤300的抖音贴纸无害，但通用来源要自己算；它逐帧 `getFrameAtIndex` 的性能不可接受。|
| 协议注意 | HyperHalo 是 GPL-3.0。我们的仓库也是 GPL-3.0（见 LICENSE）；移植算法需在源码头注明来源（已写进 `AnimatedGifWriter.java` 注释与本文）。|

---

## 1. 仓库结构 / 关键文件

| 文件 | 行数量级 | 作用 |
|---|---:|---|
| `app/src/main/java/com/hyperhalo/xposed/AnimatedMediaExtractor.kt` | 2,540 行 / 114 KB | 核心：在目标 Apps 的 View 对象图里找动图（GIF/WebP/HEIF sequence）并变成 GIF89a |
| `app/src/main/java/com/hyperhalo/xposed/Gif89Encoder.kt` | 755 行 / 26 KB | 纯 Kotlin、零依赖 GIF89a encoder：RGB555 histogram → adaptive median-cut palette → LZW |
| `app/src/main/java/com/hyperhalo/core/AnimatedMediaConverter.kt` | 250 行 / 10 KB | 分享前准备：animated WebP→GIF（`Movie` / `AnimatedImageDrawable` 采样） |
| `app/src/main/java/com/hyperhalo/xposed/HyperHaloEntry.kt` | — | LSPosed entry；`AnimatedMediaExtractor.installRuntimeHooks` |

`AnimatedMediaExtractor` 文件头注释（45–53 行）原文：

> Tier 1 (Lossless Raw GIF): returns raw GIF87a/GIF89a bytes directly from disk/memory.
> Tier 2 (GIF89a Frame Encoding): renders live animated drawable frames ... or decodes animated HEIF sequence (`ftypmsf1` + `moov`) / animated WebP containers into real GIF89a bytes via `[Gif89Encoder.encodeBitmaps]`.

所以 README 的“跨应用动图原图抓取”= Tier1 真 GIF 原字节；不是所有格式无损。

---

## 2. 它怎么 hook 抖音（我们现有架构不需要的部分）

- `AnimatedMediaExtractor.installRuntimeHooks(xposed, pkgName, classLoader)`：
  - 对 `com.tencent.mm` 装 WeChat 专用 hook（`MMAnimateView` / `MMGIFJNI` 等）。
  - 对 QQ 装 `com.tencent.libra.extension.gif.GifDrawable` 构造 hook（记住 File）。
  - 对所有三包装一个**延迟的** `FileInputStream(File)` 构造器 hook（`ensureFileInputStreamHookInstalled`）→ `recordRecentOpenedFile(file,path)`，记录最近打开过的文件（`recentFiles` 120s TTL, 64 条）。目的是：Fresco 磁盘缓存被它看到的文件，可以当“原始容器”候选。
- `extractFromViewWithDiagnostics(view)` 阶段（约 800–1026 行）：在目标 App 的 UI 线程上，直接扫 `view`/`view.tag`/`mKeyedTags`/drawable/controller 的引用图；每一样 get 出来的 field 都能看得见，所以可以调用：
  - `extractFromFrescoController(view, ctrl, ...)`：`controller.getImageRequest()` → `ImageRequest.getSourceFile()`/`getSourceUri()`；也读抖音混淆字段：`LJFF`（File）、`LIZIZ`/`LIZJ`（Uri）、`LIZLLL`（List）。
  - `queryFrescoDiskCache`：用 `ImagePipelineFactory.getInstance().getMainFileCache()/getSmallImageFileCache()` 拿 `Resource.getFile()`（真正的缓存文件）→ `inspectContainerFile` 看头判定 gif/webp/heif-seq。
  - `extractFromFrescoCloseable` / `getAnimationBackend`：直接摸 Fresco 的 `AnimatedDrawable2` AnimationBackend → `drawFrame(drawable, canvas, frameIdx)` 逐帧画（`extractGifFromFrescoBackend`，1975–2063 行）。
- 结论：这层是 **in-process Xposed + 对象图反射**，我们 `Bridge`（AES / ContentCatcher 进程）没有目标 App 的 View 对象，**不能照搬这个入口**。我们的 `animationUrl` URL 方案是在不 hook 目标 App 的前提下，另辟了一条跨进程可用的路（OPPO 17.5.8 的 Compose helper 给了同样思路）。

---

## 3. 它怎么检测容器 / 选择 Tier（可参考的判定）

`detectContainerFormat(bytes)`（600–700 行）：

- `GIF87a` / `GIF89a` → `"gif"`（**Tier1 直接 return 原始 bytes，零转码**）
- `RIFF....WEBP`：
  - `VP8X` 第20字节 `&0x02` → animated WebP，或前512B里含 ASCII `ANIM` → `"webp"`
- `ftyp` ISO BMFF：`ftypEnd=min(boxSize, ...)`里 major(8) 或 compatible brand 含 **`msf1`/`avis`** → `"heif-seq"`；
  - 否则若 brand 是 `hevc/hevx/heic/mif1` 且前512B含 `moov` → `"heif-seq"`
  - `ftyp` only heic/mif1 无 moov → 静态，null
- 这些阈值和我们的 `CaptureTiming.isAnimatedHeifSequenceHead` 一致（我们只查 msf1/avis 的 first box；HyperHalo 还覆盖 hevc+moov 情况，可作为补强）。

`MAX_ENCODE_FRAMES=28`、`MAX_ENCODE_SIDE=300`（95–96 行）；`buildSampledFrameSchedule`（2204–2230）：当总帧>28，按 `slot*total/28` 等间隔选 28 帧并把被跳过的帧 delay 累加到这一帧（保持总时长）。我们当前 13 帧不触发。

---

## 4. 最值得借鉴：`Gif89Encoder` 的调色板（画质损失根因）

### 4.1 我们为什么糊 / 色带

前一轮 `AnimatedGifWriter` 的 palette 是固定 `6×6×6` 彩色立方（216 个色）：

```
p = r*36 + g*6 + b，每个通道只有 0,51,102,153,204,255 六档
```

抖音贴纸是 240×240、渐变/半透明/阴影很多。实测把 pull 出的原始 13 帧（ffmpeg 解 HEIF）和回读的 GIF 逐帧算 PSNR：

| 版本 | 平均 PSNR | min / max | 文件 |
|---|---:|---:|---:|
| 固定 6×6×6（旧 AnimatedGifWriter） | **26.18 dB** | 25.22 / 26.78 | 104,907 B |
| HyperHalo 式 adaptive median-cut（新） | **35.28 dB** | 34.33 / 35.87 | 248,277 B |

约 +9 dB，肉眼就是“色带没了/渐变顺了”。GIF 只有 256 色（255 不透明 + 1 透明），**不用 adaptive palette 才会这么惨**；GIF 格式本身没坏。

### 4.2 HyperHalo `Gif89Encoder.buildPalette` / `medianCut` 的算法（Gif89Encoder.kt 253–597）

1. **全帧直方图**：所有帧的所有像素，`toRgb555(argb) = ((argb>>9)&0x7C00)|((argb>>6)&0x03E0)|((argb>>3)&0x001F)` → `histogram[32768]`。alpha<128 的计 `hasTransparency=true`（不占 histogram）。
2. **唯一色≤255**：直接把每个 unique RGB555 原值转 8bit（`expand5To8(v5)=(v5<<3)|(v5>>2)`）放进 palette，`rgb555Cache[key]=idx` 做 O(1) 精确查表。
3. **唯一色>255 → 加权 median-cut**（`medianCut`）：
   - 16 个 box 数组被 `BOX_COUNT=255` 档；初始一个 box，反复挑 `boxScore = 总像素数 × 该盒最大通道极差` 最大的 box；
   - 在该盒最大通道上用 32-bin counting sort 排颜色，按累计像素权重到 half 的边界切成两个 box（`accPixels>=boxPixels/2` 的 v 处，mid clamp 到 start+1..end-1）；
   - 重复到 255 个 box 或无可分；
   - 每 box 的调色板颜色 = 其包含颜色的 **以 histogram 为权重** RGB 均值（`sum(expand5To8(channel)*w)` / sumW，round）。
4. **填满补位**：未用到的 opaque slots 先用 6×6×6 cube 填充、再 grayscale ramp，确保 255 个 opaque indices 有定义（`fillFallbackSlots`）。
5. **index 255 永远保留为 transparent**，RGB=0,0,0；有透明帧时 GCE 的 transparency flag=1、disposal=`2`（restore background），无透明时 disposal=`1`、无 transparency。
6. **像素→索引**：`mapFramePixels` 先用 `rgb555Cache[key]`（未命中一次性 `findNearestColor` 线性扫 `activeCount` 个 palette 颜色、欧氏平方距离最小；结果缓存回 `rgb555Cache[key]`）。一层 cache `IntArray(32768){-1}`。
7. **LZW**：`MIN_CODE_SIZE=8`，clear=256，eoi=257，next=258；`NEXT_CODE == CODE_LIMIT(1<<codeSize)` 时在写入该 code **之后**把 codeSize++（与标准参考 encoder 的 one-code-late一致）；>=4096 回 clear；位串 LSB-first，255 字节 sub-block。透明 index255 也进入 LZW。

### 4.3 我们已移植的

`aes/src/dev/dragshare/catcher/AnimatedGifWriter.java` 已从固定 cube 改为该算法（类内 `Palette`、`medianCut`、`computeBox`、`fillFallbackSlots`、`mapFramePixels`、`findNearestColor`、`toRgb555/expand5To8`），接口不变（`encode(int[][],w,h,delayCs)`）。完整色调：上述 PSNR 35.28 vs 26.18。

---

## 5. 其它可考虑但不建议照搬

- **Tier1 无损**（`AnimatedMediaExtractor` 的 `inspectContainerBytes/File` → `extractFromViewWithDiagnostics` Tier1）：如果我们能从抖音缓存里拿到**原 GIF** 字节，当然原样；它读取 `DiskContainerHit.bytes`直接退回 `ExtractedMedia("gif",bytes)`。我们已有 `isAnimatedHead`+原字节 staging 的 Tier1，等价。HEIF 不存在无损 GIF 原件。
- **AnimationBackend 直出帧**（`extractGifFromFrescoBackend` 1975–2063）：`AnimationBackend.getFrameCount()`/`getFrameDurationMs(i)`/`drawFrame(drawable,canvas,index)` → 直接读 `AnimatedDrawable2` 的帧。若未来我们 hook 到目标进程，可比 `MediaMetadataRetriever` 快且逐帧精确；现架构没这个对象，不适用。
- **`AnimatedMediaConverter.decodeViaMovie`**：`android.graphics.Movie.decodeFile` 可读 GIF/WebP 动画帧（但它不能读 HEIF sequence，且已 deprecated）；对纯 Java/无 context 场景可试。HyperHalo 的 WebP→GIF用这个；我们没有 WebP→GIF 的需求可忽略。
- **`MAX_ENCODE_SIDE=300` 重采样**：HyperHalo 无论原尺寸都缩到≤300。我们的源 240×240 不受影响；对大于300的源会降清，不建议照它的硬上限；如果要控制体积，可只对 >1080 的源缩。
- **`MAX_ENCODE_FRAMES=28` 均匀采样的 `buildSampledFrameSchedule`**：可借；我们的 `heifSequenceToGif` 目前 `count<=120` 全帧→`getFramesAtIndex(0,count)`。当前 13 帧不必；长序列它能避免臃肿。待定。
- **HyperHalo 的 `Gif89Encoder` 实现并不是完美无缺**：它的 LZW 码宽增长在 `nextCode == codeLimit` 时（值512 before inc）等价于我们的“reference”写法；我们上一版的 off-by-one 正是照着错误实现修正的，移植时别改坏。它没有 dither（我们也没加）。

---

## 6. 对当前结果的影响

- 已合入 adaptive palette 的 `AnimatedGifWriter` 后，从设备拉的最新旧 GIF（`drag_20976875_1.gif`, 105,822B,13帧 240×240）对应旧 6×6×6 结果；新 code 生成同 13 帧变为 ~248KB 的 GIF89a（`out_adaptive.gif` 实测 248,277B）且 PSNR 35.28。
- `tests/test_gif_writer.py` 仍通过；`python tools/build.py aes` 通过。已重新安装 AES待试。
- 如果还要再提高：可加 Floyd-Steinberg dithering（HyperHalo 没做）；但只按它的做法已经 +9dB，风险低。

