package es.ralenti;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Salida de emergencia: si Ralentí falla dos veces seguidas, el coche no se queda sin pantalla. */
public final class SafeActivity extends Activity {
    private LinearLayout box;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(40, 30, 40, 30);
        TextView t = new TextView(this);
        t.setTextSize(20);
        t.setText("Ralentí ha fallado dos veces seguidas. Haz una foto de esta pantalla para poder arreglarlo.");
        box.addView(t);
        add("Volver a intentarlo", new Runnable() { public void run() {
            App.crash().edit().putInt("n", 0).commit();
            go(new Intent(SafeActivity.this, MainActivity.class));
            finish();
        } });
        if (Http.REPO.length() > 0) update();
        for (final ResolveInfo r : getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)) {
            if (r.activityInfo.packageName.equals(getPackageName())) continue;
            add("Abrir " + r.loadLabel(getPackageManager()), new Runnable() { public void run() {
                go(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(new ComponentName(r.activityInfo.packageName, r.activityInfo.name)));
            } });
        }
        add("Cambiar la pantalla de inicio", new Runnable() { public void run() { go(new Intent(Settings.ACTION_HOME_SETTINGS)); } });
        add("Ajustes de Android", new Runnable() { public void run() { go(new Intent(Settings.ACTION_SETTINGS)); } });
        TextView e = new TextView(this);
        e.setTextSize(13);
        e.setText(App.crash().getString("trace", ""));
        box.addView(e);
        ScrollView s = new ScrollView(this);
        s.addView(box);
        setContentView(s);
    }

    private Updater up;

    /** Si el fallo ya está arreglado en GitHub, de aquí se sale actualizando. */
    private void update() {
        final Button[] b = new Button[1];
        up = new Updater(getApplicationContext(), new Prefs(this), new Updater.Listener() { public void onUpdate() { b[0].setText(up.text()); } public boolean free() { return true; } });
        b[0] = add("Actualizar Ralentí", new Runnable() { public void run() { up.start(); } });
    }

    @Override protected void onResume() { super.onResume(); if (up != null) up.resume(); }

    private void go(Intent i) {
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException e) { /* ese ajuste no existe aquí */ }
    }

    private Button add(String s, final Runnable r) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { r.run(); } });
        box.addView(b);
        return b;
    }
}
