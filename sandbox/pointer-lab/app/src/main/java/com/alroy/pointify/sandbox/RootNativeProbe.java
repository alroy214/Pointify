package com.alroy.pointify.sandbox;

import android.os.IBinder;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.TreeSet;

/** Entry point for a short-lived root app_process. Never calls pointer setters. */
public final class RootNativeProbe {
    private RootNativeProbe() {}

    public static void main(String[] args) {
        int uid = android.os.Process.myUid();
        System.out.println("Root helper UID=" + uid + " SDK=" + android.os.Build.VERSION.SDK_INT);
        if (uid != 0) {
            System.out.println("ABORT: root not confirmed");
            return;
        }
        for (String name : new String[] {"android.view.PointerIcon",
                "android.hardware.input.InputManager",
                "android.hardware.input.InputManagerGlobal",
                "android.hardware.input.IInputManager",
                "android.hardware.input.IInputManager$Stub",
                "android.hardware.input.IInputManager$Stub$Proxy"}) {
            inspect(name);
        }
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method get = sm.getMethod("getService", String.class);
            IBinder binder = (IBinder) get.invoke(null, "input");
            System.out.println("input binder: " + (binder == null ? "unavailable"
                : binder.getInterfaceDescriptor() + " | alive=" + binder.isBinderAlive()));
        } catch (Exception | LinkageError e) {
            System.out.println("input binder query failed: " + e);
        }
        System.out.println("END: no pointer setter invoked");
    }

    private static void inspect(String name) {
        try {
            TreeSet<String> matches = new TreeSet<>();
            for (Method m : Class.forName(name).getDeclaredMethods()) {
                String n = m.getName().toLowerCase(Locale.ROOT);
                if (n.contains("pointer") || n.contains("cursor")) {
                    matches.add(m.toString());
                }
            }
            System.out.println(name + ": " + matches.size() + " visible methods");
            for (String match : matches) System.out.println("  " + match);
        } catch (Exception | LinkageError e) {
            System.out.println(name + ": " + e);
        }
    }
}
