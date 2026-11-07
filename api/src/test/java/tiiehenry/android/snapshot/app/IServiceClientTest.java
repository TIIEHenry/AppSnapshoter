package tiiehenry.android.snapshot.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

import androidx.annotation.NonNull;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.FileDescriptor;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class IServiceClientTest {

    private int savedTimeout;

    @Before
    public void shortenTimeout() {
        savedTimeout = IServiceClient.BIND_TIMEOUT;
        IServiceClient.BIND_TIMEOUT = 1;
    }

    @After
    public void restoreTimeout() {
        IServiceClient.BIND_TIMEOUT = savedTimeout;
    }

    @Test
    public void clientIsHiddenWhileOnConnectedRunsAndTimeoutReturnsNull() throws Exception {
        TestClient client = new TestClient();
        client.blockOnConnected = true;
        ServiceConnection registered = client.bind();
        FakeBinder binder = new FakeBinder();

        Thread callback = new Thread(() -> registered.onServiceConnected(null, binder));
        callback.start();
        assertTrue(client.onConnectedEntered.await(5, TimeUnit.SECONDS));

        assertNull(client.getClient());
        assertFalse(client.isConnected());
        assertNull(client.waitFetch(null));

        client.releaseOnConnected.countDown();
        callback.join(5000);
        assertNotNull(binder.recipient);
        assertSame(binder, client.getClient().asBinder());
        assertSame(binder, client.waitFetch(null).asBinder());
    }

    @Test
    public void failingOnConnectedNeverPublishesClient() {
        TestClient client = new TestClient();
        client.failOnConnected = true;
        ServiceConnection registered = client.bind();

        registered.onServiceConnected(null, new FakeBinder());

        assertNull(client.getClient());
        assertNull(client.waitFetch(null));
    }

    @Test
    public void deadBinderIsNotPublished() {
        TestClient client = new TestClient();
        ServiceConnection registered = client.bind();
        FakeBinder binder = new FakeBinder();
        binder.alive = false;

        registered.onServiceConnected(null, binder);

        assertNull(client.getClient());
        assertNull(client.waitFetch(null));
    }

    @Test
    public void releaseDuringOnFetchedReturnsNull() {
        TestClient client = new TestClient();
        ServiceConnection registered = client.bind();
        client.onFetchedHook = () -> client.releaseClient(null);

        registered.onServiceConnected(null, new FakeBinder());

        assertNull(client.waitFetch(null));
        assertNull(client.getClient());
    }

    @Test
    public void unbindDuringOnFetchedReturnsNull() {
        TestClient client = new TestClient();
        ServiceConnection registered = client.bind();
        client.onFetchedHook = () -> client.unbindService(null);

        registered.onServiceConnected(null, new FakeBinder());

        assertNull(client.waitFetch(null));
    }

    @Test
    public void staleBindingDoesNotPublish() {
        TestClient client = new TestClient();
        ServiceConnection registered = client.bind();
        client.unbindService(null);

        registered.onServiceConnected(null, new FakeBinder());

        assertNull(client.getClient());
    }

    private static final class TestClient extends IServiceClient<FakeService> {
        final CountDownLatch onConnectedEntered = new CountDownLatch(1);
        final CountDownLatch releaseOnConnected = new CountDownLatch(1);
        volatile boolean blockOnConnected;
        volatile boolean failOnConnected;
        volatile Runnable onFetchedHook;
        ServiceConnection registered;

        ServiceConnection bind() {
            bindRemote(null, new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                }
            });
            assertNotNull(registered);
            return registered;
        }

        @NonNull
        @Override
        public FakeService asInterface(@NonNull IBinder iBinder) {
            return new FakeService(iBinder);
        }

        @Override
        public Intent getIntent(@NonNull Context context) {
            return null;
        }

        @Override
        public ServiceConnection doBind(@NonNull Context context, Intent intent,
                                        ServiceConnection conn) {
            registered = conn;
            return conn;
        }

        @Override
        public void onConnected(FakeService service) {
            onConnectedEntered.countDown();
            if (blockOnConnected) {
                try {
                    releaseOnConnected.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failOnConnected) {
                throw new IllegalStateException("onConnected failed");
            }
        }

        @Override
        public void onFetched(Context context, FakeService service) {
            Runnable hook = onFetchedHook;
            if (hook != null) {
                hook.run();
            }
        }
    }

    private static final class FakeService implements IInterface {
        private final IBinder binder;

        FakeService(IBinder binder) {
            this.binder = binder;
        }

        @Override
        public IBinder asBinder() {
            return binder;
        }
    }

    private static final class FakeBinder implements IBinder {
        volatile boolean alive = true;
        volatile DeathRecipient recipient;

        @Override
        public String getInterfaceDescriptor() {
            return "fake";
        }

        @Override
        public boolean pingBinder() {
            return alive;
        }

        @Override
        public boolean isBinderAlive() {
            return alive;
        }

        @Override
        public IInterface queryLocalInterface(@NonNull String descriptor) {
            return null;
        }

        @Override
        public void dump(@NonNull FileDescriptor fd, String[] args) {
        }

        @Override
        public void dumpAsync(@NonNull FileDescriptor fd, String[] args) {
        }

        @Override
        public boolean transact(int code, @NonNull Parcel data, Parcel reply, int flags) {
            return false;
        }

        @Override
        public void linkToDeath(@NonNull DeathRecipient recipient, int flags)
                throws RemoteException {
            if (!alive) {
                throw new RemoteException("dead");
            }
            this.recipient = recipient;
        }

        @Override
        public boolean unlinkToDeath(@NonNull DeathRecipient recipient, int flags) {
            if (this.recipient == recipient) {
                this.recipient = null;
                return true;
            }
            return false;
        }
    }
}
