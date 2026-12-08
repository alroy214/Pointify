package com.alroy.pointify.vectorlab;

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

/** Disposable intermediate API AVDs only. Settings.Global is a lab control, not a production interface. */
public final class ProbeModule extends XposedModule {
    private static final String TAG = "PointifyVectorLab";
    private static final String KEY = "pointify_vector_lab_mode";
    private final AtomicInteger mode = new AtomicInteger(0);
    private final AtomicInteger lastReturned = new AtomicInteger(-1);
    private final AtomicBoolean initialized = new AtomicBoolean();
    private final AtomicBoolean observed = new AtomicBoolean();

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        Log.i(TAG, "MODULE_LOADED process=" + param.getProcessName()
                + " systemServer=" + param.isSystemServer());
    }

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        int sdk = Build.VERSION.SDK_INT;
        if (!(sdk == 30 || sdk == 32 || sdk == 33 || sdk == 34 || sdk == 35) || !"userdebug".equals(Build.TYPE)
                || !isDisposableEmulator()) {
            Log.i(TAG, "SKIP_UNSUPPORTED_DEVICE sdk=" + Build.VERSION.SDK_INT
                    + " type=" + Build.TYPE + " device=" + Build.DEVICE);
            return;
        }
        try {
            boolean modern = sdk == 35;
            boolean nativePtrBackend = sdk <= 32;
            Class<?> cache = Class.forName(modern ? "com.android.server.input.PointerIconCache"
                    : "com.android.server.input.InputManagerService", false, param.getClassLoader());
            Method target = modern ? cache.getDeclaredMethod("getLoadedPointerIcon", int.class, int.class)
                    : cache.getDeclaredMethod("getPointerIcon", int.class);
            if (target.getReturnType() != PointerIcon.class) {
                Log.e(TAG, "SKIP_UNEXPECTED_SIGNATURE");
                return;
            }
            Method running = cache.getDeclaredMethod("systemRunning");
            Field contextField = field(cache, "mContext");
            Field handlerField = field(cache, modern ? "mUiThreadHandler" : "mHandler");
            Field nativeField = field(cache, nativePtrBackend ? "mPtr" : "mNative");
            Method reload = nativePtrBackend ? cache.getDeclaredMethod("nativeReloadPointerIcons", long.class)
                    : nativeField.getType().getDeclaredMethod("reloadPointerIcons");
            reload.setAccessible(true);
            PointerIcon magenta = icon(Color.MAGENTA, true);
            PointerIcon cyan = icon(Color.CYAN, false);
            hook(target).intercept(chain -> {
                Object result = chain.proceed();
                if (observed.compareAndSet(false, true)) Log.i(TAG, "HOOK_INVOKED");
                if (!(result instanceof PointerIcon) || (modern && ((Integer) chain.getArg(1)) != PointerIcon.TYPE_ARROW)) return result;
                int selected = mode.get();
                if (lastReturned.getAndSet(selected) != selected) {
                    Log.i(TAG, "ARROW_MODE_RETURNED=" + selected);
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
                        Object nativeTarget = nativeField.get(instance);
                        // Do not hold the Java pointer-cache lock while invoking native reload.
                        // The observer is delivered on the existing input UI handler.
                        ContentObserver observer = new ContentObserver(handler) {
                            @Override public void onChange(boolean selfChange) {
                                try {
                                    int selected = Settings.Global.getInt(
                                            context.getContentResolver(), KEY, 0);
                                    if (selected != 1 && selected != 2) selected = 0;
                                    if (mode.getAndSet(selected) == selected) return;
                                    Log.i(TAG, "MODE_CHANGED=" + selected);
                                    if (nativePtrBackend) reload.invoke(null, nativeTarget);
                                    else reload.invoke(nativeTarget);
                                    Log.i(TAG, "NATIVE_RELOAD_REQUESTED=" + selected);
                                } catch (Throwable error) {
                                    mode.set(0);
                                    Log.e(TAG, "MODE_CHANGE_FAILED", error);
                                }
                            }
                        };
                        context.getContentResolver().registerContentObserver(
                                Settings.Global.getUriFor(KEY), false, observer);
                        Log.i(TAG, "CONTROL_READY");
                    } catch (Throwable error) {
                        mode.set(0);
                        Log.e(TAG, "CONTROL_INIT_FAILED", error);
                    }
                }
                return result;
            });
            Log.i(TAG, "HOOK_INSTALLED " + target);
        } catch (Throwable error) {
            mode.set(0);
            Log.e(TAG, "HOOK_INSTALL_FAILED", error);
        }
    }

    private static boolean isDisposableEmulator() {
        try {
            Class<?> props = Class.forName("android.os.SystemProperties");
            Method get = props.getMethod("get", String.class);
            return "1".equals(get.invoke(null, "ro.kernel.qemu"))
                    && "x86_64".equals(get.invoke(null, "ro.product.cpu.abi"));
        } catch (Throwable error) {
            Log.e(TAG, "EMULATOR_GUARD_FAILED", error);
            return false;
        }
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
