package tiiehenry.android.snapshot.provider.service;

import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.topjohnwu.superuser.ipc.RootService;

import java.util.concurrent.ConcurrentHashMap;

import tiiehenry.android.snapshot.app.IServiceClient;

public class SnapShotRootServiceClient extends IServiceClient<ISnapShotRootService> {

    public String packageName;

    private final RootServiceAwait rootAwait = new RootServiceAwait(
            task -> new Handler(Looper.getMainLooper()).post(task),
            IServiceClient::isMainThread);

    public SnapShotRootServiceClient(String providerPkg) {
        super();
        this.packageName = providerPkg;
    }

    /**
     * Returns the connected service, rebinding first if the binder has died or was never bound.
     * Off the main thread this waits for the bind; on the main thread it starts the bind and
     * throws {@link IllegalStateException} at once.
     */
    @NonNull
    public ISnapShotRootService awaitService(@NonNull Context context) {
        return rootAwait.await(this::liveClient, () -> fetchRemote(context), () -> waitFetch(context));
    }

    @Nullable
    private ISnapShotRootService liveClient() {
        ISnapShotRootService current = client;
        return current != null && current.asBinder().isBinderAlive() ? current : null;
    }

    @Override
    @NonNull
    public String getLogTag() {
        return "SnapShotRootServiceClient";
    }

    @NonNull
    @Override
    public ISnapShotRootService asInterface(@NonNull IBinder iBinder) {
        return ISnapShotRootService.Stub.asInterface(iBinder);
    }

    @Override
    public Intent getIntent(@NonNull Context context) {
        return new Intent(context, SnapshotRootService.class);
    }

    @Nullable
    @Override
    public ServiceConnection doBind(@NonNull Context context, Intent intent, ServiceConnection conn) {
        android.util.Log.i(getLogTag(), "doBind");
        RootService.bind(intent, executor, conn);
        return conn;
    }

    @Override
    public void doUnbind(@NonNull Context context, @NonNull ServiceConnection connection) {
        RootService.unbind(connection);
    }

    public static final ConcurrentHashMap<String, SnapShotRootServiceClient> instancesMap = new ConcurrentHashMap<>();

    public static SnapShotRootServiceClient getInstance(String providerPkg) {
        return instancesMap.computeIfAbsent(providerPkg, SnapShotRootServiceClient::new);
    }

    public static boolean freeInstance(String providerPkg) {
        return instancesMap.remove(providerPkg) != null;
    }
}
