package com.github.leaf.hyperportal.system;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.text.TextUtils;
import android.os.Bundle;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.view.Surface;
import java.io.File;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import com.github.leaf.hyperportal.util.PortalLog;
import android.view.SurfaceControl;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import com.github.leaf.hyperportal.transferdock.TransferDockContract;

/**
 * libxposed API 102 entry class.
 *
 * The same APK is both the bridge app and the LSPosed module, so there is only
 * one package to install. This class is only loaded by LSPosed inside
 * system_server (scope "system"); the normal app process never touches it.
 *
 * ColorOS Content Portal System Transformation:
 * - Upper screen drag: Only glow effect at bottom, Task tilt progress remains 0.
 * - Bottom threshold reached: Fullscreen standard task smoothly tilts in 3D
 *   (top wide, bottom narrow) and bottom application bar expands.
 * - Freeform / small windows: Strictly excluded from tilt focus to prevent screen distortion!
 * - Leaves bottom threshold: Smoothly un-tilts back to 0.
 * - Drag ended: Completely restored to normal 2D rendering.
 */
public final class PortalSystemModule {

    private static final String TAG = "DragShareSystem";
    private static final String DRAG_MIME = "application/x-dragshare";
    private static final String DROP_SHARE_PROP = "persist.sys.hyperportal.drop_to_share_enable";
    /**
     * Windows whose package must never receive the drop-to-share fallback:
     * system surfaces, launchers, and our own overlay (its panel window has no
     * ActivityRecord anyway, but the package check keeps service windows out).
     */
    private static final java.util.Set<String> DROP_SHARE_DENY_PACKAGES = new java.util.HashSet<>(
            java.util.Arrays.asList(
                    "android",
                    "com.android.systemui",
                    "com.android.settings",
                    "com.miui.home",
                    "com.miui.securitycenter",
                    "com.miui.permcenter",
                    "com.lbe.security.miui",
                    "com.github.leaf.hyperportal",
                    "com.dragshare.portal"));
    private static final ExecutorService sNotifyExecutor = Executors.newSingleThreadExecutor();
    private static final ExecutorService sScreenRecExecutor = Executors.newSingleThreadExecutor();
    private static final String ACTION_CAPTURE_SCREEN_FOR_RECOGNITION =
            "com.github.leaf.hyperportal.ACTION_CAPTURE_SCREEN_FOR_RECOGNITION";
    private static final String ACTION_LAUNCH_XIAOAI_SCREEN_TRANSLATE =
            "com.github.leaf.hyperportal.ACTION_LAUNCH_XIAOAI_SCREEN_TRANSLATE";
    private static final String XIAOAI_PACKAGE = "com.miui.voiceassist";
    private static final String XIAOAI_VOICE_SERVICE =
            "com.xiaomi.voiceassistant.VoiceService";
    private static final String MIUI_HOME_PACKAGE = "com.miui.home";
    private static final String PROVIDER_METHOD_PREPARE_CAPTURE = "prepareScreenCapture";
    private static final String XIAOAI_TRANSLATION_RECEIVER =
            "com.xiaomi.voiceassistant.lookout.translate.TranslationReceiver";
    private static final String XIAOAI_ACTION_TRANSLATION =
            "com.xiaomi.voiceassistant.ACTION_TRANSLATION";
    private static final String ACTION_COLLECT_VIEW_SNAPSHOT =
            "com.github.leaf.hyperportal.ACTION_COLLECT_VIEW_SNAPSHOT";
    private static final String SCREENREC_ACTIVITY_CLASS =
            "com.github.leaf.hyperportal.screenrec.ScreenRecognitionActivity";
    private static volatile BroadcastReceiver sConfigReceiver;
    private static volatile Context sConfigReceiverContext;
    /**
     * Full settings snapshot, pushed by system_server. Consumers must not treat
     * the per-event {@code position} extra of ACTION_DRAG_STATE as authoritative
     * (three processes send that broadcast, and two of them may be stale), but a
     * snapshot that only system_server produces is safe to cache.
     */
    private static final String ACTION_CONFIG_SNAPSHOT =
            "com.github.leaf.hyperportal.ACTION_CONFIG_SNAPSHOT";
    /** system_server 侧的一次性授权自检（见 runGrantSelfTest）。 */
    private static final String ACTION_GRANT_SELFTEST =
            "com.github.leaf.hyperportal.GRANT_SELFTEST";

    private static volatile XposedInterface sXposed;
    private static final Object sLogLevelLock = new Object();
    private static boolean sLogLevelConfigReceived;

    private static void log(int priority, String tag, String msg) {
        if (!PortalLog.isEnabled(priority)) return;
        if (sXposed != null) {
            try {
                sXposed.log(priority, tag, msg);
                return;
            } catch (Throwable ignored) {
            }
        }
        PortalLog.println(priority, tag, msg);
    }

    private static void log(int priority, String tag, String msg, Throwable tr) {
        if (!PortalLog.isEnabled(priority)) return;
        if (sXposed != null) {
            try {
                sXposed.log(priority, tag, msg + "\n" + PortalLog.getStackTraceString(tr));
                return;
            } catch (Throwable ignored) {
            }
        }
        PortalLog.println(priority, tag, msg);
    }

    public static void initSystemServer(XposedInterface xposed, io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam param) {
        sXposed = xposed;
        sSystemClassLoader = resolveSystemClassLoader();
        log(PortalLog.INFO, TAG, "onSystemServerStarting cl=" + sSystemClassLoader);
        installHooks(sSystemClassLoader);
        preloadWallpaperBitmap();
    }

    private static volatile boolean sDragActive;
    private static volatile Object sTask;
    private static volatile SurfaceControl sTaskSurface;
    private static volatile int sCachedCornerDisplayId = -1;
    private static volatile int sCachedCornerWidth = -1;
    private static volatile int sCachedCornerHeight = -1;
    private static volatile float[] sCachedCornerRadii;
    private static volatile Bitmap sWallpaperBitmap;
    private static volatile byte[] sWallpaperJpegBytes;
    private static volatile SurfaceControl sWallpaperSurface;
    private static volatile float sProgress = 0f;
    private static volatile float sTargetProgress = 0f;
    private static volatile float sLastLogged = -1f;
    private static volatile float sLastNotifiedX = -1f;
    private static volatile float sLastNotifiedY = -1f;
    private static volatile int sCurrentState = 0; // 0 = closed, 1 = glow only, 2 = tilt + appbar
    private static volatile float sDragStartX = -1f;
    private static volatile float sDragStartY = -1f;
    private static volatile String sTriggerPosition = "bottom";
    private static volatile String sActiveTriggerPosition;
    private static final DualEdgeTrigger sDualEdgeTrigger = new DualEdgeTrigger();
    private static volatile boolean sTickerRunning;
    private static volatile ClassLoader sSystemClassLoader;
    private static volatile Context sSystemContext;
    private static volatile float sTriggerThreshold = 0.76f;
    private static volatile boolean sReceiverRegistered = false;
    /**
     * ColorOS-inspired drop guard: a HyperPortal drag released over the very
     * window it started from is ended as "not consumed" instead of being
     * delivered to that window, so an app like WeChat cannot treat the
     * accidental shadow as a message to send. Other windows of the same app
     * (split screen, floating window, another Activity) stay valid targets.
     */
    private static volatile boolean sSameWindowGuard = true;
    private static volatile boolean sColorosConsumeAnim = true;
    private static volatile boolean sScreenRecNavLongPress = false;
    private static volatile boolean sScreenRecNavDoubleClick = false;
    private static volatile long sLastNavScreenRecTriggerMs = 0L;
    private static volatile boolean sNavGestureHookInstalled = false;
    private static volatile boolean sScreenRecBackDoubleTap = false;
    private static volatile boolean sScreenRecBackTripleTap = false;
    private static volatile long sLastBackTapScreenRecTriggerMs = 0L;
    private static volatile boolean sBackTapGestureHookInstalled = false;
    private static final long BACK_TAP_DEBOUNCE_MS = 600L;
    private static volatile boolean sLoggedGateOverride = false;
    private static volatile Object sWms;
    private static volatile String sDragSourcePackage;
    /**
     * False when the drag was started by a SystemUI-hosted surface (the transfer
     * dock panel, the shelf) instead of by an app window. Such a drag has no app
     * task of its own, so tilting "the topmost fullscreen task" would distort an
     * unrelated app that merely happens to be behind the panel.
     */
    private static volatile boolean sTiltAllowed = true;

    private static final Handler sHandler = new Handler(Looper.getMainLooper());
    private static final Runnable sTicker = new Runnable() {
        @Override
        public void run() {
            float diff = sTargetProgress - sProgress;
            if (Math.abs(diff) < 0.005f) {
                sProgress = sTargetProgress;
                applyTaskProgress(sProgress);
                sTickerRunning = false;
                return;
            }
            sProgress += diff * 0.22f;
            applyTaskProgress(sProgress);
            sHandler.postDelayed(this, 16);
        }
    };

    private static void startTicker() {
        if (!sTickerRunning) {
            sTickerRunning = true;
            sHandler.post(sTicker);
        }
    }

    private static ClassLoader resolveSystemClassLoader() {
        ArrayList<ClassLoader> candidates = new ArrayList<>();
        candidates.add(null);
        candidates.add(ClassLoader.getSystemClassLoader());
        if (ClassLoader.getSystemClassLoader() != null) {
            candidates.add(ClassLoader.getSystemClassLoader().getParent());
        }
        candidates.add(Thread.currentThread().getContextClassLoader());
        candidates.add(PortalSystemModule.class.getClassLoader());
        try {
            Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
            candidates.add(activityThreadClass.getClassLoader());
            Object thread = activityThreadClass.getMethod("currentActivityThread").invoke(null);
            Object systemContext = activityThreadClass.getMethod("getSystemContext").invoke(thread);
            if (systemContext instanceof Context) {
                sSystemContext = (Context) systemContext;
                candidates.add(sSystemContext.getClassLoader());
            }
        } catch (Throwable throwable) {
            PortalLog.i(TAG, "system context classloader unavailable: " + throwable);
        }
        for (ClassLoader candidate : candidates) {
            try {
                Class<?> type = Class.forName("com.android.server.wm.DragDropController", false, candidate);
                PortalLog.i(TAG, "DragDropController found via " + candidate + " -> " + type);
                return candidate;
            } catch (Throwable throwable) {
                PortalLog.i(TAG, "classloader miss " + candidate + ": " + throwable);
            }
        }
        return null;
    }

    private static void installHooks(ClassLoader classLoader) {
        try {
            if (classLoader == null) {
                classLoader = resolveSystemClassLoader();
            }
            Class<?> controller = Class.forName("com.android.server.wm.DragDropController", false, classLoader);
            log(PortalLog.INFO, TAG, "DragDropController=" + controller.getName());
            for (Method method : controller.getDeclaredMethods()) {
                String name = method.getName();
                if ("performDrag".equals(name)) {
                    sXposed.hook(method).setId("ddc-performDrag").intercept(PortalSystemModule::onPerformDrag);
                    log(PortalLog.INFO, TAG, "hooked performDrag " + method);
                } else if ("handleMotionEvent".equals(name)) {
                    sXposed.hook(method).setId("ddc-handleMotionEvent").intercept(PortalSystemModule::onHandleMotion);
                    log(PortalLog.INFO, TAG, "hooked handleMotionEvent " + method);
                } else if ("onDragStateClosedLocked".equals(name)) {
                    sXposed.hook(method).setId("ddc-onDragStateClosed").intercept(PortalSystemModule::onDragClosed);
                    log(PortalLog.INFO, TAG, "hooked onDragStateClosedLocked " + method);
                } else if ("reportDropResult".equals(name) && method.getParameterCount() == 2) {
                    sXposed.hook(method).setId("ddc-reportDropResult").intercept(PortalSystemModule::onReportDropResult);
                    log(PortalLog.INFO, TAG, "hooked reportDropResult " + method);
                }
            }
            Class<?> dragState = Class.forName("com.android.server.wm.DragState", false, classLoader);
            for (Method method : dragState.getDeclaredMethods()) {
                if ("updateDragSurfaceLocked".equals(method.getName())) {
                    sXposed.hook(method).setId("drag-updateSurface").intercept(PortalSystemModule::onHandleMotion);
                    log(PortalLog.INFO, TAG, "hooked updateDragSurfaceLocked " + method);
                } else if ("reportDropWindowLock".equals(method.getName())
                        && method.getParameterCount() == 5) {
                    // Release-time gate: runs before ACTION_DROP is dispatched,
                    // so returning false here means the target window never sees
                    // the drop (and cannot consume it as "send").
                    sXposed.hook(method).setId("drag-reportDropWindow").intercept(PortalSystemModule::onReportDropWindowLock);
                    log(PortalLog.INFO, TAG, "hooked reportDropWindowLock " + method);
                } else if ("endDragLocked".equals(method.getName())
                        && method.getParameterCount() == 2) {
                    sXposed.hook(method).setId("drag-endDragLocked").intercept(PortalSystemModule::onEndDragLocked);
                    log(PortalLog.INFO, TAG, "hooked endDragLocked " + method);
                }
            }

            // SELinux context fixes for re-signed UID 1000 packages (ContentCatcher / AES)
            installSELinuxHooks(classLoader);
            installAppsFilterHooks(classLoader);
            installContentExtensionGateHook(classLoader);
            installUriGrantWhitelistHook(classLoader);
            installUriGrantGateHook(classLoader);
            installNavGestureHook(classLoader);
            installBackTapGestureHook(classLoader);
            scheduleInitialConfigLoad();
        } catch (Throwable throwable) {
            log(PortalLog.ERROR, TAG, "installHooks failed", throwable);
        }
    }

    /**
     * The portal settings live in the HyperPortal app, i.e. in an ordinary
     * background process. HyperOS' freezer (Greeze) can freeze that uid at any
     * moment - the process is still alive but its ContentProvider stops being
     * resolvable for third-party callers, so Bridge.getConfig() fails and every
     * consumer silently falls back to the default "bottom" trigger edge. That is
     * exactly what turned a right-edge setup into a bottom shelf.
     *
     * <p>system_server is the only place that can always read the provider (a
     * uid 1000 caller is allowed to thaw the frozen app), so it keeps the
     * authoritative snapshot here and pushes it out instead of letting the
     * renderers and the source-app bridge pull from a process that may be
     * frozen. Load it once at startup, then keep it fresh through
     * ACTION_CONFIG_CHANGED and the per-drag query.
     */
    private static boolean isActivityServiceReady() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            return sm.getMethod("getService", String.class).invoke(null, "activity") != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void scheduleInitialConfigLoad() {
        Thread thread = new Thread(() -> {
            for (int attempt = 0; attempt < 120; attempt++) {
                try {
                    Context ctx = obtainSystemContext();
                    if (ctx != null && isActivityServiceReady()) {
                        sSystemContext = ctx;
                        ensureConfigReceiver(ctx);
                        if (sReceiverRegistered) {
                            queryConfigAsync(ctx);
                            log(PortalLog.INFO, TAG, "config channel ready after " + attempt + " attempt(s)");
                            return;
                        }
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
            log(PortalLog.WARN, TAG, "config channel unavailable: receiver registration did not succeed");
        }, "HyperPortalConfig");
        thread.setDaemon(true);
        thread.start();
    }

    private static Context obtainSystemContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
            if (thread != null) {
                Object ctx = activityThread.getMethod("getSystemContext").invoke(thread);
                if (ctx instanceof Context) {
                    return (Context) ctx;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (sWms != null) {
                Object ctx = getField(sWms, "mContext");
                if (ctx instanceof Context) {
                    return (Context) ctx;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Providers owned by us whose uri grants the core system uid may issue. */
    private static final List<String> GRANT_WHITELIST_AUTHORITIES = Arrays.asList(
            "com.android.systemui.fileprovider",
            "com.github.leaf.hyperportal.files");

    /**
     * HyperOS' UriGrantsManagerService.checkGrantUriPermissionUnlocked() drops
     * every uri grant whose granter is the core system uid (1000):
     *
     * <pre>
     * W UriGrantsManagerService: For security reasons, the system cannot issue a
     *   Uri permission grant to content://...; use startActivityAsCaller() instead
     * </pre>
     *
     * Devices whose SystemUI runs inside {@code android.uid.system} (factory
     * Android 16 images such as vermeer/OS4.0.29.0) therefore can never hand a
     * staged drag payload to the drop target: the target hits
     * "Permission Denial: ... not exported from UID 1000", WeChat reports
     * "获取资源失败", and the whole image-share path dies silently - our own
     * {@code ctx.grantUriPermission()} and the intent's
     * FLAG_GRANT_READ_URI_PERMISSION are both discarded. Devices whose SystemUI
     * owns a dedicated uid ({@code android.uid.systemui}, e.g.
     * pudding/OS4.0.6.0) never enter that branch, which is why the bug looks
     * model-specific.
     *
     * The vendor left an authority whitelist for exactly this case: before
     * refusing, the service consults
     * {@code ActivityManagerServiceStub#ignoreSpecifiedAuthority(authority)} and
     * only refuses when that returns false. Whitelisting our own two providers
     * relaxes that single gate; every other check (provider present,
     * grantUriPermissions, path patterns, target uid, holding permissions) is
     * still enforced by the framework.
     */
    private static void installUriGrantWhitelistHook(ClassLoader classLoader) {
        try {
            Class<?> stub = Class.forName("com.android.server.am.ActivityManagerServiceStub",
                    false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
            for (Method method : stub.getDeclaredMethods()) {
                if ("ignoreSpecifiedAuthority".equals(method.getName())
                        && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == String.class) {
                    sXposed.hook(method)
                            .setId("am-stub-ignoreSpecifiedAuthority")
                            .intercept(PortalSystemModule::onIgnoreSpecifiedAuthority);
                    log(PortalLog.INFO, TAG, "hooked ignoreSpecifiedAuthority, whitelist="
                            + GRANT_WHITELIST_AUTHORITIES);
                    PortalLog.println(PortalLog.INFO, "HyperPortalHotReload",
                            "hooked ignoreSpecifiedAuthority, whitelist=" + GRANT_WHITELIST_AUTHORITIES);
                    return;
                }
            }
            log(PortalLog.WARN, TAG, "ignoreSpecifiedAuthority missing; system-uid uri grants stay blocked");
            PortalLog.println(PortalLog.WARN, "HyperPortalHotReload", "ignoreSpecifiedAuthority missing");
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "ignoreSpecifiedAuthority hook unavailable", throwable);
            PortalLog.println(PortalLog.WARN, "HyperPortalHotReload",
                    "ignoreSpecifiedAuthority hook unavailable: " + throwable);
        }
    }

    private static Object onIgnoreSpecifiedAuthority(XposedInterface.Chain chain) throws Throwable {
        List<Object> args = chain.getArgs();
        Object authority = args.isEmpty() ? null : args.get(0);
        if (authority instanceof String && GRANT_WHITELIST_AUTHORITIES.contains((String) authority)) {
            log(PortalLog.INFO, TAG, "system-uid uri grant allowed for " + authority);
            PortalLog.println(PortalLog.INFO, "HyperPortalHotReload", "system-uid uri grant allowed for " + authority);
            return Boolean.TRUE;
        }
        return chain.proceed();
    }

    /**
     * 同一个问题的第二道保险：直接在真正执行的那个方法上判定。
     *
     * 上面的 authority 白名单是厂商留的正规口子，但实测（LSPosed 2.2.1 / 本机 OS4.0.6.0）
     * 把 {@code ignoreSpecifiedAuthority} 挂上之后，框架仍然照旧打印拒绝日志——那个
     * `return false` 的桩方法已经被 ART 折进调用方，钩子永远不进栈。所以这里钩
     * {@code UriGrantsManagerService#checkGrantUriPermissionUnlocked}，也就是打印那句
     * warning 的方法本身：命中我们的 provider + core uid 时，直接按框架「成功」的语义返回
     * 目标 App 的 uid（该方法正常路径的返回值就是 target uid，-1 表示拒绝）。
     */
    private static void installUriGrantGateHook(ClassLoader classLoader) {
        try {
            Class<?> service = Class.forName("com.android.server.uri.UriGrantsManagerService",
                    false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
            int hooked = 0;
            for (Method method : service.getDeclaredMethods()) {
                if ("checkGrantUriPermissionUnlocked".equals(method.getName())
                        && method.getParameterCount() == 5
                        && method.getParameterTypes()[1] == String.class) {
                    // Two overloads share the name and the first five parameters:
                    // one takes a Uri (thin wrapper), one takes a GrantUri (the
                    // real guard). Both have to be covered - hooking only the
                    // first match left the GrantUri path unguarded.
                    sXposed.hook(method)
                            .setId("ugm-checkGrantUriPermission-" + method.getParameterTypes()[2].getSimpleName())
                            .intercept(PortalSystemModule::onCheckGrantUriPermission);
                    hooked++;
                }
            }
            if (hooked > 0) {
                log(PortalLog.INFO, TAG, "hooked checkGrantUriPermissionUnlocked x" + hooked);
                PortalLog.println(PortalLog.INFO, "HyperPortalHotReload",
                        "hooked checkGrantUriPermissionUnlocked x" + hooked);
                return;
            }
            log(PortalLog.WARN, TAG, "checkGrantUriPermissionUnlocked not found");
            PortalLog.println(PortalLog.WARN, "HyperPortalHotReload", "checkGrantUriPermissionUnlocked not found");
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "checkGrantUriPermissionUnlocked hook unavailable", throwable);
            PortalLog.println(PortalLog.WARN, "HyperPortalHotReload",
                    "checkGrantUriPermissionUnlocked hook unavailable: " + throwable);
        }
    }

    private static Object onCheckGrantUriPermission(XposedInterface.Chain chain) throws Throwable {
        List<Object> args = chain.getArgs();
        if (args.size() == 5 && args.get(0) instanceof Integer) {
            Object grantee = args.get(2);
            String authority = grantee instanceof Uri
                    ? ((Uri) grantee).getAuthority()
                    : authorityOf(grantee);
            if (authority != null
                    && GRANT_WHITELIST_AUTHORITIES.contains(authority)
                    && isCoreUid(((Integer) args.get(0)).intValue())) {
                // The framework already resolves the target user's uid (the
                // final argument). Preserve it for cloned-app grants instead
                // of always substituting the user-0 package's uid.
                int targetUid = args.get(4) instanceof Integer ? (Integer) args.get(4) : -1;
                if (targetUid < 0) targetUid = resolveTargetUid(args.get(1));
                if (targetUid >= 0) {
                    log(PortalLog.INFO, TAG, "system-uid uri grant allowed for " + authority
                            + " -> " + args.get(1) + " (" + targetUid + ")");
                    PortalLog.println(PortalLog.INFO, "HyperPortalHotReload",
                            "system-uid uri grant allowed for " + authority);
                    return targetUid;
                }
            }
        }
        return chain.proceed();
    }

    /** appId 1000 (system) 或 0 (root)：HyperOS 那道 gate 针对的正是这类 uid。 */
    private static boolean isCoreUid(int uid) {
        int appId = uid % 100000; // PER_USER_RANGE
        return appId == android.os.Process.SYSTEM_UID || appId == 0;
    }

    private static String authorityOf(Object grantUri) {
        if (grantUri == null) {
            return null;
        }
        try {
            Object uri = getField(grantUri, "uri");
            if (uri instanceof Uri) {
                return ((Uri) uri).getAuthority();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int resolveTargetUid(Object targetPkg) {
        if (!(targetPkg instanceof String)) {
            return -1;
        }
        Context context = sSystemContext != null ? sSystemContext : obtainSystemContext();
        if (context == null) {
            return -1;
        }
        try {
            return context.getPackageManager().getPackageUid((String) targetPkg, 0);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static void installSELinuxHooks(ClassLoader classLoader) {
        try {
            Class<?> zygoteProcessClass = Class.forName("android.os.ZygoteProcess", false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
            for (Method method : zygoteProcessClass.getDeclaredMethods()) {
                String name = method.getName();
                if ("zygoteSendArgsAndGetResult".equals(name)) {
                    sXposed.hook(method)
                            .setId("zygote-sendArgs")
                            .intercept(PortalSystemModule::onZygoteSendArgs);
                    log(PortalLog.INFO, TAG, "hooked ZygoteProcess.zygoteSendArgsAndGetResult: " + method);
                } else if ("attemptZygoteSendArgsAndGetResult".equals(name)) {
                    sXposed.hook(method)
                            .setId("zygote-attemptSendArgs")
                            .intercept(PortalSystemModule::onAttemptZygoteSendArgs);
                    log(PortalLog.INFO, TAG, "hooked ZygoteProcess.attemptZygoteSendArgsAndGetResult: " + method);
                } else if ("startViaZygote".equals(name)) {
                    sXposed.hook(method)
                            .setId("zygote-startViaZygote")
                            .intercept(PortalSystemModule::onStartViaZygote);
                    log(PortalLog.INFO, TAG, "hooked ZygoteProcess.startViaZygote: " + method);
                }
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "hook ZygoteProcess failed", t);
        }

        try {
            Class<?> mmacClass = Class.forName("com.android.server.pm.SELinuxMMAC", false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
            for (Method method : mmacClass.getDeclaredMethods()) {
                if ("getSeInfo".equals(method.getName())) {
                    sXposed.hook(method)
                            .setId("mmac-getSeInfo")
                            .intercept(PortalSystemModule::onGetSeInfo);
                    log(PortalLog.INFO, TAG, "hooked SELinuxMMAC.getSeInfo: " + method);
                }
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "hook SELinuxMMAC failed", t);
        }
    }

    private static Object onAttemptZygoteSendArgs(XposedInterface.Chain chain) throws Throwable {
        try {
            List<Object> args = chain.getArgs();
            if (args != null && args.size() > 1 && args.get(1) instanceof String) {
                String msgStr = (String) args.get(1);
                if (msgStr.contains("com.miui.contentcatcher") || (msgStr.contains("--setuid=1000\n") && msgStr.contains("--seinfo=default"))) {
                    String fixed = msgStr.replaceAll("--seinfo=[^\r\n]+", "--seinfo=platform");
                    if (!fixed.equals(msgStr)) {
                        log(PortalLog.INFO, TAG, "onAttemptZygoteSendArgs: replaced seinfo with --seinfo=platform");
                        Object[] newArgs = args.toArray();
                        newArgs[1] = fixed;
                        return chain.proceed(newArgs);
                    }
                }
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "onAttemptZygoteSendArgs inspect error", t);
        }
        return chain.proceed();
    }

    private static Object onZygoteSendArgs(XposedInterface.Chain chain) throws Throwable {
        try {
            List<Object> args = chain.getArgs();
            if (args != null) {
                for (Object arg : args) {
                    if (arg instanceof List) {
                        @SuppressWarnings("unchecked")
                        List<String> list = (List<String>) arg;
                        boolean isTarget = false;
                        for (String s : list) {
                            if (s != null && (s.contains("com.miui.contentcatcher") || s.contains("--setuid=1000"))) {
                                isTarget = true;
                                break;
                            }
                        } 
                        if (isTarget) {
                            for (int i = 0; i < list.size(); i++) {
                                String s = list.get(i);
                                if (s != null && s.startsWith("--seinfo=") && !s.equals("--seinfo=platform")) {
                                    log(PortalLog.INFO, TAG, "onZygoteSendArgs: replacing " + s + " with --seinfo=platform");
                                    list.set(i, "--seinfo=platform");
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "onZygoteSendArgs inspect error", t);
        }
        return chain.proceed();
    }

    private static Object onStartViaZygote(XposedInterface.Chain chain) throws Throwable {
        try {
            List<Object> args = chain.getArgs();
            if (args != null) {
                boolean isTarget = false;
                for (Object arg : args) {
                    if (arg != null && (arg.toString().contains("com.miui.contentcatcher") || Integer.valueOf(1000).equals(arg))) {
                        isTarget = true;
                        break;
                    }
                }
                if (isTarget) {
                    Object[] newArgs = args.toArray();
                    boolean modified = false;
                    for (int i = 0; i < newArgs.length; i++) {
                        Object a = newArgs[i];
                        if (a instanceof String) {
                            String s = (String) a;
                            if (s.startsWith("default:") || s.equals("default")) {
                                log(PortalLog.INFO, TAG, "onStartViaZygote: replacing arg[" + i + "] " + s + " -> platform");
                                newArgs[i] = "platform";
                                modified = true;
                            }
                        }
                    }
                    if (modified) {
                        return chain.proceed(newArgs);
                    }
                }
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "onStartViaZygote inspect error", t);
        }
        return chain.proceed();
    }

    private static Object onGetSeInfo(XposedInterface.Chain chain) throws Throwable {
        Object orig = chain.proceed();
        try {
            List<Object> args = chain.getArgs();
            if (args != null) {
                for (Object arg : args) {
                    if (arg == null) continue;
                    String s = arg.toString();
                    if (s != null && s.contains("com.miui.contentcatcher")) {
                        log(PortalLog.INFO, TAG, "SELinuxMMAC.getSeInfo: overriding " + orig + " -> platform for " + s);
                        return "platform";
                    }
                    try {
                        Method getPkg = arg.getClass().getMethod("getPackageName");
                        Object pkg = getPkg.invoke(arg);
                        if ("com.miui.contentcatcher".equals(pkg)) {
                            log(PortalLog.INFO, TAG, "SELinuxMMAC.getSeInfo: overriding " + orig + " -> platform for " + pkg);
                            return "platform";
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "onGetSeInfo inspect error", t);
        }
        return orig;
    }

    private static void installAppsFilterHooks(ClassLoader classLoader) {
        try {
            Class<?> appsFilterBase = null;
            try {
                appsFilterBase = Class.forName("com.android.server.pm.AppsFilterBase", false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
            } catch (Throwable ignored) {
            }
            if (appsFilterBase == null) {
                try {
                    appsFilterBase = Class.forName("com.android.server.pm.AppsFilterImpl", false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
                } catch (Throwable ignored) {
                }
            }
            if (appsFilterBase != null) {
                for (Method method : appsFilterBase.getDeclaredMethods()) {
                    if ("shouldFilterApplication".equals(method.getName())) {
                        sXposed.hook(method)
                                .setId("appsfilter-shouldFilterApplication-" + method.getParameterCount())
                                .intercept(PortalSystemModule::onShouldFilterApplication);
                        log(PortalLog.INFO, TAG, "hooked AppsFilter.shouldFilterApplication: " + method);
                    }
                }
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "installAppsFilterHooks failed", t);
        }
    }

    /**
     * HyperOS gates the whole AES touch pipeline in the framework:
     *
     *   InterceptorProxy.dispatchTouchEvent()
     *     if (!mContentExtensionEnabled) return false;
     *   mContentExtensionEnabled = ContentCatcherManager.getContentExtensionEnabled()
     *                            = SecurityManagerService.getContentExtensionEnabled()
     *                            = Settings.System.open_content_extension_clipboard_mode == 1
     *
     * 传送门's master switch writes that setting to 0, so our Bridge.ping() inside
     * Interceptor.dispatchTouchEvent() is never called even though the long-press
     * fallback itself is self-contained. Keep the framework gate open for normal
     * app processes without touching 传送门's user-facing switch or settings.
     */
    private static void installContentExtensionGateHook(ClassLoader classLoader) {
        try {
            Class<?> securityManager = null;
            ClassLoader[] candidates = new ClassLoader[]{
                    classLoader,
                    ClassLoader.getSystemClassLoader(),
                    Thread.currentThread().getContextClassLoader()
            };
            for (ClassLoader candidate : candidates) {
                if (candidate == null) continue;
                try {
                    securityManager = Class.forName(
                            "com.miui.server.SecurityManagerService", false, candidate);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (securityManager == null) {
                log(PortalLog.WARN, TAG, "SecurityManagerService class not found");
                return;
            }
            for (Method method : securityManager.getDeclaredMethods()) {
                if ("getContentExtensionEnabled".equals(method.getName())
                        && method.getParameterCount() == 0) {
                    sXposed.hook(method)
                            .setId("security-getContentExtensionEnabled")
                            .intercept(PortalSystemModule::onGetContentExtensionEnabled);
                    log(PortalLog.INFO, TAG, "hooked SecurityManagerService.getContentExtensionEnabled");
                    return;
                }
            }
            log(PortalLog.WARN, TAG, "SecurityManagerService.getContentExtensionEnabled not found");
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "installContentExtensionGateHook failed", throwable);
        }
    }

    private static Object onGetContentExtensionEnabled(XposedInterface.Chain chain) throws Throwable {
        int callingUid = android.os.Binder.getCallingUid();
        // Leave system_server / system-UID callers (Settings, 传送门 itself) on the
        // original path so their UI state still reflects the real user switch.
        if (callingUid == android.os.Process.SYSTEM_UID || callingUid == 0) {
            return chain.proceed();
        }
        if (!sLoggedGateOverride) {
            sLoggedGateOverride = true;
            log(PortalLog.INFO, TAG, "AES content extension gate forced on for app uid=" + callingUid);
        }
        return Boolean.TRUE;
    }

    private static Object onShouldFilterApplication(XposedInterface.Chain chain) throws Throwable {
        try {
            List<Object> args = chain.getArgs();
            if (args != null) {
                for (Object arg : args) {
                    if (arg != null) {
                        String clsName = arg.getClass().getName();
                        if (clsName.contains("PackageState") || clsName.contains("PackageSetting")) {
                            try {
                                Method getPkg = arg.getClass().getMethod("getPackageName");
                                Object pkg = getPkg.invoke(arg);
                                if ("com.github.leaf.hyperportal".equals(pkg)) {
                                    return false;
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "onShouldFilterApplication error", t);
        }
        return chain.proceed();
    }

    private static Object onPerformDrag(XposedInterface.Chain chain) throws Throwable {
        try {
            ClipData clip = null;
            Object windowArg = null;
            for (Object arg : chain.getArgs()) {
                if (arg instanceof ClipData) {
                    clip = (ClipData) arg;
                } else if (arg != null && arg.getClass().getName().contains("IWindow")) {
                    windowArg = arg;
                }
            }
            if (clip == null || clip.getDescription() == null
                    || !clip.getDescription().hasMimeType(DRAG_MIME)) {
                return chain.proceed();
            }
            Object controller = chain.getThisObject();
            Object wms = null;
            try {
                wms = getField(controller, "mService");
                sWms = wms;
            } catch (Throwable ignored) {
            }
            sDragSourcePackage = resolveDragSourcePackage(wms, windowArg);
            sDragActive = true;
            sDragStartX = -1f;
            sDragStartY = -1f;
            sActiveTriggerPosition = null;
            sDualEdgeTrigger.reset();
            sProgress = 0f;
            sTargetProgress = 0f;
            sCurrentState = 1; // Drag started: Phase 1 (Glow mode)
            sLastLogged = -1f;
            sLastNotifiedX = -1f;
            sLastNotifiedY = -1f;

            try {
                Object ctx = getField(wms, "mContext");
                if (ctx instanceof Context) {
                    sSystemContext = (Context) ctx;
                }
            } catch (Throwable ignored) {
            }
            Object root = getField(wms, "mRoot");

            sTiltAllowed = !"top".equals(sTriggerPosition) && !isOverlayDragSource(sDragSourcePackage);
            Object task = resolveTargetTask(wms, root, windowArg);
            sTask = task;
            if (task != null) {
                sTaskSurface = (SurfaceControl) getField(task, "mSurfaceControl");
                log(PortalLog.INFO, TAG, "our drag started target task=" + task
                        + " surface=" + sTaskSurface + " tilt=" + sTiltAllowed
                        + " source=" + sDragSourcePackage);
                if (sTiltAllowed) {
                    prepareWallpaperSurface(task);
                }
            } else {
                sTaskSurface = null;
                log(PortalLog.WARN, TAG, "our drag started but no valid fullscreen task found"
                        + " tilt=" + sTiltAllowed + " source=" + sDragSourcePackage);
            }

            notifyPortalState(1, 0f, 0f);
            if (sSystemContext != null) {
                ensureConfigReceiver(sSystemContext);
                queryConfigAsync(sSystemContext);
            }
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "onPerformDrag inspect failed", throwable);
        }
        return chain.proceed();
    }

    /**
     * Looks a WindowState up by the client IWindow binder.
     *
     * WindowManagerService.windowForClient(Session, IWindow) additionally requires
     * the exact Session instance, and callers here have no Session to pass, so it
     * always answers null. mWindowMap is keyed by the client binder, which we do
     * have.
     */
    private static Object findWindowState(Object wms, Object windowArg) {
        if (wms == null || windowArg == null) {
            return null;
        }
        try {
            Object mapObject = getField(wms, "mWindowMap");
            if (!(mapObject instanceof Map)) {
                return null;
            }
            Object binder = null;
            if (windowArg instanceof android.os.IInterface) {
                binder = ((android.os.IInterface) windowArg).asBinder();
            } else if (windowArg instanceof android.os.IBinder) {
                binder = windowArg;
            }
            if (binder == null) {
                return null;
            }
            Object direct = ((Map<?, ?>) mapObject).get(binder);
            if (direct != null) {
                return direct;
            }
            // A client Binder and the BinderProxy the service holds for it are not
            // interchangeable as HashMap keys on every release, so fall back to a
            // linear scan over the (small) window map.
            for (Object value : ((Map<?, ?>) mapObject).values()) {
                Object client = getField(value, "mClient");
                if (client == null) {
                    continue;
                }
                Object clientBinder = client instanceof android.os.IInterface
                        ? ((android.os.IInterface) client).asBinder() : client;
                if (clientBinder == null) {
                    continue;
                }
                if (clientBinder == binder || clientBinder.equals(binder) || binder.equals(clientBinder)) {
                    return value;
                }
            }
            return null;
        } catch (Throwable throwable) {
            log(PortalLog.DEBUG, TAG, "findWindowState failed: " + throwable);
            return null;
        }
    }

    private static String resolveDragSourcePackage(Object wms, Object windowArg) {
        if (wms == null || windowArg == null) {
            return null;
        }
        try {
            Object callingWin = findWindowState(wms, windowArg);
            if (callingWin == null) {
                Method windowForClient = null;
                for (Method method : wms.getClass().getDeclaredMethods()) {
                    if ("windowForClient".equals(method.getName())
                            && method.getParameterTypes().length == 2) {
                        windowForClient = method;
                        break;
                    }
                }
                if (windowForClient == null) {
                    return null;
                }
                windowForClient.setAccessible(true);
                callingWin = windowForClient.invoke(wms, null, windowArg);
            }
            if (callingWin == null) {
                return null;
            }
            Object attrs = getField(callingWin, "mAttrs");
            Object pkg = getField(attrs, "packageName");
            return pkg == null ? null : String.valueOf(pkg);
        } catch (Throwable throwable) {
            log(PortalLog.DEBUG, TAG, "resolveDragSourcePackage failed: " + throwable);
            return null;
        }
    }

    /**
     * SystemUI and this module host drag sources as overlay windows: the transfer
     * dock panel and the portal shelf. They are not app tasks, so the 3D tilt must
     * stay off for them.
     */
    private static boolean isOverlayDragSource(String pkg) {
        return "com.android.systemui".equals(pkg)
                || "com.github.leaf.hyperportal".equals(pkg);
    }

    /**
     * Resolves the fullscreen standard Task that should tilt.
     * CRITICAL BUGFIX: If a small window / freeform window is open or being dragged from,
     * the small window must NEVER be targeted! We strictly find and tilt the underlying
     * FULLSCREEN standard task so the screen never distorts.
     */
    private static Object resolveTargetTask(Object wms, Object root, Object windowArg) {
        // 1. Try finding calling window's task from IWindow
        if (windowArg != null && wms != null) {
            try {
                Object callingWin = findWindowState(wms, windowArg);
                if (callingWin == null) {
                    Method windowForClient = wms.getClass().getDeclaredMethod("windowForClient",
                            Class.forName("com.android.server.wm.Session"),
                            Class.forName("android.view.IWindow"));
                    windowForClient.setAccessible(true);
                    callingWin = windowForClient.invoke(wms, null, windowArg);
                }
                if (callingWin != null) {
                    Object task = invoke(callingWin, "getTask");
                    if (task != null) {
                        int mode = (Integer) invoke(task, "getWindowingMode");
                        int actType = (Integer) invoke(task, "getActivityType");
                        // Mode 1 = FULLSCREEN, ActType 1 = STANDARD
                        if (mode == 1 && actType == 1) {
                            if (true) {
                                log(PortalLog.INFO, TAG, "resolved calling window task: " + task);
                            }
                            return task;
                        }
                    }
                }
            } catch (Throwable t) {
                if (true) {
                    log(PortalLog.WARN, TAG, "resolve calling task failed: " + t);
                }
            }
        }

        // 2. Fallback: find top fullscreen standard root task from DefaultTaskDisplayArea
        if (root != null) {
            try {
                Object tda = invoke(root, "getDefaultTaskDisplayArea");
                if (tda != null) {
                    Method getTop = tda.getClass().getDeclaredMethod("getTopRootTaskInWindowingMode", int.class);
                    getTop.setAccessible(true);
                    Object fsTask = getTop.invoke(tda, 1); // 1 = WINDOWING_MODE_FULLSCREEN
                    if (fsTask != null) {
                        int actType = (Integer) invoke(fsTask, "getActivityType");
                        if (actType == 1) {
                            if (true) {
                                log(PortalLog.INFO, TAG, "resolved top fullscreen root task: " + fsTask);
                            }
                            return fsTask;
                        }
                    }
                }
            } catch (Throwable t) {
                if (true) {
                    log(PortalLog.WARN, TAG, "resolve top fullscreen task failed: " + t);
                }
            }
        }

        // 3. Fallback: check getTopResumedActivity, but strictly ignore freeform windows!
        if (root != null) {
            try {
                Object activity = invoke(root, "getTopResumedActivity");
                if (activity != null) {
                    Object task = getField(activity, "task");
                    if (task != null) {
                        int mode = (Integer) invoke(task, "getWindowingMode");
                        int actType = (Integer) invoke(task, "getActivityType");
                        if (mode == 1 && actType == 1) {
                            if (true) {
                                log(PortalLog.INFO, TAG, "resolved resumed task: " + task);
                            }
                            return task;
                        }
                    }
                }
            } catch (Throwable t) {
                if (true) {
                    log(PortalLog.WARN, TAG, "resolve resumed task failed: " + t);
                }
            }
        }

        return null;
    }

    private static Object onHandleMotion(XposedInterface.Chain chain) throws Throwable {
        // Overlay triggering is independent of whether the source task can tilt.
        if (sDragActive) {
            try {
                DragMotionCoordinates motion = DragMotionCoordinates.from(chain.getArgs());
                if (motion == null) {
                    return chain.proceed();
                }
                float x = motion.x;
                float y = motion.y;
                int width = android.content.res.Resources.getSystem().getDisplayMetrics().widthPixels;
                int height = android.content.res.Resources.getSystem().getDisplayMetrics().heightPixels;

                if (sDragStartY < 0f) {
                    sDragStartY = y;
                }
                if (sDragStartX < 0f) {
                    sDragStartX = x;
                }

                if ("top".equals(sTriggerPosition)) {
                    // Auxiliary coordinates only: native-window DragEvents own island drops.
                    // Horizontal motion must survive even at a fixed screen height.
                    if (Math.hypot(x - sLastNotifiedX, y - sLastNotifiedY) > 12f) {
                        sLastNotifiedX = x;
                        sLastNotifiedY = y;
                        notifyPortalState(1, x, y);
                    }
                    return chain.proceed();
                }
                boolean isBoth = "both".equals(sTriggerPosition);
                float enterFactor = sTriggerThreshold > 0f ? sTriggerThreshold : 0.76f;
                float exitFactor = Math.max(0.40f, enterFactor - 0.06f);
                String previousEdge = sActiveTriggerPosition;
                DualEdgeTrigger.Result dualEdge = null;
                if (isBoth) {
                    dualEdge = sDualEdgeTrigger.update(x, width, enterFactor, dp(35), dp(10));
                    sActiveTriggerPosition = dualEdge.edge;
                }
                boolean edgeChanged = isBoth && (sActiveTriggerPosition == null
                        ? previousEdge != null : !sActiveTriggerPosition.equals(previousEdge));
                boolean isRight = "right".equals(sTriggerPosition)
                        || (isBoth && "right".equals(sActiveTriggerPosition));
                boolean isLeft = isBoth && "left".equals(sActiveTriggerPosition);
                if (isBoth && !isRight && !isLeft) {
                    return chain.proceed();
                }

                boolean enterCondition;
                boolean exitCondition;

                if (isBoth) {
                    enterCondition = dualEdge.expanded;
                    exitCondition = !dualEdge.expanded;
                } else if (isRight) {
                    float rightThreshold = width * enterFactor;
                    float exitThreshold = width * exitFactor;
                    if (sDragStartX >= rightThreshold) {
                        float rightwardRequired = dp(35);
                        enterCondition = (x >= sDragStartX + rightwardRequired) && (x >= rightThreshold);
                        exitCondition = (x < sDragStartX + dp(10)) || (x < exitThreshold);
                    } else {
                        enterCondition = (x >= rightThreshold);
                        exitCondition = (x < exitThreshold);
                    }
                } else {
                    float bottomThreshold = height * enterFactor;
                    float exitThreshold = height * exitFactor; // Hysteresis to prevent flutter
                    if (sDragStartY >= bottomThreshold) {
                        float downwardRequired = dp(35);
                        enterCondition = (y >= sDragStartY + downwardRequired) && (y >= bottomThreshold);
                        exitCondition = (y < sDragStartY + dp(10)) || (y < exitThreshold);
                    } else {
                        enterCondition = (y >= bottomThreshold);
                        exitCondition = (y < exitThreshold);
                    }
                }

                int newState;
                float target;
                if (sCurrentState == 2 ? !exitCondition : enterCondition) {
                    // Phase 2: Hot zone reached -> 3D tilt & expand app bar
                    target = 1.0f;
                    newState = 2;
                } else if (exitCondition) {
                    // Phase 1: Outside hot zone -> flat page, only glow
                    target = 0.0f;
                    newState = 1;
                } else {
                    target = sTargetProgress;
                    newState = sCurrentState;
                }

                if (edgeChanged || Math.abs(target - sTargetProgress) > 0.01f) {
                    if (edgeChanged && sCurrentState == 2 && newState == 2 && sProgress > 0.01f) {
                        // Avoid snapping directly from -12.5deg to +12.5deg on sparse cross-screen jumps.
                        sProgress = 0f;
                    }
                    sTargetProgress = target;
                    startTicker();
                }

                if (newState != sCurrentState || edgeChanged) {
                    sCurrentState = newState;
                    notifyPortalState(newState, x, y);
                    sLastNotifiedX = x;
                    sLastNotifiedY = y;
                } else if (newState == 1) {
                    float dist = (isRight || isLeft) ? Math.abs(x - sLastNotifiedX) : Math.abs(y - sLastNotifiedY);
                    if (dist > 25.0f) {
                        sLastNotifiedX = x;
                        sLastNotifiedY = y;
                        notifyPortalState(1, x, y);
                    }
                }
            } catch (Throwable throwable) {
                if (true) {
                    log(PortalLog.WARN, TAG, "onHandleMotion failed: " + throwable);
                }
            }
        }
        return chain.proceed();
    }

    private static Object onDragClosed(XposedInterface.Chain chain) throws Throwable {
        if (!sDragActive) {
            return chain.proceed();
        }
        sDragActive = false;
        sDragStartX = -1f;
        sDragStartY = -1f;
        sDualEdgeTrigger.reset();
        // Retain the physical side through the return-to-flat animation.
        sCurrentState = 0;
        sTargetProgress = 0f;
        startTicker();
        notifyPortalState(0, 0f, 0f);
        sHandler.postDelayed(() -> {
            if (!sDragActive) {
                sProgress = 0f;
                sTargetProgress = 0f;
                applyTaskProgress(0f);
                sActiveTriggerPosition = null;
                if (sWallpaperSurface != null) {
                    removeSurface(sWallpaperSurface);
                    sWallpaperSurface = null;
                }
                sTask = null;
                sTaskSurface = null;
                sTiltAllowed = true;
            }
        }, 300);
        log(PortalLog.INFO, TAG, "our drag closed, restoring");
        Object result = chain.proceed();
        try {
            log(PortalLog.INFO, TAG, "our drag closed cleanup wms=" + (sWms != null)
                    + " source=" + sDragSourcePackage);
            dismissWeChatHandleWindows(sWms, sDragSourcePackage);
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "dismissWeChatHandleWindows failed: " + throwable);
        }
        sDragSourcePackage = null;
        return result;
    }

    /**
     * WeChat's NativeSelectableLayout puts its two green selection handles in
     * TYPE_APPLICATION_PANEL windows.  When a system drag consumes the touch
     * stream, WeChat never gets ACTION_UP and leaves both windows visible.
     * Remove only the two matching 112x92 dp panel windows after the drag
     * closes.  This runs in the existing system_server drag hook; WeChat is not
     * hooked or modified.
     */
    private static void dismissWeChatHandleWindows(Object wms, String sourcePackage) {
        if (wms == null || (sourcePackage != null && !"com.tencent.mm".equals(sourcePackage))) {
            return;
        }
        try {
            Object mapObject = getField(wms, "mWindowMap");
            if (!(mapObject instanceof Map)) {
                return;
            }
            List<Object> targets = new ArrayList<>();
            int wechatWindows = 0;
            for (Object value : new ArrayList<>(((Map<?, ?>) mapObject).values())) {
                try {
                    Object attrs = getField(value, "mAttrs");
                    Object pkg = getField(attrs, "packageName");
                    if (pkg == null || !"com.tencent.mm".equals(String.valueOf(pkg))) {
                        continue;
                    }
                    int type = ((Number) getField(attrs, "type")).intValue();
                    int width = ((Number) getField(attrs, "width")).intValue();
                    int height = ((Number) getField(attrs, "height")).intValue();
                    wechatWindows++;
                    log(PortalLog.INFO, TAG, "WeChat window type=" + type
                            + " size=" + width + "x" + height
                            + " vis=" + getField(value, "mViewVisibility")
                            + " surface=" + getField(value, "mHasSurface"));
                    // The handles may already be GONE (mViewVisibility=8) and
                    // have no surface while WeChat is in the background; they
                    // still remain in mWindowMap and reappear when WeChat
                    // resumes.  Remove them even when currently hidden.
                    if (type != 1000 // TYPE_APPLICATION_PANEL
                            || width < 70 || width > 180
                            || height < 50 || height > 140) {
                        continue;
                    }
                    targets.add(value);
                } catch (Throwable ignored) {
                }
            }
            log(PortalLog.INFO, TAG, "windowMap=" + ((Map<?, ?>) mapObject).size()
                    + " WeChat windows=" + wechatWindows
                    + " panel candidates=" + targets.size()
                    + " source=" + sourcePackage);
            // There can be several stale pairs accumulated from earlier drags;
            // remove every matching handle panel.
            if (targets.size() < 2) {
                return;
            }
            for (Object target : targets) {
                try {
                    Object session = getField(target, "mSession");
                    Object client = getField(target, "mClient");
                    Object binder = invoke(client, "asBinder");
                    invoke(session, "remove", binder);
                    log(PortalLog.INFO, TAG, "removed stale WeChat selection handle window");
                } catch (Throwable throwable) {
                    log(PortalLog.WARN, TAG, "remove WeChat handle failed: " + throwable);
                }
            }
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "dismissWeChatHandleWindows inspect failed: " + throwable);
        }
    }

    /**
     * Same-window drop guard (ColorOS-inspired, but stricter than ColorOS).
     *
     * AOSP's DragState.isValidDropTarget() explicitly exempts the drag source
     * window ("sameWindow"), so an app is free to consume a drop that lands
     * back on the very window the drag started from — WeChat's chat page turns
     * that into "send the message the shadow was made from".
     *
     * We end such a drag right before ACTION_DROP is dispatched:
     * endDragLocked(false, false) makes WMS play the native cancel/return
     * animation, and the target window never sees the drop. Only HyperPortal
     * drags (ClipData MIME application/x-dragshare) are affected, so app-owned
     * in-app drags (text selection, dual-window file moves) are untouched and
     * another window of the same app remains a valid drop target.
     */
    private static Object onReportDropWindowLock(XposedInterface.Chain chain) throws Throwable {
        try {
            Object dragState = chain.getThisObject();
            if (dragState == null) {
                return chain.proceed();
            }
            // Mirror reportDropWindowLock()'s own early-out: never touch a drag
            // that is already animating out or closing.
            try {
                Object animator = getField(dragState, "mAnimator");
                Object closing = getField(dragState, "mIsClosing");
                if (animator != null || Boolean.TRUE.equals(closing)) {
                    return chain.proceed();
                }
            } catch (Throwable ignored) {
            }
            Object clipObject = getField(dragState, "mData");
            if (!(clipObject instanceof ClipData)) {
                return chain.proceed();
            }
            ClipDescription description = ((ClipData) clipObject).getDescription();
            boolean dockDrag = description != null
                    && description.filterMimeTypes(TransferDockContract.DRAG_MIME) != null;
            if (!dockDrag && (description == null || description.filterMimeTypes(DRAG_MIME) == null)) {
                return chain.proceed(); // not a HyperPortal drag
            }
            List<Object> args = chain.getArgs();
            if (args == null || args.isEmpty()) {
                return chain.proceed();
            }
            Object wms = getField(dragState, "mService");
            Object targetWin = findWindowByInputToken(wms, args.get(0));
            Object sourceWin = getField(dragState, "mDragWindow");
            if (targetWin == null || sourceWin == null) {
                return chain.proceed();
            }
            if (dockDrag) {
                // Native drag grants can end before the receiver's asynchronous
                // image reader runs. Grant only the actual release target, before
                // it receives ACTION_DROP, without pre-granting every share app.
                try {
                    grantNativeDockDropUris(dragState, (ClipData) clipObject, wms, sourceWin, targetWin);
                } catch (Throwable failure) {
                    log(PortalLog.WARN, TAG, "nativeDockDrop grant failed: " + failure);
                }
                return chain.proceed();
            }
            if (!isSameWindowOrPage(targetWin, sourceWin)) {
                return chain.proceed();
            }
            // Two independent reasons to kill a same-window drop:
            //  - the finger is back inside the drag circle (deliberate cancel), or
            //  - the same-window guard setting says this app must never eat our drop.
            boolean insideCircle = isInsideDragCircle(description, args);
            if (!insideCircle && !sSameWindowGuard) {
                return chain.proceed();
            }

            log(PortalLog.INFO, TAG, "same-window drop suppressed: "
                    + (insideCircle ? "inside-circle" : "guard")
                    + " pkg=" + packageOf(targetWin) + " window=" + targetWin);
            // Same call sequence AOSP uses for "drop outside a valid window":
            // ends the drag with mDragResult=false, which is what triggers the
            // native cancel/return animation (AGENTS.md Rule 3).
            invoke(dragState, "endDragLocked", false, false);
            return false; // skip reportDropWindowLockInner(): no ACTION_DROP
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "same-window guard failed: " + throwable);
            return chain.proceed();
        }
    }

    private static void grantNativeDockDropUris(Object dragState, ClipData clip, Object wms,
            Object sourceWin, Object targetWin) throws Exception {
        String targetPkg = packageOf(targetWin);
        if (DROP_SHARE_DENY_PACKAGES.contains(targetPkg)) return;
        Object notified = getField(dragState, "mNotifiedWindows");
        Object flags = getField(dragState, "mFlags");
        if (!PortalDropGrantPolicy.canGrant(true,
                flags instanceof Number && (((Number) flags).intValue()
                        & android.view.View.DRAG_FLAG_GLOBAL_URI_READ) != 0,
                packageOf(sourceWin), targetPkg, getField(targetWin, "mActivityRecord") != null,
                notified instanceof List && ((List<?>) notified).contains(targetWin))) return;
        Context context = resolveWmContext(wms);
        if (context == null) return;

        Object owner = getField(targetWin, "mOwnerUid");
        if (!(owner instanceof Number)) return;
        int targetUid = ((Number) owner).intValue();
        if (targetUid < 0) return;
        int targetUserId = PortalUserRouting.userId(targetUid);
        long identity = android.os.Binder.clearCallingIdentity();
        int granted = 0;
        try {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null && PortalUserRouting.isOwnerSystemUiAuthority(uri.getAuthority())) {
                    uri = uri.buildUpon().encodedAuthority("com.android.systemui.fileprovider").build();
                }
                if (uri == null || !PortalDropGrantPolicy.isOwnFile(
                        uri.getScheme(), uri.getAuthority(), uri.getPathSegments())) continue;
                grantPortalUriToUser(targetPkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION, targetUserId);
                granted++;
            }
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
        if (granted > 0) log(PortalLog.INFO, TAG, "nativeDockDrop granted " + granted
                + " uri(s) to " + targetPkg + " uid=" + targetUid);
    }

    /**
     * ColorOS-style drag settlement animation (both consumed success and unconsumed cancel).
     *
     * In native Android / HyperOS:
     *   - Consumed (dragResult == true): DragState.endDragLocked immediately invokes
     *     closeLocked(), destroying the shadow surface with 0ms transition.
     *   - Unconsumed (dragResult == false): WMS plays return animation translating
     *     (x, y) all the way back to the start coordinate.
     *
     * ColorOS instead plays an in-place spring animation centered at the drop point:
     *   - Consumed success: scale 1.0f -> 0.8f (483ms), alpha 0.85f -> 0.0f (617ms) (吸入消散)
     *   - Unconsumed cancel/failure: scale 1.0f -> 1.45f (617ms), alpha 0.85f -> 0.0f (834ms) (放大消散，不飞回)
     * When the animation finishes, it notifies DragDropController (MSG_ANIMATION_END)
     * to execute closeLocked().
     */
    private static Object onEndDragLocked(XposedInterface.Chain chain) throws Throwable {
        try {
            List<Object> args = chain.getArgs();
            if (args == null || args.size() < 2) {
                return chain.proceed();
            }
            boolean dragResult = Boolean.TRUE.equals(args.get(0));
            boolean relinquish = Boolean.TRUE.equals(args.get(1));
            Object dragState = chain.getThisObject();
            if (dragState == null) {
                return chain.proceed();
            }

            if (relinquish || !sColorosConsumeAnim) {
                return chain.proceed();
            }

            if (!isOurDrag(dragState)) {
                return chain.proceed();
            }

            Object existingAnimator = getField(dragState, "mAnimator");
            if (existingAnimator != null) {
                return chain.proceed();
            }

            if (playColorosEndAnimation(dragState, dragResult)) {
                return null; // Handled by custom ColorOS animation, skip native return/close
            }
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "onEndDragLocked hook failed: " + throwable);
        }
        return chain.proceed();
    }

    private static boolean isOurDrag(Object dragState) {
        try {
            Object clipObject = getField(dragState, "mData");
            if (clipObject instanceof ClipData) {
                ClipDescription description = ((ClipData) clipObject).getDescription();
                if (description != null && description.filterMimeTypes(DRAG_MIME) != null) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isShareFallbackDrag(Object dragState) {
        try {
            Object clipObject = getField(dragState, "mData");
            if (clipObject instanceof ClipData) {
                ClipDescription description = ((ClipData) clipObject).getDescription();
                return description != null
                        && (description.filterMimeTypes(DRAG_MIME) != null
                        || description.filterMimeTypes(TransferDockContract.DRAG_MIME) != null);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean playColorosEndAnimation(Object dragState, boolean success) {
        try {
            Object surfaceObj = getField(dragState, "mSurfaceControl");
            if (!(surfaceObj instanceof SurfaceControl)) {
                return false;
            }
            SurfaceControl surface = (SurfaceControl) surfaceObj;
            if (!surface.isValid()) {
                return false;
            }

            Object wms = getField(dragState, "mService");
            if (wms == null) {
                return false;
            }
            Handler animHandler = null;
            try {
                Object handlerObj = getField(wms, "mAnimationHandler");
                if (handlerObj instanceof Handler) {
                    animHandler = (Handler) handlerObj;
                }
            } catch (Throwable ignored) {
            }
            if (animHandler == null) {
                animHandler = sHandler;
            }

            Object controller = getField(dragState, "mDragDropController");
            if (controller == null) {
                return false;
            }

            float currentX = ((Number) getField(dragState, "mCurrentDisplayX")).floatValue();
            float currentY = ((Number) getField(dragState, "mCurrentDisplayY")).floatValue();
            float thumbX = ((Number) getField(dragState, "mThumbOffsetX")).floatValue();
            float thumbY = ((Number) getField(dragState, "mThumbOffsetY")).floatValue();

            int width = 0;
            int height = 0;
            try {
                Method getWidth = SurfaceControl.class.getMethod("getWidth");
                Method getHeight = SurfaceControl.class.getMethod("getHeight");
                width = ((Number) getWidth.invoke(surface)).intValue();
                height = ((Number) getHeight.invoke(surface)).intValue();
            } catch (Throwable ignored) {
            }
            if (width <= 0) {
                width = Math.round(thumbX * 2f);
            }
            if (height <= 0) {
                height = Math.round(thumbY * 2f);
            }
            if (width <= 0) width = dp(80);
            if (height <= 0) height = dp(80);

            final int surfWidth = width;
            final int surfHeight = height;

            // Set dragState drop result
            setField(dragState, "mDragResult", success);
            setField(dragState, "mRelinquishDragSurfaceToDropTarget", false);

            // Start restoring 3D tilt concurrently with the settlement animation
            sCurrentState = 0;
            sTargetProgress = 0f;
            startTicker();
            notifyPortalState(0, 0f, 0f);

            // ColorOS timing parameters:
            // Success: alpha 617ms, scale 483ms (1.0 -> 0.8)
            // Cancel/Failure: alpha 834ms, scale 617ms (1.0 -> 1.45)
            final long totalDuration = success ? 617L : 834L;
            final long scaleDuration = success ? 483L : 617L;

            ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
            animator.setDuration(totalDuration);
            Interpolator scaleInterpolator = success
                    ? new COUISpringInterpolator(0.30, 0.0)
                    : new COUISpringInterpolator(0.40, 0.0);
            Interpolator alphaInterpolator = success
                    ? new COUISpringInterpolator(0.35, 0.0)
                    : new COUISpringInterpolator(0.40, 0.0);

            animator.addUpdateListener(animation -> {
                try {
                    long playTime = animation.getCurrentPlayTime();
                    float scaleProgress = Math.min(1.0f, playTime / (float) scaleDuration);
                    float alphaProgress = Math.min(1.0f, playTime / (float) totalDuration);

                    float scaleInterp = scaleInterpolator.getInterpolation(scaleProgress);
                    float alphaInterp = alphaInterpolator.getInterpolation(alphaProgress);

                    float scale = success
                            ? (1.0f - 0.2f * scaleInterp)    // 1.0 -> 0.8
                            : (1.0f + 0.45f * scaleInterp);  // 1.0 -> 1.45
                    float alpha = 0.85f * (1.0f - alphaInterp); // 0.85 -> 0.0

                    float offsetX = (1.0f - scale) * surfWidth / 2.0f;
                    float offsetY = (1.0f - scale) * surfHeight / 2.0f;
                    float posX = currentX - thumbX + offsetX;
                    float posY = currentY - thumbY + offsetY;

                    SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                    try {
                        if (surface.isValid()) {
                            t.setAlpha(surface, alpha);
                            t.setScale(surface, scale, scale);
                            t.setPosition(surface, posX, posY);
                            t.apply();
                        }
                    } finally {
                        t.close();
                    }
                } catch (Throwable t) {
                    log(PortalLog.WARN, TAG, "ColorOS end animation update error: " + t);
                }
            });

            AnimatorListenerAdapter listener = new AnimatorListenerAdapter() {
                private boolean mDone = false;

                @Override
                public void onAnimationEnd(Animator animation) {
                    finish();
                }

                @Override
                public void onAnimationCancel(Animator animation) {
                    finish();
                }

                private void finish() {
                    if (mDone) return;
                    mDone = true;
                    try {
                        setField(dragState, "mAnimationCompleted", true);
                        invoke(controller, "sendHandlerMessage", 2, null);
                        log(PortalLog.INFO, TAG, "ColorOS end animation ended (success=" + success + "), closed drag state");
                    } catch (Throwable t) {
                        log(PortalLog.WARN, TAG, "ColorOS end animation finish failed: " + t);
                    }
                }
            };

            animator.addListener(listener);
            setField(dragState, "mAnimator", animator);
            animHandler.post(animator::start);
            log(PortalLog.INFO, TAG, "started ColorOS end animation (success=" + success
                    + (success ? ", shrink to 0.8" : ", expand to 1.45, no fly-back") + ")");
            return true;
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "playColorosEndAnimation failed: " + throwable);
            return false;
        }
    }

    /** DragState.reportDropWindowLock() resolves its token through this map. */
    private static Object findWindowByInputToken(Object wms, Object token) {
        if (wms == null || token == null) {
            return null;
        }
        try {
            Object inputMap = getField(wms, "mInputToWindowMap");
            if (inputMap instanceof Map) {
                Object win = ((Map<?, ?>) inputMap).get(token);
                if (win != null) {
                    return win;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object windowMap = getField(wms, "mWindowMap");
            if (windowMap instanceof Map) {
                return ((Map<?, ?>) windowMap).get(token);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * True when the drop point lies inside the drag circle Bridge shipped with
     * the ClipData (hp_circle_x/y/r). Missing extras → false (older drags fall
     * back to the same-window guard alone).
     */
    private static boolean isInsideDragCircle(ClipDescription description, List<Object> args) {
        try {
            android.os.PersistableBundle extras = description.getExtras();
            if (extras == null || args.size() < 3) {
                return false;
            }
            float cx = (float) extras.getDouble("hp_circle_x", Double.NaN);
            float cy = (float) extras.getDouble("hp_circle_y", Double.NaN);
            float radius = (float) extras.getDouble("hp_circle_r", 0.0);
            if (Float.isNaN(cx) || Float.isNaN(cy) || radius <= 0f) {
                return false;
            }
            float x = ((Number) args.get(1)).floatValue();
            float y = ((Number) args.get(2)).floatValue();
            double distance = Math.hypot(x - cx, y - cy);
            if (distance < radius) {
                log(PortalLog.INFO, TAG, "drop inside drag circle: dist=" + Math.round(distance)
                        + "px r=" + Math.round(radius) + "px");
                return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isSameWindowOrPage(Object targetWin, Object sourceWin) {
        if (targetWin == sourceWin) {
            return true;
        }
        try {
            Object targetRecord = getField(targetWin, "mActivityRecord");
            Object sourceRecord = getField(sourceWin, "mActivityRecord");
            return targetRecord != null && targetRecord == sourceRecord;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String packageOf(Object window) {
        try {
            Object attrs = getField(window, "mAttrs");
            Object pkg = getField(attrs, "packageName");
            return pkg == null ? null : String.valueOf(pkg);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * OPPO Content Portal "window-level share fallback" port.
     *
     * Reference: docs/OPPO_拖拽未适配窗口_应用分享回退机制.md
     *   OplusGlobalDragAndDropCallback.preReportDropResult() fires when the drop
     *   target window reports consumed=false (the app has no OnDragListener and
     *   ViewRootImpl answered ACTION_DROP with false). system_server then builds a
     *   plain ACTION_SEND / ACTION_SEND_MULTIPLE intent, setPackage()s the target
     *   window's package, and starts it, so the target app's own share entry opens
     *   (QQ: 发送给好友 / 发送到电脑). It also flips the drop result to consumed so
     *   the drag shadow does not fly back.
     *
     * HyperOS has no such callback, so we hook DragDropController.reportDropResult
     * itself: the hook runs before the WMS lock (same place OPPO's preReportDropResult
     * executes), and on success we proceed() with consumed=true.
     */
    private static Object onReportDropResult(XposedInterface.Chain chain) throws Throwable {
        boolean handedOff = false;
        try {
            handedOff = tryDropToShareFallback(chain);
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "dropToShare fallback failed: " + throwable);
        }
        if (handedOff) {
            Object[] newArgs = chain.getArgs().toArray();
            newArgs[1] = Boolean.TRUE; // no cancel fly-back, OPPO sets mConsumeResult=true too
            return chain.proceed(newArgs);
        }
        return chain.proceed();
    }

    private static boolean tryDropToShareFallback(XposedInterface.Chain chain) throws Exception {
        List<Object> args = chain.getArgs();
        if (args == null || args.size() < 2) {
            return false;
        }
        if (!Boolean.FALSE.equals(args.get(1))) {
            return false; // target consumed the drop
        }
        Object window = args.get(0);
        if (window == null) {
            return false;
        }
        Object controller = chain.getThisObject();
        if (controller == null) {
            return false;
        }
        Object dragState = getField(controller, "mDragState");
        if (!isShareFallbackDrag(dragState)) {
            return false; // preserve native handling for unrelated drags
        }
        if (!dropToShareEnabled()) {
            return false;
        }

        Object wms = getField(controller, "mService");
        if (wms == null) {
            return false;
        }
        sWms = wms;
        Object clipObject = getField(dragState, "mData");
        if (!(clipObject instanceof ClipData)) {
            return false;
        }
        ClipData clip = (ClipData) clipObject;
        if (clip.getItemCount() == 0) {
            return false;
        }

        Object targetWin = findWindow(wms, window);
        if (targetWin == null) {
            return false;
        }

        // Only real app activity windows may receive the fallback. Our portal overlay
        // and the SystemUI dock are service windows without an ActivityRecord.
        if (getField(targetWin, "mActivityRecord") == null) {
            return false;
        }

        Object targetAttrs = getField(targetWin, "mAttrs");
        Object targetPkgObject = getField(targetAttrs, "packageName");
        String targetPkg = targetPkgObject == null ? null : String.valueOf(targetPkgObject);
        if (targetPkg == null || targetPkg.isEmpty()
                || DROP_SHARE_DENY_PACKAGES.contains(targetPkg)) {
            return false;
        }

        Object sourceWin = getField(dragState, "mDragWindow");
        if (sourceWin == targetWin) {
            return false; // OPPO: never share back into the start window
        }
        String sourcePkg = null;
        if (sourceWin != null) {
            try {
                Object sourceAttrs = getField(sourceWin, "mAttrs");
                Object sourcePkgObject = getField(sourceAttrs, "packageName");
                sourcePkg = sourcePkgObject == null ? null : String.valueOf(sourcePkgObject);
            } catch (Throwable ignored) {
            }
        }
        if (targetPkg.equals(sourcePkg)) {
            return false; // same app: freeform / split windows must not self-share
        }

        Context context = resolveWmContext(wms);
        if (context == null) {
            log(PortalLog.WARN, TAG, "dropToShare skip: no system context");
            return false;
        }

        Intent send = buildDropShareIntent(clip, targetPkg, context);
        if (send == null) {
            return false;
        }
        // The drag URI belongs to HyperPortal's own provider (app-private cache).
        // startActivityAsUser's GRANT_READ flag alone is not enough for legacy
        // share entries that call openFileDescriptor(uri,"r") themselves; grant
        // the target package explicitly so Weibo's fallback copy (into its OWN
        // cache, never the gallery) can read the bytes across UIDs.
        grantShareUris(context, send, targetPkg);
        if (context.getPackageManager().resolveActivity(send, 0) == null) {
            log(PortalLog.INFO, TAG, "dropToShare skip: no ACTION_SEND entry in " + targetPkg
                    + " type=" + send.getType());
            return false;
        }

        int ownerUid = -1;
        try {
            Object uidObj = invoke(targetWin, "getOwningUid");
            if (uidObj instanceof Integer) {
                ownerUid = (Integer) uidObj;
            }
        } catch (Throwable ignored) {
            try {
                Object uidObj = getField(targetWin, "mOwnerUid");
                if (uidObj instanceof Integer) {
                    ownerUid = (Integer) uidObj;
                }
            } catch (Throwable ignored2) {
            }
        }
        android.os.UserHandle targetUser = null;
        if (ownerUid >= 0) {
            // Public API equivalent of UserHandle.of(UserHandle.getUserId(uid));
            // targets cloned apps (parallel space) with their own user.
            targetUser = android.os.UserHandle.getUserHandleForUid(ownerUid);
        }

        // OPPO parity (preReportDropResult): launch INSIDE the target app's own
        // task. Without setLaunchTaskId the disambiguation ResolverActivity gets
        // its own task; the drag-end cleanup then raises the target app's task
        // and the Chooser detects it is no longer resumed and immediately
        // self-finishes ("app-request"), which looked like the share menu
        // closing by itself.
        int launchTaskId = -1;
        try {
            Object task = invoke(targetWin, "getTask");
            if (task != null) {
                Object id = getField(task, "mTaskId");
                if (id instanceof Integer) {
                    launchTaskId = (Integer) id;
                }
            }
        } catch (Throwable ignored) {
        }

        Bundle options = null;
        try {
            android.app.ActivityOptions activityOptions = android.app.ActivityOptions.makeBasic();
            if (launchTaskId >= 0) {
                // @hide, but reflection inside system_server has no hidden-API gate.
                Method setLaunchTaskId = android.app.ActivityOptions.class
                        .getMethod("setLaunchTaskId", int.class);
                setLaunchTaskId.invoke(activityOptions, launchTaskId);
            }
            options = activityOptions.toBundle();
        } catch (Throwable ignored) {
        }

        // Fire the panel only after endDragLocked() and the dock's drag-end
        // task reshuffling have run, so the panel is the last thing on top.
        final Intent finalSend = send;
        final Bundle finalOptions = options;
        final android.os.UserHandle finalUser = targetUser;
        final int finalTaskId = launchTaskId;
        final int finalOwnerUid = ownerUid;
        final String finalSource = sourcePkg;
        final int finalItemCount = clip.getItemCount();
        sHandler.postDelayed(() -> {
            try {
                startActivityWithUser(context, finalSend, finalOptions, finalUser);
                log(PortalLog.INFO, TAG, "dropToShare: " + finalSource + " -> " + targetPkg
                        + " action=" + finalSend.getAction() + " type=" + finalSend.getType()
                        + " items=" + finalItemCount + " ownerUid=" + finalOwnerUid
                        + " task=" + finalTaskId);
            } catch (Throwable throwable) {
                Throwable cause = throwable instanceof java.lang.reflect.InvocationTargetException
                        ? ((java.lang.reflect.InvocationTargetException) throwable).getTargetException()
                        : throwable;
                log(PortalLog.WARN, TAG, "dropToShare start failed for " + targetPkg + ": " + cause);
            }
        }, 250L);
        return true;
    }

    /**
     * Mirrors OPPO createSendIntentInner(): text -> ACTION_SEND text/plain,
     * URI -> ACTION_SEND with EXTRA_STREAM, several URIs -> ACTION_SEND_MULTIPLE
     * (abort on mixed MIME, like OPPO), and it never shares file:// URIs because
     * Android 17 kills the caller on file exposure. The clip keeps our custom
     * application/x-dragshare mime, so the intent type is picked from the
     * standard mimes only.
     */
    private static Intent buildDropShareIntent(ClipData clip, String targetPkg, Context context) {
        ClipDescription description = clip.getDescription();
        Intent send = new Intent();
        send.setPackage(targetPkg);
        send.setClipData(clip);
        int count = clip.getItemCount();

        if (count == 1) {
            ClipData.Item item = clip.getItemAt(0);
            Uri uri = item.getUri();
            CharSequence text = item.getText();
            if (uri != null) {
                if ("file".equals(uri.getScheme())) {
                    return null;
                }
                String mime = pickDropShareMime(description, 0, uri, context);
                send.setAction(Intent.ACTION_SEND);
                send.putExtra(Intent.EXTRA_STREAM, uri);
                send.setType(mime != null ? mime : "*/*");
                if (text != null && text.length() > 0) {
                    send.putExtra(Intent.EXTRA_TEXT, text.toString());
                }
            } else if (text != null && text.length() > 0) {
                send.setAction(Intent.ACTION_SEND);
                send.putExtra(Intent.EXTRA_TEXT, text.toString());
                send.setType("text/plain");
            } else {
                return null;
            }
        } else {
            ArrayList<Uri> uris = new ArrayList<>();
            ArrayList<String> texts = new ArrayList<>();
            String firstMime = null;
            for (int i = 0; i < count; i++) {
                ClipData.Item item = clip.getItemAt(i);
                Uri uri = item.getUri();
                CharSequence text = item.getText();
                if (uri != null) {
                    if ("file".equals(uri.getScheme())) {
                        return null;
                    }
                    String mime = pickDropShareMime(description, i, uri, context);
                    if (mime == null) {
                        mime = "*/*";
                    }
                    if (firstMime == null) {
                        firstMime = mime;
                    } else if (!firstMime.equals(mime)) {
                        log(PortalLog.INFO, TAG, "dropToShare skip: mixed mime " + firstMime + " vs " + mime);
                        return null; // OPPO aborts mixed file drags
                    }
                    uris.add(uri);
                } else if (text != null && text.length() > 0) {
                    texts.add(text.toString());
                }
            }
            if (!uris.isEmpty() && !texts.isEmpty()) {
                return null; // mixed text+uri payload
            }
            if (!uris.isEmpty()) {
                send.setAction(Intent.ACTION_SEND_MULTIPLE);
                send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                send.setType(firstMime != null ? firstMime : "*/*");
            } else if (!texts.isEmpty()) {
                send.setAction(Intent.ACTION_SEND);
                send.putExtra(Intent.EXTRA_TEXT, texts.get(0));
                send.setType("text/plain");
            } else {
                return null;
            }
        }

        send.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        return send;
    }

    private static String pickDropShareMime(ClipDescription description, int itemIndex,
            Uri uri, Context context) {
        if (description != null) {
            if (itemIndex < description.getMimeTypeCount()) {
                String mime = description.getMimeType(itemIndex);
                if (isDropShareMime(mime)) {
                    return mime;
                }
            }
            for (int i = 0; i < description.getMimeTypeCount(); i++) {
                String mime = description.getMimeType(i);
                if (isDropShareMime(mime)) {
                    return mime;
                }
            }
        }
        try {
            String type = context.getContentResolver().getType(uri);
            if (isDropShareMime(type)) {
                return type;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isDropShareMime(String mime) {
        if (mime == null || mime.isEmpty()) {
            return false;
        }
        if (DRAG_MIME.equals(mime)) {
            return false;
        }
        if (ClipDescription.MIMETYPE_TEXT_URILIST.equals(mime)) {
            return false;
        }
        return !"*/*".equals(mime);
    }

    private static boolean dropToShareEnabled() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("getBoolean", String.class, boolean.class);
            return (Boolean) get.invoke(null, DROP_SHARE_PROP, true);
        } catch (Throwable throwable) {
            return true;
        }
    }

    /**
     * Resolve the WindowState for an IWindow argument the same way
     * DragDropController.reportDropResult() does: WindowManagerService
     * .windowForClient(null, window), with a raw mWindowMap lookup as fallback.
     */
    private static Object findWindow(Object wms, Object window) {
        try {
            Method windowForClient = null;
            for (Method method : wms.getClass().getDeclaredMethods()) {
                if ("windowForClient".equals(method.getName())
                        && method.getParameterTypes().length == 2) {
                    windowForClient = method;
                    break;
                }
            }
            if (windowForClient != null) {
                windowForClient.setAccessible(true);
                Object win = windowForClient.invoke(wms, null, window);
                if (win != null) {
                    return win;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object windowMap = getField(wms, "mWindowMap");
            if (windowMap instanceof Map) {
                Object binder = invoke(window, "asBinder");
                if (binder != null) {
                    return ((Map<?, ?>) windowMap).get(binder);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void grantShareUris(Context context, Intent send, String targetPkg) {
        int granted = 0;
        try {
            Uri stream = send.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream != null) {
                context.grantUriPermission(targetPkg, stream,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
                granted++;
            }
            java.util.ArrayList<Uri> streams =
                    send.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (streams != null) {
                for (Uri uri : streams) {
                    if (uri != null) {
                        context.grantUriPermission(targetPkg, uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        granted++;
                    }
                }
            }
            ClipData clip = send.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri uri = clip.getItemAt(i).getUri();
                    if (uri != null) {
                        context.grantUriPermission(targetPkg, uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        granted++;
                    }
                }
            }
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "dropToShare grantUriPermission failed: " + throwable);
        }
        if (granted > 0) {
            log(PortalLog.INFO, TAG, "dropToShare granted " + granted + " uri(s) to " + targetPkg);
        }
    }

    private static void startActivityWithUser(Context context, Intent intent,
            Bundle options, android.os.UserHandle user) throws Throwable {
        if (user != null) {
            try {
                Method m = Context.class.getMethod("startActivityAsUser",
                        Intent.class, Bundle.class, android.os.UserHandle.class);
                m.invoke(context, intent, options, user);
                return;
            } catch (NoSuchMethodException ignored) {
            }
            try {
                Method m = Context.class.getMethod("startActivityAsUser",
                        Intent.class, android.os.UserHandle.class);
                m.invoke(context, intent, user);
                return;
            } catch (NoSuchMethodException ignored) {
            }
        }
        context.startActivity(intent, options);
    }

    private static Context resolveWmContext(Object wms) {
        Context cached = sSystemContext;
        if (cached != null) {
            return cached;
        }
        try {
            Object ctx = getField(wms, "mContext");
            if (ctx instanceof Context) {
                sSystemContext = (Context) ctx;
                return sSystemContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void notifyPortalState(int state, float x, float y) {
        if (sSystemContext == null) {
            return;
        }
        final Context context = sSystemContext;
        final String triggerPosition = sTriggerPosition;
        final boolean dualEdge = "both".equals(triggerPosition);
        final String activeEdge = dualEdge ? sActiveTriggerPosition : null;
        sNotifyExecutor.execute(() -> {
            try {
                // Send drag state to SystemUI Overlay only (no need to wake HyperPortal app)
                String[] actions = new String[] {
                        "com.github.leaf.hyperportal.ACTION_DRAG_STATE",
                        "com.github.leaf.hyperportal.DRAG_STATE_CHANGED"
                };

                for (String act : actions) {
                    try {
                        Intent b = new Intent(act);
                        b.setPackage("com.android.systemui");
                        b.putExtra("state", state);
                        b.putExtra("x", x);
                        b.putExtra("y", y);
                        b.putExtra("position", triggerPosition);
                        if (dualEdge) {
                            b.putExtra("active_edge", activeEdge == null ? "" : activeEdge);
                        }
                        b.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                        if (Build.VERSION.SDK_INT >= 29) {
                            b.addFlags(0x01000000); // Intent.FLAG_RECEIVER_INCLUDE_BACKGROUND
                        }
                        context.sendBroadcast(b);
                    } catch (Throwable t) {
                        // ignore per-target send failure
                    }
                }

                // The drag shadow lives in the source app process. Send the
                // same state globally so its Bridge receiver can morph the
                // system DragShadowBuilder at the hot zone.
                Intent shadowBroadcast = new Intent("com.dragshare.bridge.SHADOW_STATE");
                shadowBroadcast.putExtra("state", state);
                shadowBroadcast.putExtra("x", x);
                shadowBroadcast.putExtra("y", y);
                shadowBroadcast.putExtra("position", dualEdge && activeEdge != null ? activeEdge : triggerPosition);
                if (dualEdge) {
                    shadowBroadcast.putExtra("active_edge", activeEdge == null ? "" : activeEdge);
                }
                shadowBroadcast.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                if (Build.VERSION.SDK_INT >= 29) {
                    shadowBroadcast.addFlags(0x01000000);
                }
                // Only the privileged system process crosses users. The source
                // Bridge may live in an app-clone user rather than SystemUI's user.
                Method broadcast = Context.class.getMethod("sendBroadcastAsUser",
                        Intent.class, android.os.UserHandle.class);
                android.os.UserHandle all = (android.os.UserHandle)
                        android.os.UserHandle.class.getField("ALL").get(null);
                broadcast.invoke(context, shadowBroadcast, all);
            } catch (Throwable throwable) {
                if (true) {
                    log(PortalLog.WARN, TAG, "notifyPortalState failed: " + throwable);
                }
            }
        });
    }

    /**
     * 端到端自检：system_server 自己就是 uid 1000，用它去给第三方 App 授一个
     * SystemUI 暂存文件的读权限，正好复刻「SystemUI 在 android.uid.system 里的机型」
     * 那条失败链路。没有 hook 时框架会打
     * {@code For security reasons, the system cannot issue a Uri permission grant}；
     * 有 hook 时应打印 landed=true。
     *
     *   adb shell am broadcast -a com.github.leaf.hyperportal.GRANT_SELFTEST \
     *       --es target com.tencent.mm --es file <暂存文件名>
     */
    private static void runGrantSelfTest(Context context, String target, String fileName) {
        final String pkg = TextUtils.isEmpty(target) ? "com.tencent.mm" : target;
        final String name = TextUtils.isEmpty(fileName) ? "selftest.png" : fileName;
        Uri uri = Uri.parse("content://com.android.systemui.fileprovider/hyperportal_incoming/" + name);
        int targetUid = resolveTargetUid(pkg);
        String verdict = "landed=false";
        try {
            context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (targetUid >= 0) {
                boolean granted = context.checkUriPermission(uri, -1, targetUid,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED;
                verdict = "landed=" + granted;
            } else {
                verdict = "landed=unknown (uid not resolved for " + pkg + ")";
            }
        } catch (Throwable throwable) {
            verdict = "landed=false (" + throwable + ")";
        }
        log(PortalLog.INFO, TAG, "grant self-test " + verdict + " target=" + pkg + " uri=" + uri);
        PortalLog.println(PortalLog.INFO, "HyperPortalHotReload",
                "grant self-test " + verdict + " target=" + pkg);
        try {
            context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Throwable ignored) {
        }
    }

    /** Uses the same checked URI-grant path as AMS, with an explicit target user. */
    private static void grantPortalUriToUser(String pkg, Uri uri, int flags, int targetUserId)
            throws Exception {
        ClassLoader loader = sSystemClassLoader != null ? sSystemClassLoader : resolveSystemClassLoader();
        Class<?> services = Class.forName("com.android.server.LocalServices", false, loader);
        Class<?> grantsType = Class.forName("com.android.server.uri.UriGrantsManagerInternal", false, loader);
        Object grants = services.getMethod("getService", Class.class).invoke(null, grantsType);
        if (grants == null) throw new IllegalStateException("URI grants service unavailable");
        Intent data = new Intent().setData(uri).setFlags(flags);
        Method check = grantsType.getMethod("checkGrantUriPermissionFromIntent",
                Intent.class, int.class, String.class, int.class);
        Object needed = check.invoke(grants, data, android.os.Process.SYSTEM_UID, pkg, targetUserId);
        if (needed == null) return; // Target already holds access.
        for (Method method : grantsType.getMethods()) {
            if (method.getName().equals("grantUriPermissionUncheckedFromIntent")
                    && method.getParameterCount() == 2) {
                method.invoke(grants, needed, null);
                return;
            }
        }
        throw new NoSuchMethodException("grantUriPermissionUncheckedFromIntent");
    }

    private static void grantCloneStaging(Context context, Intent intent, int senderUid) {
        try {
            int systemUiUid = context.getPackageManager().getApplicationInfo("com.android.systemui", 0).uid;
            // This action accepts only the SystemUI relay, never a claimed UID.
            if (senderUid != systemUiUid) return;
            int uid = intent.getIntExtra("source_uid", -1);
            String pkg = intent.getStringExtra("package");
            if (uid < 0 || pkg == null || PortalUserRouting.userId(uid) == 0) return;
            String[] packages = context.getPackageManager().getPackagesForUid(uid);
            if (packages == null || !Arrays.asList(packages).contains(pkg)) return;
            long identity = android.os.Binder.clearCallingIdentity();
            try {
                grantPortalUriToUser(pkg,
                        Uri.parse("content://0@com.android.systemui.fileprovider/hyperportal_incoming/"),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
                        PortalUserRouting.userId(uid));
            } finally {
                android.os.Binder.restoreCallingIdentity(identity);
            }
            log(PortalLog.INFO, TAG, "Clone staging grant uid=" + uid + " package=" + pkg);
        } catch (Throwable failure) {
            log(PortalLog.WARN, TAG, "Clone staging grant failed", failure);
        }
    }

    public static void disposeSystemServer() {
        BroadcastReceiver receiver = sConfigReceiver;
        Context ctx = sConfigReceiverContext;
        sConfigReceiver = null;
        sConfigReceiverContext = null;
        sReceiverRegistered = false;
        if (receiver != null && ctx != null) {
            try {
                ctx.unregisterReceiver(receiver);
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isHyperPortalCaller(Context ctx, int uid) {
        if (uid == android.os.Process.SYSTEM_UID) {
            return true;
        }
        if (uid < 0 || ctx == null) {
            return false;
        }
        try {
            String[] pkgs = ctx.getPackageManager().getPackagesForUid(uid);
            if (pkgs != null) {
                for (String pkg : pkgs) {
                    if ("com.github.leaf.hyperportal".equals(pkg)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Object resolveWindowManagerService() {
        Object cached = sWms;
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object binder = sm.getMethod("getService", String.class).invoke(null, "window");
            if (binder != null) {
                // WindowManagerService is itself the Binder returned by ServiceManager.getService("window").
                if (binder.getClass().getName().endsWith("WindowManagerService")) {
                    sWms = binder;
                    return binder;
                }
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "resolveWindowManagerService failed", t);
        }
        return null;
    }

    private static String resolveForegroundPackage(Context ctx) {
        try {
            android.app.ActivityManager am = ctx.getSystemService(android.app.ActivityManager.class);
            if (am != null) {
                @SuppressWarnings("deprecation")
                List<android.app.ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
                if (tasks != null && !tasks.isEmpty() && tasks.get(0).topActivity != null) {
                    String pkg = tasks.get(0).topActivity.getPackageName();
                    if (pkg != null && !pkg.isEmpty() && !"com.github.leaf.hyperportal".equals(pkg)) {
                        return pkg;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void dispatchViewSnapshotRequest(Context ctx, String token, String fgPkg, int senderUid) {
        if (fgPkg == null || fgPkg.isEmpty()) {
            return;
        }
        try {
            Intent req = new Intent(ACTION_COLLECT_VIEW_SNAPSHOT)
                    .setPackage(fgPkg)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    .putExtra("session_token", token)
                    .putExtra("target_package", fgPkg);
            long identity = android.os.Binder.clearCallingIdentity();
            try {
                int userId = senderUid >= 0 ? PortalUserRouting.userId(senderUid) : 0;
                android.os.UserHandle handle = android.os.UserHandle.getUserHandleForUid(userId * 100000);
                try {
                    Method m = Context.class.getMethod(
                            "sendBroadcastAsUser", Intent.class, android.os.UserHandle.class);
                    m.invoke(ctx, req, handle);
                } catch (Throwable ignored) {
                    ctx.sendBroadcast(req);
                }
                log(PortalLog.INFO, TAG, "dispatched view snapshot request pkg=" + fgPkg + " token=" + token);
            } finally {
                android.os.Binder.restoreCallingIdentity(identity);
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "dispatchViewSnapshotRequest failed: " + t);
        }
    }

    private static void installNavGestureHook(ClassLoader classLoader) {
        if (sNavGestureHookInstalled) return;
        try {
            Class<?> ams = Class.forName(
                    "com.android.server.am.ActivityManagerService", false, classLoader);
            int hooked = 0;
            for (Method method : ams.getDeclaredMethods()) {
                String name = method.getName();
                if (!"startService".equals(name) && !"startServiceInPackage".equals(name)) {
                    continue;
                }
                if (method.getReturnType() != ComponentName.class) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                int intentIdx = -1;
                for (int i = 0; i < params.length; i++) {
                    if (params[i] == Intent.class) {
                        intentIdx = i;
                        break;
                    }
                }
                if (intentIdx < 0) {
                    continue;
                }
                final int finalIntentIdx = intentIdx;
                final String methodName = name;
                sXposed.hook(method)
                        .setId("ams-nav-" + name + "-" + params.length)
                        .intercept(chain -> onAmsStartService(chain, finalIntentIdx, methodName));
                hooked++;
            }
            if (hooked > 0) {
                sNavGestureHookInstalled = true;
                log(PortalLog.INFO, TAG, "nav gesture hook installed on AMS (" + hooked + " method(s))");
            } else {
                log(PortalLog.WARN, TAG, "nav gesture hook found no matching AMS methods");
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "installNavGestureHook failed: " + t);
        }
    }

    private static void installBackTapGestureHook(ClassLoader classLoader) {
        if (sBackTapGestureHookInstalled) return;
        try {
            Class<?> shortcutUtils = null;
            ClassLoader[] candidates = new ClassLoader[] {
                    classLoader,
                    ClassLoader.getSystemClassLoader(),
                    Thread.currentThread().getContextClassLoader()
            };
            for (ClassLoader candidate : candidates) {
                if (candidate == null) continue;
                try {
                    shortcutUtils = Class.forName(
                            "com.miui.server.input.util.ShortCutActionsUtils", false, candidate);
                    break;
                } catch (ClassNotFoundException ignored) {
                }
            }
            if (shortcutUtils == null) {
                log(PortalLog.INFO, TAG, "back tap gesture hook skipped: ShortCutActionsUtils not found");
                return;
            }
            Method target5 = null;
            Method target4 = null;
            for (Method method : shortcutUtils.getDeclaredMethods()) {
                if (!"triggerFunction".equals(method.getName())
                        || method.getReturnType() != boolean.class) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 5
                        && params[0] == String.class
                        && params[1] == String.class
                        && params[2] == Bundle.class
                        && params[3] == boolean.class
                        && params[4] == String.class) {
                    target5 = method;
                } else if (params.length == 4
                        && params[0] == String.class
                        && params[1] == String.class
                        && params[2] == Bundle.class
                        && params[3] == boolean.class) {
                    target4 = method;
                }
            }
            Method target = (target5 != null) ? target5 : target4;
            if (target == null) {
                log(PortalLog.WARN, TAG, "back tap gesture hook found no matching triggerFunction overload");
                return;
            }
            sXposed.hook(target)
                    .setId("shortcut-backtap-triggerFunction-" + target.getParameterCount())
                    .intercept(PortalSystemModule::onShortCutTriggerFunction);
            sBackTapGestureHookInstalled = true;
            log(PortalLog.INFO, TAG, "back tap gesture hook installed on " + target);
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "installBackTapGestureHook failed: " + t);
        }
    }

    private static Object onShortCutTriggerFunction(XposedInterface.Chain chain) throws Throwable {
        if (!sScreenRecBackDoubleTap && !sScreenRecBackTripleTap) {
            return chain.proceed();
        }
        Object arg0 = chain.getArg(0);
        Object arg1 = chain.getArg(1);
        String function = (arg0 instanceof String) ? (String) arg0 : null;
        String action = (arg1 instanceof String) ? (String) arg1 : null;
        if (!BackTapGesturePolicy.shouldIntercept(
                function, action, sScreenRecBackDoubleTap, sScreenRecBackTripleTap)) {
            return chain.proceed();
        }

        Object thisObj = chain.getThisObject();
        if (Boolean.FALSE.equals(getFieldOrNull(thisObj, "mIsSystemReady"))) {
            return chain.proceed();
        }
        if (Boolean.TRUE.equals(getFieldOrNull(thisObj, "mIsKidMode"))) {
            return chain.proceed();
        }

        Object rawCtx = getFieldOrNull(thisObj, "mContext");
        Context ctx = (rawCtx instanceof Context) ? (Context) rawCtx : sSystemContext;
        if (ctx == null) {
            return chain.proceed();
        }

        android.app.KeyguardManager km = ctx.getSystemService(android.app.KeyguardManager.class);
        if (km != null && km.isKeyguardLocked()) {
            return chain.proceed();
        }
        android.os.PowerManager pm = ctx.getSystemService(android.os.PowerManager.class);
        if (pm != null && !pm.isInteractive()) {
            return chain.proceed();
        }

        int userId = 0;
        Object rawUserId = getFieldOrNull(thisObj, "mCurrentUserId");
        if (rawUserId instanceof Integer) {
            userId = (Integer) rawUserId;
        } else {
            Object wms = resolveWindowManagerService();
            Object wmsUserId = getFieldOrNull(wms, "mCurrentUserId");
            if (wmsUserId instanceof Integer) {
                userId = (Integer) wmsUserId;
            }
        }

        long now = android.os.SystemClock.uptimeMillis();
        if (!BackTapGesturePolicy.isDebounced(now, sLastBackTapScreenRecTriggerMs, BACK_TAP_DEBOUNCE_MS)) {
            sLastBackTapScreenRecTriggerMs = now;
            final int targetUserId = userId;
            log(PortalLog.INFO, TAG, "intercepted back tap action=" + action
                    + " origFunction=" + function + " user=" + targetUserId);
            sScreenRecExecutor.execute(() -> triggerScreenRecFromNavGesture(ctx, targetUserId));
        }
        return Boolean.TRUE;
    }

    private static Object onAmsStartService(XposedInterface.Chain chain,
                                            int intentIdx,
                                            String methodName) throws Throwable {
        if (!sScreenRecNavLongPress && !sScreenRecNavDoubleClick) {
            return chain.proceed();
        }
        Object rawIntent = chain.getArg(intentIdx);
        if (!(rawIntent instanceof Intent)) {
            return chain.proceed();
        }
        Intent intent = (Intent) rawIntent;
        ComponentName cmp = intent.getComponent();
        if (cmp == null
                || !XIAOAI_PACKAGE.equals(cmp.getPackageName())
                || !XIAOAI_VOICE_SERVICE.equals(cmp.getClassName())) {
            return chain.proceed();
        }

        String triggerType = intent.getStringExtra("triggerType");
        String startFrom = intent.getStringExtra("voice_assist_start_from_key");
        boolean isLongPress = "NavLongPress".equals(triggerType)
                || (startFrom != null && startFrom.contains("long_press_full"));
        boolean isDoubleClick = "NavDoubleClick".equals(triggerType)
                || (startFrom != null && startFrom.contains("double_click_full"));
        if (!isLongPress && !isDoubleClick) {
            return chain.proceed();
        }
        if (isLongPress && !sScreenRecNavLongPress) {
            return chain.proceed();
        }
        if (isDoubleClick && !sScreenRecNavDoubleClick) {
            return chain.proceed();
        }

        Object rawCtx = getField(chain.getThisObject(), "mContext");
        Context ctx = (rawCtx instanceof Context) ? (Context) rawCtx : sSystemContext;
        if (ctx == null) {
            return chain.proceed();
        }

        int callingUid = android.os.Binder.getCallingUid();
        boolean fromHome = false;
        try {
            String[] pkgs = ctx.getPackageManager().getPackagesForUid(callingUid);
            if (pkgs != null) {
                for (String pkg : pkgs) {
                    if (MIUI_HOME_PACKAGE.equals(pkg)) {
                        fromHome = true;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (!fromHome && "startServiceInPackage".equals(methodName)) {
            Object[] args = chain.getArgs().toArray();
            for (Object arg : args) {
                if (MIUI_HOME_PACKAGE.equals(arg)) {
                    fromHome = true;
                    break;
                }
            }
        }
        if (!fromHome) {
            return chain.proceed();
        }

        String fnKey = intent.getStringExtra("voice_assist_function_key");
        if (fnKey != null && (fnKey.endsWith("_up") || fnKey.endsWith("_cancel"))) {
            return new ComponentName("com.github.leaf.hyperportal", SCREENREC_ACTIVITY_CLASS);
        }

        long now = android.os.SystemClock.uptimeMillis();
        if (now - sLastNavScreenRecTriggerMs >= 450L) {
            sLastNavScreenRecTriggerMs = now;
            final int userId = PortalUserRouting.userId(callingUid);
            log(PortalLog.INFO, TAG, "intercepted nav gesture triggerType=" + triggerType
                    + " startFrom=" + startFrom + " fnKey=" + fnKey + " user=" + userId);
            sScreenRecExecutor.execute(() -> triggerScreenRecFromNavGesture(ctx, userId));
        }
        return new ComponentName("com.github.leaf.hyperportal", SCREENREC_ACTIVITY_CLASS);
    }

    private static void triggerScreenRecFromNavGesture(Context ctx, int userId) {
        String token = java.util.UUID.randomUUID().toString();
        Uri providerUri = Uri.parse("content://com.github.leaf.hyperportal.files");
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            ctx.getContentResolver().call(providerUri, PROVIDER_METHOD_PREPARE_CAPTURE, token, null);
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "prepareScreenCapture failed: " + t);
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
        handleScreenRecCapture(ctx, token, userId * 100000);
    }

    private static void handleScreenRecCapture(Context ctx, String token, int senderUid) {
        Uri providerUri = Uri.parse("content://com.github.leaf.hyperportal.files");
        android.hardware.HardwareBuffer hwBuf = null;
        try {
            // Fire Flyme-style lightweight View-tree snapshot in parallel with screen capture.
            String fgPkg = resolveForegroundPackage(ctx);
            dispatchViewSnapshotRequest(ctx, token, fgPkg, senderUid);

            Object wms = resolveWindowManagerService();
            if (wms == null) {
                deliverScreenRecError(ctx, providerUri, token, "error", "系统窗口服务暂不可用");
                return;
            }
            ClassLoader cl = wms.getClass().getClassLoader();
            Class<?> captureArgsCls = Class.forName(
                    "android.window.ScreenCaptureInternal$CaptureArgs", false, cl);
            Class<?> builderCls = Class.forName(
                    "android.window.ScreenCaptureInternal$CaptureArgs$Builder", false, cl);
            Class<?> scCls = Class.forName("android.window.ScreenCaptureInternal", false, cl);
            Class<?> listenerCls = Class.forName(
                    "android.window.ScreenCaptureInternal$ScreenCaptureListener", false, cl);

            Object builder = builderCls.getConstructor().newInstance();
            tryExcludeStatusBarLayer(wms, builderCls, builder);
            Object captureArgs = builderCls.getMethod("build").invoke(builder);
            Object syncListener = scCls.getMethod("createSyncCaptureListener").invoke(null);

            Method captureDisplay = wms.getClass().getMethod(
                    "captureDisplay", int.class, captureArgsCls, listenerCls);
            captureDisplay.invoke(wms, android.view.Display.DEFAULT_DISPLAY, captureArgs, syncListener);

            Object shotBuf = syncListener.getClass().getMethod("getBuffer").invoke(syncListener);
            if (shotBuf == null) {
                deliverScreenRecError(ctx, providerUri, token, "error", "未能截取当前屏幕");
                return;
            }
            boolean secure = false;
            try {
                Object secureObj = shotBuf.getClass().getMethod("containsSecureLayers").invoke(shotBuf);
                secure = Boolean.TRUE.equals(secureObj);
            } catch (Throwable ignored) {
            }
            Object rawHb = shotBuf.getClass().getMethod("getHardwareBuffer").invoke(shotBuf);
            if (rawHb instanceof android.hardware.HardwareBuffer) {
                hwBuf = (android.hardware.HardwareBuffer) rawHb;
            }
            if (secure) {
                deliverScreenRecError(ctx, providerUri, token, "secure_blocked",
                        "当前页面受安全保护，不支持全屏识别");
                return;
            }

            Bundle payload = new Bundle();
            payload.putString("capture_status", "ok");
            if (hwBuf != null) {
                payload.putParcelable("hardware_buffer", hwBuf);
            }
            int csId = android.graphics.ColorSpace.Named.SRGB.ordinal();
            try {
                Object csObj = shotBuf.getClass().getMethod("getColorSpace").invoke(shotBuf);
                if (csObj instanceof android.graphics.ColorSpace) {
                    csId = ((android.graphics.ColorSpace) csObj).getId();
                }
            } catch (Throwable ignored) {
            }
            payload.putInt("color_space_id", csId);
            byte[] wpBytes = getWallpaperJpegBytes();
            if (wpBytes != null && wpBytes.length > 0) {
                payload.putByteArray("blur_wallpaper_bytes", wpBytes);
            }

            Bundle reply = null;
            long identity = android.os.Binder.clearCallingIdentity();
            try {
                reply = ctx.getContentResolver().call(
                        providerUri, "deliverScreenCapture", token, payload);
            } finally {
                android.os.Binder.restoreCallingIdentity(identity);
            }
            boolean accepted = reply != null && reply.getBoolean("accepted", false);
            if (!accepted && reply != null && reply.getBoolean("need_file_fallback", false)) {
                accepted = deliverScreenRecFileFallback(ctx, providerUri, token, shotBuf);
            }
            if (accepted) {
                launchScreenRecActivity(ctx, token, senderUid);
            } else {
                log(PortalLog.WARN, TAG, "deliverScreenCapture not accepted for token=" + token);
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "handleScreenRecCapture failed", t);
            deliverScreenRecError(ctx, providerUri, token, "error", "全屏截图失败：" + t.getMessage());
        } finally {
            if (hwBuf != null) {
                try {
                    hwBuf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean deliverScreenRecFileFallback(Context ctx, Uri providerUri,
                                                        String token, Object shotBuf) {
        Bitmap bmp = null;
        try {
            Object bmpObj = shotBuf.getClass().getMethod("asBitmap").invoke(shotBuf);
            if (!(bmpObj instanceof Bitmap)) {
                deliverScreenRecError(ctx, providerUri, token, "error", "截图格式转换失败");
                return false;
            }
            bmp = (Bitmap) bmpObj;
            Uri fileUri = Uri.parse("content://com.github.leaf.hyperportal.files/screenrec_capture/" + token);
            long identity = android.os.Binder.clearCallingIdentity();
            try {
                try (java.io.OutputStream out = ctx.getContentResolver().openOutputStream(fileUri, "w")) {
                    if (out == null || !bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        deliverScreenRecError(ctx, providerUri, token, "error", "写入临时截图失败");
                        return false;
                    }
                    out.flush();
                }
                Bundle fallbackPayload = new Bundle();
                fallbackPayload.putString("capture_status", "ok");
                fallbackPayload.putString("file_fallback_path", token);
                Bundle reply = ctx.getContentResolver().call(
                        providerUri, "deliverScreenCapture", token, fallbackPayload);
                return reply != null && reply.getBoolean("accepted", false);
            } finally {
                android.os.Binder.restoreCallingIdentity(identity);
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "deliverScreenRecFileFallback failed", t);
            deliverScreenRecError(ctx, providerUri, token, "error", "临时截图回传失败");
            return false;
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    private static void deliverScreenRecError(Context ctx, Uri providerUri,
                                              String token, String status, String message) {
        try {
            Bundle err = new Bundle();
            err.putString("capture_status", status);
            err.putString("capture_error_msg", message);
            long identity = android.os.Binder.clearCallingIdentity();
            try {
                ctx.getContentResolver().call(providerUri, "deliverScreenCapture", token, err);
            } finally {
                android.os.Binder.restoreCallingIdentity(identity);
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "deliverScreenRecError failed: " + t);
        }
    }

    private static void launchScreenRecActivity(Context ctx, String token, int senderUid) {
        Intent launch = new Intent()
                .setComponent(new ComponentName("com.github.leaf.hyperportal", SCREENREC_ACTIVITY_CLASS))
                .putExtra("session_token", token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            int userId = senderUid >= 0 ? PortalUserRouting.userId(senderUid) : 0;
            android.os.UserHandle handle = android.os.UserHandle.getUserHandleForUid(
                    userId * 100000);
            try {
                Method m = Context.class.getMethod(
                        "startActivityAsUser", Intent.class, android.os.UserHandle.class);
                m.invoke(ctx, launch, handle);
            } catch (Throwable ignored) {
                ctx.startActivity(launch);
            }
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "launchScreenRecActivity failed", t);
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
    }

    private static void ensureConfigReceiver(Context ctx) {
        if (sReceiverRegistered || ctx == null) return;
        try {
            IntentFilter filter = new IntentFilter("com.github.leaf.hyperportal.ACTION_CONFIG_CHANGED");
            filter.addAction(ACTION_GRANT_SELFTEST);
            filter.addAction("com.github.leaf.hyperportal.GRANT_CLONE_STAGING");
            filter.addAction(ACTION_CAPTURE_SCREEN_FOR_RECOGNITION);
            filter.addAction(ACTION_LAUNCH_XIAOAI_SCREEN_TRANSLATE);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent != null && ACTION_CAPTURE_SCREEN_FOR_RECOGNITION.equals(intent.getAction())) {
                        final int senderUid = getSentFromUid();
                        if (!isHyperPortalCaller(context, senderUid)) {
                            log(PortalLog.WARN, TAG, "reject screenrec capture from uid=" + senderUid);
                            return;
                        }
                        final String token = intent.getStringExtra("session_token");
                        if (token == null || token.isEmpty()) {
                            return;
                        }
                        log(PortalLog.INFO, TAG, "screenrec capture request uid=" + senderUid + " token=" + token);
                        sScreenRecExecutor.execute(() -> handleScreenRecCapture(context, token, senderUid));
                        return;
                    }
                    if (intent != null && ACTION_LAUNCH_XIAOAI_SCREEN_TRANSLATE.equals(intent.getAction())) {
                        final int senderUid = getSentFromUid();
                        if (!isHyperPortalCaller(context, senderUid)) {
                            log(PortalLog.WARN, TAG, "reject xiaoai screen translate from uid=" + senderUid);
                            return;
                        }
                        boolean dispatched = dispatchXiaoAiScreenTranslate(context, senderUid);
                        if (dispatched && isOrderedBroadcast()) {
                            setResultCode(android.app.Activity.RESULT_OK);
                        }
                        return;
                    }
                    if (intent != null && "com.github.leaf.hyperportal.GRANT_CLONE_STAGING".equals(intent.getAction())) {
                        final int senderUid = getSentFromUid();
                        sNotifyExecutor.execute(() -> grantCloneStaging(context, intent, senderUid));
                        return;
                    }
                    if (intent != null && ACTION_GRANT_SELFTEST.equals(intent.getAction())) {
                        runGrantSelfTest(context, intent.getStringExtra("target"),
                                intent.getStringExtra("file"));
                        return;
                    }
                    if (intent != null) {
                        if (intent.hasExtra(PortalLog.KEY_LOG_LEVEL)) {
                            synchronized (sLogLevelLock) {
                                sLogLevelConfigReceived = true;
                                PortalLog.setLevel(intent.getIntExtra(
                                        PortalLog.KEY_LOG_LEVEL, PortalLog.DEFAULT_LEVEL));
                            }
                        }
                        String pos = intent.getStringExtra("trigger_position");
                        if (pos != null) {
                            if (!pos.equals(sTriggerPosition)) {
                                sActiveTriggerPosition = null;
                                sDualEdgeTrigger.reset();
                            }
                            sTriggerPosition = pos;
                            log(PortalLog.INFO, TAG, "trigger position updated: " + sTriggerPosition);
                        }
                        int pct = intent.getIntExtra("trigger_threshold", -1);
                        if (pct >= 50 && pct <= 95) {
                            sTriggerThreshold = pct / 100.0f;
                            log(PortalLog.INFO, TAG, "trigger threshold updated: " + sTriggerThreshold);
                        } else {
                            queryConfigAsync(context);
                        }
                        if (intent.hasExtra("same_window_guard")) {
                            sSameWindowGuard = intent.getBooleanExtra("same_window_guard", true);
                            log(PortalLog.INFO, TAG, "same-window guard updated: " + sSameWindowGuard);
                        }
                        if (intent.hasExtra("coloros_consume_anim")) {
                            sColorosConsumeAnim = intent.getBooleanExtra("coloros_consume_anim", true);
                            log(PortalLog.INFO, TAG, "coloros consume anim updated: " + sColorosConsumeAnim);
                        }
                        if (intent.hasExtra("screenrec_nav_long_press")) {
                            sScreenRecNavLongPress = intent.getBooleanExtra("screenrec_nav_long_press", false);
                            log(PortalLog.INFO, TAG, "screenrec nav long press updated: " + sScreenRecNavLongPress);
                        }
                        if (intent.hasExtra("screenrec_nav_double_click")) {
                            sScreenRecNavDoubleClick = intent.getBooleanExtra("screenrec_nav_double_click", false);
                            log(PortalLog.INFO, TAG, "screenrec nav double click updated: " + sScreenRecNavDoubleClick);
                        }
                        if (intent.hasExtra("screenrec_back_double_tap")) {
                            sScreenRecBackDoubleTap = intent.getBooleanExtra("screenrec_back_double_tap", false);
                            log(PortalLog.INFO, TAG, "screenrec back double tap updated: " + sScreenRecBackDoubleTap);
                        }
                        if (intent.hasExtra("screenrec_back_triple_tap")) {
                            sScreenRecBackTripleTap = intent.getBooleanExtra("screenrec_back_triple_tap", false);
                            log(PortalLog.INFO, TAG, "screenrec back triple tap updated: " + sScreenRecBackTripleTap);
                        }
                    }
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, filter);
            }
            sConfigReceiver = receiver;
            sConfigReceiverContext = ctx;
            sReceiverRegistered = true;
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "ensureConfigReceiver failed: " + t);
        }
    }

    private static boolean dispatchXiaoAiScreenTranslate(Context ctx, int senderUid) {
        if (ctx == null) return false;
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            Intent target = new Intent(XIAOAI_ACTION_TRANSLATION);
            target.setComponent(new ComponentName(XIAOAI_PACKAGE, XIAOAI_TRANSLATION_RECEIVER));
            target.putExtra("type", "screen");
            target.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES | Intent.FLAG_RECEIVER_FOREGROUND);
            List<android.content.pm.ResolveInfo> receivers =
                    ctx.getPackageManager().queryBroadcastReceivers(target, 0);
            if (receivers == null || receivers.isEmpty()) {
                log(PortalLog.WARN, TAG, "XiaoAi TranslationReceiver not resolved");
                return false;
            }
            try {
                android.os.UserHandle user = android.os.UserHandle.getUserHandleForUid(senderUid);
                Method sendAsUser = Context.class.getMethod(
                        "sendBroadcastAsUser", Intent.class, android.os.UserHandle.class);
                sendAsUser.invoke(ctx, target, user);
            } catch (Throwable reflectErr) {
                log(PortalLog.WARN, TAG, "sendBroadcastAsUser failed, using sendBroadcast: " + reflectErr);
                ctx.sendBroadcast(target);
            }
            log(PortalLog.INFO, TAG, "dispatched XiaoAi screen translation uid=" + senderUid);
            return true;
        } catch (Throwable t) {
            log(PortalLog.WARN, TAG, "dispatchXiaoAiScreenTranslate failed: " + t);
            return false;
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
    }

    private static void queryConfigAsync(Context ctx) {
        if (ctx == null) return;
        sNotifyExecutor.execute(() -> {
            try {
                Bundle res = null;
                try (android.database.Cursor c = ctx.getContentResolver().query(
                        Uri.parse("content://com.android.systemui.fileprovider/hyperportal_incoming/__config__"),
                        null, null, null, null)) {
                    if (c != null) {
                        res = c.getExtras();
                    }
                } catch (Throwable ignored) {
                }
                boolean configReady = res != null && res.getBoolean("config_ready", false);
                if (!configReady) {
                    Uri uri = Uri.parse("content://com.github.leaf.hyperportal.files");
                    Bundle appConfig = ctx.getContentResolver().call(uri, "getConfig", null, null);
                    if (appConfig != null && !appConfig.isEmpty()) {
                        res = appConfig;
                        configReady = true;
                    }
                }
                if (res != null && configReady) {
                    synchronized (sLogLevelLock) {
                        // A live broadcast wins over a provider cache that may still be saving it.
                        if (!sLogLevelConfigReceived && res.containsKey(PortalLog.KEY_LOG_LEVEL)) {
                            PortalLog.setLevel(res.getInt(PortalLog.KEY_LOG_LEVEL, PortalLog.DEFAULT_LEVEL));
                        }
                    }
                    String pos = res.getString("trigger_position");
                    if (pos != null) {
                        if (!pos.equals(sTriggerPosition)) {
                            sActiveTriggerPosition = null;
                            sDualEdgeTrigger.reset();
                        }
                        sTriggerPosition = pos;
                        log(PortalLog.INFO, TAG, "trigger position queried: " + sTriggerPosition);
                    }
                    int pct = res.getInt("trigger_threshold", 76);
                    if (pct >= 50 && pct <= 95) {
                        sTriggerThreshold = pct / 100.0f;
                        log(PortalLog.INFO, TAG, "trigger threshold queried: " + sTriggerThreshold);
                    }
                    sSameWindowGuard = res.getBoolean("same_window_guard", sSameWindowGuard);
                    log(PortalLog.INFO, TAG, "same-window guard queried: " + sSameWindowGuard);
                    sColorosConsumeAnim = res.getBoolean("coloros_consume_anim", sColorosConsumeAnim);
                    log(PortalLog.INFO, TAG, "coloros consume anim queried: " + sColorosConsumeAnim);
                    sScreenRecNavLongPress = res.getBoolean("screenrec_nav_long_press", sScreenRecNavLongPress);
                    sScreenRecNavDoubleClick = res.getBoolean("screenrec_nav_double_click", sScreenRecNavDoubleClick);
                    sScreenRecBackDoubleTap = res.getBoolean("screenrec_back_double_tap", sScreenRecBackDoubleTap);
                    sScreenRecBackTripleTap = res.getBoolean("screenrec_back_triple_tap", sScreenRecBackTripleTap);
                    log(PortalLog.INFO, TAG, "screenrec gestures queried: navLong="
                            + sScreenRecNavLongPress + " navDouble=" + sScreenRecNavDoubleClick
                            + " backDouble=" + sScreenRecBackDoubleTap
                            + " backTriple=" + sScreenRecBackTripleTap);
                    broadcastConfigSnapshot(ctx);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Pushes the authoritative snapshot to the source-app bridge and to
     * SystemUI. Cheap, background-executor only, and safe to repeat: consumers
     * treat it as "the value system_server last read successfully".
     */
    private static void broadcastConfigSnapshot(Context ctx) {
        if (ctx == null) return;
        try {
            Intent intent = new Intent(ACTION_CONFIG_SNAPSHOT);
            intent.putExtra("from_system_server", true);
            intent.putExtra(PortalLog.KEY_LOG_LEVEL, PortalLog.getLevel());
            intent.putExtra("trigger_position", sTriggerPosition);
            intent.putExtra("trigger_threshold", Math.round(sTriggerThreshold * 100));
            intent.putExtra("same_window_guard", sSameWindowGuard);
            intent.putExtra("coloros_consume_anim", sColorosConsumeAnim);
            intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            if (Build.VERSION.SDK_INT >= 29) {
                intent.addFlags(0x01000000); // FLAG_RECEIVER_INCLUDE_BACKGROUND
            }
            Method broadcast = Context.class.getMethod("sendBroadcastAsUser",
                    Intent.class, android.os.UserHandle.class);
            android.os.UserHandle all = (android.os.UserHandle)
                    android.os.UserHandle.class.getField("ALL").get(null);
            broadcast.invoke(ctx, intent, all);
            log(PortalLog.INFO, TAG, "config snapshot pushed pos=" + sTriggerPosition
                    + " threshold=" + Math.round(sTriggerThreshold * 100));
        } catch (Throwable throwable) {
            log(PortalLog.WARN, TAG, "config snapshot push failed: " + throwable);
        }
    }

    private static int dp(int value) {
        return Math.round(value * android.content.res.Resources.getSystem().getDisplayMetrics().density);
    }

    private static int readSystemDimenPx(android.content.res.Resources res, String name) {
        if (res == null) return 0;
        try {
            int id = res.getIdentifier(name, "dimen", "android");
            return id > 0 ? Math.max(0, res.getDimensionPixelSize(id)) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * Resolves physical display corner radii [tl, tr, br, bl] in pixels for the
     * active display size, preferring Android 12+ Display.getRoundedCorner() and
     * falling back to framework rounded_corner_radius* dimens.
     */
    private static float[] resolveScreenCornerRadii(int width, int height) {
        Context context = sSystemContext != null ? sSystemContext : obtainSystemContext();
        int displayId = android.view.Display.DEFAULT_DISPLAY;
        android.view.Display display = null;
        if (context != null) {
            try {
                android.hardware.display.DisplayManager dm =
                        context.getSystemService(android.hardware.display.DisplayManager.class);
                if (dm != null) {
                    display = dm.getDisplay(displayId);
                    if (display != null) {
                        displayId = display.getDisplayId();
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        float[] cached = sCachedCornerRadii;
        if (cached != null
                && sCachedCornerDisplayId == displayId
                && sCachedCornerWidth == width
                && sCachedCornerHeight == height) {
            return cached;
        }

        float tl = 0f, tr = 0f, br = 0f, bl = 0f;
        if (Build.VERSION.SDK_INT >= 31 && display != null) {
            try {
                android.view.RoundedCorner cTl = display.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT);
                android.view.RoundedCorner cTr = display.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_RIGHT);
                android.view.RoundedCorner cBr = display.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_RIGHT);
                android.view.RoundedCorner cBl = display.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT);
                if (cTl != null) tl = Math.max(0, cTl.getRadius());
                if (cTr != null) tr = Math.max(0, cTr.getRadius());
                if (cBr != null) br = Math.max(0, cBr.getRadius());
                if (cBl != null) bl = Math.max(0, cBl.getRadius());
            } catch (Throwable ignored) {
            }
        }

        if (tl <= 0f && tr <= 0f && br <= 0f && bl <= 0f) {
            android.content.res.Resources res = context != null
                    ? context.getResources()
                    : android.content.res.Resources.getSystem();
            int base = readSystemDimenPx(res, "rounded_corner_radius");
            int top = readSystemDimenPx(res, "rounded_corner_radius_top");
            int bottom = readSystemDimenPx(res, "rounded_corner_radius_bottom");
            float topR = top > 0 ? top : base;
            float bottomR = bottom > 0 ? bottom : base;
            tl = topR;
            tr = topR;
            br = bottomR;
            bl = bottomR;
        }

        float[] resolved = new float[]{tl, tr, br, bl};
        sCachedCornerDisplayId = displayId;
        sCachedCornerWidth = width;
        sCachedCornerHeight = height;
        sCachedCornerRadii = resolved;
        return resolved;
    }

    private static void applyTaskProgress(float progress) {
        if (!sTiltAllowed) {
            // Overlay-hosted drag (transfer dock / shelf): never touch the task that
            // happens to be behind the panel.
            return;
        }
        SurfaceControl surface = sTaskSurface;
        if (surface == null || !surface.isValid()) {
            return;
        }

        int width = android.content.res.Resources.getSystem().getDisplayMetrics().widthPixels;
        int height = android.content.res.Resources.getSystem().getDisplayMetrics().heightPixels;

        boolean logNow = Math.abs(progress - sLastLogged) >= 0.25f
                || (progress == 0f && sLastLogged > 0f)
                || (progress == 1f && sLastLogged < 1f);
        if (logNow) {
            sLastLogged = progress;
        }

        SurfaceControl.Transaction transaction = new SurfaceControl.Transaction();

        // 1. Fully reset to 2D normal state when progress reaches 0
        if (progress <= 0.001f) {
            transaction.setScale(surface, 1.0f, 1.0f);
            transaction.setPosition(surface, 0f, 0f);
            transaction.setCrop(surface, null);
            if (sWallpaperSurface != null && sWallpaperSurface.isValid()) {
                transaction.setVisibility(sWallpaperSurface, false);
                transaction.setAlpha(sWallpaperSurface, 0f);
            }
            try {
                Method setCorner = SurfaceControl.Transaction.class.getMethod(
                        "setCornerRadius", SurfaceControl.class, float.class);
                setCorner.invoke(transaction, surface, 0f);
            } catch (Throwable ignored) {
            }
            try {
                Method rotation = SurfaceControl.Transaction.class.getMethod(
                        "setSurfaceRotation", SurfaceControl.class,
                        float[].class, float[].class, float[].class, float.class, float.class);
                // Zero degrees and zero layer offsets explicitly disables rotate state in SurfaceFlinger
                rotation.invoke(transaction, surface,
                        new float[]{0f, 0f, 0f},
                        new float[]{0f, 0f},
                        new float[]{0f, 0f, 0f},
                        30.0f, 5500.0f);
            } catch (Throwable ignored) {
            }
            try {
                Method forceCorner = SurfaceControl.Transaction.class.getMethod(
                        "setForceWindowCorner", SurfaceControl.class, boolean.class);
                forceCorner.invoke(transaction, surface, false);
            } catch (Throwable ignored) {
            }
            if (sTask != null) {
                try {
                    Class<?> callback = Class.forName("miui.app.IHwuiCornerRadiiCallback");
                    Method update = sTask.getClass().getDeclaredMethod(
                            "updateMiWindowCornerRadii", float[].class, callback);
                    update.setAccessible(true);
                    update.invoke(sTask, new float[]{0, 0, 0, 0, 0, 0, 0, 0}, null);
                } catch (Throwable ignored) {
                }
            }
            transaction.apply();
            if (logNow) {
                log(PortalLog.INFO, TAG, "restored normal task 2D progress=0");
            }
            return;
        }

        // Wallpaper background: instantly visible with alpha 1.0f (no fade-in)
        if (sWallpaperSurface == null || !sWallpaperSurface.isValid()) {
            prepareWallpaperSurface(sTask);
        }
        if (sWallpaperSurface != null && sWallpaperSurface.isValid()) {
            transaction.setVisibility(sWallpaperSurface, true);
            transaction.setAlpha(sWallpaperSurface, 1.0f);
            setRelativeLayer(transaction, sWallpaperSurface, surface, -1);
        }

        // 2. 2D scale and position:
        // Subtle 5% scale down, floating like a card
        float scale = 1.0f - 0.05f * progress;
        boolean isRight = "right".equals(sTriggerPosition)
                || ("both".equals(sTriggerPosition) && "right".equals(sActiveTriggerPosition));
        boolean isLeft = "both".equals(sTriggerPosition) && "left".equals(sActiveTriggerPosition);
        boolean isSide = isRight || isLeft;
        float x;
        float y;
        if (isSide) {
            // Scale is anchored at the task surface origin. Center the shrunken
            // task horizontally as well as vertically before applying the small
            // edge-specific offset, so left and right triggers keep matching bounds.
            x = (width - width * scale) / 2.0f
                    + (isLeft ? dp(14) : -dp(14)) * progress;
            y = (height - height * scale) / 2.0f;
        } else {
            x = (width - width * scale) / 2.0f;
            y = dp(14) * progress;
        }

        transaction.setScale(surface, scale, scale);
        transaction.setPosition(surface, x, y);

        // Crucial: setCrop ensures the layer snapshot has non-zero geometry bounds,
        // preventing child layers from copying (0,0,0,0) bounds and turning black!
        transaction.setCrop(surface, new Rect(0, 0, width, height));

        // 3. 3D perspective tilt:
        // - bottom trigger: Pitch angle (-12.5 deg), pivot at screen top axis {0f, -height / 2.0f}
        // - right trigger: Yaw angle (+12.5 deg), pivot at screen left axis {-width / 2.0f, 0f}
        boolean rotationApplied = false;
        try {
            float[] rotDegrees;
            float[] centerOffsets;
            if (isSide) {
                float yawRad = (float) Math.toRadians((isLeft ? -12.5f : 12.5f) * progress);
                rotDegrees = new float[]{0f, yawRad, 0f};
                centerOffsets = new float[]{(isLeft ? width / 2.0f : -width / 2.0f), 0f};
            } else {
                float pitchRad = (float) Math.toRadians(-12.5f * progress);
                rotDegrees = new float[]{pitchRad, 0f, 0f};
                centerOffsets = new float[]{0f, -height / 2.0f};
            }
            float[] layerOffsets = new float[]{0f, 0f, 0f};
            float camDegree = 30.0f;
            float spaceDepth = 5500.0f;

            Method rotation = SurfaceControl.Transaction.class.getMethod(
                "setSurfaceRotation", SurfaceControl.class,
                float[].class, float[].class, float[].class, float.class, float.class);
            rotation.invoke(transaction, surface, rotDegrees, centerOffsets, layerOffsets,
                camDegree, spaceDepth);
            rotationApplied = true;
        } catch (Throwable throwable) {
            Throwable cause = throwable instanceof java.lang.reflect.InvocationTargetException
                ? ((java.lang.reflect.InvocationTargetException) throwable).getTargetException()
                : throwable;
            if (true) {
                log(PortalLog.WARN, TAG, "setSurfaceRotation failed: " + cause);
            }
        }

        // Fallback 2D matrix if setSurfaceRotation is unavailable
        if (!rotationApplied) {
            try {
                Matrix matrix = new Matrix();
                matrix.postScale(scale, scale);
                Method setMatrix = SurfaceControl.Transaction.class.getMethod(
                    "setMatrix", SurfaceControl.class, Matrix.class, float[].class);
                setMatrix.invoke(transaction, surface, matrix, new float[9]);
            } catch (Throwable ignored) {
            }
        }

        // 4. Physical screen rounded corners resolved from Display.getRoundedCorner()
        // (with framework rounded_corner_radius* dimen fallback).
        // Crucial: NO gradual 0 -> R transition! The instant tilt is triggered,
        // it must immediately be the full physical screen rounded corners.
        float[] cornerRadii = resolveScreenCornerRadii(width, height);
        float tl = cornerRadii[0];
        float tr = cornerRadii[1];
        float br = cornerRadii[2];
        float bl = cornerRadii[3];
        float screenCornerRadius = Math.max(Math.max(tl, tr), Math.max(bl, br));
        if (screenCornerRadius > 0f) {
            try {
                Method setCorner = SurfaceControl.Transaction.class.getMethod(
                        "setCornerRadius", SurfaceControl.class, float.class);
                setCorner.invoke(transaction, surface, screenCornerRadius);
            } catch (Throwable ignored) {
            }

            try {
                Method forceCorner = SurfaceControl.Transaction.class.getMethod(
                    "setForceWindowCorner", SurfaceControl.class, boolean.class);
                forceCorner.invoke(transaction, surface, true);
            } catch (Throwable ignored) {
            }

            if (sTask != null) {
                try {
                    float[] radii = new float[]{tl, tl, tr, tr, br, br, bl, bl};
                    Class<?> callback = Class.forName("miui.app.IHwuiCornerRadiiCallback");
                    Method update = sTask.getClass().getDeclaredMethod(
                        "updateMiWindowCornerRadii", float[].class, callback);
                    update.setAccessible(true);
                    update.invoke(sTask, radii, null);
                } catch (Throwable ignored) {
                }
            }
        }

        transaction.apply();
        if (logNow) {
            log(PortalLog.INFO, TAG, "task progress=" + progress + " rotOk=" + rotationApplied
                    + " cornerRadius=" + screenCornerRadius);
        }
    }

    private static Object invoke(Object target, String method, Object... args) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            for (Method m : type.getDeclaredMethods()) {
                if (m.getName().equals(method) && m.getParameterCount() == args.length) {
                    m.setAccessible(true);
                    return m.invoke(target, args);
                }
            }
            type = type.getSuperclass();
        }
        throw new NoSuchMethodException(method + " in " + target.getClass());
    }

    /**
     * Exact port of ColorOS 17's android.widget.COUISpringInterpolator.
     * Damped harmonic oscillator with physical spring dynamics.
     */
    private static final class COUISpringInterpolator implements Interpolator {
        private final double mUnDampedAngularFreq;
        private final double mDampingRatio;
        private final double mAngularFreq;
        private final double mImpulse;
        private float mFinalValue = -1.0f;

        public COUISpringInterpolator(double response, double damping) {
            double r = response == 0.0 ? 1.0 : response;
            double k = Math.pow((2.0 * Math.PI) / r, 2.0);
            double dampingRatio = 1.0 - damping;
            double initialVel = 0.0;
            double maxVel = 15000.0;

            this.mUnDampedAngularFreq = Math.sqrt(k <= 0 ? 40.0 : k);
            this.mDampingRatio = dampingRatio <= 0 ? 1.15 : dampingRatio;
            double initVelNorm = Math.abs(initialVel) / maxVel;

            if (this.mDampingRatio < 1.0) {
                this.mAngularFreq = this.mUnDampedAngularFreq * Math.sqrt(1.0 - this.mDampingRatio * this.mDampingRatio);
                this.mImpulse = (this.mDampingRatio * this.mUnDampedAngularFreq - initVelNorm) / this.mAngularFreq;
            } else {
                this.mAngularFreq = 0.0;
                this.mImpulse = initVelNorm + this.mUnDampedAngularFreq;
            }
        }

        private float getOriginInterpolation(float input) {
            double t = Math.max(0.0f, input);
            double decay = Math.exp(-this.mDampingRatio * this.mUnDampedAngularFreq * t);
            if (this.mDampingRatio < 1.0) {
                double val = Math.cos(this.mAngularFreq * t) + this.mImpulse * Math.sin(this.mAngularFreq * t);
                return (float) (1.0 - decay * val);
            } else {
                return (float) (1.0 - decay * (1.0 + this.mImpulse * t));
            }
        }

        @Override
        public float getInterpolation(float input) {
            if (mFinalValue == -1.0f) {
                float f = getOriginInterpolation(1.0f);
                mFinalValue = f == 0.0f ? 1.0f : f;
            }
            return getOriginInterpolation(input) / mFinalValue;
        }
    }

    private static Object getField(Object target, String name) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " in " + target.getClass());
    }

    private static Object getFieldOrNull(Object target, String name) {
        if (target == null) return null;
        try {
            return getField(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " in " + target.getClass());
    }

    private static void tryExcludeStatusBarLayer(Object wms, Class<?> builderCls, Object builder) {
        try {
            Object root = invoke(wms, "getDefaultDisplayContentLocked");
            if (root == null) return;
            java.util.ArrayList<SurfaceControl> excludes = new java.util.ArrayList<>();
            java.util.ArrayDeque<Object> stack = new java.util.ArrayDeque<>();
            stack.push(root);
            int visited = 0;
            while (!stack.isEmpty() && visited++ < 250) {
                Object node = stack.pop();
                if (node == null) continue;
                String str = String.valueOf(node);
                if (str.contains("StatusBar") && node.getClass().getName().endsWith("WindowState")) {
                    try {
                        Object sc = invoke(node, "getSurfaceControl");
                        if (sc instanceof SurfaceControl && ((SurfaceControl) sc).isValid()) {
                            excludes.add((SurfaceControl) sc);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    Object children = getField(node, "mChildren");
                    if (children instanceof java.util.List) {
                        java.util.List<?> list = (java.util.List<?>) children;
                        for (int i = list.size() - 1; i >= 0; i--) {
                            Object ch = list.get(i);
                            if (ch != null) stack.push(ch);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!excludes.isEmpty()) {
                SurfaceControl[] arr = excludes.toArray(new SurfaceControl[0]);
                Method m = builderCls.getMethod("setExcludeLayers", SurfaceControl[].class);
                m.invoke(builder, (Object) arr);
            }
        } catch (Throwable ignored) {
        }
    }

    private static byte[] getWallpaperJpegBytes() {
        byte[] cached = sWallpaperJpegBytes;
        if (cached != null && cached.length > 0) {
            return cached;
        }
        preloadWallpaperBitmap();
        Bitmap bmp = sWallpaperBitmap;
        if (bmp == null || bmp.isRecycled()) {
            return null;
        }
        try {
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream(24 * 1024);
            if (bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos)) {
                byte[] out = baos.toByteArray();
                sWallpaperJpegBytes = out;
                return out;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void preloadWallpaperBitmap() {
        if (sWallpaperBitmap != null && !sWallpaperBitmap.isRecycled()) {
            return;
        }
        try {
            File file = new File("/data/system/users/0/blurwallpaper");
            if (file.exists() && file.canRead()) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
                if (bmp != null) {
                    sWallpaperBitmap = bmp;
                    if (true) {
                        log(PortalLog.INFO, TAG, "preloaded blurwallpaper: " + bmp.getWidth() + "x" + bmp.getHeight());
                    }
                    return;
                }
            }
        } catch (Throwable t) {
            if (true) {
                log(PortalLog.WARN, TAG, "preload blurwallpaper failed: " + t);
            }
        }
        try {
            File wp = new File("/data/system/users/0/wallpaper");
            if (wp.exists() && wp.canRead()) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = 8;
                sWallpaperBitmap = BitmapFactory.decodeFile(wp.getAbsolutePath(), opts);
                if (true) {
                    log(PortalLog.INFO, TAG, "preloaded wallpaper fallback: "
                            + (sWallpaperBitmap != null ? sWallpaperBitmap.getWidth() + "x" + sWallpaperBitmap.getHeight() : "null"));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void prepareWallpaperSurface(Object task) {
        try {
            preloadWallpaperBitmap();
            if (sWallpaperBitmap == null) {
                return;
            }

            int width = android.content.res.Resources.getSystem().getDisplayMetrics().widthPixels;
            int height = android.content.res.Resources.getSystem().getDisplayMetrics().heightPixels;

            if (sWallpaperSurface != null && sWallpaperSurface.isValid()) {
                return;
            }

            SurfaceControl parentSurface = null;
            if (task != null) {
                try {
                    parentSurface = (SurfaceControl) invoke(task, "getParentSurfaceControl");
                } catch (Throwable t) {
                    try {
                        Object p = invoke(task, "getParent");
                        if (p != null) {
                            parentSurface = (SurfaceControl) invoke(p, "getSurfaceControl");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }

            SurfaceControl bgSurface = createWallpaperSurface(width, height, parentSurface);
            if (bgSurface == null || !bgSurface.isValid()) {
                if (true) {
                    log(PortalLog.WARN, TAG, "prepareWallpaperSurface: bgSurface is null or invalid");
                }
                return;
            }

            boolean rendered = renderBitmapToSurface(bgSurface, sWallpaperBitmap, width, height);
            if (!rendered) {
                if (true) {
                    log(PortalLog.WARN, TAG, "prepareWallpaperSurface: failed to render bitmap");
                }
                return;
            }

            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            t.setVisibility(bgSurface, false);
            t.setAlpha(bgSurface, 1.0f);
            t.setCrop(bgSurface, new Rect(0, 0, width, height));
            t.setPosition(bgSurface, 0f, 0f);
            if (sTaskSurface != null && sTaskSurface.isValid()) {
                setRelativeLayer(t, bgSurface, sTaskSurface, -1);
            }
            t.apply();

            sWallpaperSurface = bgSurface;
            if (true) {
                log(PortalLog.INFO, TAG, "prepared wallpaper SurfaceControl successfully parent=" + parentSurface);
            }
        } catch (Throwable throwable) {
            if (true) {
                log(PortalLog.WARN, TAG, "prepareWallpaperSurface failed: " + throwable);
            }
        }
    }

    private static SurfaceControl createWallpaperSurface(int width, int height, SurfaceControl parent) {
        try {
            Class<?> builderClass = Class.forName("android.view.SurfaceControl$Builder");
            Object builder = builderClass.getConstructor().newInstance();

            invoke(builder, "setName", "PortalWallpaperBg");
            invoke(builder, "setBufferSize", width, height);
            invoke(builder, "setFormat", 1); // PixelFormat.RGBA_8888
            invoke(builder, "setOpaque", false);
            try {
                invoke(builder, "setBLASTLayer");
            } catch (Throwable ignored) {
            }
            invoke(builder, "setCallsite", "PortalWallpaper");
            if (parent != null && parent.isValid()) {
                invoke(builder, "setParent", parent);
            }
            return (SurfaceControl) invoke(builder, "build");
        } catch (Throwable t) {
            if (true) {
                log(PortalLog.WARN, TAG, "createWallpaperSurface failed: " + t);
            }
            return null;
        }
    }

    private static boolean renderBitmapToSurface(SurfaceControl sc, Bitmap bmp, int width, int height) {
        if (sc == null || !sc.isValid() || bmp == null || bmp.isRecycled()) {
            return false;
        }
        Surface surface = null;
        try {
            surface = new Surface(sc);
            Canvas canvas = surface.lockCanvas(null);
            if (canvas != null) {
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                canvas.drawBitmap(bmp, null, new Rect(0, 0, width, height), paint);
                // Subtle darkening (ColorOS has ~15-20% dark scrim behind the card)
                canvas.drawColor(Color.argb(40, 0, 0, 0));
                surface.unlockCanvasAndPost(canvas);
                return true;
            }
        } catch (Throwable t) {
            if (true) {
                log(PortalLog.WARN, TAG, "renderBitmapToSurface failed: " + t);
            }
        } finally {
            if (surface != null) {
                try {
                    surface.release();
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }


    private static void setRelativeLayer(SurfaceControl.Transaction t, SurfaceControl sc, SurfaceControl relativeTo, int z) {
        if (t == null || sc == null || relativeTo == null) return;
        try {
            Method m = SurfaceControl.Transaction.class.getMethod(
                    "setRelativeLayer", SurfaceControl.class, SurfaceControl.class, int.class);
            m.invoke(t, sc, relativeTo, z);
        } catch (Throwable ignored) {
        }
    }

    private static void removeSurface(SurfaceControl sc) {
        if (sc == null) return;
        try {
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            Method m = SurfaceControl.Transaction.class.getMethod("remove", SurfaceControl.class);
            m.invoke(t, sc);
            t.apply();
        } catch (Throwable ignored) {
        }
        try {
            sc.release();
        } catch (Throwable ignored) {
        }
    }

}
