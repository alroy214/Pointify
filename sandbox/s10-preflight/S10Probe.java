package com.alroy.pointify.physical;

import android.os.Build;
import android.os.Process;
import android.view.PointerIcon;
import dalvik.system.PathClassLoader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Read-only, no class initialization, hooks, Binder writes or system settings. */
public final class S10Probe {
    public static void main(String[] args) {
        if (Build.VERSION.SDK_INT != 31 || !"SM-G973F".equals(Build.MODEL)
                || !"beyond1".equals(Build.DEVICE) || Process.myUid() != 0) {
            throw new IllegalStateException("Expected rooted Galaxy S10 API31 only");
        }
        System.out.println("MODEL=" + Build.MODEL + " SDK=" + Build.VERSION.SDK_INT);
        System.out.println("FINGERPRINT=" + Build.FINGERPRINT);
        checkMethod(PointerIcon.class, "semSetDefaultPointerIcon", int.class, PointerIcon.class);
        String cp = args.length == 1 && !args[0].isEmpty() ? args[0] : "/system/framework/services.jar";
        System.out.println("SERVER_CLASSPATH=" + cp);
        try {
            ClassLoader loader = new PathClassLoader(cp, S10Probe.class.getClassLoader());
            Class<?> owner = Class.forName("com.android.server.input.InputManagerService", false, loader);
            Method callback = checkMethod(owner, "getPointerIcon", int.class);
            Method running = checkMethod(owner, "systemRunning");
            Field context = checkField(owner, "mContext");
            Field handler = checkField(owner, "mHandler");
            Field ptr = checkField(owner, "mPtr");
            Method reload = checkMethod(owner, "nativeReloadPointerIcons", long.class);
            boolean matches = callback != null && callback.getReturnType() == PointerIcon.class
                    && running != null && context != null
                    && android.content.Context.class.isAssignableFrom(context.getType())
                    && handler != null && android.os.Handler.class.isAssignableFrom(handler.getType())
                    && ptr != null && ptr.getType() == long.class
                    && reload != null && Modifier.isStatic(reload.getModifiers())
                    && reload.getReturnType() == void.class;
            System.out.println("LEGACY_SIGNATURE_MATCH=" + matches);
        } catch (Throwable error) {
            System.out.println("LEGACY_SIGNATURE_UNVERIFIED");
            error.printStackTrace(System.out);
        }
        System.out.println("END_READ_ONLY");
    }
    private static Method checkMethod(Class<?> owner, String name, Class<?>... args) {
        try {
            Method method = owner.getDeclaredMethod(name, args);
            System.out.println("FOUND " + method);
            return method;
        } catch (Throwable error) {
            System.out.println("UNAVAILABLE " + owner.getName() + "." + name + ": " + error);
            return null;
        }
    }
    private static Field checkField(Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            System.out.println("FOUND " + field);
            return field;
        } catch (Throwable error) {
            System.out.println("UNAVAILABLE " + owner.getName() + "." + name + ": " + error);
            return null;
        }
    }
}
