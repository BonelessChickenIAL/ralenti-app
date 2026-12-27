package es.ralenti.car;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;

import java.lang.reflect.Method;

import es.ralenti.App;

/**
 * Habla con com.ts.MainUI, el programa que en muchas Junsun lleva la radio, el Bluetooth y los datos del coche.
 * Solo usa una llamada de lectura (requestCarBaseInfo) y, al salir de la FM, la que devuelve el altavoz a Android.
 * Interfaces documentadas por los proyectos libres ev-range-headunit (Apache 2.0), android-car-radio-tweaks (MIT)
 * y open-headunit. El número de bastidor que viene en la misma lista no se lee ni se guarda.
 */
public final class CarBox {
    public interface Listener { void onCar(int[] info); void onCarState(int state); }

    public static final int CONNECTING = 1, OK = 2, NONE = 3;
    public static final String PKG = "com.ts.MainUI";
    private static final String INFO = "com.ts.can.carinfo.ICarInfoService", COMMON = "com.ts.main.common.ITsCommon";

    /** Pantallas del ordenador de a bordo que traen estos equipos, de más a menos probable en un Citroën. */
    public static final String[][] SCREENS = {
            {PKG + "/com.ts.can.psa.CanPSADriveInfoActivity", "Viajes Citroën/Peugeot"},
            {PKG + "/com.ts.can.psa.rzc.CanPSARzcCarInfoActivity", "Coche Citroën/Peugeot (caja Raise)"},
            {PKG + "/com.ts.can.CanBaseCarInfoActivity", "Información del coche"},
            {PKG + "/com.ts.can.CanMainActivity", "Menú del coche"},
    };

    private final Context c;
    private final Listener out;
    private HandlerThread thread;
    private Handler work;
    private volatile IBinder info, common;
    private boolean infoBound, commonBound;
    private int code;
    private boolean refused, polling;
    public String why = "";              // para la pantalla de datos

    public CarBox(Context c, Listener out) { this.c = c; this.out = out; }

    public static boolean present(Context c) { return Apps.installed(c, PKG); }

    public static boolean hasScreen(Context c, String id) {
        int i = id.indexOf('/');
        try { return i > 0 && c.getPackageManager().getActivityInfo(new ComponentName(id.substring(0, i), id.substring(i + 1)), 0) != null; }
        catch (PackageManager.NameNotFoundException e) { return false; }
        catch (RuntimeException e) { return false; }
    }

    /** Programas del fabricante instalados, y las pantallas suyas que por el nombre enseñan datos del coche. */
    public static final class Found {
        public final java.util.List<String> apps = new java.util.ArrayList<String>();
        public final java.util.List<String> screens = new java.util.ArrayList<String>();
    }

    private static final java.util.regex.Pattern MAKER = java.util.regex.Pattern.compile("^com\\.(ts|hcn|spd|reglink|jancar|syu|microntek|nwd|hzbhd|yf|tw|dofun|zhonghong|zjinnova|autochips|szchoiceway|unisplendour)\\.|can_?bus|canbox|carinfo|\\.mcu|\\.obd|carservice|\\.car$");
    private static final java.util.regex.Pattern DATA = java.util.regex.Pattern.compile("(?i)driveinfo|trip|carinfo|vehicleinfo|carstat|oilwear|fuel|consum|canmain|psa|\\.can[a-z]*\\.?main");

    public static Found look(Context c) {
        Found f = new Found();
        PackageManager pm = c.getPackageManager();
        try {
            for (android.content.pm.ApplicationInfo a : pm.getInstalledApplications(0)) {
                String p = a.packageName;
                if (p.startsWith("com.google") || p.startsWith("com.android.") && !p.contains("fmradio") || !MAKER.matcher(p).find() && !p.contains("fmradio")) continue;
                f.apps.add(p);
                try {
                    android.content.pm.ActivityInfo[] l = pm.getPackageInfo(p, PackageManager.GET_ACTIVITIES).activities;
                    if (l != null) for (android.content.pm.ActivityInfo i : l)
                        if (i.exported && f.screens.size() < 20 && DATA.matcher(i.name.substring(i.name.startsWith(p) ? p.length() : 0)).find()) f.screens.add(p + "/" + i.name);
                } catch (PackageManager.NameNotFoundException e) { /* se acaba de quitar */ }
                catch (RuntimeException e) { /* demasiado grande: solo cuenta el nombre */ }
            }
        } catch (RuntimeException e) { /* el sistema no contesta */ }
        java.util.Collections.sort(f.apps);
        return f;
    }

    // ---- lectura ----
    private final ServiceConnection infoCon = new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) { info = b; code = 0; }
        public void onServiceDisconnected(ComponentName n) { info = null; }
    };

    public void start() {
        if (polling) return;
        if (refused || !present(c)) { out.onCarState(NONE); return; }
        polling = true;
        out.onCarState(CONNECTING);
        if (thread == null) { thread = new HandlerThread("coche"); thread.start(); work = new Handler(thread.getLooper()); }
        if (!infoBound) {
            Intent i = new Intent().setComponent(new ComponentName(PKG, "com.ts.can.carinfo.CarInfoService"));
            boolean ok = false;
            try { ok = c.bindService(i, infoCon, Context.BIND_AUTO_CREATE); infoBound = true; } catch (RuntimeException e) { /* esta versión no lo ofrece */ }
            if (!ok) { why = "servicio cerrado"; giveUp(); return; }
        }
        waited = 0;
        work.post(poll);
    }

    public void stop() { polling = false; if (work != null) work.removeCallbacks(poll); }

    private void giveUp() {
        polling = false;
        refused = true;
        if (infoBound) { infoBound = false; try { c.unbindService(infoCon); } catch (RuntimeException e) { /* ya estaba suelto */ } }
        out.onCarState(NONE);
    }

    private int waited;

    private final Runnable poll = new Runnable() {
        public void run() {
            if (!polling) return;
            IBinder b = info;
            int[] v = null;
            boolean bad = false;
            if (b == null) bad = ++waited > 15;
            else try {
                if (code == 0) code = code();
                if (code < 0) bad = true; else {
                    v = call(b);
                    if (v == null || v.length < 42) bad = true;         // no es la lista esperada: no se vuelve a preguntar
                    else for (int i = 42; i < Math.min(v.length, 59); i++) v[i] = 0;    // bastidor: fuera
                }
            } catch (android.os.RemoteException e) { info = null; }
            catch (RuntimeException e) { bad = true; }
            final int[] f = bad ? null : v;
            final boolean fb = bad;
            App.ui.post(new Runnable() { public void run() {
                if (!polling) return;
                if (fb) giveUp(); else if (f != null) { out.onCarState(OK); out.onCar(f); }
            } });
            if (!bad) work.postDelayed(this, 1000);
        }
    };

    /**
     * El número de la llamada puede cambiar entre versiones. Se lee del propio programa instalado;
     * si la interfaz existe pero no dice el número, se usa el 6 documentado. Si no existe, no se llama.
     */
    private int code() {
        try {
            ClassLoader l = c.createPackageContext(PKG, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY).getClassLoader();
            Class<?> i = Class.forName(INFO, false, l);
            boolean has = false;
            for (Method m : i.getDeclaredMethods()) if (m.getName().equals("requestCarBaseInfo") && m.getReturnType() == int[].class && m.getParameterTypes().length == 0) has = true;
            if (!has) { why = "sin esa función"; return -1; }
            try {
                java.lang.reflect.Field f = Class.forName(INFO + "$Stub", false, l).getDeclaredField("TRANSACTION_requestCarBaseInfo");
                f.setAccessible(true);
                return f.getInt(null);
            } catch (NoSuchFieldException e) { return 6; }
        } catch (Throwable e) { why = e.getClass().getSimpleName(); return -1; }
    }

    private int[] call(IBinder b) throws android.os.RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(INFO);
            if (!b.transact(code, d, r, 0)) return null;
            r.readException();
            return r.createIntArray();
        } finally { d.recycle(); r.recycle(); }
    }

    // ---- altavoz ----
    private final ServiceConnection commonCon = new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) { common = b; }
        public void onServiceDisconnected(ComponentName n) { common = null; }
    };

    /** Se conecta al arrancar para poder devolver el sonido luego. */
    public void open() {
        if (commonBound || !present(c)) return;
        try { commonBound = c.bindService(new Intent("android.intent.action.MAIN_UI").setPackage(PKG), commonCon, Context.BIND_AUTO_CREATE); }
        catch (RuntimeException e) { commonBound = false; }
    }

    /** Tras oír la FM estos equipos dejan el altavoz en la radio y las demás apps suenan mudas. */
    public void speakers() {
        final IBinder b = common;
        if (b == null) return;
        App.io.execute(new Runnable() { public void run() {
            try { if (mode(b, 10, null) == 1) mode(b, 1, 0); }          // 1 = radio, 0 = Android
            catch (Exception e) { /* otra versión: se deja como está */ }
        } });
    }

    private static int mode(IBinder b, int tx, Integer arg) throws android.os.RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(COMMON);
            if (arg != null) d.writeInt(arg);
            if (!b.transact(tx, d, r, 0)) return -1;
            r.readException();
            return arg == null ? r.readInt() : 0;
        } finally { d.recycle(); r.recycle(); }
    }
}
