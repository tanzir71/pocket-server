package dev.tanzir.pocketserver.functions;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Sandboxed service declared with android:isolatedProcess="true" in AndroidManifest.xml.
 * Cannot open sockets or touch app/SAF files; communicates strictly over Binder IPC.
 */
public final class IsolatedFunctionService extends Service {
    public static final String DESCRIPTOR = "dev.tanzir.pocketserver.functions.IIsolatedFunction";
    public static final int TRANSACTION_EVALUATE = IBinder.FIRST_CALL_TRANSACTION;
    public static final int TRANSACTION_HOST_CALL = IBinder.FIRST_CALL_TRANSACTION + 1;

    private final QuickJsNative engine = new QuickJsNative();

    private final Binder binder = new Binder() {
        @Override
        protected boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags)
                throws RemoteException {
            if (code == TRANSACTION_EVALUATE) {
                data.enforceInterface(DESCRIPTOR);
                String requestJson = data.readString();
                IBinder hostCallbackBinder = data.readStrongBinder();

                FunctionIpc.InvokeRequest req = FunctionIpc.InvokeRequest.fromJson(requestJson);
                FunctionIpc.InvokeResponse resp = engine.evaluate(req, hostCallJson -> {
                    if (hostCallbackBinder == null) return "{\"ok\":false,\"error\":\"No host callback\"}";
                    Parcel hData = Parcel.obtain();
                    Parcel hReply = Parcel.obtain();
                    try {
                        hData.writeInterfaceToken(DESCRIPTOR);
                        hData.writeString(hostCallJson);
                        hostCallbackBinder.transact(TRANSACTION_HOST_CALL, hData, hReply, 0);
                        hReply.readException();
                        String out = hReply.readString();
                        return out != null ? out : "{\"ok\":false,\"error\":\"Empty host reply\"}";
                    } catch (RemoteException e) {
                        return "{\"ok\":false,\"error\":\"Host IPC disconnected\"}";
                    } finally {
                        hData.recycle();
                        hReply.recycle();
                    }
                });

                if (reply != null) {
                    reply.writeNoException();
                    reply.writeString(resp.toJson());
                }
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }
}
