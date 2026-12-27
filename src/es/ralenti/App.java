package es.ralenti;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

import es.ralenti.ui.Pane;

public final class App extends Application {
    public static App me;
    public static final Handler ui = new Handler(Looper.getMainLooper());
    public static final ExecutorService io = Executors.newFixedThreadPool(3);
    private static Controller ctl;

    @Override public void onCreate() {
        super.onCreate();
        me = this;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    StringWriter w = new StringWriter();
                    e.printStackTrace(new PrintWriter(w));
                    String s = w.toString();
                    SharedPreferences p = crash();
                    long now = System.currentTimeMillis();
                    int n = Math.abs(now - p.getLong("at", 0)) < 90000 ? p.getInt("n", 0) + 1 : 1;
                    p.edit().putString("trace", s.substring(0, Math.min(6000, s.length()))).putLong("at", now).putInt("n", n).commit();
                    Log.e("Ralenti", s);
                } catch (Throwable x) { /* no se puede hacer más */ }
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
        try {
            Pane.medium = Typeface.createFromAsset(getAssets(), "barlow500.ttf");
            Pane.semi = Typeface.createFromAsset(getAssets(), "barlow600.ttf");
        } catch (RuntimeException e) { Log.w("Ralenti", "fuente", e); }
    }

    public static SharedPreferences crash() { return me.getSharedPreferences("crash", Context.MODE_PRIVATE); }

    /** Dos cierres seguidos: se entra en modo seguro en vez de quedarse en bucle. */
    public static boolean unsafe() { return crash().getInt("n", 0) >= 2; }

    public static Controller ctl() {
        if (ctl == null) ctl = new Controller(me);
        return ctl;
    }

    public static boolean running() { return ctl != null; }
}
