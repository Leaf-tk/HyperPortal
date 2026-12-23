// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.system;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;

import com.github.leaf.hyperportal.util.PortalLog;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Version-independent access hook for {@code com.xiaomi.aicr}.
 *
 * <p>AICR's {@code AccessGuardUtils} class name changes across updates
 * (e.g. {@code u8} in 4.13.2, {@code b9} in 4.13.12). Rather than hard-coding
 * an obfuscated name, we hook the un-obfuscated service entry point
 * {@code com.xiaomi.aicr.access.AiCrCoreService.onBind(Intent)} and hook the
 * returned binder's {@code onTransact(int, Parcel, Parcel, int)}.
 *
 * <p>For HyperPortal / SystemUI / SYSTEM_UID callers only, we temporarily clear
 * the calling identity while invoking {@code onTransact} so AICR sees its own
 * UID regardless of how its internal guard helper is obfuscated. Every other
 * caller runs unmodified on the original vendor check.
 */
public final class AicrAccessHook {

    private static final String TAG = "HyperPortal/AicrAccess";
    private static final String CORE_SERVICE_CLASS = "com.xiaomi.aicr.access.AiCrCoreService";

    private static volatile XposedInterface sXposed;
    private static volatile Context sAppContext;
    private static volatile boolean sLogConfigRegistered;
    private static int sLogConfigRevision;
    private static final Set<String> sHookedBinderClasses = ConcurrentHashMap.newKeySet();
    private static volatile boolean sOnBindHooked;

    private AicrAccessHook() {
    }

    public static void init(XposedInterface xposed, XposedModuleInterface.PackageLoadedParam param) {
        ClassLoader loader = param != null ? param.getDefaultClassLoader() : null;
        init(xposed, loader);
    }

    public static void initForHotReload(XposedInterface xposed) {
        sOnBindHooked = false;
        sHookedBinderClasses.clear();
        ClassLoader loader = resolveAppClassLoader();
        init(xposed, loader);
    }

    public static void init(XposedInterface xposed, ClassLoader loader) {
        sXposed = xposed;
        if (loader == null) {
            loader = resolveAppClassLoader();
        }
        if (loader == null) {
            PortalLog.w(TAG, "AICR classloader unavailable");
            return;
        }
        try {
            Class<?> serviceClass = Class.forName(CORE_SERVICE_CLASS, false, loader);
            hookOnBind(xposed, serviceClass);
            // Also eagerly hook known inner binder subclasses (e.g. AiCrCoreService$2)
            // so hot-reloaded processes that already bound are covered immediately.
            scanInnerBinderClasses(xposed, serviceClass, loader);
        } catch (ClassNotFoundException ignored) {
            // Sub-processes like :agentProvider may not load AiCrCoreService yet on first callback.
            PortalLog.i(TAG, CORE_SERVICE_CLASS + " not in classloader");
        } catch (Throwable t) {
            PortalLog.w(TAG, "install AICR access hook failed", t);
        }
    }

    private static void hookOnBind(XposedInterface xposed, Class<?> serviceClass) {
        if (sOnBindHooked) {
            return;
        }
        try {
            Method onBind = serviceClass.getDeclaredMethod("onBind", Intent.class);
            xposed.hook(onBind)
                    .setId("aicr-core-onbind")
                    .intercept(AicrAccessHook::onCoreServiceBind);
            sOnBindHooked = true;
            PortalLog.i(TAG, "hooked AiCrCoreService.onBind");
        } catch (NoSuchMethodException e) {
            PortalLog.w(TAG, "AiCrCoreService.onBind not found", e);
        }
    }

    private static void scanInnerBinderClasses(XposedInterface xposed,
                                               Class<?> serviceClass,
                                               ClassLoader loader) {
        for (int i = 1; i <= 6; i++) {
            String name = serviceClass.getName() + "$" + i;
            try {
                Class<?> inner = Class.forName(name, false, loader);
                if (IBinder.class.isAssignableFrom(inner)) {
                    hookBinderOnTransact(xposed, inner);
                }
            } catch (ClassNotFoundException ignored) {
            } catch (Throwable t) {
                PortalLog.w(TAG, "scan inner binder failed: " + name, t);
            }
        }
    }

    private static Object onCoreServiceBind(XposedInterface.Chain chain) throws Throwable {
        Object thisObj = chain.getThisObject();
        if (thisObj instanceof Service) {
            Context app = ((Service) thisObj).getApplicationContext();
            if (app != null) {
                sAppContext = app;
                try {
                    ensureLogConfig(app);
                } catch (Throwable ignored) {
                }
            }
        }
        Object result = chain.proceed();
        if (result instanceof IBinder && sXposed != null) {
            hookBinderOnTransact(sXposed, result.getClass());
        }
        return result;
    }

    private static void hookBinderOnTransact(XposedInterface xposed, Class<?> binderClass) {
        String className = binderClass.getName();
        if (className.startsWith("com.xiaomi.aicr.") && className.endsWith("$Stub")) {
            // Do not hook generated Stub base classes blindly.
            return;
        }
        if (!sHookedBinderClasses.add(className)) {
            return;
        }
        try {
            Method onTransact = binderClass.getDeclaredMethod(
                    "onTransact", int.class, Parcel.class, Parcel.class, int.class);
            xposed.hook(onTransact)
                    .setId("aicr-binder-ontransact:" + className)
                    .intercept(AicrAccessHook::onBinderTransact);
            PortalLog.i(TAG, "hooked AICR binder onTransact: " + className);
        } catch (NoSuchMethodException ignored) {
            sHookedBinderClasses.remove(className);
        } catch (Throwable t) {
            sHookedBinderClasses.remove(className);
            PortalLog.w(TAG, "hook binder onTransact failed: " + className, t);
        }
    }

    private static Object onBinderTransact(XposedInterface.Chain chain) throws Throwable {
        boolean cleared = false;
        long identity = 0L;
        try {
            Context context = sAppContext;
            if (context == null) {
                context = resolveApplication();
                if (context != null) {
                    sAppContext = context;
                }
            }
            if (context != null) {
                try {
                    ensureLogConfig(context);
                } catch (Throwable ignored) {
                    // Logging configuration must never change the access-guard verdict.
                }
            }
            int callingUid = Binder.getCallingUid();
            if (callingUid == Process.SYSTEM_UID || isAllowedUid(context, callingUid)) {
                PortalLog.i(TAG, "allow AICR OCR caller uid=" + callingUid);
                identity = Binder.clearCallingIdentity();
                cleared = true;
            }
        } catch (Throwable t) {
            PortalLog.w(TAG, "AICR binder access inspect failed", t);
        }
        try {
            return chain.proceed();
        } finally {
            if (cleared) {
                Binder.restoreCallingIdentity(identity);
            }
        }
    }

    private static Context resolveApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                return ((Context) app).getApplicationContext();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ClassLoader resolveAppClassLoader() {
        Context app = resolveApplication();
        if (app != null) {
            sAppContext = app;
            return app.getClassLoader();
        }
        return null;
    }

    /** The OCR host has no overlay/config consumer, so subscribe when its context becomes available. */
    private static void ensureLogConfig(Context context) {
        if (context == null || sLogConfigRegistered) return;
        synchronized (AicrAccessHook.class) {
            if (sLogConfigRegistered) return;
            Context application = context.getApplicationContext();
            final Context app = application != null ? application : context;
            IntentFilter filter = new IntentFilter("com.github.leaf.hyperportal.ACTION_CONFIG_CHANGED");
            filter.addAction("com.github.leaf.hyperportal.ACTION_CONFIG_SNAPSHOT");
            app.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (intent != null && intent.hasExtra(PortalLog.KEY_LOG_LEVEL)) {
                        synchronized (AicrAccessHook.class) {
                            sLogConfigRevision++;
                            PortalLog.setLevel(intent.getIntExtra(
                                    PortalLog.KEY_LOG_LEVEL, PortalLog.DEFAULT_LEVEL));
                        }
                    }
                }
            }, filter, Context.RECEIVER_EXPORTED);
            sLogConfigRegistered = true;
            final int revision = sLogConfigRevision;
            Thread loader = new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                Bundle config = null;
                try {
                    config = app.getContentResolver().call(Uri.parse(
                            "content://com.github.leaf.hyperportal.files"), "getLogConfig", null, null);
                } catch (Throwable ignored) {
                }
                synchronized (AicrAccessHook.class) {
                    if (revision == sLogConfigRevision && config != null
                            && config.containsKey(PortalLog.KEY_LOG_LEVEL)) {
                        PortalLog.setLevel(config.getInt(PortalLog.KEY_LOG_LEVEL, PortalLog.DEFAULT_LEVEL));
                    }
                }
            }, "HyperPortal-OcrLogConfig");
            loader.setDaemon(true);
            loader.start();
        }
    }

    private static boolean isAllowedUid(Context context, int uid) {
        if (context == null) {
            return false;
        }
        try {
            PackageManager pm = context.getPackageManager();
            return pm.getPackageUid("com.github.leaf.hyperportal", 0) == uid
                    || pm.getPackageUid("com.android.systemui", 0) == uid;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }
}
