// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.system;

import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Context;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.PowerManager;
import android.text.InputType;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.TextAttribute;

import com.github.leaf.hyperportal.transferdock.TransferDockContract;
import com.github.leaf.hyperportal.util.PortalLog;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import io.github.libxposed.api.XposedInterface;

/**
 * HyperOS 4 / Android 16-17 system_server adapter for unhandled plain-text drops.
 * No IME/app injection, accessibility service, clipboard mutation or SEND action.
 *
 * Android's IRemoteInputConnection commands carry a session ID. Only probe the
 * initial session (0), read-only, and give up if it is stale; never guess IDs or
 * retry a write. A successful read is NOT a transaction with the later edit.
 *
 * One replaceText(end, end, text, 1, null) dispatch finishes composing without
 * replacing that composing text, then performs a zero-width insertion. The
 * InputConnection default uses finishComposingText/setSelection/commitText in
 * one app-side call; BaseInputConnection additionally clamps the range. Separate
 * setSelection/commitText IPCs would introduce another destructive-edit race.
 *
 * This is not compare-and-insert: concurrent app edits and non-conforming custom
 * InputConnections cannot be made atomic from system_server. Read back the exact
 * expected result before reporting success; on uncertainty never retry or undo.
 * No editor contents or dropped text may be logged or retained between drops.
 */
final class HyperOs4TextDrop {
    private static final String TAG = "HyperPortalTextDrop";
    private static final int MAX_CHARS = 32768;
    private static final long QUERY_TIMEOUT_MS = 150;
    private static final boolean HYPER_OS_4 = detectHyperOs4();
    private static volatile Bridge sBridge;

    private HyperOs4TextDrop() { }

    static boolean isHyperOs4() {
        return HYPER_OS_4;
    }

    private static boolean detectHyperOs4() {
        try {
            Class<?> props = Class.forName("android.os.SystemProperties");
            String name = (String) props.getMethod("get", String.class, String.class)
                    .invoke(null, "ro.mi.os.version.name", "");
            return "OS4".equals(name) || name.startsWith("OS4.");
        } catch (ReflectiveOperationException failure) {
            return false;
        }
    }

    static void install(XposedInterface xposed, ClassLoader loader) {
        if (!HYPER_OS_4 || (Build.VERSION.SDK_INT != 36 && Build.VERSION.SDK_INT != 37)) return;
        try {
            Class<?> imms = Class.forName(
                    "com.android.server.inputmethod.InputMethodManagerService", false, loader);
            Bridge bridge = new Bridge(imms, loader);
            int hooked = 0;
            int focusReportHooks = 0;
            for (Method method : imms.getDeclaredMethods()) {
                if ("startInputOrWindowGainedFocusInternalLocked".equals(method.getName())) {
                    xposed.hook(method).setId("text-drop-focus-report-" + focusReportHooks).intercept(chain -> {
                        Object service = chain.getThisObject();
                        bridge.service = service;
                        bridge.invalidateFocusForReport(chain.getArgs());
                        return chain.proceed();
                    });
                    focusReportHooks++;
                    continue;
                }
                if (!"startInputUncheckedLocked".equals(method.getName())) continue;
                xposed.hook(method).setId("text-drop-start-input-" + hooked).intercept(chain -> {
                    Object result = chain.proceed();
                    Object service = chain.getThisObject();
                    bridge.service = service;
                    bridge.recordStartInput(service, chain.getArgs(), result);
                    return result;
                });
                hooked++;
            }
            if (hooked == 0) throw new NoSuchMethodException("startInputUncheckedLocked");
            if (focusReportHooks == 0) throw new NoSuchMethodException("startInputOrWindowGainedFocusInternalLocked");
            sBridge = bridge;
            PortalLog.println(PortalLog.INFO, TAG, "HyperOS 4 input adapter installed");
        } catch (Throwable failure) {
            // A vendor layout mismatch disables text insertion, not the drag hooks.
            PortalLog.println(PortalLog.WARN, TAG, "Input adapter unavailable: " + failure.getClass().getSimpleName());
        }
    }

    /** Classify separately from size/connection checks: rejected text must not share. */
    static boolean isPlainText(ClipData clip) {
        ClipDescription description = clip.getDescription();
        if (description == null || !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)
                || clip.getItemCount() == 0) return false;
        for (int i = 0; i < description.getMimeTypeCount(); i++) {
            String mime = description.getMimeType(i);
            if (!ClipDescription.MIMETYPE_TEXT_PLAIN.equals(mime)
                    && !"application/x-dragshare".equals(mime)
                    && !TransferDockContract.DRAG_MIME.equals(mime)) return false;
        }
        for (int i = 0; i < clip.getItemCount(); i++) {
            ClipData.Item item = clip.getItemAt(i);
            if (item.getUri() != null || item.getIntent() != null || item.getText() == null) return false;
        }
        return true;
    }

    static boolean tryAppend(ClipData clip, Context context, Object wms, Object controller,
            Object dragState, Object targetWindow, String targetPackage) {
        Bridge bridge = sBridge;
        if (bridge == null || bridge.service == null || Looper.getMainLooper().isCurrentThread()) {
            return skip("input adapter not ready or main-thread call");
        }
        boolean submitted = false;
        long identity = Binder.clearCallingIdentity();
        try {
            Object wmLock = field(wms, "mGlobalLock");
            // Never wait for an application while holding either system service lock.
            if (Thread.holdsLock(wmLock) || Thread.holdsLock(bridge.imfLock)) return skip("service lock held");
            if (!unlocked(context)) return skip("device locked or not interactive");
            String text = plainText(clip);
            if (text == null) return skip("empty or oversized payload");
            Target target = Target.capture(wmLock, controller, dragState, targetWindow, targetPackage);
            if (target == null) return skip("drop recipient is not the focused app window");
            Current current = bridge.current(target, targetPackage);
            if (current == null) return skip("no matching current text editor");
            Snapshot before = bridge.read(current.connection);
            if (before == null || before.text.length() + text.length() > MAX_CHARS) {
                return skip("no complete unselected editor snapshot");
            }
            // Re-probe the same session and reject changes instead of moving the
            // cursor speculatively. No editor mutation has happened at this point.
            Snapshot checked = bridge.read(current.connection);
            if (!before.sameAs(checked) || !current.sameAs(bridge.current(target, targetPackage))
                    || !target.stillFocused(wmLock, controller, dragState, targetWindow, targetPackage)
                    || !unlocked(context)) return skip("editor or focus changed");

            int end = before.text.length();
            submitted = true; // Binder failure can still mean delivery: never replay.
            bridge.replaceText.invoke(current.connection, bridge.header, end, end, text, 1, null);
            Snapshot after = bridge.read(current.connection);
            boolean confirmed = after != null && after.cursor == after.text.length()
                    && after.text.equals(before.text + text)
                    && current.sameAs(bridge.current(target, targetPackage));
            PortalLog.println(PortalLog.INFO, TAG, confirmed ? "Append confirmed" : "Append unconfirmed; not retried or undone");
            return confirmed;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return skip(submitted ? "append unconfirmed after interruption; no retry" : "read interrupted");
        } catch (Throwable failure) {
            // Exception messages from an editor can contain private text.
            return skip((submitted ? "append unconfirmed; no retry: " : "unavailable: ")
                    + failure.getClass().getSimpleName());
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private static String plainText(ClipData clip) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < clip.getItemCount(); i++) {
            CharSequence part = clip.getItemAt(i).getText();
            int separator = i == 0 ? 0 : 1;
            if (part == null || part.length() == 0 || part.length() > MAX_CHARS - text.length() - separator) return null;
            if (separator != 0) text.append('\n');
            text.append(part);
        }
        return text.length() == 0 ? null : text.toString();
    }

    private static boolean unlocked(Context context) {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        return keyguard != null && power != null && !keyguard.isKeyguardLocked() && power.isInteractive();
    }

    private static boolean ordinaryText(EditorInfo editor, String pkg) {
        if (editor == null || !pkg.equals(editor.packageName)
                || (editor.inputType & InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false;
        int variation = editor.inputType & InputType.TYPE_MASK_VARIATION;
        return variation != InputType.TYPE_TEXT_VARIATION_PASSWORD
                && variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                && variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
    }

    private static boolean skip(String reason) {
        PortalLog.println(PortalLog.INFO, TAG, "Text drop cancelled: " + reason);
        return false;
    }

    private static final class Bridge {
        final Object imfLock;
        final Object header;
        final Constructor<?> futureConstructor;
        final Method getUserData;
        final Method resolveImeUserIdFromWindow;
        final Method getExtractedText;
        final Field inputBindResultCode;
        final int[] acceptedStartResults;
        final Map<Integer, FocusStamp> focusStamps = new HashMap<>();
        final Method replaceText;
        volatile Object service;

        Bridge(Class<?> imms, ClassLoader loader) throws ReflectiveOperationException {
            imfLock = Class.forName("com.android.server.inputmethod.ImfLock", false, loader);
            Class<?> connection = Class.forName("com.android.internal.inputmethod.IRemoteInputConnection", false, loader);
            Class<?> headerType = Class.forName("com.android.internal.inputmethod.InputConnectionCommandHeader", false, loader);
            Class<?> futureType = Class.forName("com.android.internal.infra.AndroidFuture", false, loader);
            header = headerType.getConstructor(int.class).newInstance(0);
            futureConstructor = futureType.getConstructor();
            getUserData = imms.getDeclaredMethod("getUserData", int.class);
            getUserData.setAccessible(true);
            Method resolver;
            try {
                resolver = imms.getDeclaredMethod("resolveImeUserIdFromWindowLocked", IBinder.class);
                resolver.setAccessible(true);
            } catch (NoSuchMethodException unavailable) {
                resolver = null;
            }
            resolveImeUserIdFromWindow = resolver;
            Class<?> bindResult = Class.forName("com.android.internal.inputmethod.InputBindResult", false, loader);
            Class<?> resultCodes = Class.forName("com.android.internal.inputmethod.InputBindResult$ResultCode", false, loader);
            inputBindResultCode = bindResult.getDeclaredField("result");
            inputBindResultCode.setAccessible(true);
            acceptedStartResults = new int[] {
                    resultCodes.getField("SUCCESS_WITH_IME_SESSION").getInt(null),
                    resultCodes.getField("SUCCESS_WAITING_IME_SESSION").getInt(null),
                    resultCodes.getField("SUCCESS_WAITING_IME_BINDING").getInt(null)
            };
            getExtractedText = connection.getMethod("getExtractedText", headerType,
                    ExtractedTextRequest.class, int.class, futureType);
            replaceText = connection.getMethod("replaceText", headerType, int.class, int.class,
                    CharSequence.class, int.class, TextAttribute.class);
        }

        Current current(Target target, String pkg) throws ReflectiveOperationException {
            synchronized (imfLock) {
                int userId = resolveImeUserId(target);
                if (userId < 0) return rejectCurrent("inputMethodUser");
                Object data = getUserData.invoke(service, userId);
                if (data == null) return rejectCurrent("userData");
                if (((Number) field(data, "mUserId")).intValue() != userId) return rejectCurrent("userDataUser");

                Object client = field(data, "mCurClient");
                Object binding = field(data, "mImeBindingState");
                Object connection = field(data, "mCurInputConnection");
                EditorInfo editor = (EditorInfo) field(data, "mCurEditorInfo");
                StringBuilder mismatch = new StringBuilder();
                IBinder focusedWindow = null;
                if (client == null) appendMismatch(mismatch, "currentClient");
                if (binding == null) appendMismatch(mismatch, "bindingState");
                if (!(connection instanceof IInterface)) appendMismatch(mismatch, "inputConnection");
                if (!ordinaryText(editor, pkg)) appendMismatch(mismatch, "currentEditorInfo");
                if (binding != null) {
                    if (field(binding, "mFocusedWindowClient") != client) appendMismatch(mismatch, "focusedClient");
                    focusedWindow = (IBinder) field(binding, "mFocusedWindow");
                    if (!target.token.equals(focusedWindow)) appendMismatch(mismatch, "focusedWindowToken");
                    if (((Number) field(binding, "mUserId")).intValue() != userId) appendMismatch(mismatch, "bindingUser");
                }
                if (client != null) {
                    if (((Number) field(client, "mUid")).intValue() != target.uid) appendMismatch(mismatch, "clientUid");
                    if (((Number) field(client, "mSelfReportedDisplayId")).intValue() != target.displayId) {
                        appendMismatch(mismatch, "clientDisplay");
                    }
                }
                FocusStamp stamp = focusStamps.get(userId);
                if (stamp == null || !stamp.matches(data, binding, focusedWindow, client, connection, editor)) {
                    appendMismatch(mismatch, "connectionFocusState");
                }
                if (mismatch.length() != 0) return rejectCurrent(mismatch.toString());
                return new Current(data, client, connection, editor);
            }
        }

        private int resolveImeUserId(Target target) throws ReflectiveOperationException {
            if (resolveImeUserIdFromWindow != null) {
                return ((Number) resolveImeUserIdFromWindow.invoke(service, target.token)).intValue();
            }
            if (Boolean.TRUE.equals(field(service, "mConcurrentMultiUserModeEnabled"))) return -1;
            return ((Number) field(service, "mCurrentImeUserId")).intValue();
        }

        private boolean acceptedStartResult(Object result) throws ReflectiveOperationException {
            if (result == null) return false;
            int code = inputBindResultCode.getInt(result);
            for (int accepted : acceptedStartResults) {
                if (code == accepted) return true;
            }
            return false;
        }

        void invalidateFocusForReport(List<Object> args) {
            if (!Thread.holdsLock(imfLock)) {
                synchronized (imfLock) { focusStamps.clear(); }
                return;
            }
            synchronized (imfLock) {
                try {
                    Object controller = findBindingController(args);
                    if (controller == null) {
                        focusStamps.clear();
                        return;
                    }
                    int userId = ((Number) call(controller, "getUserId")).intValue();
                    focusStamps.remove(userId);
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    focusStamps.clear();
                }
            }
        }

        void recordStartInput(Object inputService, List<Object> args, Object result) {
            if (!Thread.holdsLock(imfLock)) {
                synchronized (imfLock) { focusStamps.clear(); }
                return;
            }
            synchronized (imfLock) {
                int userId = -1;
                try {
                    if (args == null || args.size() < 9) {
                        focusStamps.clear();
                        return;
                    }
                    Object clientArg = args.get(0);
                    Object connectionArg = args.get(1);
                    Object editorArg = args.get(3);
                    Object controller = findBindingController(args);
                    if (controller == null) {
                        focusStamps.clear();
                        return;
                    }
                    userId = ((Number) call(controller, "getUserId")).intValue();
                    if (userId < 0 || !acceptedStartResult(result)) {
                        focusStamps.remove(userId);
                        return;
                    }
                    Object data = getUserData.invoke(inputService, userId);
                    Object binding = data == null ? null : field(data, "mImeBindingState");
                    IBinder window = binding == null ? null : (IBinder) field(binding, "mFocusedWindow");
                    if (data == null || binding == null || window == null
                            || !(connectionArg instanceof IInterface) || !(editorArg instanceof EditorInfo)
                            || field(data, "mCurClient") != clientArg
                            || field(data, "mCurInputConnection") != connectionArg
                            || field(data, "mCurEditorInfo") != editorArg) {
                        focusStamps.remove(userId);
                        return;
                    }
                    focusStamps.put(userId, new FocusStamp(data, binding, window, clientArg,
                            connectionArg, editorArg));
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    if (userId >= 0) focusStamps.remove(userId);
                    else focusStamps.clear();
                }
            }
        }

        private static Object findBindingController(List<Object> args) {
            if (args == null) return null;
            for (int i = args.size() - 1; i >= 0; i--) {
                Object arg = args.get(i);
                if (arg != null && arg.getClass().getName().endsWith(".InputMethodBindingController")) {
                    return arg;
                }
            }
            return null;
        }

        private static final class FocusStamp {
            final WeakReference<Object> data;
            final WeakReference<Object> binding;
            final WeakReference<IBinder> window;
            final WeakReference<Object> client;
            final WeakReference<Object> connection;
            final WeakReference<Object> editor;

            FocusStamp(Object data, Object binding, IBinder window, Object client,
                    Object connection, Object editor) {
                this.data = new WeakReference<>(data);
                this.binding = new WeakReference<>(binding);
                this.window = new WeakReference<>(window);
                this.client = new WeakReference<>(client);
                this.connection = new WeakReference<>(connection);
                this.editor = new WeakReference<>(editor);
            }

            boolean matches(Object data, Object binding, IBinder focusedWindow, Object client,
                    Object connection, Object editor) {
                IBinder recordedWindow = window.get();
                return this.data.get() == data && this.binding.get() == binding
                        && recordedWindow != null && recordedWindow.equals(focusedWindow)
                        && this.client.get() == client && this.connection.get() == connection
                        && this.editor.get() == editor;
            }
        }

        private static Current rejectCurrent(String checks) {
            // Only static predicate labels are logged, never text, package names or identifiers.
            PortalLog.println(PortalLog.INFO, TAG, "Current editor mismatch: " + checks);
            return null;
        }

        private static void appendMismatch(StringBuilder checks, String label) {
            if (checks.length() != 0) checks.append(',');
            checks.append(label);
        }

        Snapshot read(Object connection) throws Exception {
            Future<?> future = (Future<?>) futureConstructor.newInstance();
            try {
                ExtractedTextRequest request = new ExtractedTextRequest();
                request.hintMaxChars = MAX_CHARS + 1;
                request.hintMaxLines = MAX_CHARS + 1;
                // No monitor and no span-based composition inference across Binder.
                getExtractedText.invoke(connection, header, request, 0, future);
                Object result = future.get(QUERY_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (!(result instanceof ExtractedText)) return null;
                ExtractedText extracted = (ExtractedText) result;
                if (extracted.text == null || extracted.startOffset != 0
                        || extracted.partialStartOffset != -1 || extracted.partialEndOffset != -1
                        || extracted.text.length() > MAX_CHARS
                        || extracted.selectionStart < 0 || extracted.selectionStart > extracted.text.length()
                        || extracted.selectionStart != extracted.selectionEnd
                        || (extracted.flags & ExtractedText.FLAG_SELECTING) != 0) return null;
                return new Snapshot(extracted.text.toString(), extracted.selectionStart);
            } finally {
                future.cancel(false);
            }
        }
    }

    private static final class Target {
        final IBinder token;
        final int uid;
        final int displayId;

        Target(IBinder token, int uid, int displayId) {
            this.token = token;
            this.uid = uid;
            this.displayId = displayId;
        }

        static Target capture(Object lock, Object controller, Object dragState,
                Object window, String pkg) throws ReflectiveOperationException {
            synchronized (lock) {
                IBinder token = ((IInterface) field(window, "mClient")).asBinder();
                Object display = call(window, "getDisplayContent");
                WindowManager.LayoutParams attrs = (WindowManager.LayoutParams) field(window, "mAttrs");
                if (token == null || field(controller, "mDragState") != dragState
                        || !token.equals(field(dragState, "mToken"))
                        || field(dragState, "mAnimator") != null || Boolean.TRUE.equals(field(dragState, "mIsClosing"))
                        || display == null || field(display, "mCurrentFocus") != window
                        || Boolean.TRUE.equals(field(window, "mRemoved"))
                        || !Boolean.TRUE.equals(field(window, "mHasSurface"))
                        || !pkg.equals(attrs.packageName) || (attrs.flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) return null;
                int uid = ((Number) field(window, "mOwnerUid")).intValue();
                int displayId = ((Number) call(window, "getDisplayId")).intValue();
                return uid < 0 || displayId < 0 ? null : new Target(token, uid, displayId);
            }
        }

        boolean stillFocused(Object lock, Object controller, Object dragState,
                Object window, String pkg) throws ReflectiveOperationException {
            Target now = capture(lock, controller, dragState, window, pkg);
            return now != null && uid == now.uid && displayId == now.displayId && token.equals(now.token);
        }
    }

    private static final class Current {
        final Object data;
        final Object client;
        final Object connection;
        final EditorInfo editor;
        final int fieldId;
        final int inputType;

        Current(Object data, Object client, Object connection, EditorInfo editor) {
            this.data = data;
            this.client = client;
            this.connection = connection;
            this.editor = editor;
            fieldId = editor.fieldId;
            inputType = editor.inputType;
        }

        boolean sameAs(Current other) {
            return other != null && data == other.data && client == other.client
                    && connection == other.connection && editor == other.editor
                    && fieldId == other.fieldId && inputType == other.inputType;
        }
    }

    private static final class Snapshot {
        final String text;
        final int cursor;

        Snapshot(String text, int cursor) {
            this.text = text;
            this.cursor = cursor;
        }

        boolean sameAs(Snapshot other) {
            return other != null && cursor == other.cursor && text.equals(other.text);
        }
    }

    private static Object call(Object object, String name) throws ReflectiveOperationException {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod(name);
                method.setAccessible(true);
                return method.invoke(object);
            } catch (NoSuchMethodException missing) {
                // WindowState/WindowContainer APIs are not necessarily public.
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static Object field(Object object, String name) throws ReflectiveOperationException {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(object);
            } catch (NoSuchFieldException missing) {
                // Only superclass lookup is allowed, never a guessed vendor field.
            }
        }
        throw new NoSuchFieldException(name);
    }
}
