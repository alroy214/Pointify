package com.alroy.pointify.s10lab;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.provider.Settings;
import android.util.Log;
import android.view.PointerIcon;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Explicit physical S10 trial only. Settings.Global is a lab control, not a production interface. */
public final class ProbeModule extends XposedModule {
    private static final String TAG = "PointifyS10Lab";
    private static final String KEY = "pointify_s10_lab_mode";
    private final AtomicInteger mode = new AtomicInteger(0);
    private final AtomicInteger lastReturned = new AtomicInteger(-1);
    private final AtomicBoolean initialized = new AtomicBoolean();
    private final AtomicBoolean observed = new AtomicBoolean();

    // Vector 2.2 retains VectorContext (null tag), not arbitrary module log tags.
    // Report to retained module logs as well as Logcat. Never fail the system
    // callback merely because diagnostic logging itself fails.
    private void report(String message) {
        Log.i(TAG, message);
        try { log(Log.INFO, null, TAG + ": " + message); } catch (Throwable ignored) { }
    }

    private void reportError(String message) {
        Log.e(TAG, message);
        try { log(Log.ERROR, null, TAG + ": " + message); } catch (Throwable ignored) { }
    }

    private void reportError(String message, Throwable error) {
        Log.e(TAG, message, error);
        try { log(Log.ERROR, null, TAG + ": " + message, error); } catch (Throwable ignored) { }
    }

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        report("LAB_0_3 MODULE_LOADED process=" + param.getProcessName()
                + " systemServer=" + param.isSystemServer());
    }

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        report("LAB_0_3 SYSTEM_SERVER_STARTING");
        if (!isExactS10()) {
            report("SKIP_UNSUPPORTED_DEVICE sdk=" + Build.VERSION.SDK_INT
                    + " type=" + Build.TYPE + " device=" + Build.DEVICE
                    + " model=" + Build.MODEL + " fingerprint=" + Build.FINGERPRINT);
            return;
        }
        try {
            report("RESOLVING_INPUT_MANAGER");
            Class<?> cache = Class.forName("com.android.server.input.InputManagerService", false,
                    param.getClassLoader());
            Method target = cache.getDeclaredMethod("getPointerIcon", int.class);
            if (target.getReturnType() != PointerIcon.class) {
                reportError("SKIP_UNEXPECTED_SIGNATURE");
                return;
            }
            Method running = cache.getDeclaredMethod("systemRunning");
            Field contextField = field(cache, "mContext");
            Field handlerField = field(cache, "mHandler");
            Field nativeField = field(cache, "mPtr");
            Method reload = cache.getDeclaredMethod("nativeReloadPointerIcons", long.class);
            reload.setAccessible(true);
            report("INPUT_MANAGER_ABI_RESOLVED");
            PointerIcon magenta = icon(Color.MAGENTA, true);
            PointerIcon cyan = icon(Color.CYAN, false);
            hook(target).intercept(chain -> {
                Object result = chain.proceed();
                if (observed.compareAndSet(false, true)) report("HOOK_INVOKED");
                if (!(result instanceof PointerIcon)) return result;
                int selected = mode.get();
                if (lastReturned.getAndSet(selected) != selected) {
                    report("ARROW_MODE_RETURNED=" + selected);
                }
                if (selected == 1) return magenta;
                if (selected == 2) return cyan;
                return result;
            });
            hook(running).intercept(chain -> {
                Object result = chain.proceed();
                if (initialized.compareAndSet(false, true)) {
                    try {
                        Object instance = chain.getThisObject();
                        Context context = (Context) contextField.get(instance);
                        Handler handler = (Handler) handlerField.get(instance);
                        long nativePtr = nativeField.getLong(instance);
                        // Do not hold the Java pointer-cache lock while invoking native reload.
                        // The observer is delivered on the existing input UI handler.
                        Runnable autoRestore = () -> {
                            if (mode.getAndSet(0) == 0) return;
                            try {
                                reload.invoke(null, nativePtr);
                                report("AUTO_RESTORED");
                            } catch (Throwable error) {
                                reportError("AUTO_RESTORE_FAILED", error);
                            }
                        };
                        ContentObserver observer = new ContentObserver(handler) {
                            @Override public void onChange(boolean selfChange) {
                                try {
                                    int selected = Settings.Global.getInt(
                                            context.getContentResolver(), KEY, 0);
                                    if (selected != 1 && selected != 2) selected = 0;
                                    handler.removeCallbacks(autoRestore);
                                    if (selected != 0) handler.postDelayed(autoRestore, 30000);
                                    if (mode.getAndSet(selected) == selected) return;
                                    report("MODE_CHANGED=" + selected);
                                    reload.invoke(null, nativePtr);
                                    report("NATIVE_RELOAD_REQUESTED=" + selected);
                                } catch (Throwable error) {
                                    mode.set(0);
                                    reportError("MODE_CHANGE_FAILED", error);
                                }
                            }
                        };
                        context.getContentResolver().registerContentObserver(
                                Settings.Global.getUriFor(KEY), false, observer);
                        report("CONTROL_READY");
                    } catch (Throwable error) {
                        mode.set(0);
                        reportError("CONTROL_INIT_FAILED", error);
                    }
                }
                return result;
            });
            report("HOOK_INSTALLED " + target);
        } catch (Throwable error) {
            mode.set(0);
            reportError("HOOK_INSTALL_FAILED", error);
        }
    }

    private static boolean isExactS10() {
        return Build.VERSION.SDK_INT == 31 && "SM-G973F".equals(Build.MODEL)
                && "beyond1".equals(Build.DEVICE)
                && "arm64-v8a".equals(Build.SUPPORTED_ABIS[0])
                && "samsung/beyond1ltexx/beyond1:12/SP1A.210812.016/G973FXXSGHWC1:user/release-keys".equals(Build.FINGERPRINT);
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static PointerIcon icon(int color, boolean ring) {
        Bitmap bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(6f);
        if (ring) canvas.drawCircle(24f, 24f, 17f, paint);
        else {
            canvas.drawLine(8f, 24f, 40f, 24f, paint);
            canvas.drawLine(24f, 8f, 24f, 40f, paint);
        }
        return PointerIcon.create(bitmap, 24f, 24f);
    }
}
