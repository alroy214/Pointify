package com.alroy.pointify.enabler;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.SystemClock;
import java.util.UUID;

/** Internal binder rendezvous. No cursor commands or exported data operations. */
public final class BridgeProvider extends ContentProvider {
    static final String PACKAGE = "com.alroy.pointify.enabler";
    static final String MAIN = "com.alroy.pointify";
    static final Uri URI = Uri.parse("content://" + PACKAGE + ".bridge");
    private volatile IBinder endpoint;
    private volatile long hostReadyAt = -1L;
    private final String instanceId = UUID.randomUUID().toString();

    @Override public boolean onCreate() { return true; }

    static boolean trustedMain(Context context, int uid) {
        try {
            PackageManager pm = context.getPackageManager();
            String[] packages = pm.getPackagesForUid(uid);
            return packages != null && packages.length == 1 && MAIN.equals(packages[0])
                    && pm.getPackageUid(MAIN, 0) == uid
                    && pm.checkSignatures(MAIN, PACKAGE) == PackageManager.SIGNATURE_MATCH;
        } catch (Exception error) {
            return false;
        }
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        Bundle result = new Bundle();
        // Companion-only diagnostics. Never returns the endpoint or accepts cursor commands.
        if ("health".equals(method) && uid == Process.myUid()) {
            IBinder current = endpoint;
            boolean alive = current != null && current.isBinderAlive();
            result.putBoolean("bridgePresent", alive);
            result.putLong("hostReadyAt", alive ? hostReadyAt : -1L);
            return result;
        }
        if ("publish".equals(method) && uid == Process.SYSTEM_UID) {
            if (extras == null || extras.getBinder("endpoint") == null) {
                throw new IllegalArgumentException("Missing endpoint");
            }
            IBinder next = extras.getBinder("endpoint");
            if (endpoint != next) hostReadyAt = -1L;
            endpoint = next;
            result.putBoolean("ok", true);
            result.putString("instanceId", instanceId);
            return result;
        }
        if ("hostReady".equals(method) && trustedMain(getContext(), uid)) {
            IBinder current = endpoint;
            if (current != null && current.isBinderAlive()) hostReadyAt = SystemClock.elapsedRealtime();
            return result;
        }
        if ("connect".equals(method) && trustedMain(getContext(), uid)) {
            IBinder current = endpoint;
            if (current != null && current.isBinderAlive()) result.putBinder("endpoint", current);
            return result;
        }
        throw new SecurityException("Unauthorized bridge access");
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
