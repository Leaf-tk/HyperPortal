## HyperPortal 0.2.7

本版本新增抖音实况图片 / GIF 动图保存支持：识别 HEIF 图片序列并从 Fresco ImageRequest 的 animationUrl 候选下载，转成高画质 GIF89a 保存到相册。

### 抖音实况图片 / GIF 动图提取

- 新增 `ComposeVisibleImageExtractHelper` 式动画 URL 候选探测：`AnimatedProbeHint.candidateUrls` 从 Fresco ImageRequest 的 `getSourceUri` / `getSourceFile` / `getUri` 及字段对象图收集候选，`scoreAnimationUrl` 按后缀、关键词和来源加权排序，再在 staging worker 中 HTTP 下载并校验字节。
- 抖音 `sticker_heif` 实际是 HEIF 图片序列（`ftyp msf1/hevc`）：新增 `isAnimatedHeifSequenceHead` / 动画描述符识别，`sniffAnimatedBytesMime` 返回 `image/heif`。
- 小米相册不播放 HEIF 图片序列：在 staging worker 用 `MediaMetadataRetriever.getFramesAtIndex` 一次批量取帧，`AnimatedGifWriter` 转成 GIF89a；采用 HyperHalo 的 RGB555 直方图自适应 median-cut 255 色调色板（平均 PSNR 35.28 dB，旧固定 6×6×6 调色板 26.18 dB），带透明索引、disposal 与无限循环，保存相册时自动纠正 `.heif` 后缀。
- 抖音包探测预算提升到 600 节点 / 深度 8（`com.ss.android.ugc.aweme`、`.lite`），其余应用保持原预算；完整研究见 `docs/OPPO_17.5.8_实况图片与GIF提取新增机制研究.md` 与 `docs/HyperHalo_动图提取方案研究与借鉴.md`。

### 安装包与版本信息

- `HyperPortal.apk`：主应用与 LSPosed 模块（版本 `0.2.7`，versionCode `21`），云端 R8 构建并保留 mapping。
- `AES-patched.apk`：ContentCatcher 的 AES Hook（versionCode `1000000059`），保持未混淆。

更新后请自行让新模块在目标进程生效；更新 AES Hook 后，请手动彻底关闭并重新打开目标应用。

**Full Changelog**: https://github.com/Leaf-tk/HyperPortal/compare/v0.2.6...v0.2.7
