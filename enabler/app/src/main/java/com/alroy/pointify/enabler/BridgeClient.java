package com.alroy.pointify.enabler;

import android.content.Context;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;

/** Runs only in the injected Pointify process. Main app has no dependency on this class. */
final class BridgeClient {
    static boolean transact(Context context, int code, byte[] bytes) {
        if (context == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            Bundle response = context.getContentResolver().call(BridgeProvider.URI, "connect", null, null);
            IBinder endpoint = response == null ? null : response.getBinder("endpoint");
            if (endpoint == null) return false;
            data.writeInterfaceToken(CursorEndpoint.DESCRIPTOR);
            if (code == CursorEndpoint.APPLY) data.writeByteArray(bytes);
            if (!endpoint.transact(code, data, reply, 0)) return false;
            reply.readException();
            return reply.readInt() == 1;
        } catch (Exception error) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
