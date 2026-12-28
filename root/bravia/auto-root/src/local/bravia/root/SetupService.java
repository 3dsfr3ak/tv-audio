package local.bravia.root;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

public class SetupService extends Service {
    static final String TAG = "BraviaRoot";
    static final String CH = "bravia_root";
    static final int NID = 1;
    static final String EXTRA_FORCE = "force";
    static final String EXTRA_REASON = "reason";
    private volatile boolean running;

    static void start(Context c, String reason, boolean force) {
        try {
            Intent i = new Intent(c, SetupService.class)
                    .putExtra(EXTRA_REASON, reason)
                    .putExtra(EXTRA_FORCE, force);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable t) {
            Log.e(TAG, "start service failed", t);
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH, "Bravia Root", NotificationManager.IMPORTANCE_LOW));
    }

    private Notification notif(String text) {
        return new Notification.Builder(this, CH)
                .setContentTitle("Bravia Root")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        final boolean force = intent != null && intent.getBooleanExtra(EXTRA_FORCE, false);
        final String reason = intent == null ? "null" : intent.getStringExtra(EXTRA_REASON);
        startForeground(NID, notif("Einrichtung laeuft ..."));
        if (!running) {
            running = true;
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    String res = Setup.run(SetupService.this, reason, force);
                    try {
                        ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(NID, notif(res));
                    } catch (Throwable x) { }
                    running = false;
                    stopForeground(true);
                    stopSelf();
                }
            }, "bravia-setup");
            t.start();
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent i) {
        return null;
    }
}
