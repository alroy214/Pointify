package com.alroy.pointify.enabler;

import android.content.Context;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.PointerIcon;
import java.util.concurrent.atomic.AtomicReference;

/** System-server endpoint. All changes are validated, serialized on the input handler. */
final class CursorEndpoint extends Binder {
    private static final String TAG = "PointifyEnabler";
    static final String DESCRIPTOR = "com.alroy.pointify.enabler.internal.v2";
    static final int STATUS = IBinder.FIRST_CALL_TRANSACTION;
    static final int APPLY = STATUS + 1;
    static final int RESTORE = STATUS + 2;
    private final Context context;
    private final Handler handler;
    private final Runnable reload;
    private final CursorIconCodec codec;
    private final AtomicReference<PointerIcon> current;
    private volatile boolean ready = true;
    private final BridgeLease lease = new BridgeLease();
    private final Runnable expireLease = this::checkExpiry;

    // Serialize publication transitions and command admission only, never native reload or Binder I/O.
    synchronized boolean publicationSucceeded() {
        if (!ready) return false;
        long now = SystemClock.uptimeMillis();
        if (lease.hasPublication() && lease.token(now) == 0) publicationLost();
        if (!ready) return false;
        lease.renew(now);
        handler.removeCallbacks(expireLease);
        if (!handler.postAtTime(expireLease, lease.deadline())) {
            publicationLost();
            return false;
        }
        return true;
    }

    private synchronized void checkExpiry() {
        if (lease.hasPublication() && lease.token(SystemClock.uptimeMillis()) == 0) {
            publicationLost();
        }
    }

    synchronized void publicationLost() {
        if (!lease.lose()) return;
        handler.removeCallbacks(expireLease);
        // Invalidate old commands before scheduling restoration. New-generation commands queue after it.
        if (!handler.post(() -> {
            if (current.getAndSet(null) == null) return;
            try {
                reload.run();
                Log.i(TAG, "CURSOR_RESTORED_BRIDGE_LOST");
            } catch (RuntimeException error) {
                ready = false;
                Log.e(TAG, "RELOAD_FAILED", error);
            }
        })) {
            ready = false;
            current.set(null);
            Log.e(TAG, "RESTORE_HANDLER_UNAVAILABLE");
        }
    }

    private synchronized long generation() {
        return ready ? lease.token(SystemClock.uptimeMillis()) : 0;
    }

    private synchronized boolean enqueue(long token, long deadline, Runnable command) {
        if (token == 0 || token != generation() || !CommandDeadline.valid(SystemClock.elapsedRealtime(), deadline)) return false;
        return handler.post(() -> {
            if (token == generation() && CommandDeadline.valid(SystemClock.elapsedRealtime(), deadline)) {
                command.run();
            }
        });
    }

    CursorEndpoint(Context context, Handler handler, Runnable reload, AtomicReference<PointerIcon> current) {
        this.context = context;
        this.handler = handler;
        this.reload = reload;
        this.current = current;
        this.codec = new CursorIconCodec();
        attachInterface(null, DESCRIPTOR);
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code != STATUS && code != APPLY && code != RESTORE) {
            return super.onTransact(code, data, reply, flags);
        }
        if (!BridgeProvider.trustedMain(context, Binder.getCallingUid())) {
            throw new SecurityException("Unauthorized cursor caller");
        }
        data.enforceInterface(DESCRIPTOR);
        boolean accepted = false;
        try {
            long token = generation();
            if (code == STATUS) {
                accepted = token != 0 && data.dataAvail() == 0;
            } else if (token != 0) {
                if (data.dataAvail() < Long.BYTES) throw new IllegalArgumentException("Missing deadline");
                long deadline = data.readLong();
                if (!CommandDeadline.valid(SystemClock.elapsedRealtime(), deadline)) {
                    throw new IllegalArgumentException("Expired or excessive command deadline");
                }
                PointerIcon next = null;
                if (code == APPLY) {
                    if (data.dataAvail() > CursorPayload.MAX_BYTES + 4) throw new IllegalArgumentException("Oversize");
                    next = codec.materialize(CursorPayload.decode(data.createByteArray()));
                }
                if (data.dataAvail() != 0) throw new IllegalArgumentException("Trailing data");
                final PointerIcon selected = next;
                accepted = enqueue(token, deadline, () -> {
                    current.set(selected);
                    try {
                        reload.run();
                        Log.i(TAG, selected == null ? "CURSOR_RESTORED" : "CURSOR_APPLIED");
                    } catch (RuntimeException error) {
                        ready = false;
                        current.set(null);
                        Log.e(TAG, "RELOAD_FAILED", error);
                        try { reload.run(); } catch (RuntimeException ignored) { }
                    }
                });
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "REQUEST_REJECTED", error);
        }
        reply.writeNoException();
        reply.writeInt(accepted ? 1 : 0);
        return true;
    }
}
