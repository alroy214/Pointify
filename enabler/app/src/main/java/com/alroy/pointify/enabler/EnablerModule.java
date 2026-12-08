package com.alroy.pointify.enabler;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.PointerIcon;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Field;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Optional native cursor backend; unsupported runtime signatures leave the original cursor intact. */
public final class EnablerModule extends XposedModule {
    private static final String TAG = "PointifyEnabler";
    private final AtomicReference<PointerIcon> cursor = new AtomicReference<>();
    private final AtomicBoolean initialized = new AtomicBoolean();

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        if (!eligibleRuntime()) return;
        BackendSpec spec = BackendSpec.forSdk(Build.VERSION.SDK_INT);
        if (spec == null) return;
        try {
            Class<?> owner = Class.forName(spec.owner, false, param.getClassLoader());
            boolean singleArgument = spec.arguments == 1;
            boolean nativePtrBackend = spec == BackendSpec.LEGACY;
            Method callback = singleArgument ? owner.getDeclaredMethod(spec.callback, int.class)
                    : owner.getDeclaredMethod(spec.callback, int.class, int.class);
            if (callback.getReturnType() != PointerIcon.class || Modifier.isStatic(callback.getModifiers())) return;
            Field contextField = field(owner, "mContext");
            Field handlerField = field(owner, singleArgument ? "mHandler" : "mUiThreadHandler");
            Field nativeField = field(owner, nativePtrBackend ? "mPtr" : "mNative");
            Method reload = nativePtrBackend ? owner.getDeclaredMethod("nativeReloadPointerIcons", long.class)
                    : nativeField.getType().getDeclaredMethod("reloadPointerIcons");
            Method running = owner.getDeclaredMethod("systemRunning");
            if (running.getReturnType() != void.class || Modifier.isStatic(running.getModifiers())
                    || !Context.class.isAssignableFrom(contextField.getType())
                    || !Handler.class.isAssignableFrom(handlerField.getType())
                    || Modifier.isStatic(contextField.getModifiers()) || Modifier.isStatic(handlerField.getModifiers())
                    || Modifier.isStatic(nativeField.getModifiers())
                    || (nativePtrBackend && nativeField.getType() != long.class)
                    || reload.getReturnType() != void.class
                    || Modifier.isStatic(reload.getModifiers()) != nativePtrBackend) {
                log(Log.WARN, null, TAG + ": UNSUPPORTED_BACKEND_ABI");
                return;
            }
            reload.setAccessible(true);
            hook(callback).intercept(chain -> {
                Object original = chain.proceed();
                PointerIcon selected = cursor.get();
                return selected != null && original instanceof PointerIcon &&
                        (singleArgument || ((Integer) chain.getArg(1)) == PointerIcon.TYPE_ARROW)
                        ? selected : original;
            });
            hook(running).intercept(chain -> {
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
                        // Binder/provider I/O must not block the input handler.
                        new BridgePublisher(context, endpoint).start();
                    } catch (Throwable error) {
                        Log.e(TAG, "BRIDGE_INIT_FAILED", error);
                        log(Log.ERROR, null, TAG + ": BRIDGE_INIT_FAILED", error);
                    }
                }
                return result;
            });
            Log.i(TAG, "BACKEND_HOOK_INSTALLED " + spec);
            log(Log.INFO, null, TAG + ": BACKEND_HOOK_INSTALLED " + spec);
        } catch (Throwable error) {
            cursor.set(null);
            Log.e(TAG, "BACKEND_UNAVAILABLE", error);
            log(Log.ERROR, null, TAG + ": BACKEND_UNAVAILABLE", error);
        }
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage() || !BridgeProvider.MAIN.equals(param.getPackageName())
                || !eligibleRuntime() || BackendSpec.forSdk(Build.VERSION.SDK_INT) == null) return;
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
            Class<?> failed = Class.forName("com.alroy.pointify.engine.EngineResult$Failed", false, loader);
            Constructor<?> failedResult = failed.getConstructor(String.class);
            Method available = engine.getDeclaredMethod("getAvailable");
            Method apply = engine.getDeclaredMethod("apply", PointerIcon.class);
            Method restore = engine.getDeclaredMethod("restore");
            Method active = status.getDeclaredMethod("isActive");
            Method supported = status.getDeclaredMethod("isSupported");
            CursorIconCodec codec = new CursorIconCodec();
            // Install action interception before readiness, so an incomplete hook cannot report active.
            hook(apply).intercept(chain -> {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    return failedResult.newInstance("Enabler requires a background request.");
                }
                final byte[] bytes;
                try {
                    bytes = codec.capture((PointerIcon) chain.getArg(0)).encode();
                } catch (Exception error) {
                    return failedResult.newInstance("Enabler rejected the cursor payload.");
                }
                return mutationResult(submittedInstance, failedResult, CursorEndpoint.APPLY, bytes);
            });
            hook(restore).intercept(chain -> {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    return failedResult.newInstance("Enabler requires a background request.");
                }
                return mutationResult(submittedInstance, failedResult, CursorEndpoint.RESTORE, null);
            });
            hook(available).intercept(chain -> Boolean.TRUE.equals(chain.proceed()) || connected());
            hook(active).intercept(chain -> connected());
            hook(supported).intercept(chain -> connected());
            Log.i(TAG, "POINTIFY_HOOKS_INSTALLED");
        } catch (Throwable error) {
            Log.e(TAG, "POINTIFY_HOOKS_UNAVAILABLE", error);
            log(Log.ERROR, null, TAG + ": POINTIFY_HOOKS_UNAVAILABLE", error);
        }
    }

    private static final BoundedStatus STATUS = new BoundedStatus(1500);
    private static final BoundedMutation MUTATIONS = new BoundedMutation(CommandDeadline.MAX_MS);

    private static Object mutationResult(Field submitted, Constructor<?> failed, int code, byte[] bytes)
            throws ReflectiveOperationException {
        long deadline = SystemClock.elapsedRealtime() + CommandDeadline.MAX_MS;
        BoundedMutation.Outcome result = MUTATIONS.submit(
                () -> BridgeClient.mutate(application(), code, bytes, deadline));
        switch (result) {
            case ACCEPTED: return submitted.get(null);
            case BUSY: return failed.newInstance("Previous Enabler request is still pending. No new command sent.");
            case UNKNOWN: return failed.newInstance("Enabler could not confirm the request. Check the pointer; restore explicitly when connected.");
            default: return failed.newInstance("Enabler did not accept the request.");
        }
    }

    private static boolean connected() {
        // Accidentally calling this hook on the UI thread must never wait on Binder.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false;
        return STATUS.query(() -> BridgeClient.status(application()));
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

    private static boolean eligibleRuntime() {
        if (RuntimeEligibility.pixel(Build.VERSION.SDK_INT, Build.TYPE, Build.MANUFACTURER,
                Build.BRAND, Build.MODEL, Build.SUPPORTED_ABIS)) return true;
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
