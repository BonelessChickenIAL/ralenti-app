package es.ralenti;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        boolean fresh = Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction());
        if (fresh) App.crash().edit().putInt("n", 0).commit();         // los fallos eran de la versión anterior
        if (App.unsafe()) return;
        CoreService.start(c);
        Prefs p = new Prefs(c);
        // Recién actualizada solo se abre si se hizo con el botón de Ajustes.
        if (fresh ? Updater.replaced(c, p) : p.b("ready", false) && p.b("openOnBoot", true)) {
            if (fresh) Updater.knock(c);
            try { c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (RuntimeException e) { /* Android 10+ puede impedirlo si no es la pantalla de inicio */ }
        }
    }
}
