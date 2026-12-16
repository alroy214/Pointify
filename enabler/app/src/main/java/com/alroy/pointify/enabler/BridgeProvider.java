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
import java.security.MessageDigest;
import java.util.UUID;

/** Internal binder rendezvous. No cursor commands or exported data operations. */
public final class BridgeProvider extends ContentProvider {
    static final String PACKAGE = "com.alroy.pointify.enabler";
    static final String MAIN = "com.alroy.pointify";
    static final String PREVIEW = "com.alroy.pointify.preview";
    private static final String PREVIEW_CERT_SHA256 =
            "5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa";
    static final Uri URI = Uri.parse("content://" + PACKAGE + ".bridge");
    private volatile IBinder endpoint;
    private volatile long hostReadyAt = -1L;
    private final String instanceId = UUID.randomUUID().toString();

    @Override public boolean onCreate() { return true; }

    static boolean trustedMain(Context context, int uid) {
        try {
            PackageManager pm = context.getPackageManager();
            String[] packages = pm.getPackagesForUid(uid);
            if (packages == null || packages.length != 1) return false;
            String host = packages[0];
            return knownHost(host) && pm.getPackageUid(host, 0) == uid
                    && trustedHostSigner(pm, host);
        } catch (Exception error) {
            return false;
        }
    }

    static boolean knownHost(String host) {
        return MAIN.equals(host) || PREVIEW.equals(host);
    }

    static boolean trustedHostSigner(PackageManager pm, String host) {
        if (MAIN.equals(host)) {
            return pm.checkSignatures(MAIN, PACKAGE) == PackageManager.SIGNATURE_MATCH;
        }
        if (!PREVIEW.equals(host)) return false;
        try {
            android.content.pm.SigningInfo info = pm.getPackageInfo(
                    PREVIEW, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo;
            if (info == null || info.hasMultipleSigners()) return false;
            android.content.pm.Signature[] signers = info.getApkContentsSigners();
            if (signers == null || signers.length != 1) return false;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray());
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            return PREVIEW_CERT_SHA256.contentEquals(hex);
        } catch (PackageManager.NameNotFoundException | java.security.NoSuchAlgorithmException
                | SecurityException error) {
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
