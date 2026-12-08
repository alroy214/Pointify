package com.alroy.pointify.vectorlab;

import android.os.Build;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Color;
import android.util.Log;
import android.view.PointerIcon;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/** Disposable AVD only. Replaces only the default arrow, preserving all other icons. */
public final class ProbeModule extends XposedModule {
    private static final String TAG = "PointifyVectorLab";
    private final AtomicBoolean observed = new AtomicBoolean();
    private final AtomicBoolean replaced = new AtomicBoolean();

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        Log.i(TAG, "MODULE_LOADED process=" + param.getProcessName()
                + " systemServer=" + param.isSystemServer());
    }

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        Log.i(TAG, "SYSTEM_SERVER_STARTING sdk=" + Build.VERSION.SDK_INT
                + " type=" + Build.TYPE + " device=" + Build.DEVICE);
        if (Build.VERSION.SDK_INT != 36 || !"userdebug".equals(Build.TYPE)
                || !"emu64xa".equals(Build.DEVICE)) {
            Log.i(TAG, "SKIP_UNSUPPORTED_DEVICE");
            return;
        }
        try {
            Class<?> cache = Class.forName("com.android.server.input.PointerIconCache", false,
                param.getClassLoader());
            Method target = cache.getDeclaredMethod("getLoadedPointerIcon", int.class, int.class);
            if (target.getReturnType() != PointerIcon.class) {
                Log.e(TAG, "SKIP_UNEXPECTED_SIGNATURE");
                return;
            }
            Bitmap bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(Color.MAGENTA);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(6f);
            canvas.drawCircle(24f, 24f, 17f, paint);
            PointerIcon testIcon = PointerIcon.create(bitmap, 24f, 24f);
            hook(target).intercept(chain -> {
                Object result = chain.proceed();
                if (observed.compareAndSet(false, true)) {
                    Log.i(TAG, "HOOK_INVOKED");
                }
                if (result instanceof PointerIcon && ((Integer) chain.getArg(1)) == PointerIcon.TYPE_ARROW) {
                    if (replaced.compareAndSet(false, true)) {
                        Log.i(TAG, "ARROW_REPLACED");
                    }
                    return testIcon;
                }
                return result;
            });
            Log.i(TAG, "HOOK_INSTALLED " + target);
        } catch (Throwable error) {
            Log.e(TAG, "HOOK_INSTALL_FAILED", error);
        }
    }
}
