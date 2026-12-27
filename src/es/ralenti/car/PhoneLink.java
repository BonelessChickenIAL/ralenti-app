package es.ralenti.car;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import es.ralenti.App;
import es.ralenti.Prefs;
import es.ralenti.ui.Model;

/**
 * Enciende Bluetooth y Wi-Fi y conecta con el móvil sin pasar por los ajustes.
 * La pantalla hace de "auriculares" del móvil: perfiles A2DP sink y manos libres cliente,
 * que Android tiene pero no publica; por eso se piden por su número.
 */
public final class PhoneLink {
    public interface Listener { void onLink(); void onPhone(boolean connected); void onNet(boolean up); }

    private static final int SINK = 11, AVRCP = 12, HFP_CLIENT = 16;
    private static final int[] PROFILES = {HFP_CLIENT, SINK, AVRCP};

    private final Context c;
    private final Prefs prefs;
    private final Listener out;
    public final BluetoothAdapter adapter;
    private final Map<Integer, BluetoothProfile> proxies = new HashMap<Integer, BluetoothProfile>();
    private boolean asked, exempted;
    public boolean native_;                 // el Bluetooth lo lleva Android y se deja controlar
    public int state = Model.BT_OFF;
    public String error = "";
    private int tries, run;
    private boolean aclUp;
    public boolean net;

    public PhoneLink(Context c, Prefs prefs, Listener out) {
        this.c = c;
        this.prefs = prefs;
        this.out = out;
        BluetoothAdapter a = null;
        try { a = BluetoothAdapter.getDefaultAdapter(); } catch (RuntimeException e) { /* aparato sin Bluetooth de Android */ }
        adapter = a;
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction("android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED");
        f.addAction("android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED");
        f.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        c.registerReceiver(events, f);
        net = online();
    }

    private final BroadcastReceiver events = new BroadcastReceiver() {
        @Override public void onReceive(Context x, Intent i) {
            String a = String.valueOf(i.getAction());
            if (a.equals(ConnectivityManager.CONNECTIVITY_ACTION)) {
                es.ralenti.Http.forget();
                boolean n = online();
                if (n != net) { net = n; out.onNet(n); }
                out.onLink();
                return;
            }
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (a.equals(BluetoothDevice.ACTION_ACL_CONNECTED) && isTarget(d)) aclUp = true;
            if (a.equals(BluetoothDevice.ACTION_ACL_DISCONNECTED) && isTarget(d)) aclUp = false;
            if (a.equals(BluetoothDevice.ACTION_BOND_STATE_CHANGED) && d != null
                    && i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0) == BluetoothDevice.BOND_BONDED
                    && prefs.s("phone", "").length() == 0) choose(d);
            if (a.equals(BluetoothAdapter.ACTION_STATE_CHANGED)
                    && i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) == BluetoothAdapter.STATE_ON && state == Model.BT_SEARCH) {
                final int r = run;
                App.ui.postDelayed(new Runnable() { public void run() { if (r == run) attempt(r); } }, 700);
            }
            check();
        }
    };

    // ---- teléfono elegido ----
    public List<BluetoothDevice> paired() {
        List<BluetoothDevice> l = new ArrayList<BluetoothDevice>();
        try { if (adapter != null && adapter.getBondedDevices() != null) l.addAll(adapter.getBondedDevices()); }
        catch (RuntimeException e) { /* sin permiso o Bluetooth apagado */ }
        return l;
    }

    public void choose(BluetoothDevice d) {
        prefs.set("phone", d.getAddress());
        prefs.set("phoneName", name(d));
    }

    public static String name(BluetoothDevice d) {
        String n = null;
        try { n = d.getName(); } catch (RuntimeException e) { /* sin nombre */ }
        return n == null || n.length() == 0 ? d.getAddress() : n;
    }

    public BluetoothDevice target() {
        String a = prefs.s("phone", "");
        List<BluetoothDevice> l = paired();
        for (BluetoothDevice d : l) if (d.getAddress().equals(a)) return d;
        BluetoothDevice one = null;
        int n = 0;
        for (BluetoothDevice d : l) {
            BluetoothClass k = d.getBluetoothClass();
            if (k != null && k.getMajorDeviceClass() == BluetoothClass.Device.Major.PHONE) { one = d; n++; }
        }
        return n == 1 ? one : l.size() == 1 ? l.get(0) : null;
    }

    private boolean isTarget(BluetoothDevice d) {
        BluetoothDevice t = target();
        return d != null && t != null && t.getAddress().equals(d.getAddress());
    }

    // ---- conexión ----

    /** Todo el proceso con un solo toque. hard = lo ha pedido la persona. */
    public void connect(boolean hard) {
        final int r = ++run;
        tries = hard ? 6 : 14;
        error = "";
        wifiOn();
        if (adapter == null) { fail("Esta pantalla usa su propio Bluetooth"); return; }
        if (isConnected()) { set(Model.BT_ON); return; }
        set(Model.BT_SEARCH);
        boolean on = false;
        try { on = adapter.isEnabled(); if (!on) adapter.enable(); } catch (RuntimeException e) { /* se verá en el intento */ }
        if (on) attempt(r);
        App.ui.postDelayed(new Runnable() { public void run() { if (r == run && state == Model.BT_SEARCH) attempt(r); } }, 6000);
    }

    private void attempt(final int r) {
        if (r != run || state != Model.BT_SEARCH) return;
        if (isConnected()) { set(Model.BT_ON); return; }
        if (tries-- <= 0) { fail("No encuentro el móvil. ¿Tiene el Bluetooth encendido?"); return; }
        final BluetoothDevice d = target();
        boolean on;
        try { on = adapter.isEnabled(); } catch (RuntimeException e) { on = false; }
        if (on && d == null) { fail(paired().isEmpty() ? "Aún no hay ningún móvil emparejado" : "Elige cuál es tu móvil"); return; }
        if (on) {
            proxiesOn();
            App.ui.postDelayed(new Runnable() { public void run() { if (r == run && state == Model.BT_SEARCH) call(d); } }, 500);
        }
        final int left = tries;
        App.ui.postDelayed(new Runnable() { public void run() { if (r == run && tries == left) attempt(r); } }, 11000);
    }

    private void proxiesOn() {
        if (asked) return;
        asked = true;
        exempt();
        for (final int id : PROFILES) {
            try {
                boolean ok = adapter.getProfileProxy(c, new BluetoothProfile.ServiceListener() {
                    public void onServiceConnected(int p, BluetoothProfile x) { proxies.put(p, x); native_ = true; check(); }
                    public void onServiceDisconnected(int p) { proxies.remove(p); asked = false; }
                }, id);
                if (ok) native_ = true;
            } catch (RuntimeException e) { /* este aparato no tiene ese perfil */ }
        }
    }

    private void call(BluetoothDevice d) {
        if (d == null) return;
        for (int id : PROFILES) {
            BluetoothProfile x = proxies.get(id);
            if (x == null || id == AVRCP) continue;
            try {
                try {                                       // que Android recuerde conectarse solo
                    Method pr = x.getClass().getMethod("setPriority", BluetoothDevice.class, int.class);
                    pr.invoke(x, d, 1000);
                } catch (Exception e) { /* no disponible en esta versión */ }
                Method m = x.getClass().getMethod("connect", BluetoothDevice.class);
                m.invoke(x, d);
            } catch (Exception e) { error = String.valueOf(e.getCause() != null ? e.getCause().getMessage() : e.getMessage()); }
        }
        // No todas las pantallas avisan cuando se conectan: se mira un par de veces.
        for (int t : new int[]{1500, 4000, 7500}) App.ui.postDelayed(new Runnable() { public void run() { if (state == Model.BT_SEARCH) check(); } }, t);
    }

    /** Android 9 y 10 ocultan estos perfiles a las apps; esto los vuelve a dejar visibles. */
    private void exempt() {
        if (exempted || Build.VERSION.SDK_INT < 28) return;
        exempted = true;
        try {
            Method forName = Class.class.getDeclaredMethod("forName", String.class);
            Method getM = Class.class.getDeclaredMethod("getDeclaredMethod", String.class, Class[].class);
            Class<?> vm = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
            Method get = (Method) getM.invoke(vm, "getRuntime", null);
            Method set = (Method) getM.invoke(vm, "setHiddenApiExemptions", new Class[]{String[].class});
            set.invoke(get.invoke(null), new Object[]{new String[]{"Landroid/bluetooth/"}});
        } catch (Throwable e) { /* versiones más nuevas no lo permiten: queda la vía normal */ }
    }

    public boolean isConnected() {
        BluetoothDevice d = target();
        if (d == null) return false;
        for (BluetoothProfile x : proxies.values()) {
            try { if (x.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED) return true; } catch (RuntimeException e) { /* perfil caído */ }
        }
        return proxies.isEmpty() && aclUp;
    }

    private void check() {
        if (isConnected()) set(Model.BT_ON);
        else if (state == Model.BT_ON) set(Model.BT_OFF);
        out.onLink();
    }

    private void set(int s) {
        if (s == state) return;
        boolean was = state == Model.BT_ON;
        state = s;
        if (s == Model.BT_ON) error = "";
        out.onLink();
        if (s == Model.BT_ON) out.onPhone(true); else if (was) out.onPhone(false);
    }

    private void fail(String why) { error = why; set(Model.BT_FAIL); out.onLink(); }

    // ---- internet ----
    public void wifiOn() {
        try {
            WifiManager w = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (w == null) return;
            if (!w.isWifiEnabled()) w.setWifiEnabled(true);
            else if (!online()) w.reconnect();
        } catch (RuntimeException e) { /* el fabricante no lo permite */ }
    }

    public boolean online() {
        try {
            NetworkInfo n = ((ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetworkInfo();
            if (n != null && n.isConnected()) return true;
        } catch (RuntimeException e) { /* se mira de otra forma */ }
        return es.ralenti.Http.recent();
    }

    /** Repaso cada pocos segundos: hay pantallas que no avisan cuando vuelve internet. */
    public void look() {
        boolean n = online();
        if (n == net) return;
        net = n;
        out.onNet(n);
        out.onLink();
    }

    public String netName() {
        try {
            NetworkInfo n = ((ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetworkInfo();
            if (n == null || !n.isConnected()) return "";
            if (n.getType() != ConnectivityManager.TYPE_WIFI) return "Datos";
            WifiInfo i = ((WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE)).getConnectionInfo();
            String s = i == null ? null : i.getSSID();
            return s == null || s.contains("unknown") ? "Wi-Fi" : s.replace("\"", "");
        } catch (RuntimeException e) { return "Wi-Fi"; }
    }
}
