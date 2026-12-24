# AGENTS.md — AI & Contributor Engineering Guide

> **Target Audience:** Autonomous AI Coding Agents (Claude, Gemini, Antigravity, Codex) and Human Engineers.  
> **Purpose:** Prevent regressions, maintain architectural integrity, and enforce strict hardware/system invariants when maintaining or extending `ohmyAES`.

---

## 1. Project Overview & Architectural Model

`ohmyAES` (HyperPortal) ports the fluid, multimodal **ColorOS 17 Content Portal (DragShare / 内容传送门)** experience to **Xiaomi HyperOS 4 (Android 17)**.

It uses a dual-engine architecture:
```
+-------------------------------------------------------------------------------+
| Target Application Process (WeChat, Coolapk, Weibo, Telegram, etc.)            |
|                                                                               |
|  [View Hierarchy / Compose Tree]                                              |
|            |                                                                  |
|            v (Touch Event / Long-Press)                                       |
|  [com.miui.contentcatcher (AES Interceptor.smali)]                            |
|            | (Static Invocation)                                              |
|            v                                                                  |
|  [dev.dragshare.catcher.Bridge (classes2.dex)]                                |
|    - Deep View & Compose Semantics extraction                                 |
|    - WMS DragShadowBuilder & Dynamic Card Morphing                            |
|    - Threshold tracking (0.76f enter / 0.70f exit)                            |
|    - Native fly-back restoration (return false on ACTION_DROP)                |
+-------------------------------------------------------------------------------+
       | Intent (Payload) & Broadcast (Drag State 1/2/0)
       v
+-------------------------------------------------------------------------------+
| SystemUI Process (com.android.systemui, LSPosed)                              |
|                                                                               |
|  [PortalSystemUiModule.SystemUiOverlay]                                       |
|    - ColorOS Aurora GlowView (AGSL RuntimeShader with modulo 60s time)        |
|    - Bottom Shelf Target Bar (Horizontally scrollable AppTargets)             |
|    - FileProvider staging & intent dispatch                                  |
+-------------------------------------------------------------------------------+
       |
+-------------------------------------------------------------------------------+
| Android system_server (com.android.server.wm)                                 |
|                                                                               |
|  [com.android.server.wm.DragState]                                            |
|            ^                                                                  |
|            | (LSPosed Hook via PortalSystemModule)                            |
|  SurfaceControl.Transaction.setMatrix (3D Perspective Tilt Matrix)            |
+-------------------------------------------------------------------------------+
```

---

## 2. Hard Invariants & Non-Negotiable Rules

Any AI agent modifying this codebase **MUST STRICTLY OBEY** the following rules:

### ⚠️ Rule 1: NEVER Automate Touch Events on the Physical Device
- **DO NOT** run `adb shell input tap`, `input swipe`, `input draganddrop`, or `monkey`.
- **Reason:** The user actively tests real finger gestures and haptics on physical hardware. Synthetic touch injection interferes with physical touch input, causes race conditions, and violates explicit user instructions (`你想测试什么就告诉我，我来帮你测，你只需要日志监听即可，不要自己操作`).
- **Required Workflow:** Build and install the APKs, instruct the human tester what to try, and passively monitor logs using `python tools/deploy.py --logs`.

### ⚠️ Rule 2: NEVER Use Full-Screen Fallback Screenshots
- **DO NOT** add OCR or full-screen screen capture fallback logic (`不要全量兜底截屏`).
- **Reason:** The extraction must be 100% semantic and multi-modal (true View tree, text, bitmaps, URLs, PFD streams, Compose semantics). Fullscreen screenshotting produces massive memory spikes, blurry graphics, privacy issues, and breaks ColorOS drag-and-drop parity.

### ⚠️ Rule 3: Native Cancel Fly-Back Animation Mechanics
- **Mechanism:** In Android's `WindowManagerService` (`DragState.java`), `createCancelAnimationLocked` only fires if `mDragResult == false`.
- **Invariant:**
  - `Bridge.java`: In `root.setOnDragListener`, `DragEvent.ACTION_DROP` **MUST ALWAYS `return false;`**.
  - `PortalSystemUiModule.SystemUiOverlay`: In `container.setOnDragListener`, `DragEvent.ACTION_DROP` **MUST `return false;`** unless the item was dropped squarely onto a valid, clickable `AppTarget`.
- **Failure Mode:** If either listener returns `true`, WMS marks the drag as "successfully consumed", skipping the cancel animation. The shadow abruptly vanishes instead of smoothly flying back to the source text/image position.

### ⚠️ Rule 4: Thresholds & Hysteresis Synchronization
To prevent flickering or oscillation when the user drags near the bottom of the screen:
- **Enter Hot Zone (Morph into card, expand shelf):** `screenHeight * 0.76f`
- **Exit Hot Zone (Expand back to original shadow, collapse shelf):** `screenHeight * 0.70f`
- Both `Bridge.java` and `PortalSystemUiModule.SystemUiOverlay` must respect this hysteresis gap (6% screen height).

### ⚠️ Rule 5: AGSL Shader Precision & Time Wrapping
- In `GlowView`:
  ```java
  // CORRECT:
  float time = (SystemClock.uptimeMillis() % 60000) / 1000.0f;

  // INCORRECT (Causes NaN / precision collapse after running for minutes):
  float time = (System.currentTimeMillis() - mStartTime) / 1000.0f;
  ```
- Mobile GPUs (Adreno / Mali) execute AGSL fragment shaders in 16-bit or 32-bit floating point. Unbounded time causes trigonometric functions (`sin`, `cos`) in noise rotation routines to glitch or output NaN, making the aurora glow disappear.

### ⚠️ Rule 6: Jetpack Compose & Hybrid View Penetration (Coolapk, etc.)
- Coolapk embeds traditional Android views inside Jetpack Compose:
  `ComposeView` $\rightarrow$ `AndroidComposeView` $\rightarrow$ `AndroidViewsHandler` $\rightarrow$ `ViewFactoryHolder` $\rightarrow$ `FixAppCompatTextView` / `ImageView`.
- Compose Semantics inspection only reveals empty containers for these nodes.
- **Invariant:** When encountering a `ViewGroup` (even inside `ComposeView`), recursively call `findDeepChildInGroup()` and bypass transparent touch-intercepting overlays (like `CanvasProxyView` / `Slidr` / `SwipeBack`).

### ⚠️ Rule 7: NEVER Reboot the Device or Soft Reboot Automatically
- **DO NOT** run `adb shell "su -c killall system_server"`, `python tools/deploy.py --soft-reboot`, `adb reboot`, or restart device processes on your own (`不要重启`).
- **Reason:** Rebooting disconnects ADB wireless debugging, drops dynamic wireless debugging ports, interrupts the user's active device usage, and clears testing state. 
- **Required Workflow:** After building and installing APKs (`python tools/deploy.py --install all --refresh-lsp`), only notify the user and monitor logs passively (`python tools/deploy.py --logs`). Never initiate any soft or hard reboot unless the user explicitly tells you to do so in that exact turn.

### ⚠️ Rule 8: Commit Code Changes Promptly to Git
- **Requirement:** Whenever functional modifications, features, or bug fixes are verified (e.g. compiling successfully, tests passing, or logic confirmed), commit the changes promptly via Git (`git add` and a concise, meaningful conventional commit message).
- **Reason:** Prevents loss of working context during multi-turn agent iterations, keeps uncommitted working-tree diffs focused and reviewable, and makes it trivial to isolate and roll back unexpected regressions.

### ⚠️ Rule 9: Release Signing & R8 Boundary
- **Local signing material:** `.sign/my-release-key.jks` (keystore) + `.sign/qianming.txt` (`ALIAS`, `KEY_PASSWORD`, `KEYSTORE_PASSWORD`). `.sign/` is **git-ignored**; never commit it, copy it into `dist/`, or print its passwords in logs/answers.
- **No debug fallback:** both the bridge release and the AES `ContentCatcher-patched.apk` must be signed with this keystore. `tools/config.py` and `bridge/build.gradle.kts` read it automatically; if it is missing the build must fail loudly rather than silently use a debug key. The old `signing/poc.jks` (alias `poc` / `pocpass`) is deleted.
- **Key swap on device:** `python tools/deploy.py --install all` replaced the poc-signed packages in place on this HyperOS device (`adb install -r -d`, `signatures` moved to the new key, app data preserved). Do **not** `adb uninstall` by default; only `tools/deploy.py` prints the uninstall remediation when a signature mismatch is actually rejected. After swapping the bridge APK, always run `--refresh-lsp` (the `/data/app/~~<hash>/` path changed).
- **Normal test builds run WITHOUT R8:** `python tools/build.py bridge` / `python tools/build.py all` produce unminified releases (only D8 dexing + signing). This keeps mapping-free logs and fast iteration.
- **R8 is a pre-release gate only:** `python tools/build.py bridge --r8` enables `isMinifyEnabled` via `-Phyperportal.minify=true` and writes `dist/HyperPortal-r8.apk` (mapping in `bridge/build/outputs/mapping/release/mapping.txt`). **AES is never R8-minified** — it is a single-Java-file D8 build. If R8 breaks anything, extend `bridge/proguard-rules.pro` (entry points, manifest components, JNI `TextSegmenter`, Xposed `HyperPortalEntry`) instead of disabling R8.
- **Release verification:** before shipping, confirm signatures with `apksigner verify --print-certs` and re-test the app + LSPosed scope.

---

## 3. Toolchain & Development Workflow

**DO NOT create versioned one-off scripts like `build_v45.py` or `patch_v45.py`!**  
All build and deployment tasks are unified under `tools/`:

| Task | Command |
| :--- | :--- |
| **Build Everything (no R8, default)** | `python tools/build.py all` |
| **Build Bridge & LSPosed (no R8)** | `python tools/build.py bridge` |
| **R8 Pre-release Build (bridge only)** | `python tools/build.py bridge --r8` → `dist/HyperPortal-r8.apk` |
| **Build AES Hook (always unminified)** | `python tools/build.py aes` |
| **Clean Build Cache** | `python tools/build.py clean` |
| **Install Both APKs** | `python tools/deploy.py --install all --refresh-lsp` |
| **Perform Soft Reboot** | `python tools/deploy.py --soft-reboot` |
| **Live Logcat Monitor** | `python tools/deploy.py --logs` |
| **One-Click Deploy All** | `python tools/deploy.py --all` |

### Source Locations:
- Edit AES Hook: `aes/src/dev/dragshare/catcher/Bridge.java`
- Edit Companion & Glow: `bridge/src/main/java/com/github/leaf/hyperportal/system/PortalSystemUiModule.java`
- Edit 3D Tilt Hook: `bridge/src/main/java/com/github/leaf/hyperportal/system/PortalSystemModule.java`

---

## 4. LSPosed & `system_server` Architecture Note

`PortalSystemModule` hooks `system_server` (scope: `system`).

### Why `system_server` Behaves Differently:
1. When `adb install -r` is executed on Android 12+, PackageManager assigns a new randomized directory hash (`/data/app/~~<random_hash>/.../base.apk`).
2. `system_server` is forked only **once** during device boot. It does not dynamically reload modified APKs.
3. Therefore:
   - **During development (after pushing new APK via ADB):** Run `python tools/deploy.py --refresh-lsp`. Wait for user instructions before any reboot (DO NOT auto-reboot, per Rule 7).
   - **In everyday usage (hard reboots / cold boots):** LSPosed retains the established valid path. `system_server` automatically loads the hook on boot. **No soft reboot is needed during normal daily use.**

---

## 5. Critical Code Locations

- **`MainActivity.kt`**: App shell only — a two-page `HorizontalPager` (首页 / 设置) with a
  blurred `NavigationBar` in the outer `Scaffold`. The bar's height is passed down to each page
  as `bottomPadding`; each page owns its own `Scaffold` + `TopAppBar` via `PortalPageScaffold`.
  Back goes to page 0 before leaving the app.
- **`ui/HomePage.kt`**: Status only, no switches. The big card has four states — paused
  (master switch off), ready (all three hooks), waiting for an AES handshake, and not activated
  — laid out like KernelSU / HyperMusicCover / InstallerX / MiuiBackGestureHook: title+summary
  top-left, working mode bottom-left, oversized icon bleeding off the bottom-right. Tapping it
  (or the top-bar refresh) re-probes.
- **`data/PortalStatus.kt`** + **`data/LsposedStatus.kt`** + **`data/PortalStatusStore.kt`**:
  where the home page's answers come from. `LsposedStatus` binds the libxposed service and reads
  `runningTargets` (the only authority on which processes the module is injected into; a target
  counts as system_server by name `system`/`android` or uid 1000). `PortalStatusStore` records
  the AES handshake — `Bridge.ensureConfig()` queries SystemUI's `__config__` endpoint, where
  `PortalSystemUiModule` records the caller's uid and exposes it through `__status__`; the
  `PortalFileProvider.getConfig` fallback records the same handshake in the app process.
  SystemUI and system_server callers are filtered out of the AES record; they have their own
  signals (`runningTargets` and SystemUI's reported `systemuiAt`).
- **`ui/SettingsPage.kt`**: The screen the app used to open on, unchanged in content.
- **`Bridge.java`**:
  - `findDeepTouchView(View root, float rawX, float rawY)`: Target view hit testing.
  - `findDeepChildInGroup(ViewGroup group, ...)`: Jetpack Compose / AndroidViewsHandler hybrid tree penetration.
  - `updateSystemShadow(boolean inHotZone)`: ColorOS card morphing animation.
  - `notifyPortalDragState(Context ctx, int state, float y)`: Continuous motion IPC dispatch.
  - `root.setOnDragListener(...)`: Window-level drag event handling and cancel fly-back trigger.
  - **Animated payloads must never be rasterised.** Staging a PNG of the first frame is what
    made "drag an animated image, save an animated image" fail — the staged file is copied
    verbatim by share / gallery save / clipboard / the dock. `sniffMime()` reads magic bytes
    first (`GIF87a`, `GIF89a`, `RIFF…WEBP`, plus QQ's mangled `GHF99\`` sticker header which
    `copyPfdToPortal()` repairs in-flight), and `preferPngForGif` only applies when the
    descriptor is not genuinely animated. The bitmap stays the drag shadow only.
  - **Source apps that hide the file behind a view** (QQ's `com.tencent.image.URLDrawable`)
    go through `attachAnimatedSource()` / `findAnimatedFile()`: a bounded reflective walk
    (depth 4, 400 nodes) probing `getURL`/`getSrcUrl`/… and any reachable `File`/`Uri` for a
    real animated file. `URLDrawable.getURL()` returns `java.net.URL`, **not** `String`, and
    its `toString()` is `file:/storage/...` with a single slash. Sticker views often expose
    only a 32-hex content hash (WeChat's `ChattingEmojiView`), so the walk also collects
    hashes and `resolveEmojiByHash()` maps them onto `MicroMsg/*/emoji/<md5>` (WeChat) or
    `.emotionsm/<packId>/<md5>` (QQ).
  - **Modality is decided by rule first, heuristics only as fallback.** `DragRules.java` (generated by
    `tools/gen_drag_rules.py` from ColorOS 17's `/system_ext/oplus/sys_view_drag_list.xml`) pins a view
    class to exactly one content type per package+activity. `applyRule()` runs in `preExtract()` after the
    tag/WeChat file shortcuts and before `extractContentColorOS()`; `computeRuleHits()` collects the view
    chain under the finger (single branch, innermost last) and matches **innermost first** (ColorOS matches
    outermost, but our table is a subset without OPPO's reflection paths, so the leaf must win), honouring
    `touch-view` (innermost only) and a modality guard (never flip an image to text, or a real `TextView`
    to image, from a container-level rule). `extractRuleContent()` then extracts **only** that modality
    (`extractFile` → bitmap for `image`, `extractTextStrict` for `text`, plus file/video/web/compose).
    Apps without a rule fall through to the old cascade, whose container branch now descends
    `childContainingPoint()` first — whole-card text aggregation (`extractViewGroupText`) is only reached
    when no child covers the touch point, which is what used to turn "long press the image" into its caption.
- **`PortalSystemUiModule.SystemUiOverlay`** (the only portal renderer now):
  - `GlowView`: Custom AGSL RuntimeShader view rendering ColorOS Aurora glow.
  - `setPhase1Progress(float progress)`: Glow intensity ramp (Phase 1).
  - `setPhase2()`: Bottom shelf expansion (Phase 2).
  - `container.setOnDragListener(...)`: Drop interception & target delivery.
  - `getCachedConfigBundle()` / `saveCachedConfig()`: the runtime config cache. Keep
    `long_press_duration`, `touch_slop`, and `config_ready` in sync with
    `PortalFileProvider.getConfig()`; the AES bridge reads this bundle.
- **`PortalSystemModule.java`**:
  - `hookDragState(XC_LoadPackage.LoadPackageParam lpparam)`: Attaches to `com.android.server.wm.DragState`.
  - `SurfaceControl.Transaction.setMatrix(...)`: Applies 3D rotation matrix to `mSurfaceControl`.
- **全屏识别 Live 图（Motion Photo）链路**（只动 ScreenRec，勿改单指拖拽主流程；完整手册见
  `docs/全屏识别_Live图提取与MotionPhoto封装实现手册.md`）：
  - 规则：`tools/gen_live_rules.py` 从 `DirectService.db`（`scene='liveExtraction'`）生成纯 Java
    `aes/src/dev/dragshare/catcher/LivePhotoRules.java`（含 `viewClassNames` / `behaviorClassNames` /
    `assistCoverViewClassNames` / `widthList` / `heightList` / `livePhotoVersion` / `idRegular`）。
  - 采集合并与遮挡过滤：`ScreenRecViewCollector.java`（严格遍历 `activity.getWindow().getDecorView()`，
    缩略图 `ImageView` 命中 `viewClassNames` 也可成为 Live 候选但禁止全局 URL 乱配视频；重叠去重保留大图，
    `assistCover` 与容器锚点绝不单独画框）。
  - MP4 查找（全在后台线程）：`ScreenRecLivePhoto.java`（小红书模型链 + 本地 `live_photo_netcache` 预加载
    缓存 `-map` 切片直读 + 多镜像并发竞速硬超时下载；抖音只采 `VideoUrlModel` 字段；所有来源过
    `isCompleteMp4` box 链完整性校验；自己超时不冷却域名）。找不到 MP4 时回退原静态原图/GIF 管道。
  - 合成与保存：`MotionPhotoMuxer.kt`（标准 Motion Photo v1 + MicroVideo XMP，MP4 紧跟 `FF D9`），
    `PortalFileProvider` 通过 `view_image_video_pfd` / `view_image_is_live` 在 Binder 线程合成
    `MVIMG_*.jpg`；`ScreenCaptureSessionStore.OriginalImage.isLivePhoto` 驱动 `"实况"` 角标与
    `Pictures/HyperPortal` 下 `MVIMG_HyperPortal_*.jpg`（`image/jpeg`）保存。

- **`TextSegmentationActivity.kt`**:
  - Compose BigBang overlay shell; launched from the SystemUI dock's “文本分词” target.
  - Word-chip selection/copy/search/share live in `BoomChipPage` / `BoomActionHandler`.
- **`TextSegmenter.kt`**:
  - `cppjieba` JNI wrapper; copies `assets/dict/*.utf8` into `filesDir/dragshare_jieba` on first use.
  - JNI class path must stay `com/github/leaf/hyperportal/bigbang/TextSegmenter` in `text_segmenter_jni.cpp`.
- **`PortalSystemUiModule.java`**:
  - `buildTargets(...)`: Text branch adds the built-in “文本分词” target before “搜索”.
  - `ACTION_DROP`: stores the drop coordinates so the BigBang chips animate from the drop point.
  - Image targets never build `file://` URIs; they stage bytes in SystemUI's
    `com.android.systemui.fileprovider/hyperportal_incoming/` namespace and dispatch the
    share directly as SystemUI. `ShareProxyActivity` is only the external-URI fallback.
  - **Never block SystemUI's main thread**: no `ContentResolver.call`, `PackageManager` query,
    icon decode or `SharedPreferences` read on it. The drag path (`handleIntent` →
    `handleDragStateChanged`) once called `getConfig` there, waited on
    `ActivityThread.acquireProvider()` for the cold HyperPortal process, and got SystemUI
    ANR-killed on the first drag after a cold boot. Config is cached (`applyConfig` /
    `applyConfigBroadcast`), targets build on `sBgExecutor`, and the receiver is registered
    before any expensive work. See `docs/ARCHITECTURE.md` §5.
  - Views must exist before a drag starts (a window added mid-drag gets no
    `ACTION_DRAG_STARTED`), which is why `warmUp()` posts `ensureViews()` on the first frame.
- **`PortalSystemUiModule.dispatchImageShare(...)` / `PortalShareContract.java`**:
  - SystemUI owns the staging provider, so it grants the target URI and starts
    `ACTION_SEND` directly. `ShareProxyActivity` is only the external-provider-URI
    trampoline.
- **`PortalFileProvider.java`**:
  - Config bootstrap only. `call("getConfig")` returns the app's preferences and records
    the AES handshake; it no longer hosts drag files. `PortalSystemUiModule`'s
    `__config__` cache is the primary runtime source.
