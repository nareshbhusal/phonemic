package dev.phonemic;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Common part of MicService and SpeakerService: listen on a port, check the
 * password for network clients, and hand each accepted client to handle().
 *
 * Listening address: loopback only (USB / adb forward) or all interfaces when
 * network mode is on and a password is set. Loopback clients never need the
 * password; network clients always do.
 *
 * Only one client is served at a time and the newest one wins: when a fresh,
 * authenticated client connects, the previous one is dropped. That makes
 * reconnecting after a Wi-Fi hiccup work even if the phone never noticed the
 * old connection die.
 */
abstract class BridgeService extends Service {
    static final String TAG = "PhoneMic";

    /** Set when the service is shutting down; handle() loops must watch it. */
    protected volatile boolean stop;

    private volatile boolean active;
    private volatile boolean networkOn;
    private volatile ServerSocket server;
    private volatile Socket current;
    private Thread acceptor;
    private Thread handler;

    // Held only while a client is streaming, so an idle (waiting) service costs
    // no battery. Without them the CPU / Wi-Fi radio may sleep with the screen
    // off and the stream stutters or stops.
    private final Object lockGuard = new Object();
    private int lockHolders;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    protected abstract int port();

    protected abstract int notificationId();

    protected abstract String label();

    /** Lets the subclass expose its state to the UI. */
    protected abstract void publish(boolean running, boolean streaming, boolean network);

    /** Serve one client. Runs on its own thread; return (or throw) when done. */
    protected abstract void handle(Socket client) throws IOException;

    protected final void setStreaming(boolean streaming) {
        publish(active, streaming, networkOn);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (acceptor != null) {
            return START_NOT_STICKY;
        }
        final String secret = Prefs.secret(this);
        final boolean net = Prefs.networkEnabled(this) && secret.length() > 0;
        networkOn = net;
        startForeground(notificationId(), Notifications.build(this,
                label() + ": waiting for the PC (port " + port()
                        + (net ? ", network on" : ", USB only") + ")"));
        stop = false;
        active = true;
        publish(true, false, net);
        acceptor = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop(net, secret);
            }
        }, "phonemic-" + label() + "-accept");
        acceptor.start();
        return START_NOT_STICKY;
    }

    private void acceptLoop(boolean net, String secret) {
        try {
            if (net) {
                server = new ServerSocket(port(), 4); // all interfaces
            } else {
                server = new ServerSocket(port(), 4, InetAddress.getByName("127.0.0.1"));
            }
        } catch (IOException e) {
            Log.e(TAG, label() + ": cannot listen on port " + port(), e);
            stopSelf();
            return;
        }
        while (!stop) {
            Socket client = null;
            boolean handedOff = false;
            try {
                client = server.accept();
                client.setTcpNoDelay(true);
                client.setKeepAlive(true);
                if (Auth.accept(client, secret)) {
                    takeOver(client);
                    handedOff = true;
                }
            } catch (Exception e) {
                if (!stop) {
                    Log.w(TAG, label() + ": " + e);
                }
            } finally {
                if (!handedOff) {
                    closeQuietly(client);
                }
            }
        }
    }

    /** Drops the current client (if any) and starts serving the new one. */
    private void takeOver(final Socket client) {
        Socket old = current;
        Thread oldHandler = handler;
        if (old != null) {
            closeQuietly(old); // unblocks the old handler
        }
        if (oldHandler != null) {
            try {
                oldHandler.join(2000); // let it release the microphone / speaker first
            } catch (InterruptedException ignored) {
            }
        }
        current = client;
        handler = new Thread(new Runnable() {
            @Override
            public void run() {
                android.os.Process.setThreadPriority(
                        android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
                acquireLocks();
                try {
                    handle(client);
                } catch (Exception e) {
                    if (!stop) {
                        Log.w(TAG, label() + " connection ended: " + e);
                    }
                } finally {
                    releaseLocks();
                    setStreaming(false);
                    closeQuietly(client);
                    if (current == client) {
                        current = null;
                    }
                }
            }
        }, "phonemic-" + label() + "-stream");
        handler.start();
    }

    @SuppressWarnings("deprecation") // WIFI_MODE_FULL_HIGH_PERF: still the right lock on 8.1
    private void acquireLocks() {
        synchronized (lockGuard) {
            if (lockHolders++ > 0) {
                return;
            }
            try {
                if (wake == null) {
                    PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                    wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonemic-" + label());
                    wake.setReferenceCounted(false);
                }
                wake.acquire();
                if (networkOn) {
                    if (wifi == null) {
                        WifiManager wm = (WifiManager) getApplicationContext()
                                .getSystemService(Context.WIFI_SERVICE);
                        if (wm != null) {
                            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                                    "phonemic-" + label());
                            wifi.setReferenceCounted(false);
                        }
                    }
                    if (wifi != null) {
                        wifi.acquire();
                    }
                }
            } catch (RuntimeException e) {
                Log.w(TAG, label() + ": could not take a wake lock: " + e);
            }
        }
    }

    private void releaseLocks() {
        synchronized (lockGuard) {
            if (lockHolders == 0 || --lockHolders > 0) {
                return;
            }
            dropLocks();
        }
    }

    private void dropLocks() {
        try {
            if (wake != null && wake.isHeld()) {
                wake.release();
            }
            if (wifi != null && wifi.isHeld()) {
                wifi.release();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, label() + ": releasing a wake lock failed: " + e);
        }
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    public void onDestroy() {
        stop = true;
        active = false;
        publish(false, false, false);
        closeQuietly(server); // unblocks accept()
        closeQuietly(current); // unblocks the handler
        synchronized (lockGuard) {
            lockHolders = 0;
            dropLocks();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
