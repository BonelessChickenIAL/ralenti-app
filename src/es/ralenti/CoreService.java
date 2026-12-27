package es.ralenti;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

/** Mantiene vivos la música, el guiado y la conexión mientras hay otra app delante. */
public final class CoreService extends Service {
    private long offAt;
    private BroadcastReceiver power;

    public static void start(Context c) {
        Intent i = new Intent(c, CoreService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) Context.class.getMethod("startForegroundService", Intent.class).invoke(c, i);
            else c.startService(i);
        } catch (Exception e) { /* se reintenta al abrir la pantalla */ }
    }

    @Override public void onCreate() {
        super.onCreate();
        startForeground(1, note());
        if (App.unsafe()) { stopSelf(); return; }
        power = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) { offAt = SystemClock.elapsedRealtime(); App.ctl().sleep(); }
                else if (Intent.ACTION_SCREEN_ON.equals(i.getAction()) && offAt > 0) {     // muchas pantallas no se apagan: se duermen
                    long slept = SystemClock.elapsedRealtime() - offAt;
                    offAt = 0;
                    App.ctl().wake(slept > 60000);
                }
            }
        };
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(power, f);
        App.ctl().boot();
    }

    @Override public int onStartCommand(Intent i, int flags, int id) { return START_STICKY; }

    @Override public void onDestroy() {
        if (power != null) unregisterReceiver(power);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    private Notification note() {
        Notification.Builder b = null;
        if (Build.VERSION.SDK_INT >= 26) try {          // canales: no existen en la API con la que se compila
            Class<?> k = Class.forName("android.app.NotificationChannel");
            Object ch = k.getConstructor(String.class, CharSequence.class, int.class).newInstance("core", "En marcha", 2);
            NotificationManager.class.getMethod("createNotificationChannel", k).invoke(getSystemService(NOTIFICATION_SERVICE), ch);
            b = Notification.Builder.class.getConstructor(Context.class, String.class).newInstance(this, "core");
        } catch (Exception e) { b = null; }
        if (b == null) b = new Notification.Builder(this).setPriority(Notification.PRIORITY_MIN);
        return b.setSmallIcon(R.drawable.ic_note).setContentTitle("Ralentí").setContentText("Música y mapa en marcha")
                .setOngoing(true).setShowWhen(false)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), Build.VERSION.SDK_INT >= 23 ? 0x04000000 : 0)).build();
    }
}
