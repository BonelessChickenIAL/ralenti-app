package es.ralenti;

import android.content.Context;
import android.content.SharedPreferences;

/** Ajustes guardados en el propio aparato. */
public final class Prefs {
    private final SharedPreferences p;

    public Prefs(Context c) { p = c.getSharedPreferences("ralenti", Context.MODE_PRIVATE); }

    public String s(String k, String d) { return p.getString(k, d); }
    public boolean b(String k, boolean d) { return p.getBoolean(k, d); }
    public int i(String k, int d) { return p.getInt(k, d); }
    /** Se escribe ya, sin esperar: en un coche la corriente se puede ir en cualquier momento. */
    public void keep(String k, String v) { p.edit().putString(k, v).commit(); }
    public void set(String k, String v) { p.edit().putString(k, v).apply(); }
    public void set(String k, boolean v) { p.edit().putBoolean(k, v).apply(); }
    public void set(String k, int v) { p.edit().putInt(k, v).apply(); }
}
