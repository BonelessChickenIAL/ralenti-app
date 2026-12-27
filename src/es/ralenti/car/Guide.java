package es.ralenti.car;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import es.ralenti.App;
import es.ralenti.Http;
import es.ralenti.Prefs;
import es.ralenti.map.Geo;
import es.ralenti.map.Traffic;
import es.ralenti.map.Place;
import es.ralenti.map.Nav;
import es.ralenti.map.TileStore;
import es.ralenti.ui.Model;

/** GPS, cálculo de rutas y voz. */
public final class Guide implements LocationListener, Nav.Voice, TileStore.Source {
    public interface Listener { void onFix(double lat, double lon, float brg, float spd); void onNav(); void onRoutes(); }

    private final Context c;
    private final Prefs prefs;
    private final Model m;
    private final Listener out;
    private final LocationManager lm;
    private final AudioManager am;
    private boolean running;
    private volatile int token;
    private long lastRoute, lastFix, lastSave;
    public double lat, lon;
    public float brg, spd;
    public boolean known;
    private TextToSpeech tts;
    private boolean ttsOk;

    public Guide(Context c, Prefs p, Model m, Listener out) {
        this.c = c;
        prefs = p;
        this.m = m;
        this.out = out;
        lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        String s = p.s("last", "");
        int i = s.indexOf(',');
        if (i > 0) try {
            lat = Double.parseDouble(s.substring(0, i));
            lon = Double.parseDouble(s.substring(i + 1));
            known = true;
        } catch (NumberFormatException e) { known = false; }
    }

    // ---- GPS ----
    public static boolean allowed(Context c) {
        return Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    public void gps(boolean on) {
        if (lm == null || on == running) return;
        try {
            if (!on) { lm.removeUpdates(this); running = false; return; }
            if (!allowed(c)) return;
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER})
                if (lm.getAllProviders().contains(p)) {
                    lm.requestLocationUpdates(p, p.equals(LocationManager.GPS_PROVIDER) ? 1000 : 10000, 0, this, App.ui.getLooper());
                    Location l = lm.getLastKnownLocation(p);
                    if (l != null && !m.gps && Math.abs(System.currentTimeMillis() - l.getTime()) < 86400000L * 2) seen(l, false);
                }
            running = true;
        } catch (RuntimeException e) { running = false; }
    }

    public boolean stale() { return SystemClock.elapsedRealtime() - lastFix > 12000; }

    @Override public void onLocationChanged(Location l) {
        if (LocationManager.GPS_PROVIDER.equals(l.getProvider())) seen(l, true);
        else if (stale()) seen(l, false);
    }

    private void seen(Location l, boolean sat) {
        if (Double.isNaN(l.getLatitude()) || l.getLatitude() == 0 && l.getLongitude() == 0) return;
        long now = SystemClock.elapsedRealtime();
        float s = l.hasSpeed() ? l.getSpeed() : 0, b = l.hasBearing() ? l.getBearing() : brg;
        lat = l.getLatitude();
        lon = l.getLongitude();
        brg = b;
        spd = sat ? s : 0;
        known = true;
        m.located = true;
        if (sat) { m.gps = true; lastFix = now; }
        if (now - lastSave > 45000) { lastSave = now; prefs.set("last", lat + "," + lon); }
        Nav n = m.nav;
        if (n.driving && sat) {
            boolean re = n.update(Geo.wx(lon), Geo.wy(lat), brg, spd, l.hasAccuracy() ? l.getAccuracy() : 20, m.voice ? this : null);
            if (re && now - lastRoute > 12000) route(true);
        }
        out.onFix(lat, lon, brg, spd);
    }

    @Override public void onStatusChanged(String p, int s, Bundle b) {}
    @Override public void onProviderEnabled(String p) {}
    @Override public void onProviderDisabled(String p) {}

    // ---- rutas ----
    public static final String[] ROUTERS = {"https://router.project-osrm.org/route/v1/driving/", "https://routing.openstreetmap.de/routed-car/route/v1/driving/"};

    /** CartoCiudad, del Instituto Geográfico Nacional. Solo España, y no depende del servicio principal. */
    public static final String IGN = "https://www.cartociudad.es/services/api/route?orig=%.6f,%.6f&dest=%.6f,%.6f&locale=es&vehicle=CAR";
    private volatile long badUntil;

    private static boolean spain(double la, double lo) { return la > 27 && la < 44 && lo > -18.5 && lo < 4.6; }

    public void cancel() { token++; m.nav.loading = false; }

    public void route(final boolean again) {
        final Nav n = m.nav;
        if (n.dest == null) return;
        if (!known) { n.error = "Todavía no sé dónde estás. Espera a tener GPS."; out.onNav(); return; }
        final int t = ++token;
        lastRoute = SystemClock.elapsedRealtime();
        n.loading = true;
        n.error = "";
        final double a = lat, o = lon;
        final Place to = n.dest;
        final String q = String.format(Locale.ROOT, "%.6f,%.6f;%.6f,%.6f%s", o, a, to.lon, to.lat, OPTS) + (again ? "" : "&alternatives=3");
        final String heading = again && spd > 3 ? String.format(Locale.ROOT, "&bearings=%d,60;", Math.round(brg + 360) % 360) : "";
        out.onNav();
        App.io.execute(new Runnable() {
            public void run() {
                List<Nav.Route> r = null;
                boolean disk = false, reached = false, none = false;
                List<String> ask = new ArrayList<String>();
                for (String s : ROUTERS) ask.add(s + q + heading);
                if (heading.length() > 0) for (String s : ROUTERS) ask.add(s + q);
                String ign = String.format(Locale.ROOT, IGN, a, o, to.lat, to.lon);
                // Si hace poco el servicio principal no contestaba, se empieza por el del IGN.
                if (spain(a, o) && spain(to.lat, to.lon)) ask.add(SystemClock.elapsedRealtime() < badUntil ? 0 : ask.size(), ign);
                boolean osrm = false;
                for (int i = 0; i < ask.size() && r == null; i++) {
                    if (t != token) return;
                    boolean main = !ask.get(i).equals(ign);
                    try {
                        r = Nav.parseAll(Http.text(ask.get(i), 10000));
                        reached = true;
                        if (main) badUntil = 0;
                    } catch (IOException e) {
                        if (String.valueOf(e.getMessage()).startsWith("HTTP 4")) { reached = true; none = true; }
                        else { if (!Http.unreachable(e)) reached = true; if (main) osrm = true; }
                    }
                    catch (JSONException e) { reached = true; none = true; }
                    catch (RuntimeException e) { reached = true; none = true; }
                }
                if (osrm && r != null) badUntil = SystemClock.elapsedRealtime() + 600000;
                String err = none ? "No encuentro una ruta hasta ahí"
                        : !reached ? (m.net ? "Internet no contesta" : "No hay internet para calcular la ruta")
                        : Http.wrongDays() > 0 ? "La fecha de la pantalla está mal"
                        : "No consigo calcular la ruta";
                if (r == null) {
                    r = stored(to, a, o);
                    disk = r != null;
                }
                final List<Nav.Route> f = r;
                final String fe = err;
                final boolean fd = disk;
                App.ui.post(new Runnable() {
                    public void run() {
                        if (t != token) return;
                        n.loading = false;
                        if (f != null) { n.error = ""; n.options = f; n.fromDisk = fd; n.offer = null; n.start(f.get(0)); } else if (n.driving) n.onRoute = false; else n.error = fe;
                        out.onNav();
                        if (f != null) out.onRoutes();
                    }
                });
            }
        });
    }

    private static final String OPTS = "?overview=full&geometries=polyline&steps=true";

    public interface Found { void on(List<Nav.Route> l); }

    /** Busca caminos que esquiven un corte: primero las alternativas normales y luego dando un rodeo por los lados. */
    public void around(final Nav.Route bad, final Traffic.Hit h, final List<Traffic.Incident> inc, final Found out) {
        final Place to = m.nav.dest;
        if (to == null || !known) return;
        final double a = lat, o = lon;
        final String head = m.nav.driving && spd > 3 ? String.format(Locale.ROOT, "%d,60", Math.round(brg + 360) % 360) : "";
        App.io.execute(new Runnable() {
            public void run() {
                List<Nav.Route> good = new ArrayList<Nav.Route>();
                pick(good, String.format(Locale.ROOT, "%.6f,%.6f;%.6f,%.6f%s&alternatives=3", o, a, to.lon, to.lat, OPTS) + (head.length() > 0 ? "&bearings=" + head + ";" : ""), inc);
                if (good.isEmpty()) {
                    int i = 0;
                    double mid = (h.at + h.end) / 2;
                    while (i < bad.dist.length - 2 && bad.dist[i + 1] < mid) i++;
                    double dx = bad.wx[i + 1] - bad.wx[i], dy = bad.wy[i + 1] - bad.wy[i], len = Math.max(1e-12, Math.hypot(dx, dy)), k = 1 / Geo.metersPerWorld(bad.wy[i]);
                    for (int off : new int[]{3000, -3000, 9000, -9000}) {
                        double vx = bad.wx[i] - dy / len * off * k, vy = bad.wy[i] + dx / len * off * k;
                        pick(good, String.format(Locale.ROOT, "%.6f,%.6f;%.6f,%.6f;%.6f,%.6f%s&continue_straight=true", o, a, Geo.lon(vx), Geo.lat(vy), to.lon, to.lat, OPTS) + (head.length() > 0 ? "&bearings=" + head + ";;" : ""), inc);
                        if (good.size() > 1) break;
                    }
                }
                java.util.Collections.sort(good, new java.util.Comparator<Nav.Route>() { public int compare(Nav.Route p, Nav.Route q) { return Double.compare(p.secs, q.secs); } });
                final List<Nav.Route> f = good;
                App.ui.post(new Runnable() { public void run() { if (m.nav.dest == to) out.on(f); } });
            }

            private void pick(List<Nav.Route> good, String q, List<Traffic.Incident> inc) {
                for (String s : ROUTERS) {
                    try {
                        for (Nav.Route r : Nav.parseAll(Http.text(s + q, 12000))) {
                            r.hits = Traffic.match(r, inc);
                            if (r.closure(0) == null && r.secs < bad.secs * 3 + 2400) good.add(r);
                        }
                        return;
                    } catch (IOException e) { /* el otro servidor */ }
                    catch (JSONException e) { return; }
                    catch (RuntimeException e) { return; }
                }
            }
        });
    }

    // ---- rutas guardadas ----
    private File routes() { return new File(c.getFilesDir(), "rutas"); }

    private static String name(Place p) { return String.format(Locale.ROOT, "%.4f_%.4f", p.lat, p.lon); }

    /** Guarda la ruta elegida para poder seguirla sin internet. */
    public void keep(final Nav.Route r, final Place to) {
        App.io.execute(new Runnable() {
            public void run() {
                try {
                    File d = routes();
                    d.mkdirs();
                    File[] old = d.listFiles();
                    if (old != null && old.length >= 12) {
                        File w = old[0];
                        for (File f : old) if (f.lastModified() < w.lastModified()) w = f;
                        w.delete();
                    }
                    FileOutputStream f = new FileOutputStream(new File(d, name(to)));
                    try { f.write(r.json().getBytes("UTF-8")); } finally { f.close(); }
                } catch (IOException e) { /* sin sitio: el mapa se guarda igual */ }
                catch (JSONException e) { /* la ruta no se puede guardar */ }
            }
        });
    }

    /** Sin internet: una ruta guardada a ese destino que pase por donde estamos. */
    private List<Nav.Route> stored(Place to, double a, double o) {
        File f = new File(routes(), name(to));
        if (!f.exists()) return null;
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int n = 0, k;
            try { while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k; } finally { in.close(); }
            List<Nav.Route> l = Nav.parseAll(new String(b, 0, n, "UTF-8"));
            double[] d = new double[2];
            Traffic.near(l.get(0), Geo.wx(o), Geo.wy(a), d);
            return d[0] < 500 ? l : null;
        } catch (IOException e) { return null; }
        catch (JSONException e) { return null; }
        catch (RuntimeException e) { return null; }
    }

    /** Teselas de los próximos kilómetros de la ruta. */
    public List<long[]> corridor() {
        List<long[]> l = new ArrayList<long[]>();
        Nav.Route r = m.nav.route;
        if (r == null) return l;
        Set<Long> seen = new HashSet<Long>();
        for (int i = 0; i < r.wx.length && l.size() < 160; i++) {
            if (r.dist[i] < 45000) tile(l, seen, 14, r.wx[i], r.wy[i]);
            tile(l, seen, 12, r.wx[i], r.wy[i]);
        }
        return l;
    }

    private static void tile(List<long[]> l, Set<Long> seen, int z, double x, double y) {
        int n = 1 << z, tx = (int) (x * n), ty = (int) (y * n);
        if (seen.add(TileStore.key(z, tx, ty))) l.add(new long[]{z, tx, ty});
    }

    // ---- teselas ----
    private volatile String template;
    private volatile long templateAt;

    @Override public byte[] fetch(int z, int x, int y) throws IOException {
        String t = template();
        try { return Http.get(t.replace("{z}", "" + z).replace("{x}", "" + x).replace("{y}", "" + y), 15000); }
        catch (IOException e) {
            if (String.valueOf(e.getMessage()).startsWith("HTTP 4")) templateAt = 0;       // el mapa se ha renovado: pedir la dirección nueva
            throw e;
        }
    }

    private synchronized String template() throws IOException {
        long now = SystemClock.elapsedRealtime();
        if (template != null && templateAt > 0 && now - templateAt < 86400000L) return template;
        try {
            template = new JSONObject(Http.text("https://tiles.openfreemap.org/planet", 12000)).getJSONArray("tiles").getString(0);
            templateAt = Math.max(1, now);
            prefs.set("tiles", template);
        } catch (JSONException e) { throw new IOException("mapa"); }
        catch (IOException e) {
            String s = prefs.s("tiles", "");
            if (s.length() == 0) throw e;
            template = s;
        }
        return template;
    }

    // ---- voz ----
    public void voiceOn() {
        if (tts != null || !m.voice) return;
        try {
            tts = new TextToSpeech(c, new TextToSpeech.OnInitListener() {
                public void onInit(int st) {
                    if (st != TextToSpeech.SUCCESS || tts == null) { noVoice(); return; }
                    int r = tts.setLanguage(new Locale("es", "ES"));
                    if (r < 0) r = tts.setLanguage(new Locale("es"));
                    if (r < 0) { noVoice(); return; }
                    ttsOk = true;
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override public void onStart(String id) {}
                        @Override public void onDone(String id) { am.abandonAudioFocus(duck); }
                        @Override public void onError(String id) { am.abandonAudioFocus(duck); }
                    });
                }
            });
        } catch (RuntimeException e) { noVoice(); }
    }

    private void noVoice() { ttsOk = false; m.mapNote = "Sin voz en español en esta pantalla"; out.onNav(); }

    private final AudioManager.OnAudioFocusChangeListener duck = new AudioManager.OnAudioFocusChangeListener() { public void onAudioFocusChange(int f) {} };

    /** Aviso que espera su turno: no corta una indicación. */
    public void tell(String s) { speak(s, TextToSpeech.QUEUE_ADD); }

    @Override public void say(String s) { speak(s, TextToSpeech.QUEUE_FLUSH); }

    private void speak(String s, int how) {
        if (!ttsOk || !m.voice) return;
        am.requestAudioFocus(duck, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        Bundle b = new Bundle();
        b.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC);
        if (tts.speak(s, how, b, "nav") != TextToSpeech.SUCCESS) am.abandonAudioFocus(duck);
    }
}
