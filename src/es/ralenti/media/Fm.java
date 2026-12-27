package es.ralenti.media;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import es.ralenti.App;
import es.ralenti.Prefs;

/**
 * La antena FM del coche, manejada desde Ralentí. El sintonizador lo sigue llevando el programa de radio
 * de fábrica (tiene que estar instalado); aquí solo se le dice qué poner. Las emisoras se guardan en Ralentí.
 *
 * Conoce dos familias: com.hcn.autoradio y com.ts.MainUI. Las interfaces están documentadas por los
 * proyectos libres Radio+ (MIT, © 2026 Radio+ contributors) y android-car-radio-tweaks (MIT).
 * Antes de mandar nada se hacen solo lecturas; si las respuestas no cuadran, no se toca la radio.
 */
public final class Fm {
    public interface Listener { void onFm(); }

    public static final class Station {
        public int khz;
        public String name = "";
        public boolean fav, sure;           // sure: el nombre se ha visto quieto un rato
        Station(int k) { khz = k; }
        public String title() { return name.length() > 0 ? name : mhz(khz); }
    }

    public static final int IDLE = 0, CONNECTING = 1, READY = 2, FAILED = 3;
    public static final String HCN = "com.hcn.autoradio", TS = "com.ts.MainUI";
    public static final int MIN = 87500, MAX = 108000;

    private final Context c;
    private final Prefs prefs;
    private final Listener out;
    private final AudioManager am;
    private Handler work;
    private boolean bound;
    private String pkg = "";
    private volatile Tuner tuner;
    private volatile int seq;               // cada orden nueva invalida las anteriores

    // Todo esto se lee y se cambia solo en el hilo de interfaz.
    public int state = IDLE;
    public String why = "", via = "";
    public int khz;
    public boolean on, busy, scanning;
    public int found;
    public long since;
    public final List<Station> list = new ArrayList<Station>();

    public Fm(Context c, Prefs p, Listener out) {
        this.c = c;
        prefs = p;
        this.out = out;
        am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        khz = p.i("fmKhz", 0);
        read(p.s("fmList", ""));
    }

    public static String mhz(int k) { return String.format(Locale.ROOT, "%d,%d MHz", k / 1000, k % 1000 / 100); }

    // ==== qué hay instalado ====
    private static boolean has(Context c, String p) {
        try { return c.getPackageManager().getApplicationInfo(p, 0).enabled; }
        catch (PackageManager.NameNotFoundException e) { return false; }
        catch (RuntimeException e) { return false; }
    }

    public static boolean present(Context c) { return has(c, HCN) || has(c, TS); }

    /** Programas de fábrica que llevan la radio: su sesión no es «otra app sonando». */
    public static boolean maker(String p) { return p.equals(HCN) || p.equals(TS); }

    // ==== emisoras guardadas ====
    private void read(String s) {
        if (s.length() == 0) return;
        try {
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Station t = new Station(o.getInt("f"));
                t.name = o.optString("n");
                t.fav = o.optBoolean("s");
                t.sure = o.optBoolean("q");
                if (valid(t.khz) && of(t.khz) == null) list.add(t);
            }
        } catch (JSONException e) { /* lista dañada: se vuelve a buscar */ }
        sort();
    }

    private void write() {
        JSONArray a = new JSONArray();
        try { for (Station s : list) a.put(new JSONObject().put("f", s.khz).put("n", s.name).put("s", s.fav).put("q", s.sure)); }
        catch (JSONException e) { return; }
        prefs.keep("fmList", a.toString());
    }

    public Station of(int k) { for (Station s : list) if (s.khz == k) return s; return null; }

    public boolean isFav(int k) { Station s = of(k); return s != null && s.fav; }

    private Station add(int k) {
        Station s = of(k);
        if (s != null) return s;
        s = new Station(k);
        list.add(s);
        sort();
        return s;
    }

    private void sort() {
        Collections.sort(list, new Comparator<Station>() { public int compare(Station a, Station b) { return a.khz - b.khz; } });
    }

    public void toggleFav(int k) {
        if (!valid(k)) return;
        Station s = add(k);
        s.fav = !s.fav;
        write();
        out.onFm();
    }

    public String title() { Station s = of(khz); return s == null ? mhz(khz) : s.title(); }

    public String info() { Station s = of(khz); return s == null || s.name.length() == 0 ? "Radio FM" : mhz(khz); }

    static boolean valid(int k) { return k >= MIN && k <= MAX; }

    // ==== mandos (hilo de interfaz) ====
    public void play(int k) {
        if (!valid(k)) return;
        boolean fresh = !on || state != READY;      // entre emisoras no se suelta el altavoz: daría un corte
        khz = k;
        prefs.set("fmKhz", k);
        on = true;
        busy = true;
        scanning = false;
        since = SystemClock.elapsedRealtime();
        letGo();
        final int id = ++seq;
        if (ensure()) order(id, fresh);
        out.onFm();
    }

    private void order(final int id, final boolean source) {
        final int k = khz;
        work.post(new Runnable() { public void run() {
            Tuner t = tuner;
            if (t == null || id != seq) return;
            String bad = null;
            try {
                t.tune(k);
                if (id != seq) return;
                if (source) t.on(); else t.again();
            } catch (Exception e) { bad = text(e); }
            final String b = bad;
            App.ui.post(new Runnable() { public void run() {
                if (id != seq) return;
                busy = false;
                if (b != null) { fail("no obedece: " + b); return; }
                since = SystemClock.elapsedRealtime();
                nameNow = "";
                watch(id);
                out.onFm();
            } });
        } });
    }

    /** La persona para la radio. Pedir el altavoz un momento hace que el programa de fábrica la calle como es debido. */
    public void pause() {
        if (!on && !busy) return;
        if (!pkg.equals(TS)) am.requestAudioFocus(hush, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        App.ui.postDelayed(leave, 2000);
        yield();
        final int id = seq;
        // El programa de fábrica puede reabrir el sonido medio segundo después de una orden anterior.
        for (int ms : new int[]{700, 1400}) work().postDelayed(new Runnable() { public void run() { if (id == seq && tuner != null) try { tuner.off(); } catch (Exception e) { /* ya está callada */ } } }, ms);
    }

    /** Otra cosa de Ralentí va a sonar: se calla la FM sin tocar el altavoz. */
    public void yield() {
        final int id = ++seq;
        on = busy = scanning = false;
        work().post(new Runnable() { public void run() { if (id == seq && tuner != null) try { tuner.off(); } catch (Exception e) { /* nada que callar */ } } });
        out.onFm();
    }

    /** Otra app se ha quedado con el altavoz, o la pantalla se ha dormido: solo se apunta. */
    public void lost() {
        seq++;
        on = busy = scanning = false;
        out.onFm();
    }

    private final AudioManager.OnAudioFocusChangeListener hush = new AudioManager.OnAudioFocusChangeListener() { public void onAudioFocusChange(int f) { } };
    private final Runnable leave = new Runnable() { public void run() { am.abandonAudioFocus(hush); } };

    private void letGo() { App.ui.removeCallbacks(leave); am.abandonAudioFocus(hush); }

    /** ⏮ ⏭: por las favoritas; si no hay, por las encontradas; si tampoco, busca la siguiente en el aire. */
    public void step(int d) {
        List<Integer> l = new ArrayList<Integer>();
        for (Station s : list) if (s.fav) l.add(s.khz);
        if (l.size() < 2) { l.clear(); for (Station s : list) l.add(s.khz); }
        if (l.size() < 2) { seek(d); return; }
        int best = -1;
        for (int i = 0; i < l.size(); i++) if (d > 0 ? l.get(i) > khz : l.get(l.size() - 1 - i) < khz) { best = d > 0 ? i : l.size() - 1 - i; break; }
        play(l.get(best >= 0 ? best : d > 0 ? 0 : l.size() - 1));
    }

    private void seek(final int d) {
        if (!on || tuner == null) { play(valid(khz) ? khz : MIN); return; }
        final int id = ++seq;
        busy = true;
        out.onFm();
        work.post(new Runnable() { public void run() {
            int k = 0;
            try { k = hop(id, d); } catch (Exception e) { /* se queda donde estaba */ }
            final int f = k;
            App.ui.post(new Runnable() { public void run() {
                if (id != seq) return;
                busy = false;
                if (f > 0) { khz = f; prefs.set("fmKhz", f); }
                nameNow = "";
                watch(id);
                out.onFm();
            } });
        } });
    }

    /** Recorre toda la banda y apunta lo que se oye. Las favoritas no se borran nunca. */
    public void scan() {
        on = true;
        scanning = busy = true;
        found = 0;
        since = SystemClock.elapsedRealtime();
        letGo();
        final int id = ++seq;
        if (ensure()) sweep(id);
        out.onFm();
    }

    public void stopScan() { if (scanning) play(valid(khz) ? khz : MIN); }

    private void sweep(final int id) {
        final int back = khz;
        work.post(new Runnable() { public void run() {
            final List<Station> got = new ArrayList<Station>();
            String bad = null;
            try {
                Tuner t = tuner;
                if (t == null) return;
                t.tune(MIN);
                t.on();
                sleep(500);
                int last = MIN;
                long end = SystemClock.elapsedRealtime() + 240000;
                while (id == seq && got.size() < 70 && SystemClock.elapsedRealtime() < end) {
                    int k = hop(id, 1);
                    if (k <= last) break;               // ha dado la vuelta a la banda, o no hay más
                    last = k;
                    Station s = new Station(k);
                    got.add(s);
                    show(id, k, got.size());
                    for (int i = 0; i < 9 && id == seq && s.name.length() == 0; i++) { sleep(250); s.name = clean(t.name(k)); }
                }
            } catch (Exception e) { bad = text(e); }
            if (id != seq) return;
            final String b = bad;
            App.ui.post(new Runnable() { public void run() {
                if (id != seq) return;
                scanning = busy = false;
                if (b != null && got.isEmpty()) { fail("no puede buscar: " + b); return; }
                merge(got);
                int k = of(back) != null ? back : got.isEmpty() ? valid(back) ? back : MIN : got.get(0).khz;
                none = got.isEmpty();
                play(k);
            } });
        } });
    }

    public boolean none;                    // la última búsqueda no encontró nada

    private void merge(List<Station> got) {
        if (got.isEmpty()) return;
        List<Station> old = new ArrayList<Station>(list);
        list.clear();
        for (Station s : old) if (s.fav) list.add(s);
        for (Station g : got) {
            Station was = null;
            for (Station s : old) if (s.khz == g.khz) was = s;
            if (was == null) list.add(g);
            else { if (!was.sure && g.name.length() > 0) was.name = g.name; if (!was.fav) list.add(was); }
        }
        sort();
        write();
    }

    private void show(final int id, final int k, final int n) {
        App.ui.post(new Runnable() { public void run() { if (id == seq) { khz = k; found = n; out.onFm(); } } });
    }

    /** Pide la siguiente emisora y espera a que la aguja se pare. Devuelve 0 si no encuentra. */
    private int hop(int id, int d) throws Exception {
        Tuner t = tuner;
        if (t == null) return 0;
        int from = t.freq(), seen = from;
        long now = SystemClock.elapsedRealtime(), start = now, still = now;
        t.seek(d);
        while (id == seq && now - start < 15000) {
            sleep(150);
            int k = t.freq();
            boolean b = t.busy();
            now = SystemClock.elapsedRealtime();
            if (k != seen) { seen = k; still = now; if (valid(k)) show(id, k, found); }
            if (seen != from && !b && now - still >= 900) return valid(seen) ? seen : 0;
            if (seen == from && !b && now - start > 5000) return 0;
        }
        return 0;
    }

    // ==== mientras suena: nombre RDS y cambios hechos fuera (volante, radio original) ====
    private String nameNow = "";
    private long nameAt;
    private int away, turns;

    private void watch(final int id) {
        work.postDelayed(new Runnable() { public void run() {
            Tuner t = tuner;
            if (id != seq || t == null) return;
            try {
                final int k = t.freq();
                final String n = clean(t.name(k));
                final boolean mine = t.mine();
                App.ui.post(new Runnable() { public void run() {
                    if (id != seq) return;
                    away = mine ? 0 : away + 1;
                    if (away > 2) { away = 0; lost(); return; }
                    if (valid(k) && k != khz) { khz = k; prefs.set("fmKhz", k); nameNow = ""; out.onFm(); }
                    else if (valid(k)) named(k, n);
                    watch(id);
                } });
            } catch (Exception e) { App.ui.post(new Runnable() { public void run() { if (id == seq) watch(id); } }); }
        } }, 1500);
    }

    /** Hay emisoras que usan el nombre como letrero que va cambiando: solo cuenta el que se queda quieto. */
    private void named(int k, String n) {
        long now = SystemClock.elapsedRealtime();
        if (n.length() == 0) return;
        Station s = of(k);
        if (!n.equals(nameNow)) {
            turns = nameNow.length() == 0 ? 0 : turns + 1;
            nameNow = n;
            nameAt = now;
            // Un letrero que no para no es un nombre: mejor la frecuencia.
            if (turns >= 3 && s != null && !s.sure) { s.name = ""; s.sure = true; write(); out.onFm(); }
            return;
        }
        if (now - nameAt < 9000 || s == null || s.sure) return;
        s.name = n;
        s.sure = true;
        write();
        out.onFm();
    }

    static String clean(String s) {
        if (s == null) return "";
        s = s.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        return s.length() < 2 || s.equalsIgnoreCase("null") || s.matches("[\\W_]*") || s.matches("[\\d.,: ]+(?i:mhz)?") ? "" : s;
    }

    // ==== conexión ====
    private Handler work() {
        if (work == null) { HandlerThread t = new HandlerThread("fm"); t.start(); work = new Handler(t.getLooper()); }
        return work;
    }

    /** Se conecta solo cuando hace falta: abrir el programa de fábrica puede cortar lo que esté sonando. */
    private boolean ensure() {
        work();
        if (tuner != null) return true;
        if (state == CONNECTING) return false;
        state = CONNECTING;
        why = "";
        if (bound) { try { c.unbindService(con); } catch (RuntimeException e) { /* ya estaba suelto */ } bound = false; }
        boolean ok = false;
        if (has(c, HCN)) {
            pkg = HCN;
            ComponentName n = new ComponentName(HCN, HCN + ".service.FMPlugService");
            ok = bind(new Intent(HCN + ".FM_PLUG_SERVICE").setComponent(n)) || bind(new Intent("com.hcn.radio.FM_PLUG_SERVICE").setComponent(n))
                    || bind(new Intent(HCN + ".FM_PLUG_SERVICE").setPackage(HCN));
        }
        if (!ok && has(c, TS)) { pkg = TS; ok = bind(new Intent("android.intent.action.MAIN_UI").setPackage(TS)); }
        if (!ok) { fail(pkg.length() == 0 ? "programa de radio desconocido" : "servicio cerrado"); return false; }
        final int id = ++tries;
        App.ui.postDelayed(new Runnable() { public void run() { if (id == tries && state == CONNECTING) fail("el servicio no contesta"); } }, 12000);
        return false;
    }

    private int tries;

    private boolean bind(Intent i) {
        try { bound = c.bindService(i, con, Context.BIND_AUTO_CREATE); if (!bound) c.unbindService(con); }
        catch (RuntimeException e) { bound = false; }
        return bound;
    }

    private void fail(String w) {
        state = FAILED;
        why = w;
        seq++;
        on = busy = scanning = false;
        tuner = null;
        if (bound) { try { c.unbindService(con); } catch (RuntimeException e) { /* ya estaba suelto */ } bound = false; }
        out.onFm();
    }

    private final ServiceConnection con = new ServiceConnection() {
        public void onServiceConnected(ComponentName n, final IBinder b) {
            state = CONNECTING;
            work().post(new Runnable() { public void run() {
                Tuner t = null;
                String bad = "";
                for (int i = 0; i < 6 && t == null; i++) {          // recién encendida, la radio tarda en dar datos
                    if (i > 0) sleep(700);
                    try { Tuner q = pkg.equals(TS) ? new Ts(b) : new Hcn(b); q.check(); t = q; } catch (Exception e) { bad = text(e); }
                }
                final Tuner q = t;
                final String w = bad;
                App.ui.post(new Runnable() { public void run() {
                    if (state != CONNECTING) return;
                    if (q == null) { fail(w); return; }
                    tuner = q;
                    via = q.about();
                    state = READY;
                    if (!on) { out.onFm(); return; }
                    if (scanning) sweep(seq); else order(seq, true);
                } });
            } });
        }
        public void onServiceDisconnected(ComponentName n) {        // Android la vuelve a conectar sola
            tuner = null;
            if (state == READY) state = CONNECTING;
            if (on) { busy = true; seq++; out.onFm(); }
        }
    };

    private static String text(Exception e) {
        String s = e.getMessage();
        return e instanceof IOException && s != null ? s : e.getClass().getSimpleName() + (s == null ? "" : " " + s);
    }

    private static void sleep(int ms) { SystemClock.sleep(ms); }

    // ==== sintonizadores (hilo propio) ====
    private abstract static class Tuner {
        final IBinder b;
        final String token;

        Tuner(IBinder b, String token) { this.b = b; this.token = token; }

        /** Solo lecturas: comprueba que al otro lado está lo que se espera. */
        abstract void check() throws Exception;
        abstract int freq() throws Exception;
        abstract void tune(int k) throws Exception;
        abstract void seek(int d) throws Exception;
        abstract boolean busy() throws Exception;
        abstract String name(int k) throws Exception;
        abstract void on() throws Exception;
        abstract void again() throws Exception;
        abstract void off() throws Exception;
        abstract boolean mine() throws Exception;
        abstract String about();

        final void same() throws Exception { if (!token.equals(b.getInterfaceDescriptor())) throw new IOException("otra interfaz"); }

        static final int VOID = 0, INT = 1, TEXT = 2, BINDER = 3;

        static Object call(IBinder b, String token, int code, Object arg, int kind) throws Exception {
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(token);
                if (arg instanceof Integer) d.writeInt((Integer) arg); else if (arg != null) d.writeString((String) arg);
                if (!b.transact(code, d, r, 0)) throw new IOException("orden " + code + " rechazada");
                r.readException();
                return kind == INT ? (Object) r.readInt() : kind == TEXT ? r.readString() : kind == BINDER ? r.readStrongBinder() : null;
            } finally { d.recycle(); r.recycle(); }
        }

        int ask(int code, Object arg) throws Exception { return (Integer) call(b, token, code, arg, INT); }
        void tell(int code, Object arg) throws Exception { call(b, token, code, arg, VOID); }
    }

    private static boolean real(int f) { return f >= 64000 && f <= 109000 || f >= 500 && f <= 1800; }

    /** com.hcn.autoradio. El orden de las llamadas cambia entre versiones: se lee del programa instalado o se deduce. */
    private final class Hcn extends Tuner {
        private int next = 5, up = 9, down = 10, tune = 14, band, freq, seeking, auto, play, name, focus, release;
        private String how = "";
        private Object player, source;

        Hcn(IBinder b) { super(b, HCN + ".IRadioServiceAPI"); }

        @Override void check() throws Exception {
            same();
            if (!named()) {
                // En la antigua, 18 es la frecuencia; en la nueva, 18 es la banda y 19 la frecuencia. Ambas son lecturas.
                int v = ask(18, null);
                if (real(v)) { band = 17; freq = 18; auto = 19; seeking = 22; play = 25; how = "25"; }
                else if (v >= 0 && v < 9 && real(ask(19, null))) { band = 18; freq = 19; name = 20; auto = 23; seeking = 26; play = 29; focus = 30; release = 31; how = "31"; }
                else throw new IOException("respuestas raras (" + v + ")");
            }
            int f = freq();
            if (!real(f)) throw new IOException("frecuencia rara (" + f + ")");
            try { player = Class.forName("android.radio.RadioPlayer").getMethod("getRadioPlayer").invoke(null); } catch (Throwable e) { /* no todas lo traen */ }
            try { source = Class.forName("android.sourceservice.SourceInfo").getMethod("getInstance").invoke(null); } catch (Throwable e) { /* no todas lo traen */ }
        }

        private boolean named() {
            try {
                ClassLoader l = c.createPackageContext(HCN, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY).getClassLoader();
                Class<?> s = Class.forName(token + "$Stub", false, l);
                next = code(s, "onBandEvent"); up = code(s, "onSeekDownEvent"); down = code(s, "onSeekUpEvent"); tune = code(s, "gotoFreq");
                band = code(s, "getCurrentBand"); freq = code(s, "getCurrentFreq"); auto = code(s, "IsAS"); seeking = code(s, "IsSeek"); play = code(s, "requestPlayAudio");
                name = maybe(s, "getCurrentFreqRdsPs"); focus = maybe(s, "requestAudioFocus"); release = maybe(s, "releaseAudioFocus");
                how = "leída";
                return true;
            } catch (Throwable e) { next = 5; up = 9; down = 10; tune = 14; name = focus = release = 0; return false; }
        }

        private int code(Class<?> s, String n) throws Exception {
            java.lang.reflect.Field f = s.getDeclaredField("TRANSACTION_" + n);
            f.setAccessible(true);
            return f.getInt(null);
        }

        private int maybe(Class<?> s, String n) { try { return code(s, n); } catch (Exception e) { return 0; } }

        @Override int freq() throws Exception { return ask(freq, null); }

        @Override void tune(int k) throws Exception {
            for (int i = 0; i < 6 && ask(band, null) >= 3; i++) { tell(next, null); sleep(150); }     // 0-2 son FM; de 3 en adelante, AM
            if (ask(band, null) >= 3) throw new IOException("no sale de AM");
            tell(tune, k);
        }

        // En esta interfaz «Down» sube de frecuencia y «Up» baja.
        @Override void seek(int d) throws Exception { tell(d > 0 ? up : down, null); }

        @Override boolean busy() throws Exception { return ask(seeking, null) != 0 || ask(auto, null) != 0; }

        @Override String name(int k) {
            if (player != null) try {
                Object i = player.getClass().getMethod("getRadioInfo").invoke(player);
                if (i != null && i.getClass().getField("mFreq").getInt(i) == k) {
                    String s = clean(String.valueOf(i.getClass().getField("mPSname").get(i)));
                    if (s.length() > 0) return s;
                }
            } catch (Throwable e) { /* esta versión no lo da */ }
            if (name > 0) try { return (String) call(b, token, name, null, TEXT); } catch (Exception e) { name = 0; }
            return "";
        }

        @Override void on() throws Exception {
            if (release > 0) try { tell(release, null); } catch (Exception e) { release = 0; }     // suelta un permiso viejo para pedirlo de verdad
            ask(play, null);
            if (focus > 0) try { tell(focus, null); } catch (Exception e) { focus = 0; }
            mute(false);
        }

        @Override void again() throws Exception { ask(play, null); }

        @Override void off() {
            mute(true);
            if (release > 0) try { tell(release, null); } catch (Exception e) { release = 0; }
        }

        private void mute(boolean q) {
            if (player == null) return;
            for (String n : new String[]{"setMute", "setRadioMute"})
                try { player.getClass().getMethod(n, boolean.class).invoke(player, q); } catch (Throwable e) { /* tiene la otra */ }
        }

        @Override boolean mine() {
            if (source == null) return true;
            String p;
            try { p = String.valueOf(source.getClass().getMethod("getSourcePackage").invoke(source)).trim(); } catch (Throwable e) { return true; }
            if (p.length() == 0 || p.equals("null") || p.startsWith(HCN) || p.startsWith(c.getPackageName())) return true;
            try { return !(Boolean) player.getClass().getMethod("getRadioMute").invoke(player); } catch (Throwable e) { return true; }
        }

        @Override String about() { return "orden " + how + (player != null ? ", con RDS" : ""); }
    }

    /** com.ts.MainUI: la radio va aparte, por una segunda interfaz que entrega la primera. */
    private static final class Ts extends Tuner {
        private static final String COMMON = "com.ts.main.common.ITsCommon", RADIO = "com.ts.main.common.ITsRadioCommon";
        private final IBinder common;
        private int count, first, step;

        Ts(IBinder b) throws Exception { super(radio(b), RADIO); common = b; }

        private static IBinder radio(IBinder b) throws Exception {
            if (!COMMON.equals(b.getInterfaceDescriptor())) throw new IOException("otra interfaz");
            IBinder r = (IBinder) call(b, COMMON, 55, "Radio", BINDER);
            if (r == null) throw new IOException("sin interfaz de radio");
            return r;
        }

        @Override void check() throws Exception {
            same();
            int v = ask(3, null);
            if (v < 0 || v > 5) throw new IOException("banda rara (" + v + ")");
            if (!real(freq())) throw new IOException("frecuencia rara (" + freq() + ")");
            if (v < 4) grid();
        }

        /** Se sintoniza por número de paso, no por frecuencia: se lee la regla de la propia radio. */
        private void grid() throws Exception {
            count = ask(8, null);
            first = ask(9, 0);
            step = ask(9, 1) - first;
            if (count < 2 || count > 10000 || first < 6400 || first > 10800 || step <= 0 || step > 100) throw new IOException("regla rara (" + count + ", " + first + ", " + step + ")");
        }

        @Override int freq() throws Exception { int f = ask(25, 1); return ask(3, null) < 4 ? f * 10 : f; }

        @Override void tune(int k) throws Exception {
            for (int i = 0; i < 10 && ask(3, null) >= 4; i++) { if (i == 0) tell(14, null); sleep(100); }
            if (ask(3, null) >= 4) throw new IOException("no sale de AM");
            grid();
            int raw = k / 10, i = (raw - first) / step;
            if (raw < first || (raw - first) % step != 0 || i >= count || ask(9, i) != raw) throw new IOException("esa frecuencia no está en su regla");
            tell(34, i);
        }

        @Override void seek(int d) throws Exception { tell(20, d > 0 ? 1 : 0); }
        @Override boolean busy() { return false; }
        @Override String name(int k) throws Exception { return (String) call(b, token, 30, null, TEXT); }
        @Override void on() throws Exception { tell(29, 1); }
        @Override void again() throws Exception { tell(29, 1); }
        @Override void off() throws Exception { if (source() == 1) tell(29, 0); }      // solo si sigue siendo la radio
        @Override boolean mine() throws Exception { return source() == 1; }
        private int source() throws Exception { return (Integer) call(common, COMMON, 10, null, INT); }
        @Override String about() { return "por MainUI"; }
    }
}
