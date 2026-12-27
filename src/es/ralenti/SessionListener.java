package es.ralenti;

import android.service.notification.NotificationListenerService;

/** Solo existe para que Android deje ver y controlar lo que suena. No lee ninguna notificación. */
public final class SessionListener extends NotificationListenerService {
    @Override public void onListenerConnected() {
        App.ui.post(new Runnable() { public void run() { if (App.running()) App.ctl().hub.refresh(); } });
    }
}
