package com.alroy.pointify.enabler;

import android.os.Build;
import android.util.Log;
import android.view.PointerIcon;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;

/** Development milestone: passive discovery only, no system writes or exposed command endpoint. */
public final class EnablerModule extends XposedModule {
    private static final String TAG = "PointifyEnabler";

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        if (!isLabEmulator()) return;
        BackendSpec spec = BackendSpec.forSdk(Build.VERSION.SDK_INT);
        if (spec == null) return;
        try {
            Class<?> owner = Class.forName(spec.owner, false, param.getClassLoader());
            Method callback = spec.arguments == 1
                    ? owner.getDeclaredMethod(spec.callback, int.class)
                    : owner.getDeclaredMethod(spec.callback, int.class, int.class);
            if (callback.getReturnType() != PointerIcon.class) return;
            // Resolve both known backends without changing the system cursor.
            // Actual interception and activation require authenticated internal transport.
            Log.i(TAG, "BACKEND_DISCOVERED " + spec.name() + " " + callback);
        } catch (Throwable error) {
            Log.e(TAG, "BACKEND_UNAVAILABLE", error);
        }
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage() || !"com.alroy.pointify".equals(param.getPackageName())
                || !isLabEmulator()) return;
        // No status spoofing or command hooks until the backend is genuinely ready.
        Log.i(TAG, "POINTIFY_SCOPE_DISCOVERED");
    }

    private static boolean isLabEmulator() {
        if (!"userdebug".equals(Build.TYPE)) return false;
        try {
            Method get = Class.forName("android.os.SystemProperties").getMethod("get", String.class);
            return "1".equals(get.invoke(null, "ro.kernel.qemu"))
                    && "x86_64".equals(get.invoke(null, "ro.product.cpu.abi"));
        } catch (Throwable ignored) {
            return false;
        }
    }
}
