// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.ocr;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;

import com.github.leaf.hyperportal.util.PortalLog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Direct AICR {@code INerService} client for offline screen-recognition entity extraction.
 * Uses its own dedicated daemon executor and binder address so it runs concurrently with
 * {@link AicrOcrClient} and never conflicts with OCR slots.
 */
public final class AicrNerClient {
    private static final String TAG = "HyperPortal/AicrNer";
    private static final String CORE = "com.xiaomi.aicr.IAiCrCoreService";
    private static final String NER = "com.xiaomi.aicr.plugin.INerService";
    private static final String CALLBACK = "com.xiaomi.aicr.ICoreServiceCallback";
    private static final ComponentName SERVICE_COMPONENT = new ComponentName(
            "com.xiaomi.aicr", "com.xiaomi.aicr.access.AiCrCoreService");
    private static final int TRANSACTION_EXTRACT_FOR_SCREEN_REC = 3;
    private static final int CONNECT_TIMEOUT_SECONDS = 4;
    private static final int MAX_INPUT_CHARS = 8000;
    private static final int MAX_ENTITY_COUNT = 2048;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "HyperPortal-AicrNer");
        t.setDaemon(true);
        return t;
    });

    private AicrNerClient() {
    }

    public interface ResultCallback {
        /** Main thread, called once after release and unbind. */
        void onComplete(List<AicrNerEntity> entities, Exception error);
    }

    public static Request extractForScreenRecognition(Context context,
                                                      String text,
                                                      ResultCallback callback) {
        String safeText = text == null ? "" : text;
        if (safeText.length() > MAX_INPUT_CHARS) {
            safeText = safeText.substring(0, MAX_INPUT_CHARS);
        }
        Request request = new Request(context.getApplicationContext(), safeText, callback);
        if (safeText.trim().isEmpty()) {
            MAIN.post(() -> callback.onComplete(Collections.emptyList(), null));
            return request;
        }
        try {
            EXECUTOR.execute(request::run);
        } catch (Throwable failure) {
            MAIN.post(() -> callback.onComplete(null, new IOException("无法启动 AICR NER", failure)));
        }
        return request;
    }

    /**
     * Reads {@code List<com.xiaomi.aicr.nlp.Entity>} written by {@code writeTypedList} directly
     * from the reply parcel without touching vendor Parcelable classloaders.
     */
    static List<AicrNerEntity> readEntities(Parcel reply) {
        int count = reply.readInt();
        if (count <= 0) {
            return Collections.emptyList();
        }
        if (count > MAX_ENTITY_COUNT) {
            throw new IllegalStateException("AICR NER entity count out of range: " + count);
        }
        List<AicrNerEntity> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (reply.readInt() == 0) {
                continue;
            }
            String text = reply.readString();
            int type = reply.readInt();
            int start = reply.readInt();
            int end = reply.readInt();
            if (text != null && !text.isEmpty()) {
                out.add(new AicrNerEntity(text, type, start, end));
            }
        }
        return out;
    }

    public static final class Request {
        private final Context context;
        private final String inputText;
        private final ResultCallback callback;
        private final String address;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicBoolean delivered = new AtomicBoolean();
        private final CountDownLatch connected = new CountDownLatch(1);
        private final long startedAt = SystemClock.elapsedRealtime();
        private volatile IBinder core;
        private volatile boolean bound;
        private String stage = "连接服务";

        private final ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                core = binder;
                connected.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                core = null;
            }

            @Override
            public void onNullBinding(ComponentName name) {
                connected.countDown();
            }

            @Override
            public void onBindingDied(ComponentName name) {
                core = null;
                connected.countDown();
            }
        };

        private Request(Context context, String inputText, ResultCallback callback) {
            this.context = context;
            this.inputText = inputText;
            this.callback = callback;
            this.address = context.getPackageName() + ":ner:" + UUID.randomUUID();
        }

        public void cancel() {
            cancelled.set(true);
            connected.countDown();
        }

        private void run() {
            if (cancelled.get()) {
                deliver(null, new CancellationException("AICR NER 已取消"));
                return;
            }
            try {
                ServiceInfo service = context.getPackageManager().getServiceInfo(
                        SERVICE_COMPONENT, PackageManager.MATCH_DISABLED_COMPONENTS);
                if (!service.applicationInfo.enabled || !service.enabled) {
                    throw new IOException("系统 AICR 服务已停用");
                }
            } catch (PackageManager.NameNotFoundException error) {
                deliver(null, new IOException("系统 AICR 服务未安装", error));
                return;
            } catch (SecurityException error) {
                deliver(null, new IOException("系统拒绝连接 AICR NER", error));
                return;
            } catch (IOException error) {
                deliver(null, error);
                return;
            } catch (Throwable error) {
                deliver(null, new IOException("无法查询 AICR 服务", error));
                return;
            }

            Intent intent = new Intent("com.xiaomi.aicr.access.AICR_ENGINE")
                    .setComponent(SERVICE_COMPONENT)
                    .putExtra("bind_type", address);
            try {
                bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
                if (!bound) {
                    throw new IOException("无法连接 AICR NER 服务");
                }
            } catch (Throwable error) {
                deliver(null, error instanceof IOException ? (IOException) error
                        : new IOException("连接 AICR NER 失败：" + error.getMessage(), error));
                return;
            }

            IBinder service = null;
            boolean requestedPlugin = false;
            List<AicrNerEntity> entities = null;
            Exception failure = null;
            try {
                if (!connected.await(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IOException("连接 AICR NER 超时");
                }
                checkCancelled();
                service = core;
                if (service == null) {
                    throw new IOException("AICR NER 未提供可用连接");
                }
                if (!CORE.equals(service.getInterfaceDescriptor())) {
                    throw new IOException("当前 AICR 服务接口不受支持");
                }
                stage = "取得 NER 引擎";
                requestedPlugin = true;
                IBinder ner = plugin(service, address);
                checkCancelled();
                if (!NER.equals(ner.getInterfaceDescriptor())) {
                    throw new IOException("当前 AICR NER 接口不受支持");
                }
                stage = "提取语义实体";
                entities = extract(ner, inputText);
                checkCancelled();
                long elapsed = SystemClock.elapsedRealtime() - startedAt;
                PortalLog.i(TAG, "elapsed_ms=" + elapsed
                        + " chars=" + inputText.length()
                        + " count=" + entities.size()
                        + " items=" + summarize(entities));
            } catch (CancellationException error) {
                failure = error;
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                failure = new IOException("AICR NER 被中断", error);
            } catch (IOException | RemoteException | RuntimeException error) {
                failure = error instanceof IOException ? error
                        : new IOException("AICR NER " + stage + "失败：" + error.getMessage(), error);
                PortalLog.w(TAG, "failed at " + stage, error);
            } catch (Throwable error) {
                failure = new IOException("AICR NER 处理失败", error);
                PortalLog.w(TAG, "unexpected error at " + stage, error);
            } finally {
                if (requestedPlugin && service != null) {
                    try {
                        release(service, address);
                    } catch (Throwable error) {
                        PortalLog.w(TAG, "unable to release AICR NER connection", error);
                    }
                }
                List<AicrNerEntity> finalEntities = entities;
                Exception finalError = failure;
                MAIN.post(() -> deliver(finalEntities, finalError));
            }
        }

        private void checkCancelled() {
            if (cancelled.get()) {
                throw new CancellationException("AICR NER 已取消");
            }
        }

        private void deliver(List<AicrNerEntity> entities, Exception failure) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                MAIN.post(() -> deliver(entities, failure));
                return;
            }
            if (bound) {
                try {
                    context.unbindService(connection);
                } catch (RuntimeException error) {
                    PortalLog.w(TAG, "unable to unbind AICR NER", error);
                }
                bound = false;
            }
            if (!delivered.compareAndSet(false, true)) {
                return;
            }
            if (cancelled.get()) {
                callback.onComplete(null, new CancellationException("AICR NER 已取消"));
            } else {
                callback.onComplete(failure == null ? entities : null, failure);
            }
        }
    }

    private static String summarize(List<AicrNerEntity> entities) {
        if (entities.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        int limit = Math.min(entities.size(), 12);
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append(", ");
            AicrNerEntity e = entities.get(i);
            String t = e.text.replace('\n', ' ').trim();
            if (t.length() > 16) t = t.substring(0, 16) + "…";
            sb.append(AicrNerEntity.typeName(e.type)).append(':').append(t);
        }
        if (entities.size() > limit) {
            sb.append(", +").append(entities.size() - limit);
        }
        return sb.append(']').toString();
    }

    private static IBinder plugin(IBinder service, String address)
            throws RemoteException, IOException {
        Binder callback = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                if (code == INTERFACE_TRANSACTION) {
                    if (reply != null) {
                        reply.writeString(CALLBACK);
                    }
                    return true;
                }
                if (code == 1 || code == 2) {
                    data.enforceInterface(CALLBACK);
                    if (code == 1) {
                        data.readStrongBinder();
                    } else {
                        data.readString();
                        data.readLong();
                    }
                    return true;
                }
                return super.onTransact(code, data, reply, flags);
            }
        };
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(CORE);
            data.writeStrongBinder(callback);
            data.writeString(address);
            data.writeString(NER);
            // INerService expects an empty version string (unlike IVisionService "V2").
            data.writeString("");
            transact(service, 1, data, reply);
            IBinder binder = reply.readStrongBinder();
            Bundle status = new Bundle();
            if (reply.readInt() != 0) {
                status.readFromParcel(reply);
            }
            if (!status.containsKey("Status")) {
                throw new IOException("AICR NER 未返回引擎状态");
            }
            int code = status.getInt("Status");
            if (code != 0) {
                throw new IOException("AICR NER 返回状态：" + code);
            }
            if (binder == null) {
                throw new IOException("AICR NER 引擎尚未就绪");
            }
            return binder;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static List<AicrNerEntity> extract(IBinder ner, String text) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(NER);
            data.writeString(text);
            transact(ner, TRANSACTION_EXTRACT_FOR_SCREEN_REC, data, reply);
            return readEntities(reply);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static void release(IBinder service, String address) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(CORE);
            data.writeString(address);
            transact(service, 2, data, reply);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static void transact(IBinder binder, int code, Parcel data, Parcel reply)
            throws RemoteException {
        if (!binder.transact(code, data, reply, 0)) {
            throw new RemoteException("unsupported transaction " + code);
        }
        reply.readException();
    }
}
