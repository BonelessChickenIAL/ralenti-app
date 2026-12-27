package es.ralenti;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (App.unsafe()) return;
        CoreService.start(c);
        Prefs p = new Prefs(c);
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction()) && p.b("ready", false) && p.b("openOnBoot", true))
            try { c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (RuntimeException e) { /* Android 10+ puede impedirlo si no es la pantalla de inicio */ }
    }
}
