package top.zainzh.rearscreen;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/** Finds the pairing port by mDNS and reads the 6-digit code from a notification reply. */
public final class AdbPairingService extends Service {
    private static final String REPLY = "top.zainzh.rearscreen.ADB_PAIR_REPLY";
    private static final String CHANNEL = "adb_pairing", CODE = "code", TYPE = "_adb-tls-pairing._tcp";
    private static final int ID = 4107, DONE_ID = 4108;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::stopSelf;
    private NsdManager nsd;
    private NsdManager.DiscoveryListener listener;
    private String host;
    private int port;
    private boolean busy;

    static void start(Context context) {
        context.startForegroundService(new Intent(context, AdbPairingService.class));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                CHANNEL, getString(R.string.adb_pair_title), NotificationManager.IMPORTANCE_HIGH));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(ID, build(getString(R.string.adb_pair_wait), true),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 10 * 60_000L);
        discover();
        if (intent != null && REPLY.equals(intent.getAction())) reply(intent);
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (listener != null) try { nsd.stopServiceDiscovery(listener); } catch (RuntimeException ignored) { }
        super.onDestroy();
    }

    private Notification build(String text, boolean input) {
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.adb_pair_title))
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true);
        if (input) {
            PendingIntent pending = PendingIntent.getService(this, 900,
                    new Intent(this, AdbPairingService.class).setAction(REPLY),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            builder.addAction(new Notification.Action.Builder(null, getString(R.string.adb_pair_enter), pending)
                    .addRemoteInput(new RemoteInput.Builder(CODE).setLabel(getString(R.string.adb_pair_enter)).build())
                    .build());
        }
        return builder.build();
    }

    private void show(int id, String text, boolean input) {
        getSystemService(NotificationManager.class).notify(id, build(text, input));
    }

    private void discover() {
        if (listener != null) return;
        nsd = getSystemService(NsdManager.class);
        listener = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String type, int error) { }
            @Override public void onStopDiscoveryFailed(String type, int error) { }
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onServiceLost(NsdServiceInfo info) { }
            @Override public void onServiceFound(NsdServiceInfo info) { resolve(info); }
        };
        nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
    }

    @SuppressWarnings("deprecation")
    private void resolve(NsdServiceInfo info) {
        nsd.resolveService(info, new NsdManager.ResolveListener() {
            @Override public void onResolveFailed(NsdServiceInfo i, int error) { }
            @Override public void onServiceResolved(NsdServiceInfo found) {
                if (found.getHost() == null) return;
                main.post(() -> {
                    host = found.getHost().getHostAddress();
                    port = found.getPort();
                    if (!busy) show(ID, getString(R.string.adb_pair_found), true);
                });
            }
        });
    }

    private void reply(Intent intent) {
        android.os.Bundle results = RemoteInput.getResultsFromIntent(intent);
        CharSequence value = results == null ? null : results.getCharSequence(CODE);
        String code = value == null ? "" : value.toString().trim();
        if (!code.matches("\\d{6}") || port <= 0) { show(ID, getString(R.string.adb_pair_retry), true); return; }
        if (busy) return;
        busy = true;
        show(ID, getString(R.string.adb_pair_working), false);
        String targetHost = host;
        int targetPort = port;
        Context app = getApplicationContext();
        new Thread(() -> {
            boolean paired;
            try { paired = AdbManager.get(app).pair(targetHost, targetPort, code); }
            catch (Throwable error) { android.util.Log.w("AdbPairing", "pair_failed", error); paired = false; }
            boolean success = paired;
            main.post(() -> {
                busy = false;
                if (!success) { show(ID, getString(R.string.adb_pair_retry), true); return; }
                show(DONE_ID, getString(R.string.adb_pair_done), false);
                TaskServiceManager.requestConnection(app);
                stopSelf();
            });
        }).start();
    }
}
