package dev.tanzir.pocketserver.functions;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Main-process FunctionEngine client that binds to IsolatedFunctionService
 * (android:isolatedProcess="true") and executes functions over Binder IPC.
 */
public final class IsolatedFunctionClient implements FunctionEngine {
    private final Context appContext;
    private final AtomicReference<IBinder> remote = new AtomicReference<>();

    public IsolatedFunctionClient(Context context) {
        this.appContext = context.getApplicationContext();
    }

    @Override
    public FunctionIpc.InvokeResponse evaluate(FunctionIpc.InvokeRequest request, HostDispatcher hostDispatcher) {
        IBinder service = ensureBound();
        if (service == null) {
            return FunctionIpc.InvokeResponse.error(503, "Isolated function runtime unavailable");
        }
        Binder hostCallbackBinder = new Binder() {
            @Override
            protected boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags)
                    throws RemoteException {
                if (code == IsolatedFunctionService.TRANSACTION_HOST_CALL) {
                    data.enforceInterface(IsolatedFunctionService.DESCRIPTOR);
                    String callJson = data.readString();
                    String resultJson = hostDispatcher.handleCall(callJson);
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeString(resultJson);
                    }
                    return true;
                }
                return super.onTransact(code, data, reply, flags);
            }
        };

        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IsolatedFunctionService.DESCRIPTOR);
            data.writeString(request.toJson());
            data.writeStrongBinder(hostCallbackBinder);
            service.transact(IsolatedFunctionService.TRANSACTION_EVALUATE, data, reply, 0);
            reply.readException();
            String respJson = reply.readString();
            return respJson != null
                    ? FunctionIpc.InvokeResponse.fromJson(respJson)
                    : FunctionIpc.InvokeResponse.error(500, "Empty isolated reply");
        } catch (RemoteException e) {
            remote.set(null);
            return FunctionIpc.InvokeResponse.error(503, "Function process crashed or disconnected");
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private IBinder ensureBound() {
        IBinder cur = remote.get();
        if (cur != null && cur.isBinderAlive()) return cur;
        CountDownLatch latch = new CountDownLatch(1);
        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                remote.set(service);
                latch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                remote.set(null);
            }
        };
        Intent intent = new Intent(appContext, IsolatedFunctionService.class);
        if (!appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)) {
            return null;
        }
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return remote.get();
    }
}
