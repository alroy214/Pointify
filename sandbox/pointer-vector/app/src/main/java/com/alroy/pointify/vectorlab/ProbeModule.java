package com.alroy.pointify.vectorlab;

import android.os.Build;
import android.util.Log;
import android.view.PointerIcon;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/** Disposable AVD only. Observes one call, never changes the original result. */
public final class ProbeModule extends XposedModule {
    private static final String TAG = "PointifyVectorLab";
    private final AtomicBoolean observed = new AtomicBoolean();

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
            hook(target).intercept(chain -> {
                Object result = chain.proceed();
                if (observed.compareAndSet(false, true)) {
                    Log.i(TAG, "HOOK_INVOKED");
                }
                return result;
            });
            Log.i(TAG, "HOOK_INSTALLED " + target);
        } catch (Throwable error) {
            Log.e(TAG, "HOOK_INSTALL_FAILED", error);
        }
    }
}
