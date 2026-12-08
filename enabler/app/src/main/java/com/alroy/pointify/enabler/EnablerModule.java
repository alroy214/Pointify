package com.alroy.pointify.enabler;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.PointerIcon;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Emulator-only integrated trial. No physical-device activation. */
public final class EnablerModule extends XposedModule {
    private static final String TAG = "PointifyEnabler";
    private final AtomicReference<PointerIcon> cursor = new AtomicReference<>();
    private final AtomicBoolean initialized = new AtomicBoolean();

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        if (!isLabEmulator()) return;
        BackendSpec spec = BackendSpec.forSdk(Build.VERSION.SDK_INT);
        if (spec == null) return;
        try {
            Class<?> owner = Class.forName(spec.owner, false, param.getClassLoader());
            boolean singleArgument = spec.arguments == 1;
            boolean nativePtrBackend = spec == BackendSpec.LEGACY;
            Method callback = singleArgument ? owner.getDeclaredMethod(spec.callback, int.class)
                    : owner.getDeclaredMethod(spec.callback, int.class, int.class);
            if (callback.getReturnType() != PointerIcon.class) return;
            Field contextField = field(owner, "mContext");
            Field handlerField = field(owner, singleArgument ? "mHandler" : "mUiThreadHandler");
            Field nativeField = field(owner, nativePtrBackend ? "mPtr" : "mNative");
            Method reload = nativePtrBackend ? owner.getDeclaredMethod("nativeReloadPointerIcons", long.class)
                    : nativeField.getType().getDeclaredMethod("reloadPointerIcons");
            reload.setAccessible(true);
            hook(callback).intercept(chain -> {
                Object original = chain.proceed();
                PointerIcon selected = cursor.get();
                return selected != null && original instanceof PointerIcon &&
                        (singleArgument || ((Integer) chain.getArg(1)) == PointerIcon.TYPE_ARROW)
                        ? selected : original;
            });
            hook(owner.getDeclaredMethod("systemRunning")).intercept(chain -> {
                Object result = chain.proceed();
                if (initialized.compareAndSet(false, true)) {
                    try {
                        Object instance = chain.getThisObject();
                        Context context = (Context) contextField.get(instance);
                        Handler handler = (Handler) handlerField.get(instance);
                        Object nativeTarget = nativeField.get(instance);
                        Runnable refresh = () -> {
                            try {
                                if (nativePtrBackend) reload.invoke(null, nativeTarget);
                                else reload.invoke(nativeTarget);
                            } catch (ReflectiveOperationException error) {
                                throw new IllegalStateException(error);
                            }
                        };
                        CursorEndpoint endpoint = new CursorEndpoint(context, handler, refresh, cursor);
                        // Publish after boot, outside systemRunning and without input locks.
                        handler.postDelayed(new Runnable() {
                            @Override public void run() {
                                try {
                                    Bundle request = new Bundle();
                                    request.putBinder("endpoint", endpoint);
                                    Bundle response = context.getContentResolver().call(
                                            BridgeProvider.URI, "publish", null, request);
                                    if (response != null && response.getBoolean("ok")) {
                                        Log.i(TAG, "BRIDGE_PUBLISHED");
                                        return;
                                    }
                                } catch (RuntimeException error) {
                                    Log.w(TAG, "BRIDGE_NOT_READY", error);
                                }
                            }
                        }, 10000);
                    } catch (Throwable error) {
                        Log.e(TAG, "BRIDGE_INIT_FAILED", error);
                    }
                }
                return result;
            });
            Log.i(TAG, "BACKEND_HOOK_INSTALLED " + spec);
        } catch (Throwable error) {
            cursor.set(null);
            Log.e(TAG, "BACKEND_UNAVAILABLE", error);
        }
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage() || !BridgeProvider.MAIN.equals(param.getPackageName())
                || !isLabEmulator() || BackendSpec.forSdk(Build.VERSION.SDK_INT) == null) return;
        try {
            // Preserve the native Samsung route; never replace an available OEM implementation.
            try {
                PointerIcon.class.getMethod("semSetDefaultPointerIcon", int.class, PointerIcon.class);
                return;
            } catch (NoSuchMethodException absent) { /* AOSP path */ }
            ClassLoader loader = param.getClassLoader();
            Class<?> engine = Class.forName("com.alroy.pointify.engine.SamsungEngine", false, loader);
            Class<?> status = Class.forName("com.alroy.pointify.engine.EnablerStatus", false, loader);
            Class<?> submitted = Class.forName("com.alroy.pointify.engine.EngineResult$Submitted", false, loader);
            Field submittedInstance = submitted.getField("INSTANCE");
            Method available = engine.getDeclaredMethod("getAvailable");
            Method apply = engine.getDeclaredMethod("apply", PointerIcon.class);
            Method restore = engine.getDeclaredMethod("restore");
            Method active = status.getDeclaredMethod("isActive");
            Method supported = status.getDeclaredMethod("isSupported");
            CursorIconCodec codec = new CursorIconCodec();
            // Install action interception before readiness, so an incomplete hook cannot report active.
            hook(apply).intercept(chain -> {
                try {
                    CursorPayload payload = codec.capture((PointerIcon) chain.getArg(0));
                    if (BridgeClient.transact(application(), CursorEndpoint.APPLY, payload.encode())) {
                        return submittedInstance.get(null);
                    }
                } catch (Exception error) {
                    Log.w(TAG, "APPLY_NOT_SUBMITTED", error);
                }
                return chain.proceed();
            });
            hook(restore).intercept(chain -> {
                if (BridgeClient.transact(application(), CursorEndpoint.RESTORE, null)) {
                    return submittedInstance.get(null);
                }
                return chain.proceed();
            });
            hook(available).intercept(chain -> Boolean.TRUE.equals(chain.proceed()) || connected());
            hook(active).intercept(chain -> connected());
            hook(supported).intercept(chain -> connected());
            Log.i(TAG, "POINTIFY_HOOKS_INSTALLED");
        } catch (Throwable error) {
            Log.e(TAG, "POINTIFY_HOOKS_UNAVAILABLE", error);
        }
    }

    private static boolean connected() {
        return BridgeClient.transact(application(), CursorEndpoint.STATUS, null);
    }

    private static Context application() {
        try {
            return (Context) Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
        } catch (ReflectiveOperationException error) {
            return null;
        }
    }

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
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
