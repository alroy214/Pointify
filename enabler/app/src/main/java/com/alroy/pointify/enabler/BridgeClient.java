package com.alroy.pointify.enabler;

import android.content.Context;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;

/** Runs only in injected Pointify; never retries a mutation with an ambiguous outcome. */
final class BridgeClient {
    static boolean status(Context context) {
        return transact(context, CursorEndpoint.STATUS, null, 0) == BoundedMutation.Outcome.ACCEPTED;
    }

    static BoundedMutation.Outcome mutate(Context context, int code, byte[] bytes, long deadline) {
        return transact(context, code, bytes, deadline);
    }

    private static BoundedMutation.Outcome transact(Context context, int code, byte[] bytes, long deadline) {
        if (context == null) return BoundedMutation.Outcome.REJECTED;
        boolean sent = false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            Bundle response = context.getContentResolver().call(BridgeProvider.URI, "connect", null, null);
            IBinder endpoint = response == null ? null : response.getBinder("endpoint");
            if (endpoint == null) return BoundedMutation.Outcome.REJECTED;
            data.writeInterfaceToken(CursorEndpoint.DESCRIPTOR);
            if (code != CursorEndpoint.STATUS) {
                if (!CommandDeadline.valid(SystemClock.elapsedRealtime(), deadline)) {
                    return BoundedMutation.Outcome.REJECTED;
                }
                data.writeLong(deadline);
            }
            if (code == CursorEndpoint.APPLY) data.writeByteArray(bytes);
            sent = true;
            if (!endpoint.transact(code, data, reply, 0)) return BoundedMutation.Outcome.UNKNOWN;
            reply.readException();
            return reply.readInt() == 1 ? BoundedMutation.Outcome.ACCEPTED : BoundedMutation.Outcome.REJECTED;
        } catch (Exception error) {
            return sent ? BoundedMutation.Outcome.UNKNOWN : BoundedMutation.Outcome.REJECTED;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
