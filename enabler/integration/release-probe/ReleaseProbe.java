package com.alroy.pointify.releaseprobe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;
import android.view.PointerIcon;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/** Dependency-free platform instrumentation; never assumes the target retains Kotlin or AndroidX. */
public final class ReleaseProbe extends Instrumentation {
    private static final Uri URI = Uri.parse("content://com.alroy.pointify.enabler.bridge");
    private static final String DESCRIPTOR = "com.alroy.pointify.enabler.internal.v2";
    private String probe;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        probe = arguments == null ? null : arguments.getString("probe");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context context = getTargetContext();
            check("com.alroy.pointify".equals(context.getPackageName()), "Incorrect target package");
            check((context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0,
                    "Expected non-debuggable release");
            if ("signedReleaseHostAndProtocol".equals(probe)) {
                signedReleaseHostAndProtocol(context);
            } else if ("wrongSignerCannotConnect".equals(probe)) {
                wrongSignerCannotConnect(context);
            } else {
                throw new AssertionError("Unknown probe");
            }
            result.putString("release_probe", "PASS:" + probe);
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("release_probe", "FAIL:" + probe);
            result.putString("stack", Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static void check(boolean expected, String message) {
        if (!expected) throw new AssertionError(message);
    }

    private interface Body { void write(Parcel data); }

    private static boolean call(IBinder endpoint, int code, String token, Body body) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(token);
            if (body != null) body.write(data);
            check(endpoint.transact(code, data, reply, 0), "Transaction unavailable");
            reply.readException();
            return reply.readInt() == 1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void signedReleaseHostAndProtocol(Context context) throws Exception {
        ClassLoader loader = context.getClassLoader();
        Class<?> status = Class.forName("com.alroy.pointify.engine.EnablerStatus", false, loader);
        check(Boolean.TRUE.equals(status.getDeclaredMethod("isActive").invoke(null)), "Inactive release hook");
        Class<?> type = Class.forName("com.alroy.pointify.engine.SamsungEngine", false, loader);
        Constructor<?> ctor = type.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object engine = ctor.newInstance();
        Object submitted = Class.forName("com.alroy.pointify.engine.EngineResult$Submitted", false, loader)
                .getField("INSTANCE").get(null);
        Method restore = type.getDeclaredMethod("restore");
        Method apply = type.getDeclaredMethod("apply", PointerIcon.class);
        check(Boolean.TRUE.equals(type.getDeclaredMethod("getAvailable").invoke(engine)), "Engine unavailable");
        Bundle response = context.getContentResolver().call(URI, "connect", null, null);
        IBinder endpoint = response == null ? null : response.getBinder("endpoint");
        check(endpoint != null, "Trusted release endpoint missing");
        int statusCode = IBinder.FIRST_CALL_TRANSACTION, applyCode = statusCode + 1, restoreCode = statusCode + 2;
        check(call(endpoint, statusCode, DESCRIPTOR, null), "Valid status refused");
        check(!call(endpoint, statusCode, DESCRIPTOR, p -> p.writeInt(123)), "Trailing status accepted");
        check(!call(endpoint, restoreCode, DESCRIPTOR,
                p -> p.writeLong(SystemClock.elapsedRealtime() - 1)), "Expired restore accepted");
        check(!call(endpoint, restoreCode, DESCRIPTOR,
                p -> p.writeLong(SystemClock.elapsedRealtime() + 60_000)), "Excessive deadline accepted");
        check(!call(endpoint, restoreCode, DESCRIPTOR, p -> {
            p.writeLong(SystemClock.elapsedRealtime() + 4000); p.writeInt(123);
        }), "Trailing restore accepted");
        check(!call(endpoint, applyCode, DESCRIPTOR, p -> {
            p.writeLong(SystemClock.elapsedRealtime() + 4000); p.writeByteArray(new byte[] {1, 2, 3});
        }), "Malformed payload accepted");
        check(!call(endpoint, applyCode, DESCRIPTOR, p -> {
            p.writeLong(SystemClock.elapsedRealtime() + 4000); p.writeByteArray(new byte[650_000]);
        }), "Oversize payload accepted");
        try {
            call(endpoint, statusCode, "com.alroy.pointify.enabler.internal.v1", null);
            throw new AssertionError("Obsolete protocol accepted");
        } catch (SecurityException expected) { }
        Bitmap bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(Color.MAGENTA);
        try {
            check(submitted == apply.invoke(engine, PointerIcon.create(bitmap, 24f, 24f)), "Release apply refused");
            Thread.sleep(1000);
        } finally {
            try {
                check(submitted == restore.invoke(engine), "Release restore refused");
                Thread.sleep(1000);
            } finally {
                bitmap.recycle();
            }
        }
    }

    private static void wrongSignerCannotConnect(Context context) {
        try {
            context.getContentResolver().call(URI, "connect", null, null);
            throw new AssertionError("Wrong certificate accepted for exact host package");
        } catch (SecurityException expected) { }
    }
}
