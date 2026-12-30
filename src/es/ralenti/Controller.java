package es.ralenti;

import android.Manifest;
import android.app.ActivityManager;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.session.MediaController;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.view.View;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import es.ralenti.car.Apps;
import es.ralenti.car.CarBox;
import es.ralenti.car.Gazetteer;
import es.ralenti.car.Guide;
import es.ralenti.car.PhoneLink;
import es.ralenti.car.Tidy;
import es.ralenti.map.Geo;
import es.ralenti.map.Nav;
import es.ralenti.map.Place;
import es.ralenti.map.Traffic;
import es.ralenti.map.TileStore;
import es.ralenti.media.Fm;
import es.ralenti.media.Hub;
import es.ralenti.media.Player;
import es.ralenti.media.Radio;
import es.ralenti.media.YtPlay;
import es.ralenti.media.Ytm;
import es.ralenti.ui.A;
import es.ralenti.ui.Host;
import es.ralenti.ui.Icons;
import es.ralenti.ui.Layout;
import es.ralenti.ui.Model;
import es.ralenti.ui.Row;
import es.ralenti.ui.Theme;

/** El cerebro: une pantalla, música, móvil y mapa. Vive mientras viva la app. */
public final class Controller implements Host, Player.Listener, Hub.Listener, Radio.Listener, PhoneLink.Listener, Guide.Listener, CarBox.Listener, Tunes.Out, YtPlay.Out, Updater.Listener {
    private final Context c;
    public final Prefs prefs;
    private final Model m = new Model();
    public final Player player;
    public final Hub hub;
    private final Radio radio;
    private final PhoneLink link;
    private final Guide guide;
    private final CarBox car;
    private final Tunes tunes;
    private final YtPlay yt;
    private final Updater updater;
    private TileStore tiles;
    private MainActivity ui;
    private boolean visible, booted;
    public boolean returning;               // se vuelve solo al mapa: no hay que cerrar nada

    private List<Apps.Item> apps = new ArrayList<Apps.Item>();
    private List<Player.Track> songs = new ArrayList<Player.Track>();

    public Controller(Context c) {
        this.c = c;
        prefs = new Prefs(c);
        player = new Player(c, prefs, this);
        hub = new Hub(c, m, player, this);
        radio = new Radio(prefs, this);
        link = new PhoneLink(c, prefs, this);
        guide = new Guide(c, prefs, m, this);
        car = new CarBox(c, this);
        car.open();
        m.swap = prefs.b("swap", false);
        tunes = new Tunes(c, m, prefs, this);
        yt = new YtPlay(c, this);
        updater = new Updater(c, prefs, this);
        m.fresh = updater.state == Updater.AVAILABLE;
        m.fuel.unit = prefs.s("fuelUnit", "auto");
        m.voice = prefs.b("voice", true);
        Http.off(prefs.s("off", ""));
        if (!prefs.b("last18", false)) {
            // Hasta la 1.7, arrancar sin internet dejaba apuntada «Mi música» como lo último, sin que nadie la eligiera.
            prefs.set("last18", true);
            if (prefs.s("bootPlay", "").equals("local")) prefs.set("bootPlay", "last");
            if (prefs.s("lastSource", "").equals("local") && Apps.installed(c, Apps.ytm(c))) prefs.set("lastSource", "app:" + Apps.ytm(c));
        }
        m.net = link.net;
        m.canTunes = Apps.installed(c, Apps.ytm(c));
        Theme.set(night());
        clock();
        hub.refresh();
        scanApps();
        // Si al abrirse ya hay red no llega ningún aviso: hay que mirar qué quedó a medias.
        if (m.net) App.ui.postDelayed(new Runnable() { public void run() { tiles(); resume(); } }, 20000);
    }

    @Override public Model model() { return m; }

    public TileStore tiles() {
        if (tiles == null) {
            tiles = new TileStore(new File(c.getFilesDir(), "mapa"), guide);
            zones = readZones();
            tiles.begin(pins());
            tiles.setNight(Theme.get().night);
        }
        return tiles;
    }

    // ==== pantalla ====
    public void attach(MainActivity a) {
        ui = a;
        if (guide.known) a.map.setStart(guide.lat, guide.lon);
        a.map.tilt = prefs.b("tilt", true);
        a.map.light = prefs.b("light", false);
        a.moves = moves();
        a.map.headingUp = m.nav.driving ? navUp : prefs.b("headingUp", false);
        if (!prefs.b("ready", false)) openPage("setup", false);
        show();
    }

    /** Mapa girado con la marcha durante la ruta: se recuerda aunque Android recree la pantalla. */
    private boolean navUp = true;

    /** Tamaño elegido para la música. */
    public int split() { return Math.max(0, Math.min(Layout.SIZES - 1, prefs.i("split", Layout.NORMAL))); }

    public void detach(MainActivity a) { if (ui == a) ui = null; }

    public void visible(boolean v) {
        visible = v;
        yt.front(v);
        if (v) {
            returning = false;
            guide.gps(true);
            blind();
            hub.refresh();
            clock();
            App.ui.removeCallbacks(tick);
            App.ui.postDelayed(tick, 1000);
            updater.resume();
            if (page.equals("tidy")) tidy();
            if (page.equals("permit") && Hub.allowed(c)) { if (parent.equals("setup")) openPage("setup", false); else closeStage(); }
            if (Http.REPO.length() > 0) updater.look();
            if (m.stage == Model.PAGE) rebuild();
            fuel();
            show();
        } else {
            car.stop();
            if (!m.nav.driving) guide.gps(false);
        }
    }

    private int beat;

    private final Runnable tick = new Runnable() {
        public void run() {
            if (!visible) return;
            String old = m.clock;
            clock();
            if (!old.equals(m.clock)) {
                rail();
                if (Theme.get().night != night()) applyTheme();
                player.savePos();
            }
            if (++beat % 4 == 0) link.look();
            if (m.blind) listen();
            if (beat % 30 == 0 && m.net && Http.REPO.length() > 0) updater.look();         // él mismo decide si toca
            mapNote();
            traffic(false);
            App.ui.postDelayed(this, 1000);
        }
    };

    private void clock() {
        Calendar k = Calendar.getInstance();
        m.clock = String.format(Locale.ROOT, "%d:%02d", k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE));
    }

    private boolean night() {
        String t = prefs.s("theme", "auto");
        if (t.equals("dark")) return true;
        if (t.equals("light")) return false;
        return Geo.isNight(guide.known ? guide.lat : 40.4, guide.known ? guide.lon : -3.7, System.currentTimeMillis());
    }

    private void applyTheme() {
        Theme.set(night());
        if (ui != null) { ui.map.themeChanged(); show(); }
    }

    private void mapNote() {
        String s = !Guide.allowed(c) ? "Falta el permiso de ubicación" : !m.gps || guide.stale() ? (m.net ? "Buscando GPS…" : "Buscando GPS… · Sin internet") : !m.net ? "Sin internet" : "";
        if (s.length() == 0 && job != null && job.state == TileStore.Job.RUN) s = "Guardando el mapa · " + job.percent() + " %";
        if (!s.equals(m.mapNote)) { m.mapNote = s; if (ui != null) ui.map.invalidate(); }
        if (guide.stale() && ui != null && ui.map.speed > 0) { ui.map.speed = 0; ui.map.invalidate(); }
    }

    private boolean moves() { return prefs.b("motion", true) && !prefs.b("light", false); }

    private String seen = "";               // lo que se veía, para animar solo cuando cambia

    private void show() {
        if (ui == null) return;
        boolean map = m.stage == Model.MAP;
        String now = m.stage + (m.stage == Model.PAGE ? page : m.tunes ? "m" : "");
        boolean fresh = seen.length() > 0 && !now.equals(seen);
        seen = now;
        if (map != (ui.map.getVisibility() == View.VISIBLE)) ui.arrange();
        ui.map.setVisibility(map ? View.VISIBLE : View.INVISIBLE);
        ui.stage.setVisibility(map ? View.INVISIBLE : View.VISIBLE);
        ui.grip.setVisibility(map ? View.VISIBLE : View.INVISIBLE);
        if (fresh) if (map) ui.enter(ui.map, 0.3f, 0); else ui.enter(ui.stage, 0, 28);
        ui.map.invalidate();
        ui.stage.invalidate();
        ui.music.invalidate();
        ui.rail.invalidate();
    }

    private void rail() { if (ui != null) ui.rail.invalidate(); }

    private void stage(int s, int tab) {
        if (s != Model.SEARCH && m.tunes) tunes.close();
        m.stage = s;
        m.tab = tab;
        if (ui != null) ui.stage.resetScroll();
        show();
    }

    /** Botón de inicio: siempre vuelve a música y mapa. */
    public void home() {
        m.musicMode = Model.NOW;
        if (m.stage != Model.MAP) closeStage(); else show();
        if (ui != null && !m.nav.preview) ui.map.recenter();
    }

    public void back() {
        if (m.stage == Model.PAGE && m.pageBack && parent.length() > 0) openPage(parent, false);
        else if (m.stage != Model.MAP) closeStage();
        else if (m.musicMode != Model.NOW) musicBack();
        else if (m.nav.preview) act(A.NAV_STOP, null);
    }

    private void closeStage() {
        if ("setup".equals(page)) prefs.set("ready", true);
        page = "";
        stage(Model.MAP, A.MAP);
        Gazetteer.free();
    }

    // ==== acciones ====
    @Override public void act(int a, Object arg) {
        switch (a) {
            case A.MAP: home(); break;
            case A.PHONE: if (m.tab == A.PHONE) closeStage(); else { openPage("phone", false); link.connect(true); rebuild(); } break;
            case A.RADIO: if (m.musicMode == Model.LIST && (list.equals("radio") || list.equals("fm"))) { m.musicMode = Model.NOW; list = ""; music(); } else openList("radio"); break;
            case A.APPS: if (m.tab == A.APPS) closeStage(); else { page = ""; stage(Model.APPS, A.APPS); scanApps(); } break;
            case A.SETTINGS: if (m.tab == A.SETTINGS) closeStage(); else openPage("settings", false); break;
            case A.AUTO: openAuto(); break;

            case A.SWAP: m.swap = !m.swap; prefs.set("swap", m.swap); if (ui != null) { ui.arrange(); ui.grip.invalidate(); ui.enter(ui.music, 0.2f, 0); ui.enter(m.stage == Model.MAP ? ui.map : ui.stage, 0.2f, 0); } break;
            case A.SPLIT: prefs.set("split", (Integer) arg); if (ui != null) ui.split((Integer) arg); break;
            case A.PLAY: play(); break;
            case A.NEXT: next(); break;
            case A.PREV: prev(); break;
            case A.SEEK: hub.seek((Long) arg); music(); break;
            case A.SOURCES: openList("sources"); break;
            case A.MUSIC_BACK: musicBack(); break;
            case A.MUSIC_ROW: musicRow((Row) arg); break;
            case A.MUSIC_SIDE: musicSide((Row) arg); break;

            case A.TUNES: openTunes(); break;
            case A.SHUFFLE: hub.mix(); break;
            case A.UP_NEXT: upNext(); break;
            case A.COVER: if (hub.ownActive()) { dir = prefs.s("dirLast", ""); openList("dir"); } else openList("queue"); break;
            case A.HIT: hit((Ytm.Hit) arg); break;
            case A.HIT_FAV: tunes.favourite((Ytm.Hit) arg); break;
            case A.HIT_KIND: tunes.kind((Integer) arg); break;
            case A.HINT: tunes.search((String) arg); break;
            case A.TYPE: tunes.type(); break;
            case A.WIPE: tunes.wipe(); break;

            case A.SEARCH: openSearch(""); break;
            case A.CENTER: if (ui != null) ui.map.recenter(); break;
            case A.ZOOM_IN: if (ui != null) ui.map.zoomBy(1); break;
            case A.ZOOM_OUT: if (ui != null) ui.map.zoomBy(-1); break;
            case A.ALLOW: notificationAccess(); break;
            case A.FM_TUNE: tuneFm((Integer) arg); break;
            case A.FM_STAR: player.fm.toggleFav(m.fm); break;
            case A.FM_INSTEAD: source("fm", false); break;
            case A.NORTH: if (ui != null) { if (ui.map.turned() || m.nav.preview) { ui.map.north(); break; } ui.map.toggleHeading(); ui.map.recenter(); if (m.nav.driving) navUp = ui.map.headingUp; else prefs.set("headingUp", ui.map.headingUp); } break;
            case A.NAV_OPTION: {
                Nav n = m.nav;
                int i = (Integer) arg;
                if (!n.preview || i >= n.options.size()) break;
                chosen = true;
                choose(n.options.get(i));
                break;
            }
            case A.SAVE_ROUTE: saveRoute(); break;
            case A.OFFER_YES: {
                Nav n = m.nav;
                if (n.offer == null) break;
                n.options = new ArrayList<Nav.Route>(java.util.Collections.singletonList(n.offer));
                n.start(n.offer);
                n.offer = null;
                tiles().prefetch(guide.corridor());
                show();
                break;
            }
            case A.OFFER_NO: m.nav.offer = null; show(); break;
            case A.INCIDENT: {
                Traffic.Incident q = (Traffic.Incident) arg;
                toast(q.title() + (q.place().length() > 0 ? " · " + q.place() : ""));
                break;
            }
            case A.MUTE: m.voice = !m.voice; prefs.set("voice", m.voice); if (m.voice) guide.voiceOn(); show(); break;
            case A.NAV_GO: go(); break;
            case A.NET_TEST: check(); openPage("test", false); break;
            case A.NAV_STOP: guide.cancel(); m.nav.clear(); if (ui != null) { ui.map.headingUp = prefs.b("headingUp", false); ui.map.recenter(); } show(); break;
            case A.NAV_EXTERNAL: external(String.valueOf(arg)); break;
            case A.SAVE_HOME: savePlace("home", "Casa"); break;
            case A.SAVE_WORK: savePlace("work", "Trabajo"); break;
            case A.DROP_PIN: {
                double[] g = (double[]) arg;
                if (!m.nav.driving) destination(new Place("Punto en el mapa", "", g[0], g[1]), false);
                break;
            }

            case A.FUEL: m.fuelOpen = !m.fuelOpen; show(); break;
            case A.FUEL_READ: prefs.set("fuel", true); fuel(); show(); break;
            case A.FUEL_SCREEN: Apps.open(c, tripScreen()); break;

            case A.CLOSE: if ("back".equals(arg)) back(); else closeStage(); break;
            case A.ROW: row((Row) arg); break;
            case A.APP: Apps.open(c, String.valueOf(((Row) arg).key)); closeStage(); break;
            case A.KEY: if (m.tunes) tunes.key(String.valueOf(arg)); else key(String.valueOf(arg)); break;
            case A.RESULT: result((Place) arg); break;
            case A.MIC: mic(); break;
            default: break;
        }
    }

    // ==== consumo ====

    /** Pantalla de viajes elegida o la primera que exista en este equipo. */
    private String tripScreen() {
        String s = prefs.s("tripScreen", "");
        if (s.length() > 0) return s.equals("-") ? "" : s;
        for (String[] q : CarBox.SCREENS) if (CarBox.hasScreen(c, q[0])) return q[0];
        return "";
    }

    private void fuel() {
        m.hasTrips = tripScreen().length() > 0;
        boolean here = CarBox.present(c);
        m.fuelChip = prefs.b("fuelChip", true) && (here || m.hasTrips);
        if (!m.fuelChip) { m.fuelOpen = false; car.stop(); m.fuel.state = es.ralenti.ui.Fuel.OFF; return; }
        if (!here) m.fuel.state = es.ralenti.ui.Fuel.NO_SERVICE;
        else if (prefs.b("fuel", false)) car.start();
    }

    @Override public void onCarState(int s) {
        if (s == CarBox.OK) return;                 // el estado bueno lo pone la propia lectura
        if (s == CarBox.CONNECTING && m.fuel.state == es.ralenti.ui.Fuel.OK) return;
        m.fuel.state = s == CarBox.CONNECTING ? es.ralenti.ui.Fuel.CONNECTING : es.ralenti.ui.Fuel.NO_SERVICE;
        if (ui != null) ui.map.invalidate();
    }

    @Override public void onCar(int[] v) {
        m.fuel.read(v, guide.stale() ? 0 : guide.spd * 3.6f);
        if (ui != null && m.stage == Model.MAP) ui.map.invalidate();
    }

    private long tripAt;

    private void trip(float spd) {
        long now = SystemClock.elapsedRealtime();
        long dt = now - tripAt;
        tripAt = now;
        if (dt > 0 && dt < 5000 && spd > 0.8f) { m.tripKm += spd * dt / 1e6f; m.tripMs += dt; }
    }

    // ==== arranque ====

    /** Se llama una vez al encender el coche. */
    public void boot() {
        if (booted) return;
        booted = true;
        if (!prefs.b("ready", false)) return;
        begin(2500);
    }

    /** La pantalla se ha despertado de su reposo. */
    public void wake(boolean longSleep) {
        if (!longSleep) return;
        m.tripKm = 0;
        m.tripMs = 0;
        if (player.fm.on) player.fm.lost();        // con la pantalla dormida la antena se apaga sola
        if (prefs.b("ready", false)) begin(1500);
    }

    public void sleep() { player.savePos(); }

    private void begin(long delay) {
        autoOpened = false;
        if (prefs.b("autoLink", true)) link.connect(false); else link.wifiOn();
        App.ui.postDelayed(new Runnable() { public void run() { startup(); } }, delay);
    }

    private void startup() {
        String want = prefs.s("bootPlay", "last");
        if (want.equals("none") || hub.anyPlaying()) return;
        if (want.equals("last")) want = prefs.s("lastSource", "");
        if (want.length() == 0) return;
        if (want.startsWith("app:") && !link.online() && Apps.installed(c, want.substring(4))) { hold(want); return; }
        source(want, true);
    }

    private String held = "";               // app que espera a que haya internet para seguir sonando
    private int heldId;

    /** Al arrancar aún no hay internet: se queda en esa app, parada, y sigue sola en cuanto lo haya. No se cambia a otra cosa. */
    private void hold(String want) {
        String pkg = want.substring(4);
        heldId = pick();
        held = want;
        blind();
        m.srcName = Apps.label(c, pkg);
        m.srcIcon = Apps.icon(c, pkg);
        m.note = "Esperando internet";
        music();
        // Sin abrirla: si tiene canciones descargadas, puede seguir con ellas.
        MediaController k = hub.of(pkg);
        if (k != null) k.getTransportControls().play(); else hub.wake(pkg);
    }

    private boolean autoOpened;

    private void openAuto() {
        String id = role(Apps.AUTO);
        if (id == null) return;
        if (m.bt != Model.BT_ON) link.connect(true);
        Apps.open(c, id);
    }

    // ==== música ====
    /** Enseña unos segundos qué canción viene. */
    private void upNext() {
        String[] n = hub.after();
        m.after = n == null ? "No lo sé" : n[0];
        m.afterBy = n == null ? m.srcName + " no lo dice" : n[1];
        music();
        App.ui.removeCallbacks(hideNext);
        App.ui.postDelayed(hideNext, 5000);
    }

    private final Runnable hideNext = new Runnable() { public void run() { if (m.after.length() > 0) { m.after = ""; music(); } } };

    public void next() {
        App.ui.removeCallbacks(hideNext);
        m.after = "";
        if (hub.ownActive() && player.mode == Player.FM) player.fm.step(1);
        else if (hub.ownActive() && player.mode == Player.RADIO) { Radio.Station s = radio.step(player.url, 1); if (s != null) station(s); }
        else if (hub.ownActive()) player.next(); else hub.next();
    }

    public void prev() {
        if (hub.ownActive() && player.mode == Player.FM) player.fm.step(-1);
        else if (hub.ownActive() && player.mode == Player.RADIO) { Radio.Station s = radio.step(player.url, -1); if (s != null) station(s); }
        else if (hub.ownActive()) player.prev(); else hub.prev();
    }

    private void play() {
        pick();
        // Al reanudar la FM el altavoz es suyo: las dos órdenes a la vez la dejaban muda unas veces sí y otras no.
        if (!hub.ownActive() || player.mode != Player.FM || player.playing) car.speakers();
        if (hub.toggle()) { music(); return; }
        String last = prefs.s("lastSource", "");
        String boot = prefs.s("bootPlay", "last");
        if (last.length() == 0 && !boot.equals("last") && !boot.equals("none")) last = boot;
        if (last.length() > 0) source(last, false); else openList("sources");
    }

    private void station(Radio.Station s) {
        pick();
        car.speakers();
        pauseOthers();
        prefs.set("station", s.json());
        player.playRadio(s.name, s.info, s.url);
    }

    private void tuneFm(int khz) {
        pick();
        m.note = "";
        pauseOthers();
        player.playFm(khz);
    }

    private void pauseOthers() {
        String p = hub.currentPkg();
        MediaController k = p == null ? null : hub.of(p);
        if (Hub.isPlaying(k)) k.getTransportControls().pause();
    }

    private int starting;                   // invalida arranques a medias si la persona elige otra cosa

    private int pick() { if (yt.busy()) yt.cancel(); if (wanted.length() > 0) { wanted = ""; m.note = ""; hub.publish(); } return ++starting; }


    /** Pone en marcha una fuente: "app:paquete", "radio", "fm", "local" o "phone". */
    private void source(final String key, final boolean auto) {
        final int id = pick();
        m.note = "";
        if (key.equals("radio")) {
            Radio.Station s = Radio.Station.from(prefs.s("station", ""));
            if (s == null && !radio.favs.isEmpty()) s = radio.favs.get(0);
            if (s != null) station(s); else if (!auto) openList("radio");
        } else if (key.equals("fm")) {
            Fm f = player.fm;
            if (f.khz > 0) tuneFm(f.khz); else if (!f.list.isEmpty()) tuneFm(f.list.get(0).khz); else if (!auto) openList("fm");
        } else if (key.equals("local")) {
            localPlay(id, auto, 0);
        } else if (key.equals("phone")) {
            phonePlay(id, auto ? 20 : 4);
        } else if (key.startsWith("app:")) app(key.substring(4), auto, id);
    }

    // ==== carpetas de Mi música ====
    private String dir = "";                // la que se está viendo; vacía, todas

    private List<Player.Track> in(String d) {
        if (d.length() == 0) return songs;
        List<Player.Track> l = new ArrayList<Player.Track>();
        for (Player.Track t : songs) if (t.dir().equals(d)) l.add(t);
        return l;
    }

    private List<String> dirs() {
        List<String> l = new ArrayList<String>(new java.util.LinkedHashSet<String>(dirCount().keySet()));
        final java.text.Collator col = java.text.Collator.getInstance(new Locale("es"));
        Collections.sort(l, new java.util.Comparator<String>() { public int compare(String a, String b) {
            int k = col.compare(Player.dirName(a), Player.dirName(b));
            return k != 0 ? k : a.compareTo(b);
        } });
        return l;
    }

    private java.util.Map<String, Integer> dirCount() {
        java.util.Map<String, Integer> n = new java.util.HashMap<String, Integer>();
        for (Player.Track t : songs) { String d = t.dir(); Integer k = n.get(d); n.put(d, k == null ? 1 : k + 1); }
        return n;
    }

    /** Al arrancar suena la carpeta por defecto; sin ella, la última. El USB tarda en leerse: se espera hasta dos minutos. */
    private void localPlay(final int id, final boolean auto, final int n) {
        loadSongs(new Runnable() { public void run() {
            if (id != starting) return;
            String d = prefs.s("dirMain", "");
            if (d.length() == 0) d = prefs.s("dirLast", "");
            List<Player.Track> l = in(d);
            // Si falta la última canción puede ser que el USB aún no esté: medio minuto de margen antes de poner otra cosa.
            boolean late = auto && n < 6 && d.length() == 0 && prefs.s("track", "").length() > 0;
            if (late) for (Player.Track t : l) if (t.path.equals(prefs.s("track", ""))) { late = false; break; }
            if (!late && !l.isEmpty() && new java.io.File(l.get(0).path).exists()) { local(l, d, -1, false); return; }
            if (!auto) { openList("local"); return; }
            if (n < 24) App.ui.postDelayed(new Runnable() { public void run() { if (id == starting) localPlay(id, true, n + 1); } }, 5000);
        } });
    }

    private void local(List<Player.Track> l, String d, int start, boolean mix) {
        prefs.set("dirLast", d);
        car.speakers();
        pauseOthers();
        player.playLocal(l, start, mix);
    }

    private void localRows(List<Row> r, String d) {
        List<Player.Track> l = in(d);
        r.add(new Row("shuffle", "Reproducir en aleatorio").sub(l.size() + (l.size() == 1 ? " canción" : " canciones")).icon(Icons.SHUFFLE));
        boolean mine = player.mode == Player.LOCAL && hub.ownActive();
        for (int i = 0; i < l.size() && i < 1500; i++) r.add(new Row("song", l.get(i).title).sub(l.get(i).artist).on(mine && l.get(i).path.equals(player.url)).arg(i));
    }

    private void phonePlay(final int id, final int tries) {
        if (id != starting) return;
        hub.phoneOn();
        MediaController k = hub.phone();
        if (k != null) {
            if (player.playing) player.pause();
            k.getTransportControls().play();
            return;
        }
        if (tries > 0) { App.ui.postDelayed(new Runnable() { public void run() { phonePlay(id, tries - 1); } }, 3000); return; }
        String bt = role(Apps.BLUETOOTH);
        if (visible && bt != null && !booting()) Apps.open(c, bt);
    }

    private boolean booting() { return SystemClock.elapsedRealtime() < 120000; }

    private void app(final String pkg, final boolean auto, final int id) {
        if (!Apps.installed(c, pkg)) return;
        if (player.playing || player.busy) player.pause();
        hub.leave();
        if (!auto) prefs.set("lastSource", "app:" + pkg);
        blind();
        if (m.blind) { m.srcName = Apps.label(c, pkg); m.srcIcon = Apps.icon(c, pkg); }
        hub.refresh();
        car.speakers();
        m.note = "Abriendo " + Apps.label(c, pkg) + "…";
        music();
        String saved = prefs.s("link:" + pkg, "");
        if (auto && saved.length() > 0) { openLink(pkg, saved, id); return; }
        final MediaController k = hub.of(pkg);
        if (k != null) k.getTransportControls().play(); else hub.wake(pkg);
        // Si en unos segundos no suena, se abre la app un momento y se vuelve al mapa.
        App.ui.postDelayed(new Runnable() { public void run() {
            if (id != starting || heard(pkg)) return;
            MediaController n = hub.of(pkg);
            if (n != null) n.getTransportControls().play();
            App.ui.postDelayed(new Runnable() { public void run() {
                if (id != starting || heard(pkg)) return;
                String l = prefs.s("link:" + pkg, "");
                if (l.length() > 0) openLink(pkg, l, id);
                else if (Apps.open(c, pkg)) { watch(pkg, id, 0); stuck(); }
            } }, 2500);
        } }, 3500);
    }

    private boolean heard(String pkg) {
        if (!playingNow(pkg)) return false;
        if (m.note.length() > 0) { m.note = ""; music(); }
        return true;
    }

    private void blind() {
        String s = prefs.s("lastSource", "");
        m.blind = !Hub.allowed(c) && s.startsWith("app:");
        if (!m.blind) return;
        if (m.srcName.length() == 0) { m.srcName = Apps.label(c, s.substring(4)); m.srcIcon = Apps.icon(c, s.substring(4)); }
        hub.peek(s.substring(4));
        listen();
    }

    private void listen() {
        boolean on = m.blind && ((android.media.AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).isMusicActive();
        if (on == m.sounding) return;
        m.sounding = on;
        if (on) hub.peek(prefs.s("lastSource", "").replace("app:", ""));          // la app puede haberse cerrado y vuelto a abrir
        music();
    }

    private boolean playingNow(String pkg) {
        if (Hub.allowed(c) || hub.of(pkg) != null) return Hub.isPlaying(hub.of(pkg));
        return ((android.media.AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).isMusicActive();
    }

    private void openLink(String pkg, String uri, int id) {
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg);
        if (!Apps.start(c, i) && !Apps.open(c, pkg)) { m.note = "No puedo abrir la lista guardada"; music(); return; }
        watch(pkg, id, 0);
        if (visible) stuck();
    }

    /** Vigila cada segundo: en cuanto suena, vuelve al mapa. */
    private void watch(final String pkg, final int id, final int n) {
        App.ui.postDelayed(new Runnable() { public void run() {
            if (id != starting) return;
            if (heard(pkg)) { App.ui.postDelayed(new Runnable() { public void run() { if (id == starting) returnHome(); } }, 900); return; }
            MediaController k = hub.of(pkg);
            if (n == 4 || n == 9) { if (k != null) k.getTransportControls().play(); else hub.wake(pkg); }
            if (n < 20) { watch(pkg, id, n + 1); return; }
            returnHome();
            m.note = "No ha empezado. Toca play";      // se queda en esa app, parada
            music();
        } }, 1000);
    }

    /** Desde Android 10 una app no puede ponerse delante sola sin ese permiso. */
    private void stuck() {
        if (Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(c)) toast("Para que Ralentí vuelva sola, activa «Volver solo al mapa» en Ajustes, Repetir la puesta a punto");
    }

    private void returnHome() {
        if (visible) return;
        returning = true;
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try { c.startActivity(i); } catch (RuntimeException e) { returning = false; }
    }

    private String list = "";

    private void musicBack() {
        if (list.equals("ytm")) openList("sources");
        else if (list.equals("fm")) { boolean s = fromSources; openList("radio"); fromSources = s; }
        else if (list.equals("dir") && dirCount().size() > 1) openList("local");
        else if (list.equals("dir") || list.equals("local") || list.equals("radio") && fromSources) openList("sources");
        else { m.musicMode = Model.NOW; list = ""; music(); }
    }

    private boolean fromSources;

    private void openList(String l) {
        if (!l.equals("fm")) fromSources = list.equals("sources");
        list = l;
        m.musicMode = Model.LIST;
        if (ui != null) { ui.music.resetScroll(); ui.enter(ui.music, 0.35f, 0); }
        if (l.equals("radio") && (radio.all.isEmpty() || radio.failed)) radio.load();
        if (l.equals("local") || l.equals("dir")) loadSongs(null);
        if (l.equals("ytm")) tunes.library();
        if (l.equals("queue")) { tracks = null; tracksWhy = ""; tracks(); }
        fill();
        if (ui != null) for (int i = 0; i < m.musicRows.size(); i++) if (m.musicRows.get(i).on && (l.equals("queue") || l.equals("dir"))) { ui.music.show(i); break; }
    }

    private void fill() {
        if (m.musicMode != Model.LIST) return;
        want.clear();
        List<Row> r = new ArrayList<Row>();
        if (list.equals("sources")) {
            m.musicTitle = "Música";
            String cur = prefs.s("lastSource", "");
            if (!Hub.allowed(c)) r.add(new Row("allow", "Permitir controlar la música").sub("Hace falta para ver título y carátula").icon(Icons.BELL));
            if (m.canTunes) r.add(new Row("tunes", "Buscar música").sub("Canciones, listas y álbumes").icon(Icons.SEARCH).side(Icons.CHEV));
            for (String p : Apps.players(c))
                r.add(new Row("app:" + p, Apps.label(c, p)).bmp(Apps.icon(c, p)).side(Icons.OPEN).on(cur.equals("app:" + p) && m.active)
                        .sub(prefs.s("link:" + p, "").length() > 0 ? "Lista guardada" : ""));
            r.add(new Row("radio", "Radio").sub("Emisoras y FM").icon(Icons.RADIO));
            r.add(new Row("phone", "Lo que suena en el móvil").sub("Por Bluetooth").icon(Icons.PHONE));
            r.add(new Row("local", "Mi música").sub("Guardada aquí o en un USB").icon(Icons.FOLDER));
        } else if (list.equals("ytm")) {
            String pkg = Apps.ytm(c);
            m.musicTitle = Apps.label(c, pkg);
            boolean on = pkg.equals(hub.currentPkg()) && m.active;
            r.add(new Row("app:" + pkg, on && m.playing ? "Sonando ahora" : "Seguir escuchando").sub(on ? m.title : "Lo último que sonaba").icon(on && m.playing ? Icons.MUSIC : Icons.PLAY).side(Icons.OPEN).on(on));
            r.add(new Row("tunes", "Buscar música").sub("Canciones, listas y álbumes").icon(Icons.SEARCH).side(Icons.CHEV));
            hits(r, tunes.home(false, false));
            Ytm.Hit like = new Ytm.Hit();
            like.kind = Ytm.LIST;
            like.list = "LM";
            like.title = "Música que me gusta";
            like.sub = "Lista automática de YouTube Music";
            if (!tunes.likes()) { if (!tunes.hasLists()) r.add(new Row("", "Tus listas").type(Row.HEADER)); r.add(new Row("tune", like.title).sub(like.sub).icon(Icons.STAR).arg(like)); }
            hits(r, tunes.home(true, false));
            if (!tunes.hasLists()) r.add(new Row("", "Para traer una lista tuya, ábrela en YouTube Music, toca Compartir y elige «Guardar en Ralentí».").type(Row.NOTE));
            hits(r, tunes.home(false, true));
        } else if (list.equals("queue")) queue(r);
        else if (list.equals("radio")) {
            m.musicTitle = "Radio";
            Fm f = player.fm;
            boolean mine = Fm.present(c);
            if (mine) r.add(new Row("fmlist", "Radio FM").sub(f.state == Fm.FAILED ? "No me hace caso. Toca para ver por qué" : "Con la antena, sin internet").icon(Icons.RADIO).side(Icons.CHEV).on(player.mode == Player.FM && m.active));
            if ((!mine || f.state == Fm.FAILED) && role(Apps.RADIO) != null) r.add(new Row("fm", mine ? "Radio de fábrica" : "Radio FM del coche").sub("Sin internet").icon(Icons.RADIO).side(Icons.OPEN));
            boolean any = !radio.favs.isEmpty();
            if (mine) for (Fm.Station s : f.list) any |= s.fav;
            if (any) r.add(new Row("", "Favoritas").type(Row.HEADER));
            if (mine) for (Fm.Station s : f.list) if (s.fav) r.add(fmRow(s));
            for (Radio.Station s : radio.favs) r.add(new Row("st", s.name).sub(s.info).side(Icons.STAR).on(true).arg(s));
            r.add(new Row("", "Por internet").type(Row.HEADER));
            if (radio.all.isEmpty()) r.add(radio.loading ? new Row("", "Buscando emisoras…").type(Row.NOTE)
                    : new Row("reload", "Reintentar").sub("No he podido cargar las emisoras").icon(Icons.REFRESH));
            for (Radio.Station s : radio.all) if (!radio.isFav(s)) r.add(new Row("st", s.name).sub(s.info).side(Icons.STAR).arg(s));
        } else if (list.equals("fm")) {
            Fm f = player.fm;
            m.musicTitle = "Radio FM";
            if (f.state == Fm.FAILED) {
                r.add(new Row("", "No consigo manejar la antena de esta pantalla (" + f.why + "). Manda una foto de Ajustes → Datos de la pantalla y lo miro.").type(Row.NOTE));
                r.add(new Row("fmscan", "Probar otra vez").icon(Icons.REFRESH));
            } else if (f.scanning) r.add(new Row("fmstop", "Parar la búsqueda").sub(f.found == 0 ? "Buscando emisoras…" : f.found == 1 ? "1 encontrada" : f.found + " encontradas").icon(Icons.X));
            else r.add(new Row("fmscan", f.list.isEmpty() ? "Buscar emisoras" : "Buscar otra vez").sub(f.none ? "No he encontrado ninguna aquí" : f.list.isEmpty() ? "Tarda un par de minutos" : "Tus favoritas no se borran").icon(Icons.SEARCH));
            for (Fm.Station s : f.list) r.add(fmRow(s));
            if (role(Apps.RADIO) != null) r.add(new Row("fm", "Radio de fábrica").icon(Icons.RADIO).side(Icons.OPEN));
        } else if (list.equals("local")) {
            m.musicTitle = "Mi música";
            if (songs.isEmpty()) r.add(new Row("", "No hay canciones. Copia archivos MP3 en un USB o en la carpeta Music de la pantalla y vuelve a entrar.").type(Row.NOTE));
            else {
                java.util.Map<String, Integer> n = dirCount();
                if (n.size() < 2) { dir = ""; localRows(r, ""); }
                else {
                    boolean mine = player.mode == Player.LOCAL && hub.ownActive();
                    String main = prefs.s("dirMain", ""), now = prefs.s("dirLast", "");
                    r.add(new Row("mixall", "Mezclar todas").sub(songs.size() + " canciones de " + n.size() + " carpetas" + (mine && now.length() == 0 ? " · Sonando" : "")).icon(Icons.SHUFFLE));
                    r.add(new Row("", "Carpetas").type(Row.HEADER));
                    for (String d : dirs()) r.add(new Row("dir", Player.dirName(d)).sub(n.get(d) + (n.get(d) == 1 ? " canción" : " canciones") + (mine && now.equals(d) ? " · Sonando" : "") + (main.equals(d) ? " · Por defecto" : "")).icon(Icons.FOLDER).side(Icons.STAR).on(main.equals(d)).arg(d));
                    r.add(new Row("", main.length() == 0 ? "Toca una estrella para elegir la carpeta que suena cuando el coche arranca con Mi música." : "Cuando el coche arranca con Mi música, suena la de la estrella. Quítala para seguir con la última.").type(Row.NOTE));
                }
            }
        } else if (list.equals("dir")) {
            m.musicTitle = dir.length() == 0 ? "Mi música" : Player.dirName(dir);
            localRows(r, dir);
        }
        m.musicRows = r;
        music();
        if (list.equals("queue") && want.size() > 40) {
            int at = 0;
            for (int i = 0; i < r.size(); i++) if (r.get(i).on) { at = i; break; }
            at = Math.max(0, Math.min(at - 8, want.size() - 40));
            want.subList(at + 40, want.size()).clear();
            want.subList(0, at).clear();
        }
        if (!want.isEmpty()) { tunes.fetch(new ArrayList<String>(want)); want.clear(); }
    }

    private void hits(List<Row> r, List<Ytm.Hit> l) {
        List<String> t = new ArrayList<String>();
        for (Ytm.Hit h : l) {
            if (h.kind == 0) { r.add(new Row("", h.title).type(Row.HEADER)); continue; }
            r.add(new Row("tune", h.title).sub(h.sub).icon(h.kind == Ytm.LIST ? Icons.LIST : Icons.MUSIC).thumb(h.thumb).arg(h));
            t.add(h.thumb);
        }
        want.addAll(t);
    }

    private final List<String> want = new ArrayList<String>();          // carátulas de la lista que se está montando

    // ---- canciones de lo que suena ----
    private List<Ytm.Hit> tracks;           // las de internet, cuando la app no enseña su cola
    private String tracksOf = "", tracksWhy = "", tracksName = "";

    /** YouTube Music no siempre enseña su cola. Si se sabe qué lista se puso desde aquí, se le pregunta a su web. */
    private void tracks() {
        final String l = prefs.s("nowList", "");
        if (!hub.songs().isEmpty() || !Apps.isYtm(hub.currentPkg()) || l.length() == 0) return;
        tracksOf = l;
        tracksWhy = "Buscando las canciones…";
        App.io.execute(new Runnable() { public void run() {
            List<Ytm.Hit> r = null;
            final String[] name = {""};
            try { r = Ytm.tracks(l, name); } catch (IOException e) { /* se dice abajo */ } catch (RuntimeException e) { /* se dice abajo */ } catch (OutOfMemoryError e) { /* se dice abajo */ }
            final List<Ytm.Hit> f = r;
            App.ui.post(new Runnable() { public void run() {
                if (!list.equals("queue") || !l.equals(tracksOf)) return;
                tracks = f;
                tracksName = name[0];
                tracksWhy = f == null ? link.online() ? "YouTube Music no responde. Vuelve atrás y toca otra vez la carátula." : "Sin internet no puedo ver las canciones." : "";
                fill();
                if (ui != null) for (int i = 0; i < m.musicRows.size(); i++) if (m.musicRows.get(i).on) { ui.music.show(i); break; }
            } });
        } });
    }

    private void queue(List<Row> r) {
        List<android.media.session.MediaSession.QueueItem> q = hub.songs();
        m.musicTitle = "Canciones";
        if (!q.isEmpty()) {
            CharSequence t = hub.songsTitle();
            if (t != null && t.length() > 0) m.musicTitle = t.toString();
            long now = hub.songNow();
            for (android.media.session.MediaSession.QueueItem i : q) {
                android.media.MediaDescription d = i.getDescription();
                if (d == null || d.getTitle() == null) continue;
                String th = d.getIconUri() == null ? "" : d.getIconUri().toString();
                r.add(new Row("queued", d.getTitle().toString()).sub(d.getSubtitle() == null ? "" : d.getSubtitle().toString()).icon(Icons.MUSIC).bmp(d.getIconBitmap()).thumb(th).on(i.getQueueId() == now).arg(i));
                want.add(th);
            }
            return;
        }
        boolean here = false;
        boolean exact = false;         // «Stay» no es «Stay With Me» si están las dos
        if (tracks != null) for (Ytm.Hit h : tracks) { here |= YtPlay.same(m.title, h.title); exact |= m.title.equalsIgnoreCase(h.title); }
        // Si lo que suena no está en esa lista es que se ha cambiado desde la propia app: no se enseña la que no es.
        if (tracks != null && here) {
            if (tracksName.length() > 0) m.musicTitle = tracksName;
            boolean one = false;
            for (Ytm.Hit h : tracks) {
                boolean on = !one && (exact ? m.title.equalsIgnoreCase(h.title) : YtPlay.same(m.title, h.title));
                one |= on;
                r.add(new Row("tune", h.title).sub(h.sub).icon(Icons.MUSIC).thumb(h.thumb).on(on).arg(h));
                want.add(h.thumb);
            }
            return;
        }
        r.add(new Row("", tracks == null && tracksWhy.length() > 0 ? tracksWhy : m.srcName + " no me enseña las canciones de esta lista.").type(Row.NOTE));
        String pkg = hub.currentPkg();
        if (pkg != null) r.add(new Row("open:" + pkg, "Verlas en " + m.srcName).sub("Se abre la app").icon(Icons.OPEN));
        if (Apps.isYtm(pkg)) r.add(new Row("ytm", "Mis listas").icon(Icons.LIST).side(Icons.CHEV));
    }

    /** Salta a una canción de la cola. Si la app no hace caso, se busca por su nombre. */
    private void jump(final android.media.session.MediaSession.QueueItem i) {
        final String t = String.valueOf(i.getDescription().getTitle()), a = i.getDescription().getSubtitle() == null ? "" : i.getDescription().getSubtitle().toString(), pkg = hub.currentPkg();
        if (i.getQueueId() == hub.songNow()) { if (!m.playing) hub.toggle(); return; }
        final int id = pick();
        final String was = m.title;
        hub.jump(i.getQueueId());
        if (!Apps.isYtm(pkg)) return;
        App.ui.postDelayed(new Runnable() { public void run() {
            if (id != starting || !m.title.equals(was) || YtPlay.same(m.title, t) || !link.online()) return;
            App.io.execute(new Runnable() { public void run() {
                Ytm.Hit f = null;
                try { for (Ytm.Hit h : Ytm.search(t + " " + a, Ytm.SONGS)) if (YtPlay.same(h.title, t)) { f = h; break; } } catch (IOException e) { /* se queda como está */ } catch (RuntimeException e) { /* se queda como está */ }
                final Ytm.Hit h = f;
                if (h != null) App.ui.post(new Runnable() { public void run() { if (id == starting && m.title.equals(was) && !YtPlay.same(m.title, t)) hit(h); } });
            } });
        } }, 3500);
    }

    @Override public void lists() { if (list.equals("ytm")) fill(); }

    private Row fmRow(Fm.Station s) {
        return new Row("fms", s.title()).sub(s.name.length() > 0 ? Fm.mhz(s.khz) : "FM").side(Icons.STAR).on(s.fav).arg(s);
    }

    private void loadSongs(final Runnable then) {
        App.io.execute(new Runnable() { public void run() {
            final List<Player.Track> l = Player.library(c);
            App.ui.post(new Runnable() { public void run() {
                songs = l;
                if (list.equals("local") || list.equals("dir")) fill();
                if (then != null) then.run();
            } });
        } });
    }

    private void musicRow(Row q) {
        if (q.key.equals("radio") || q.key.equals("local")) openList(q.key);
        else if (q.key.equals("tunes")) openTunes();
        else if (q.key.equals("allow")) notificationAccess();
        else if (q.key.equals("reload")) { radio.load(); fill(); }
        else if (q.key.equals("fm")) { quiet(); Apps.open(c, role(Apps.RADIO)); }
        else if (q.key.equals("fmlist")) openList("fm");
        else if (q.key.equals("fms")) { tuneFm(((Fm.Station) q.arg).khz); now(); }
        else if (q.key.equals("fmscan")) { pick(); m.note = ""; pauseOthers(); player.scanFm(); }
        else if (q.key.equals("fmstop")) player.fm.stopScan();
        else if (q.key.equals("st")) { station((Radio.Station) q.arg); now(); }
        else if (q.key.equals("song")) { pick(); local(in(dir), dir, (Integer) q.arg, prefs.b("shuffle", false)); now(); }
        else if (q.key.equals("shuffle")) { pick(); local(in(dir), dir, 0, true); now(); }
        else if (q.key.equals("mixall")) { pick(); local(songs, "", 0, true); now(); }
        else if (q.key.equals("dir")) { dir = (String) q.arg; openList("dir"); }
        else if (q.key.equals("tune")) hit((Ytm.Hit) q.arg);
        else if (q.key.equals("queued")) { now(); jump((android.media.session.MediaSession.QueueItem) q.arg); }
        else if (q.key.startsWith("open:")) { pick(); now(); Apps.open(c, q.key.substring(5)); }
        // YouTube Music enseña antes las listas; dentro, la misma fila es la de seguir escuchando
        else if (q.key.equals("ytm") || Apps.isYtm(q.key) && !list.equals("ytm") && q.key.equals("app:" + Apps.ytm(c))) openList("ytm");
        else { now(); if (q.on && m.playing) return; source(q.key, false); }
    }

    private void quiet() { pick(); if (player.playing || player.busy) player.pause(); pauseOthers(); }

    private void now() { m.musicMode = Model.NOW; list = ""; music(); }

    private void musicSide(Row q) {
        if (q.key.equals("st")) { radio.toggleFav((Radio.Station) q.arg); fill(); }
        else if (q.key.equals("fms")) player.fm.toggleFav(((Fm.Station) q.arg).khz);
        else if (q.key.equals("fmlist") || q.key.equals("tunes") || q.key.equals("ytm")) musicRow(q);
        else if (q.key.equals("fm")) musicRow(q);
        else if (q.key.equals("dir")) { prefs.set("dirMain", q.on ? "" : (String) q.arg); fill(); }
        else if (q.key.startsWith("app:")) { pick(); now(); Apps.open(c, q.key.substring(4)); }
    }

    private void music() { if (ui != null) ui.music.invalidate(); }

    @Override public void onPlayer() {
        Fm f = player.fm;
        m.fmHere = Fm.present(c) && f.state != Fm.FAILED;
        if (m.fmDots.length != f.list.size() || f.scanning || player.mode == Player.FM) {
            m.fmDots = new int[f.list.size()];
            for (int i = 0; i < m.fmDots.length; i++) m.fmDots[i] = f.list.get(i).khz;
        }
        hub.publish();
        if (list.equals("fm") || list.equals("radio")) fill();
    }

    @Override public void onMusic() {
        if (yt.busy()) yt.session(hub.of(Apps.ytm(c)));
        if (wanted.length() > 0) coming(); else music();
        // La lista abierta sigue a la música: marca la que suena y no se queda con una cola vieja.
        if (list.equals("queue") && (queueSeen != hub.queued || songSeen != hub.songNow() || !titleSeen.equals(m.title))) { queueSeen = hub.queued; songSeen = hub.songNow(); titleSeen = m.title; fill(); }
    }

    @Override public void onSource(String key) { if (!key.equals(prefs.s("lastSource", ""))) prefs.set("lastSource", key); }

    @Override public void onStations() { if (list.equals("radio")) fill(); }

    // ==== móvil e internet ====
    @Override public void onLink() {
        m.bt = link.state;
        m.net = link.net;
        rail();
        if (page.equals("phone")) rebuild();
    }

    /** Cada tres días mira si hay que dejar de usar algún servicio. */
    private void switches() {
        final long now = System.currentTimeMillis();
        if (Http.REPO.length() == 0 || Math.abs(now / 1000 - prefs.i("offAt", 0)) < 3 * 86400) return;
        App.io.execute(new Runnable() { public void run() {
            final String s = Http.switches();
            if (s != null) App.ui.post(new Runnable() { public void run() { Http.off(s); prefs.set("off", s); prefs.set("offAt", (int) (now / 1000)); } });
        } });
    }

    @Override public void onPhone(boolean on) {
        if (!on) { hub.phoneOff(); return; }
        hub.phoneOn();
        String id = role(Apps.AUTO);
        if (prefs.b("bootAuto", false) && id != null && !autoOpened && prefs.b("ready", false)) {
            autoOpened = true;
            Apps.open(c, id);
        }
    }

    @Override public void onNet(boolean up) {
        m.net = up;
        if (!up) return;
        if (radio.all.isEmpty()) radio.load();
        tiles().refreshStale();
        switches();
        if (Http.REPO.length() > 0) updater.look();
        resume();
        if (held.length() > 0) {
            String h = held;
            held = "";
            if (heldId == starting && !hub.anyPlaying()) source(h, true);
        }
        if (ui != null) ui.map.invalidate();
        Nav n = m.nav;
        if (n.dest != null && n.route == null && !n.loading) guide.route(false);
    }

    // ==== mapa ====
    @Override public void onFix(double lat, double lon, float b, float s) {
        trip(s);
        if (m.nav.driving) { traffic(false); warn(); }
        if (ui != null && visible) ui.map.setFix(lat, lon, b, s);
        if (m.nav.arrived && arrivedAt == 0) {
            arrivedAt = SystemClock.elapsedRealtime();
            App.ui.postDelayed(new Runnable() { public void run() { arrivedAt = 0; if (m.nav.arrived) act(A.NAV_STOP, null); } }, 25000);
        }
    }

    private long arrivedAt;

    @Override public void onNav() {
        Nav n = m.nav;
        if (n.preview && n.route != null && ui != null) ui.map.showRoute(n.route);
        if (n.driving && n.route != null && !n.loading) tiles().prefetch(guide.corridor());
        if (ui != null) ui.map.invalidate();
    }

    // ==== tráfico ====
    private final Traffic traffic = new Traffic();
    private long trafficAt = -600000;
    private boolean trafficBusy, chosen, detoured;
    private String asked = "";
    private final java.util.Set<String> told = new java.util.HashSet<String>();

    @Override public void onRoutes() {
        chosen = detoured = false;
        if (!m.nav.driving) { m.save = -1; told.clear(); asked = ""; }
        traffic(true);
    }

    /** Solo con una ruta a la vista: el archivo de la DGT pesa, y así no gasta datos sin necesidad. */
    private void traffic(boolean fresh) {
        final Nav n = m.nav;
        if (n.dest == null || n.route == null || trafficBusy) return;
        if (!prefs.b("traffic", true)) { n.traffic = Nav.T_OFF; m.traffic = java.util.Collections.emptyList(); return; }
        long t = SystemClock.elapsedRealtime(), age = t - trafficAt;
        final boolean load = m.net && (age > 300000 || !traffic.loaded && age > (fresh ? 5000 : 60000));
        if (!load && !fresh) return;
        if (!load && !traffic.loaded) { n.traffic = Nav.T_FAIL; return; }
        trafficBusy = true;
        if (load) { trafficAt = t; if (n.traffic != Nav.T_OK) n.traffic = Nav.T_WAIT; }
        final List<Nav.Route> l = new ArrayList<Nav.Route>(n.options);
        if (!l.contains(n.route)) l.add(n.route);
        new Thread(new Runnable() {
            public void run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                boolean ok = traffic.loaded;
                if (load) try { traffic.refresh(); ok = true; } catch (IOException e) { /* se usa lo último que hubiera */ }
                catch (RuntimeException e) { /* archivo raro: igual */ }
                final List<List<Traffic.Hit>> hits = new ArrayList<List<Traffic.Hit>>();
                if (ok) for (Nav.Route r : l) hits.add(Traffic.match(r, traffic.all));
                final boolean f = ok;
                App.ui.post(new Runnable() {
                    public void run() {
                        trafficBusy = false;
                        if (n.dest == null || n.route == null) return;
                        if (!f) { n.traffic = Nav.T_FAIL; if (ui != null) ui.map.invalidate(); return; }
                        for (int i = 0; i < l.size(); i++) l.get(i).hits = hits.get(i);
                        if (!l.contains(n.route)) { traffic(true); return; }        // la ruta cambió mientras tanto
                        n.traffic = Nav.T_OK;
                        m.traffic = traffic.all;
                        trafficReady();
                    }
                });
            }
        }, "trafico").start();
    }

    private void trafficReady() {
        final Nav n = m.nav;
        if (n.preview) {
            if (!chosen && n.route.closure(0) != null) {
                Nav.Route best = null;
                for (Nav.Route r : n.options) if (r.closure(0) == null && (best == null || r.secs < best.secs)) best = r;
                if (best != null) choose(best);
                else if (!detoured && m.net) {
                    detoured = true;
                    guide.around(n.route, n.route.closure(0), traffic.all, new Guide.Found() {
                        public void on(List<Nav.Route> l) {
                            if (!n.preview || l.isEmpty()) return;
                            n.options = new ArrayList<Nav.Route>(n.options);
                            while (n.options.size() > 2) n.options.remove(2);
                            n.options.add(l.get(0));
                            if (!chosen) choose(l.get(0)); else onNav();
                        }
                    });
                }
            }
            onNav();
            return;
        }
        if (!n.driving) return;
        final Traffic.Hit h = n.route.closure(n.route.total - n.left);
        if (n.offer != null && h == null) n.offer = null;       // la han reabierto
        if (h != null && !key(h).equals(asked)) {
            asked = key(h);
            told.add(asked);
            final Nav.Route from = n.route;
            guide.around(from, h, traffic.all, new Guide.Found() {
                public void on(List<Nav.Route> l) {
                    if (!n.driving || n.route != from) return;
                    double d = h.at - (from.total - n.left);
                    if (l.isEmpty()) { guide.tell("Atención: " + far(h.inc.title(), d) + ". No encuentro otro camino."); return; }
                    n.offer = l.get(0);
                    long more = Math.round((n.offer.secs - n.leftSecs) / 60);
                    n.offerText = h.inc.title();
                    guide.tell("Atención: " + far(h.inc.title(), d) + ". Hay otro camino, " + (more > 0 ? more + (more == 1 ? " minuto más" : " minutos más") : "igual de rápido") + ".");
                    if (ui != null) ui.map.invalidate();
                }
            });
        }
        if (ui != null) ui.map.invalidate();
    }

    private static String key(Traffic.Hit h) { return h.inc.kind + h.inc.road + h.inc.km; }

    private static String far(String what, double d) {
        return what.toLowerCase(Locale.ROOT) + (d < 1000 ? " a " + Math.max(100, Math.round(d / 100) * 100) + " metros" : " a " + Math.round(d / 1000) + (d < 1500 ? " kilómetro" : " kilómetros"));
    }

    /** Avisa una vez de lo que se acerca. Las obras solo se pintan. */
    private void warn() {
        Nav n = m.nav;
        if (n.route == null || !n.onRoute || n.toNext < 350) return;
        double at = n.route.total - n.left;
        for (Traffic.Hit h : n.route.hits) {
            double d = h.at - at;
            if (d < 150 || h.inc.kind >= Traffic.LANE) continue;
            if (d > 3000) break;
            if (told.add(key(h))) { guide.tell("Atención: " + far(h.inc.title(), d)); return; }
        }
    }

    private void choose(Nav.Route r) {
        m.nav.start(r);
        m.save = -1;
        onNav();
    }

    // ==== mapa sin internet ====
    private static final class Zone { String name = ""; double lat, lon, km; long at, bytes; }

    private List<Zone> zones = new ArrayList<Zone>();
    private TileStore.Job job;
    private Zone jobZone;                   // null: el trabajo en marcha es una ruta
    private Nav.Route jobRoute;

    private static Zone zone(JSONObject o) {
        Zone z = new Zone();
        z.name = o.optString("n");
        z.lat = o.optDouble("a");
        z.lon = o.optDouble("o");
        z.km = o.optDouble("k");
        z.at = o.optLong("t");
        z.bytes = o.optLong("b");
        return z;
    }

    private static JSONObject json(Zone z) {
        try { return new JSONObject().put("n", z.name).put("a", z.lat).put("o", z.lon).put("k", z.km).put("t", z.at).put("b", z.bytes); }
        catch (JSONException e) { return new JSONObject(); }
    }

    private List<Zone> readZones() {
        List<Zone> l = new ArrayList<Zone>();
        try {
            JSONArray a = new JSONArray(prefs.s("zones", "[]"));
            for (int i = 0; i < a.length(); i++) l.add(zone(a.getJSONObject(i)));
        } catch (JSONException e) { /* sin zonas */ }
        return l;
    }

    private void writeZones() {
        JSONArray a = new JSONArray();
        for (Zone z : zones) a.put(json(z));
        prefs.set("zones", a.toString());
        tiles().pin(pins());
    }

    private double[][] pins() {
        double[][] p = new double[zones.size()][];
        for (int i = 0; i < p.length; i++) p[i] = new double[]{zones.get(i).lat, zones.get(i).lon, zones.get(i).km};
        return p;
    }

    private Place center() {
        Place h = prefs.b("zoneHome", false) ? Place.from(prefs.s("place:home", "")) : null;
        return h != null ? h : guide.known ? new Place("", "", guide.lat, guide.lon) : null;
    }

    private void newZone(final double km) {
        final Place p = center();
        if (p == null) { toast("Todavía no sé dónde estás. Espera a tener GPS."); return; }
        final Zone z = new Zone();
        z.lat = p.lat;
        z.lon = p.lon;
        z.km = km;
        z.name = p.name.length() > 0 ? p.name : "Mi zona";
        App.io.execute(new Runnable() {
            public void run() {
                final String s = p.name.length() > 0 ? p.name : Gazetteer.near(c, p.lat, p.lon);
                App.ui.post(new Runnable() { public void run() { if (m.stage != Model.SEARCH) Gazetteer.free(); if (s.length() > 0) z.name = s; startZone(z, 0); } });
            }
        });
    }

    private void startZone(Zone z, long renew) {
        if (job != null) tiles().cancel(job);
        jobZone = z;
        jobRoute = null;
        z.at = renew;
        prefs.set("zoneJob", json(z).toString());
        launch(new TileStore.Job(TileStore.around(z.lat, z.lon, z.km), renew));
    }

    private void launch(final TileStore.Job j) {
        job = j;
        if (!m.net) { j.state = TileStore.Job.WAIT; jobTick(); return; }
        tiles().save(j, new Runnable() { public void run() { if (job == j) jobTick(); } });
        jobTick();
    }

    /** Sigue con lo que quedó a medias: al volver la red, al encender o al acabar una ruta. */
    private void resume() {
        if (job != null) { if (job.state == TileStore.Job.WAIT && m.net) launch(job); return; }
        String s = prefs.s("zoneJob", "");
        if (s.length() == 0 || !m.net) return;
        try { Zone z = zone(new JSONObject(s)); startZone(z, z.at); } catch (JSONException e) { prefs.set("zoneJob", ""); }
    }

    private void jobTick() {
        TileStore.Job j = job;
        boolean end = j.state == TileStore.Job.DONE || j.state == TileStore.Job.FULL || j.state == TileStore.Job.SPACE;
        if (jobRoute != null) {
            if (m.nav.route == jobRoute) m.save = j.state == TileStore.Job.WAIT ? -2 : end ? 100 : Math.min(99, j.percent());
            if (end) { if (j.state != TileStore.Job.DONE) toast(j.state == TileStore.Job.SPACE ? "Queda poco sitio: el mapa de la ruta se ha guardado a medias" : "Ruta muy larga: se ha guardado la primera parte del detalle"); job = null; jobRoute = null; resume(); }
        } else if (jobZone != null && end) {
            Zone z = jobZone;
            z.at = System.currentTimeMillis();
            z.bytes = j.bytes;
            for (int i = zones.size() - 1; i >= 0; i--) if (zones.get(i).km == z.km && Geo.meters(zones.get(i).lat, zones.get(i).lon, z.lat, z.lon) < 3000) zones.remove(i);
            zones.add(z);
            writeZones();
            prefs.set("zoneJob", "");
            toast(j.state == TileStore.Job.DONE ? "Mapa guardado: " + z.name + " y " + Math.round(z.km) + " km alrededor" : "Mapa guardado hasta donde ha cabido");
            job = null;
            jobZone = null;
        }
        if (page.equals("offline") || page.equals("setup")) rebuild();
        if (ui != null) ui.map.invalidate();
    }

    private void saveRoute() {
        final Nav.Route r = m.nav.route;
        if (r == null || m.save >= 0) return;
        guide.keep(r, m.nav.dest);
        m.save = 0;
        App.io.execute(new Runnable() {
            public void run() {
                final List<long[]> l = TileStore.along(r);
                App.ui.post(new Runnable() { public void run() {
                    if (job != null) tiles().cancel(job);
                    jobZone = null;
                    jobRoute = r;
                    launch(new TileStore.Job(l, 0));
                } });
            }
        });
    }

    private static String mb(long b) { return b < 100000 ? "menos de 0,1 MB" : String.format(Locale.ROOT, "%.1f", b / 1e6).replace('.', ',') + " MB"; }

    private void offlinePage(List<Row> r) {
        m.pageTitle = "Mapa sin internet";
        if (job != null && jobZone != null) {
            boolean wait = job.state == TileStore.Job.WAIT;
            r.add(new Row("", "Guardando " + jobZone.name + " · " + Math.round(jobZone.km) + " km").sub(wait ? "Sin internet. Sigue sola cuando vuelva." : job.done + " de " + job.tiles.size() + " trozos · " + mb(job.bytes)).icon(Icons.SAVE).value(job.percent() + " %"));
            r.add(new Row("zoneStop", "Parar la descarga").icon(Icons.X));
        }
        boolean home = prefs.b("zoneHome", false) && prefs.s("place:home", "").length() > 0;
        r.add(new Row("", home ? "Guardar alrededor de casa" : "Guardar alrededor de donde estoy").type(Row.HEADER));
        r.add(new Row("zone:15", "15 km a la redonda").sub("Para el día a día").icon(Icons.SAVE));
        r.add(new Row("zone:30", "30 km a la redonda").sub("Con los pueblos de alrededor").icon(Icons.SAVE));
        r.add(new Row("zone:40", "40 km a la redonda").sub("Lo máximo de una vez").icon(Icons.SAVE));
        if (prefs.s("place:home", "").length() > 0) r.add(new Row("zoneHome", "Usar mi casa como centro").icon(Icons.HOME).type(Row.SWITCH).on(home));
        if (!zones.isEmpty()) r.add(new Row("", "Ya guardado").type(Row.HEADER));
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d MMM", new Locale("es", "ES"));
        for (int i = 0; i < zones.size(); i++) {
            Zone z = zones.get(i);
            r.add(new Row("zoneGet:" + i, z.name + " · " + Math.round(z.km) + " km").sub(mb(z.bytes) + " · " + f.format(new java.util.Date(z.at)) + " · Toca para actualizar").icon(Icons.CHECK));
            r.add(new Row("zoneDel:" + i, "Quitar " + z.name + " · " + Math.round(z.km) + " km").icon(Icons.X));
        }
        r.add(new Row("", "El mapa guardado sale al momento, con o sin cobertura. Para calcular una ruta nueva sí hace falta internet. Si vas a hacer un viaje, guarda la ruta desde su ficha antes de empezar.").type(Row.NOTE));
    }

    private boolean zoneRow(Row q) {
        String k = q.key;
        if (k.startsWith("zone:")) newZone(Integer.parseInt(k.substring(5)));
        else if (k.startsWith("zoneGet:")) { Zone z = zones.get(Integer.parseInt(k.substring(8))); startZone(zone(json(z)), System.currentTimeMillis()); }
        else if (k.startsWith("zoneDel:")) { Zone z = zones.remove(Integer.parseInt(k.substring(8))); writeZones(); tiles().drop(z.lat, z.lon, z.km); }
        else if (k.equals("zoneStop")) { if (job != null) tiles().cancel(job); job = null; jobZone = null; prefs.set("zoneJob", ""); }
        else return false;
        rebuild();
        return true;
    }

    private void destination(Place p, boolean remember) {
        guide.cancel();
        m.nav.clear();
        m.nav.dest = p;
        m.nav.preview = true;
        page = "";
        stage(Model.MAP, A.MAP);
        if (ui != null) ui.map.showPoint(p.lat, p.lon);
        if (remember) recent(p);
        guide.route(false);
    }

    private void go() {
        Nav n = m.nav;
        if (n.route == null) { if (!n.loading) guide.route(false); return; }
        n.preview = false;
        n.driving = true;
        navUp = true;
        guide.voiceOn();
        guide.gps(true);
        tiles().prefetch(guide.corridor());
        if (ui != null) { ui.map.headingUp = true; ui.map.recenter(); }
        show();
    }

    private void external(String app) {
        Place d = m.nav.dest;
        if (d == null) return;
        String ll = String.format(Locale.ROOT, "%.6f,%.6f", d.lat, d.lon);
        Intent i = app.equals("waze") ? new Intent(Intent.ACTION_VIEW, Uri.parse("waze://?ll=" + ll + "&navigate=yes")).setPackage("com.waze")
                : new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + ll)).setPackage("com.google.android.apps.maps");
        if (Apps.start(c, i)) act(A.NAV_STOP, null); else toast("No se ha podido abrir");
    }

    private void savePlace(String key, String name) {
        Place d = m.nav.dest;
        if (d == null) return;
        String det = d.name.equals("Punto en el mapa") ? "" : d.name + (d.detail.length() > 0 ? " · " + d.detail : "");
        prefs.set("place:" + key, new Place(name, det, d.lat, d.lon).json().toString());
        toast(key.equals("home") ? "Casa guardada" : "Trabajo guardado");
        if (ui != null) ui.map.invalidate();
    }

    private void recent(Place p) {
        List<Place> l = recents();
        JSONArray a = new JSONArray();
        a.put(p.json().toString());
        for (Place q : l) if (a.length() < 8 && !(q.name.equals(p.name) && q.detail.equals(p.detail))) a.put(q.json().toString());
        prefs.set("recents", a.toString());
    }

    private List<Place> recents() {
        List<Place> l = new ArrayList<Place>();
        try {
            JSONArray a = new JSONArray(prefs.s("recents", "[]"));
            for (int i = 0; i < a.length(); i++) { Place p = Place.from(a.getString(i)); if (p != null) { p.kind = Place.RECENT; l.add(p); } }
        } catch (JSONException e) { /* se empieza de cero */ }
        return l;
    }

    // ---- buscador ----
    private int searching;
    private List<Place> towns = new ArrayList<Place>(), remote = new ArrayList<Place>();

    private void openSearch(String hint) {
        if (m.tunes) tunes.close();
        m.query = "";
        m.searchNote = hint;
        page = "";
        m.mic = c.getPackageManager().resolveActivity(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0) != null;
        suggestions();
        if (hint.length() > 0) m.results = new ArrayList<Place>();
        stage(Model.SEARCH, A.MAP);
    }

    private void openTunes() {
        if (!m.canTunes) return;
        m.mic = c.getPackageManager().resolveActivity(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0) != null;
        page = "";
        searching++;
        m.musicMode = Model.NOW;
        list = "";
        tunes.open();
        stage(Model.SEARCH, A.MAP);
    }

    @Override public void redraw(boolean top) { if (m.musicMode == Model.LIST) music(); if (ui != null && m.stage == Model.SEARCH) { if (top) ui.stage.resetScroll(); ui.stage.invalidate(); } }

    @Override public boolean online() { return link.online(); }

    private void suggestions() {
        List<Place> l = new ArrayList<Place>();
        l.add(fixed("home", "Casa", Place.HOME));
        l.add(fixed("work", "Trabajo", Place.WORK));
        l.addAll(recents());
        m.results = l;
    }

    private Place fixed(String key, String name, int kind) {
        Place p = Place.from(prefs.s("place:" + key, ""));
        if (p == null) { p = new Place(name, "Toca para guardar la dirección", 0, 0); p.unset = true; }
        p.kind = kind;
        return p;
    }

    private void key(String k) {
        if (k.equals("back")) { if (m.query.length() > 0) m.query = m.query.substring(0, m.query.length() - 1); }
        else if (k.equals("go")) { find(0); return; }
        else if (m.query.length() < 80 && !(k.equals(" ") && (m.query.length() == 0 || m.query.endsWith(" ")))) m.query += m.query.length() == 0 ? k.toUpperCase(new Locale("es")) : k;
        find(550);
    }

    private void find(long wait) {
        final int id = ++searching;
        if (ui != null) ui.stage.resetScroll();
        final String q = m.query.trim();
        if (q.length() < 3) {
            if (q.length() == 0) { m.searchNote = ""; suggestions(); }
            if (ui != null) ui.stage.invalidate();
            return;
        }
        if (ui != null) ui.stage.invalidate();
        final boolean go = wait == 0;
        App.io.execute(new Runnable() { public void run() {         // los pueblos salen al momento, sin internet
            if (id != searching) return;
            final List<Place> near = Gazetteer.find(c, q, guide.known, guide.lat, guide.lon, 4);
            App.ui.post(new Runnable() { public void run() {
                if (id != searching || m.stage != Model.SEARCH) return;
                towns = near;
                merge();
            } });
        } });
        towns = new ArrayList<Place>();
        remote = new ArrayList<Place>();
        App.ui.postDelayed(new Runnable() { public void run() {
            if (id != searching) return;
            App.io.execute(new Runnable() { public void run() {
                List<Place> l = null;
                try {
                    String u = "https://photon.komoot.io/api/?limit=8&q=" + URLEncoder.encode(q, "UTF-8");
                    if (guide.known) u += String.format(Locale.ROOT, "&lat=%.3f&lon=%.3f", guide.lat, guide.lon);
                    l = Place.photon(Http.text(u, 9000));
                } catch (IOException e) { l = null; }
                catch (JSONException e) { l = null; }
                // Segundo buscador: solo al pulsar Buscar, como piden sus normas de uso.
                if ((l == null || l.isEmpty()) && go) try { l = Place.nominatim(Http.text("https://nominatim.openstreetmap.org/search?format=jsonv2&addressdetails=1&limit=8&accept-language=es&countrycodes=es&q=" + URLEncoder.encode(q, "UTF-8"), 9000)); }
                catch (IOException e) { /* se queda lo que haya */ }
                catch (JSONException e) { /* se queda lo que haya */ }
                final List<Place> r = l;
                App.ui.post(new Runnable() { public void run() {
                    if (id != searching || m.stage != Model.SEARCH) return;
                    if (r != null) remote = r;
                    if (!merge()) {
                        m.results = new ArrayList<Place>();
                        m.searchNote = r == null ? (link.online() ? (go ? "El buscador no responde. Prueba otra vez." : "Toca Buscar para seguir buscando.") : "Sin internet. Conecta la pantalla a la zona Wi-Fi del móvil.")
                                : "No encuentro «" + q + "». Prueba con la calle y la ciudad.";
                        if (ui != null) ui.stage.invalidate();
                    }
                } });
            } });
        } }, wait);
    }

    /** Junta pueblos (sin internet) y direcciones (con internet), lleguen en el orden que lleguen. */
    private boolean merge() {
        List<Place> all = new ArrayList<Place>(towns);
        for (Place p : remote) {
            // El buscador es mundial: fuera lo que está a un océano de distancia (Canarias entra).
            if (guide.known && Geo.meters(guide.lat, guide.lon, p.lat, p.lon) > 2500000) continue;
            boolean dup = false;
            for (Place t : towns) if (Gazetteer.norm(t.name).equals(Gazetteer.norm(p.name)) && Math.hypot(t.lat - p.lat, t.lon - p.lon) < 0.04) dup = true;
            if (!dup) all.add(p);
        }
        if (all.isEmpty()) return false;
        m.results = all;
        m.searchNote = "";
        if (ui != null) ui.stage.invalidate();
        return true;
    }

    private void result(Place p) {
        if (p.unset) {
            openSearch(p.kind == Place.HOME ? "Busca tu dirección y luego toca «Guardar como casa»" : "Busca la dirección y luego toca «Guardar como trabajo»");
            return;
        }
        destination(p, p.kind == Place.NORMAL);
    }

    private void mic() {
        if (ui == null) return;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES").putExtra(RecognizerIntent.EXTRA_PROMPT, m.tunes ? "¿Qué quieres oír?" : "¿A dónde vamos?");
        try { ui.startActivityForResult(i, MainActivity.VOICE); } catch (RuntimeException e) { toast("No hay dictado en esta pantalla"); }
    }

    public void spoken(String s) {
        if (m.tunes) { tunes.search(s); return; }
        if (m.stage != Model.SEARCH) openSearch("");
        m.query = s;
        find(0);
    }

    /** Pone en YouTube Music lo elegido, sin dejar esta pantalla. */
    private void hit(Ytm.Hit h) {
        final String pkg = Apps.ytm(c), link = h.link();
        tunes.played(h);
        prefs.set("nowList", h.kind == Ytm.LIST || h.kind == Ytm.ALBUM ? h.list : h.in.length() > 0 ? h.in : "RDAMVM" + h.video);
        m.musicMode = Model.NOW;
        list = "";
        closeStage();
        if (!Apps.installed(c, pkg)) return;
        final int id = pick();
        if (player.playing || player.busy) player.pause();
        hub.leave();
        prefs.set("lastSource", "app:" + pkg);
        blind();
        car.speakers();
        wanted = h.title;
        m.srcName = Apps.label(c, pkg);
        m.srcIcon = Apps.icon(c, pkg);
        coming();
        // Un momento para que el mapa vuelva a estar pintado: es lo que se ve mientras la otra app arranca detrás.
        App.ui.postDelayed(new Runnable() { public void run() {
            if (id != starting) return;
            yt.cover(ui == null || !visible || !prefs.b("cover", false) ? null : ui.snapshot());
            yt.online(Controller.this.link.online() || Http.recent());
            yt.play(pkg, hub.of(pkg), link, wanted);
            coming();
        } }, 120);
    }

    private int queueSeen;
    private long songSeen = -1;
    private String titleSeen = "";
    private String wanted = "";             // lo que se ha pedido a YouTube Music y aún no suena

    private void coming() {
        if (wanted.length() == 0) return;
        m.active = true;
        m.title = wanted;
        m.note = "Poniéndola…";
        m.busy = true;
        m.dur = 0;             // el tiempo que hay es el de la anterior
        music();
    }

    @Override public void playing() { arrived(""); }

    @Override public void failed(String why) { arrived(why); }

    private void arrived(String note) {
        wanted = "";
        m.note = note;
        hub.publish();
        if (note.length() > 0) { m.note = note; music(); }
    }

    @Override public void goHome() { returnHome(); }

    /** Desde «Guardar en Ralentí» del menú Compartir. */
    public void keep(final Ytm.Hit h, boolean named) {
        tunes.keep(h);
        if (named) return;
        App.io.execute(new Runnable() { public void run() {
            final String[] name = {""};
            try {
                List<Ytm.Hit> l = Ytm.tracks(h.list.length() > 0 ? h.list : "RDAMVM" + h.video, name);
                if (h.list.length() == 0) { name[0] = ""; for (Ytm.Hit x : l) if (x.video.equals(h.video)) { name[0] = x.title; break; } }
            } catch (IOException e) { return; } catch (RuntimeException e) { return; }
            App.ui.post(new Runnable() { public void run() { tunes.rename(h, name[0]); } });
        } });
    }

    // ==== apps ====
    private long scanned;

    private void scanApps() {
        long t = SystemClock.elapsedRealtime();
        if (scanned > 0 && t - scanned < 30000) return;
        scanned = t;
        App.io.execute(new Runnable() { public void run() {
            final List<Apps.Item> l = Apps.all(c);
            App.ui.post(new Runnable() { public void run() {
                apps = l;
                List<Row> r = new ArrayList<Row>();
                for (Apps.Item a : l) r.add(new Row(a.id(), a.label).bmp(a.icon));
                m.apps = r;
                m.hasAuto = role(Apps.AUTO) != null;
                m.canTunes = Apps.installed(c, Apps.ytm(c));
                externals();
                fuel();
                show();
            } });
        } });
    }

    /** Por defecto todo se queda en esta pantalla; los botones a otras apps de mapas son opcionales. */
    private void externals() {
        boolean on = prefs.b("otherMaps", false);
        m.hasGmaps = on && Apps.installed(c, "com.google.android.apps.maps");
        m.hasWaze = on && Apps.installed(c, "com.waze");
    }

    private static final String[] ROLE = {"roleRadio", "roleBt", "roleAuto"};

    /** App elegida para la radio FM, el Bluetooth o Android Auto: la marcada a mano o la detectada. */
    private String role(int what) {
        String s = prefs.s(ROLE[what], "");
        if (s.equals("-")) return null;
        if (s.length() > 0) return s;
        Apps.Item a = Apps.guess(apps, what);
        return a == null ? Apps.fallback(c, what) : a.id();
    }

    private String roleName(int what) {
        String id = role(what);
        if (id == null) return "Ninguna";
        for (Apps.Item a : apps) if (a.id().equals(id)) return a.label;
        return "La del coche";
    }

    // ==== páginas de ajustes ====
    private String page = "", parent = "settings";

    private void openPage(String p, boolean keep) {
        boolean sub = p.startsWith("pick") || p.equals("offline") || p.equals("permit"), was = page.startsWith("pick") || page.equals("offline");
        if (sub) parent = was ? parent : page;
        boolean same = p.equals(page) && keep;
        page = p;
        m.pageBack = sub || p.equals("info") || p.equals("tidy") || p.equals("test");
        if (p.equals("tidy")) tidy();
        if (p.equals("info") || p.equals("tidy") || p.equals("test")) parent = "settings";
        rebuild();
        if (!same) stage(Model.PAGE, p.equals("phone") ? A.PHONE : A.SETTINGS);
        else show();
    }

    private String sourceName(String k) {
        if (k.equals("last")) return "Lo último que sonó";
        if (k.equals("none")) return "Nada";
        if (k.equals("radio")) return "La última emisora por internet";
        if (k.equals("fm")) return "La radio FM";
        if (k.equals("local")) return "Mi música";
        if (k.equals("phone")) return "El móvil";
        return k.startsWith("app:") ? Apps.label(c, k.substring(4)) : k;
    }

    private boolean isHome() {
        ResolveInfo r = c.getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && r.activityInfo.packageName.equals(c.getPackageName());
    }

    private boolean storage() {
        return Build.VERSION.SDK_INT < 23 || c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void rebuild() {
        List<Row> r = new ArrayList<Row>();
        if (page.equals("setup")) {
            m.pageTitle = "Puesta a punto";
            r.add(new Row("perms", "Ubicación y archivos").sub("Para el mapa y tu música guardada").type(Row.STEP).icon(Icons.LOCATE).on(Guide.allowed(c) && storage()));
            r.add(new Row("listener", "Controlar la música").sub("Activa Ralentí en la lista que se abre").type(Row.STEP).icon(Icons.MUSIC).on(Hub.allowed(c)));
            r.add(new Row("pair", "Tu móvil").sub(link.target() != null ? PhoneLink.name(link.target()) : "Empareja el teléfono por Bluetooth").type(Row.STEP).icon(Icons.PHONE).on(link.target() != null));
            r.add(new Row("home", "Pantalla de inicio").sub("Elige Ralentí para que arranque sola").type(Row.STEP).icon(Icons.HOME).on(isHome()));
            if (Build.VERSION.SDK_INT >= 29) r.add(new Row("overlay", "Volver solo al mapa").sub("Permite mostrarse sobre otras apps").type(Row.STEP).icon(Icons.MAP).on(Settings.canDrawOverlays(c)));
            r.add(new Row("offline", "Mapa sin internet").sub(job != null && jobZone != null ? "Guardando · " + job.percent() + " %" : zones.isEmpty() ? "Guarda tu zona para no esperar nunca" : "Guardado: " + zones.get(0).name).type(Row.STEP).icon(Icons.SAVE).on(!zones.isEmpty()));
            r.add(new Row("pickBoot", "Qué suena al arrancar").sub(sourceName(prefs.s("bootPlay", "last"))).type(Row.STEP).icon(Icons.BOOT).on(!prefs.s("bootPlay", "").isEmpty()));
            r.add(new Row("done", "Listo, a conducir").type(Row.BIG).on(true));
            r.add(new Row("", "Solo una vez. Luego se pone todo en marcha solo.").type(Row.NOTE));
        } else if (page.equals("permit")) {
            m.pageTitle = "Ver título y carátula";
            r.add(new Row("", "Android guarda este permiso aparte: se llama «Acceso a notificaciones» y no sale con los demás. Ralentí lo usa solo para saber qué canción suena. No lee tus notificaciones.").type(Row.NOTE));
            r.add(new Row("listener", "Abrir el permiso").type(Row.BIG).icon(Icons.BELL).on(true));
            r.add(new Row("", "Activa Ralentí y vuelve atrás.").type(Row.NOTE));
            if (Build.VERSION.SDK_INT >= 33) {
                r.add(new Row("", "Si pone «Ajuste restringido»").type(Row.HEADER));
                r.add(new Row("", "1. Abre la ficha de Ralentí con el botón de abajo.").type(Row.NOTE));
                r.add(new Row("", "2. Toca los tres puntos de arriba y elige «Permitir ajustes restringidos».").type(Row.NOTE));
                r.add(new Row("", "3. Vuelve aquí y abre el permiso otra vez.").type(Row.NOTE));
                r.add(new Row("appinfo", "Abrir la ficha de Ralentí").icon(Icons.OPEN));
            }
            if (lowRam()) r.add(new Row("", "Esta pantalla se declara de poca memoria, y algunos Android no dejan dar este permiso en ese caso. La música funciona igual, sin título ni carátula.").type(Row.NOTE).on(true));
        } else if (page.equals("phone")) {
            m.pageTitle = "Móvil";
            BluetoothDevice t = link.target();
            String name = t == null ? prefs.s("phoneName", "") : PhoneLink.name(t);
            boolean on = link.state == Model.BT_ON;
            r.add(new Row("connect", on ? "Conectado" : link.state == Model.BT_SEARCH ? "Buscando el móvil…" : "Conectar").type(Row.BIG).icon(on ? Icons.CHECK : Icons.PHONE).on(!on));
            r.add(new Row("btapp", "Bluetooth").sub(on ? name : link.state == Model.BT_SEARCH ? (name.length() > 0 ? "Llamando a " + name : "Encendiendo") : link.error.length() > 0 ? link.error : "Sin conectar")
                    .type(Row.STEP).icon(Icons.BT).on(on));
            r.add(new Row("wifi", "Internet").sub(link.net ? link.netName() : "Enciende la zona Wi-Fi del móvil").type(Row.STEP).icon(Icons.WIFI).on(link.net));
            List<BluetoothDevice> l = link.paired();
            if (!l.isEmpty()) r.add(new Row("", "¿Cuál es tu móvil?").type(Row.HEADER));
            for (BluetoothDevice d : l) r.add(new Row("device", PhoneLink.name(d)).icon(Icons.PHONE).arg(d).side(t != null && t.getAddress().equals(d.getAddress()) ? Icons.CHECK : -1));
            r.add(new Row("pair", "Emparejar otro móvil").icon(Icons.PLUS));
            if (role(Apps.BLUETOOTH) != null) r.add(new Row("openbt", "Abrir el Bluetooth del coche").sub("El programa que trae la pantalla").icon(Icons.OPEN));
        } else if (page.equals("settings")) {
            m.pageTitle = "Ajustes";
            if (Http.REPO.length() > 0) {
                Row q = update();
                boolean big = q.sub.length() > 62;          // en la fila solo cabe una línea
                String t = q.sub;
                r.add(big ? q.sub("Tienes la " + updater.installed()) : q);
                if (big) r.add(new Row("", t).type(Row.NOTE).on(updater.state == Updater.FAILED));
            }
            r.add(new Row("", "Al arrancar").type(Row.HEADER));
            r.add(new Row("pickBoot", "Música").icon(Icons.MUSIC).value(sourceName(prefs.s("bootPlay", "last"))));
            r.add(new Row("autoLink", "Conectar con el móvil").icon(Icons.PHONE).type(Row.SWITCH).on(prefs.b("autoLink", true)));
            if (role(Apps.AUTO) != null) r.add(new Row("bootAuto", "Abrir Android Auto").sub("En cuanto se conecte el móvil").icon(Icons.CAR).type(Row.SWITCH).on(prefs.b("bootAuto", false)));
            r.add(new Row("openOnBoot", "Mostrar Ralentí al encender").icon(Icons.BOOT).type(Row.SWITCH).on(prefs.b("openOnBoot", true)));
            r.add(new Row("", "Pantalla y mapa").type(Row.HEADER));
            r.add(new Row("offline", "Mapa sin internet").icon(Icons.SAVE).value(job != null && jobZone != null ? job.percent() + " %" : zones.isEmpty() ? "Sin guardar" : zones.size() == 1 ? zones.get(0).name : zones.size() + " zonas"));
            r.add(new Row("traffic", "Avisos de tráfico").sub("Cortes, accidentes y retenciones de la DGT").icon(Icons.WARN).type(Row.SWITCH).on(prefs.b("traffic", true)));
            r.add(new Row("tilt", "Mapa inclinado").sub("Al seguir una ruta, como si miraras la carretera").icon(Icons.COMPASS).type(Row.SWITCH).on(prefs.b("tilt", true)));
            r.add(new Row("motion", "Animaciones").sub("Al abrir y cambiar de sitio. Quítalas si va a tirones").icon(Icons.SPLIT).type(Row.SWITCH).on(moves()));
            String th = prefs.s("theme", "auto");
            r.add(new Row("theme", "Colores").icon(Icons.SUN).value(th.equals("auto") ? "Según la hora" : th.equals("dark") ? "Siempre noche" : "Siempre día"));
            r.add(new Row("pickSize", "Tamaño de música y mapa").icon(Icons.SPLIT).value(Layout.NAMES[split()]));
            if (m.canTunes) r.add(new Row("cover", "Tapar YouTube Music al abrirse").sub("Antes, parado, prueba la cámara de marcha atrás").icon(Icons.MUSIC).type(Row.SWITCH).on(prefs.b("cover", false)));
            r.add(new Row("voice", "Indicaciones por voz").icon(Icons.VOL).type(Row.SWITCH).on(m.voice));
            if (Apps.installed(c, "com.google.android.apps.maps") || Apps.installed(c, "com.waze"))
                r.add(new Row("otherMaps", "Botones de Google Maps y Waze").sub("Se abren a pantalla completa").icon(Icons.OPEN).type(Row.SWITCH).on(prefs.b("otherMaps", false)));
            r.add(new Row("", "Consumo").type(Row.HEADER));
            if (!CarBox.present(c)) r.add(new Row("", "Esta pantalla no usa el programa del coche que sé leer, así que no puedo mostrar el consumo instantáneo. Manda la foto de «Datos de la pantalla» y miro cómo leerlo en la tuya.").type(Row.NOTE));
            if (!CarBox.present(c) && tripScreen().length() == 0) r.add(new Row("pickTrips", "Pantalla de viajes").sub("Busca la original del coche").icon(Icons.CAR).side(Icons.CHEV));
            else {
                r.add(new Row("fuelChip", "Consumo sobre el mapa").icon(Icons.FUEL).type(Row.SWITCH).on(prefs.b("fuelChip", true)));
                r.add(new Row("fuelUnit", "Ajustar la cifra").sub(m.fuel.state == es.ralenti.ui.Fuel.OK ? "Ahora marca " + es.ralenti.ui.Fuel.text(m.fuel.avg) + " de media" : "Si no coincide con la del coche").icon(Icons.REFRESH).value(m.fuel.unitName()));
                r.add(new Row("pickTrips", "Pantalla de viajes").icon(Icons.CAR).side(Icons.CHEV));
            }
            r.add(new Row("", "Este coche").type(Row.HEADER));
            r.add(new Row("pickRadio", "Radio FM").icon(Icons.RADIO).value(roleName(Apps.RADIO)));
            r.add(new Row("pickBt", "Bluetooth del coche").icon(Icons.BT).value(roleName(Apps.BLUETOOTH)));
            r.add(new Row("pickAuto", "Android Auto").icon(Icons.CAR).value(roleName(Apps.AUTO)));
            r.add(new Row("android", "Ajustes de Android").icon(Icons.GEAR).side(Icons.OPEN));
            r.add(new Row("setup", "Repetir la puesta a punto").icon(Icons.REFRESH).side(Icons.CHEV));
            r.add(new Row("test", "Probar la conexión").icon(Icons.WIFI).side(Icons.CHEV));
            r.add(new Row("info", "Datos de la pantalla").icon(Icons.INFO).side(Icons.CHEV));
            r.add(new Row("tidy", "Optimizar la pantalla").sub("Rendimiento y apps que sobran").icon(Icons.WRENCH).side(Icons.CHEV));
        } else if (page.equals("pickBoot")) {
            m.pageTitle = "Música al arrancar";
            String cur = prefs.s("bootPlay", "last");
            r.add(choice("last", "Lo último que sonó", Icons.CLOCK, cur));
            for (String p : Apps.players(c)) {
                Row q = choice("app:" + p, Apps.label(c, p), -1, cur).bmp(Apps.icon(c, p));
                boolean has = prefs.s("link:" + p, "").length() > 0;
                r.add(q.sub(has ? "Tu lista guardada" : "Sigue donde lo dejaste"));
                if (has) r.add(new Row("forget:" + p, "Quitar la lista guardada de " + Apps.label(c, p)).icon(Icons.X));
            }
            if (Fm.present(c) && player.fm.state != Fm.FAILED) r.add(choice("fm", "La radio FM", Icons.RADIO, cur));
            r.add(choice("radio", "La última emisora por internet", Icons.RADIO, cur));
            r.add(choice("phone", "Lo que suene en el móvil", Icons.PHONE, cur));
            r.add(choice("local", "Mi música guardada", Icons.FOLDER, cur));
            r.add(choice("none", "Nada", Icons.MUTE, cur));
            r.add(new Row("", "Para que suene siempre una lista concreta: ábrela en Spotify o YouTube Music en esta pantalla, toca Compartir y elige «Poner al arrancar el coche».").type(Row.NOTE));
        } else if (page.equals("pickSize")) {
            m.pageTitle = "Música y mapa";
            String[] sub = {"La música, lo justo", "Un tercio para la música", "Mismo sitio para los dos", "La música manda"};
            for (int i = 0; i < Layout.SIZES; i++) r.add(new Row("size:" + i, Layout.NAMES[i]).sub(sub[i]).icon(Icons.SPLIT).side(i == split() ? Icons.CHECK : -1));
            r.add(new Row("", "También puedes arrastrar la raya que hay entre la música y el mapa. Un toque en ella pasa al tamaño siguiente.").type(Row.NOTE));
        } else if (page.equals("offline")) offlinePage(r);
        else if (page.equals("pickTrips")) {
            m.pageTitle = "Pantalla de viajes";
            String cur = tripScreen();
            boolean any = false;
            r.add(new Row("", "Toca una para abrirla. La última que abras será la del botón «Ver viajes del coche».").type(Row.NOTE));
            for (String[] q : CarBox.SCREENS) if (CarBox.hasScreen(c, q[0])) { any = true; r.add(new Row("trips:" + q[0], q[1]).icon(Icons.CAR).side(q[0].equals(cur) ? Icons.CHECK : Icons.OPEN)); }
            for (String q : CarBox.look(c).screens) {
                boolean known = false;
                for (String[] z : CarBox.SCREENS) if (z[0].equals(q)) known = true;
                if (known) continue;
                any = true;
                r.add(new Row("trips:" + q, q.substring(q.lastIndexOf('.') + 1)).sub(q.substring(0, q.indexOf('/'))).icon(Icons.CAR).side(q.equals(cur) ? Icons.CHECK : Icons.OPEN));
            }
            if (!any) r.add(new Row("", "No encuentro ninguna en este equipo.").type(Row.NOTE).on(true));
        } else if (page.startsWith("pick")) {
            int w = page.equals("pickRadio") ? Apps.RADIO : page.equals("pickBt") ? Apps.BLUETOOTH : Apps.AUTO;
            m.pageTitle = w == Apps.RADIO ? "App de radio FM" : w == Apps.BLUETOOTH ? "App de Bluetooth" : "App de Android Auto";
            String cur = role(w);
            r.add(new Row("role:-", "Ninguna").icon(Icons.X).side(cur == null ? Icons.CHECK : -1));
            for (Apps.Item a : apps) r.add(new Row("role:" + a.id(), a.label).bmp(a.icon).side(a.id().equals(cur) ? Icons.CHECK : -1));
        } else if (page.equals("test")) {
            m.pageTitle = "Probar la conexión";
            r.add(new Row("", "Ralentí " + version(c.getPackageName()) + " · Android " + realAndroid() + " · " + new java.text.SimpleDateFormat("d/M/yyyy H:mm", Locale.ROOT).format(new java.util.Date())).type(Row.NOTE));
            for (Check k : checks) r.add(new Row("", k.name).sub(!k.done ? "Probando…" : k.ok ? k.text : "No va").icon(!k.done ? Icons.CLOCK : k.ok ? Icons.CHECK : Icons.WARN));
            for (Check k : checks) if (k.done && !k.ok) r.add(new Row("", k.name + ": " + k.text).type(Row.NOTE).on(true));
            r.add(new Row("again", "Probar otra vez").icon(Icons.REFRESH));
            r.add(new Row("", "Con una foto de esta lista sé qué falla.").type(Row.NOTE));
        } else if (page.equals("tidy")) tidyPage(r);
        else if (page.equals("info")) {
            m.pageTitle = "Datos de la pantalla";
            r.add(new Row("test", "Probar la conexión").sub("Mira uno por uno los servicios que usa el mapa").icon(Icons.WIFI).side(Icons.CHEV));
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mi);
            r.add(new Row("", "Versión de Ralentí").value(version(c.getPackageName())));
            r.add(new Row("", "Android real").value(realAndroid() + " (API " + Build.VERSION.SDK_INT + ")"));
            r.add(new Row("", "Modelo").value(Build.MODEL + " · " + Build.HARDWARE));
            String abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "";
            r.add(new Row("", "Procesador").value((abi.equals("arm64-v8a") ? "arm64" : abi.startsWith("armeabi") ? "arm32" : abi) + " · " + Runtime.getRuntime().availableProcessors() + " núcleos"));
            r.add(new Row("", "Permiso para ver la música").value(Hub.allowed(c) ? "Dado" : lowRam() ? "Sin dar, y Android dice poca memoria" : "Sin dar"));
            r.add(new Row("", "Canciones de la lista").value(hub.currentPkg() == null ? "No suena ninguna app" : hub.songs().isEmpty() ? "La app no las enseña" : hub.songs().size() + " en la cola"));
            String yt = Apps.ytm(c);
            if (Apps.installed(c, yt)) r.add(new Row("", "YouTube Music").value(version(yt) + (tunes.hasLists() ? " · enseña tus listas" : "")).sub(yt));
            r.add(new Row("", "Memoria").value(String.format(Locale.ROOT, "%.1f GB, libre %.1f", mi.totalMem / 1e9, mi.availMem / 1e9)));
            if (ui != null) { View d = ui.getWindow().getDecorView(); r.add(new Row("", "Resolución").value(d.getWidth() + " × " + d.getHeight())); }
            r.add(new Row("", "Bluetooth").value(link.adapter == null ? "Propio del fabricante" : link.native_ ? "Android, controlable" : "Android, sin control directo"));
            r.add(new Row("", "Programa del coche").value(CarBox.present(c) ? "com.ts.MainUI " + version(CarBox.PKG) : "Otro"));
            Fm fm = player.fm;
            r.add(new Row("", "Antena FM").value(!Fm.present(c) ? "Programa que no conozco" : fm.state == Fm.READY ? "La manejo · " + fm.via : fm.state == Fm.FAILED ? "No: " + fm.why : "Sin probar"));
            r.add(new Row("", "Radio de fábrica: " + radios()).type(Row.NOTE));
            if (CarBox.present(c)) r.add(new Row("", "Consumo").value(m.fuel.state == es.ralenti.ui.Fuel.OK ? java.util.Arrays.toString(m.fuel.raw).replace(" ", "") : car.why.length() > 0 ? "No: " + car.why : prefs.b("fuel", false) ? "Sin datos" : "Sin activar"));
            if (!CarBox.present(c)) {
                CarBox.Found f = CarBox.look(c);
                r.add(new Row("", "Programas del fabricante: " + (f.apps.isEmpty() ? "ninguno conocido" : android.text.TextUtils.join(", ", f.apps))).type(Row.NOTE));
                if (!f.screens.isEmpty()) r.add(new Row("", "Pantallas del coche: " + android.text.TextUtils.join(", ", f.screens)).type(Row.NOTE));
            }
            if (link.error.length() > 0) r.add(new Row("", "Último aviso: " + link.error).type(Row.NOTE));
            if (Http.trouble.length() > 0) r.add(new Row("", "Último fallo de internet: " + Http.trouble).type(Row.NOTE));
            String tr = App.crash().getString("trace", "");
            if (tr.length() > 0) r.add(new Row("", "Último fallo: " + tr.substring(0, Math.min(420, tr.length())).replace('\n', ' ').replace('\t', ' ')).type(Row.NOTE));
            r.add(new Row("test", "Probar la conexión").icon(Icons.WIFI).side(Icons.CHEV));
            r.add(new Row("", "Si algo no va bien, haz una foto de esta pantalla.").type(Row.NOTE));
        }
        m.page = r;
        if (ui != null) ui.stage.invalidate();
    }

    /** Un solo botón: mira en GitHub, baja la versión nueva y la instala encima, con los ajustes como estaban. */
    private Row update() {
        int s = updater.state;
        Row r = new Row("update", s == Updater.AVAILABLE ? "Actualizar a la " + updater.version : "Actualizar Ralentí").sub(updater.text());
        r.icon(s == Updater.LATEST ? Icons.CHECK : s == Updater.FAILED ? Icons.WARN : Icons.SAVE);
        return s == Updater.AVAILABLE ? r.value("Nueva") : r;
    }

    /** Con una ruta en marcha no se tapa el mapa con el aviso de Android. */
    @Override public boolean free() { return !m.nav.driving; }

    @Override public void onUpdate() {
        m.fresh = updater.state == Updater.AVAILABLE;
        rail();
        if (page.equals("settings")) rebuild();
    }

    /** Programas que por el nombre llevan la radio, con su versión: con esto se sabe cómo hablarles. */
    // ==== optimizar ====
    private Tidy.Report report;

    private void tidy() {
        final java.util.Map<String, String> need = new java.util.HashMap<String, String>();
        for (String p : Apps.players(c)) if (("app:" + p).equals(prefs.s("lastSource", "")) || p.equals(Apps.ytm(c)) && !p.equals(Apps.YTM)) need.put(p, "La usas para la música");
        String boot = prefs.s("bootPlay", "last");
        if (boot.startsWith("app:")) need.put(boot.substring(4), "Suena al arrancar");
        for (int w : new int[]{Apps.RADIO, Apps.BLUETOOTH, Apps.AUTO}) { String id = role(w); if (id != null) need.put(id.split("/")[0], "Ralentí la abre desde sus botones"); }
        final boolean home = isHome();
        App.io.execute(new Runnable() { public void run() {
            Tidy.Report t = null;
            try { t = Tidy.scan(c, need, home); } catch (RuntimeException e) { /* se dice en la página */ } catch (OutOfMemoryError e) { /* se dice en la página */ }
            final Tidy.Report f = t == null ? new Tidy.Report() : t;
            App.ui.post(new Runnable() { public void run() { report = f; if (page.equals("tidy")) rebuild(); } });
        } });
    }

    private void tidyPage(List<Row> r) {
        m.pageTitle = "Optimizar la pantalla";
        r.add(new Row("", "Rendimiento").type(Row.HEADER));
        r.add(new Row("light", "Modo ligero").sub("Mapa plano, menos fino y sin animaciones").icon(Icons.MAP).type(Row.SWITCH).on(prefs.b("light", false)));
        float an = Settings.Global.getFloat(c.getContentResolver(), Settings.Global.TRANSITION_ANIMATION_SCALE, 1);
        r.add(new Row("anim", "Animaciones de Android").sub(an > 0.5f ? "Más cortas, y las apps parecen abrirse antes" : "Ya están acortadas").icon(an > 0.5f ? Icons.CLOCK : Icons.CHECK).value(an == 0 ? "Quitadas" : an > 0.5f ? "Normales" : "Cortas"));
        Tidy.Report t = report;
        if (t == null) { r.add(new Row("", "Mirando las apps…").type(Row.NOTE)); return; }
        boolean low = t.total > 0 && (t.free < 1000000000L || t.free < t.total / 10);
        if (t.total > 0) r.add(new Row("storage", "Espacio libre").sub(low ? "Con tan poco, Android va a tirones" : "Va sobrado").icon(low ? Icons.WARN : Icons.CHECK).value(Tidy.bytes(t.free) + " de " + Tidy.bytes(t.total)));
        if (t.heat > 0) r.add(new Row("", "Procesador").sub(t.heat >= 80 ? "Muy caliente: puede ir más lento para enfriarse" : "Temperatura normal").icon(t.heat >= 80 ? Icons.WARN : Icons.CHECK).value(t.heat + " °C"));
        if (t.boots > 0) r.add(new Row("", t.boots == 1 ? "Una de tus apps arranca sola al encender" : t.boots + " de tus apps arrancan solas al encender").type(Row.NOTE));
        int kind = -1;
        for (Tidy.App a : t.apps) {
            if (a.kind != kind) { kind = a.kind; r.add(new Row("", kind == Tidy.DROP ? "Podrías quitar" : kind == Tidy.YOURS ? "Tú decides" : "Mejor no tocar").type(Row.HEADER)); }
            String s = a.why.length() > 0 ? a.why : a.boot ? "Arranca sola al encender" : "";
            r.add(new Row("tidyapp", a.label).sub(s).icon(Icons.APPS).bmp(a.icon).value(a.size > 0 ? Tidy.bytes(a.size) : "").arg(a));
        }
        if (t.apps.isEmpty()) r.add(new Row("", "No hay apps instaladas por ti, así que no sobra ninguna.").type(Row.NOTE));
        else r.add(new Row("", "Toca una app para quitarla. Android te pregunta antes.").type(Row.NOTE));
        if (!t.usage && !t.apps.isEmpty()) r.add(new Row("usage", "Ver cuáles no usas").sub("Pide un permiso. Es opcional").icon(Icons.CLOCK).side(Icons.OPEN));
        if (t.factory > 0) r.add(new Row("", "Las " + t.factory + " de fábrica no salen: la cámara, la radio o el volante pueden depender de ellas.").type(Row.NOTE));
    }

    private void remove(Tidy.App a) {
        if (m.nav.driving) { toast("Termina la ruta antes de quitar apps"); return; }
        Uri u = Uri.parse("package:" + a.pkg);
        if (a.kind == Tidy.KEEP) { toast(a.why); sys(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, u)); return; }
        if (!sys(new Intent(Intent.ACTION_DELETE, u)) && !sys(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, u))) toast("Esta pantalla no deja quitarla desde aquí");
    }

    private String radios() {
        List<String> l = new ArrayList<String>();
        try {
            for (android.content.pm.ApplicationInfo a : c.getPackageManager().getInstalledApplications(0)) {
                String p = a.packageName, q = p.toLowerCase(Locale.ROOT);
                if (q.contains("radio") && (a.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 && !q.contains("cellbroadcast") || p.equals(Fm.TS) || p.equals("com.syu.ms") || p.equals("com.nwd.kernel")) l.add(p + " " + version(p));
            }
        } catch (RuntimeException e) { return "Android no contesta"; }
        return l.isEmpty() ? "no encuentro ninguna" : android.text.TextUtils.join(", ", l);
    }

    // ==== prueba de conexión ====
    private static final class Check { final String name, url; boolean done, ok; String text = ""; Check(String n, String u) { name = n; url = u; } }

    private List<Check> checks = new ArrayList<Check>();

    /** Prueba cada servicio por separado y dice qué ha pasado con cada uno. */
    private void check() {
        double a = guide.known ? guide.lat : 40.4168, o = guide.known ? guide.lon : -3.7038;
        String pair = String.format(Locale.ROOT, "%.5f,%.5f;%.5f,%.5f?overview=false", o, a, o + 0.02, a + 0.02);
        final List<Check> l = new ArrayList<Check>();
        l.add(new Check("Internet", ""));
        l.add(new Check("Mapa", "https://tiles.openfreemap.org/planet"));
        l.add(new Check("Rutas, principal", Guide.ROUTERS[0] + pair));
        l.add(new Check("Rutas, reserva", Guide.ROUTERS[1] + pair));
        l.add(new Check("Rutas, IGN", String.format(Locale.ROOT, Guide.IGN, a, o, a + 0.02, o + 0.02)));
        l.add(new Check("Buscador", "https://photon.komoot.io/api/?q=Madrid&limit=1"));
        checks = l;
        App.io.execute(new Runnable() { public void run() {
            for (final Check k : l) {
                if (checks != l) return;
                long t = SystemClock.elapsedRealtime();
                String s;
                boolean ok = false;
                try {
                    if (k.url.length() == 0) {
                        ok = Http.realTime() > 0;
                        long d = Http.wrongDays();
                        s = !ok ? "No contesta" + (link.net ? ", aunque Android dice que hay red" : ". Android dice que no hay red") : d > 0 ? "Funciona, pero la fecha de la pantalla está mal por " + d + (d == 1 ? " día" : " días") : "Funciona";
                        ok = ok && d == 0;
                    } else {
                        String b = Http.text(k.url, 12000);
                        ok = b.length() > 20;
                        s = ok ? "Funciona" : "Respuesta vacía";
                    }
                } catch (java.io.IOException e) { s = String.valueOf(e.getMessage()).startsWith("HTTP") ? "Contesta " + e.getMessage() : e.getClass().getSimpleName() + ": " + e.getMessage(); }
                catch (RuntimeException e) { s = String.valueOf(e); }
                final String fs = (s.length() > 150 ? s.substring(0, 150) : s) + " · " + (SystemClock.elapsedRealtime() - t) + " ms";
                final boolean fo = ok;
                App.ui.post(new Runnable() { public void run() { k.done = true; k.ok = fo; k.text = fs; if (page.equals("test")) rebuild(); } });
            }
        } });
    }

    private String version(String pkg) {
        try { return String.valueOf(c.getPackageManager().getPackageInfo(pkg, 0).versionName); }
        catch (PackageManager.NameNotFoundException e) { return "?"; }
        catch (RuntimeException e) { return "?"; }
    }

    /** Algunas pantallas dicen llevar un Android más nuevo del que tienen; el número de API no miente. */
    private static String realAndroid() {
        String[] v = {"5.0", "5.1", "6", "7.0", "7.1", "8.0", "8.1", "9", "10", "11", "12", "12L", "13", "14", "15", "16"};
        int i = Build.VERSION.SDK_INT - 21;
        return i >= 0 && i < v.length ? v[i] : Build.VERSION.RELEASE;
    }

    private static Row choice(String key, String title, int icon, String cur) {
        return new Row("boot:" + key, title).icon(icon).side(key.equals(cur) ? Icons.CHECK : -1);
    }

    private void row(Row q) {
        String k = q.key;
        if (k.length() == 0) return;
        if (k.startsWith("boot:")) { prefs.set("bootPlay", k.substring(5)); back(); return; }
        if (k.startsWith("size:")) { act(A.SPLIT, Integer.valueOf(k.substring(5))); home(); return; }
        if (k.startsWith("forget:")) { prefs.set("link:" + k.substring(7), ""); rebuild(); return; }
        if (k.startsWith("trips:")) { prefs.set("tripScreen", k.substring(6)); fuel(); rebuild(); if (!Apps.open(c, k.substring(6))) toast("Esa pantalla no se deja abrir"); return; }
        if (k.startsWith("role:")) {
            prefs.set(page.equals("pickRadio") ? ROLE[0] : page.equals("pickBt") ? ROLE[1] : ROLE[2], k.substring(5));
            m.hasAuto = role(Apps.AUTO) != null;
            back();
            return;
        }
        if (k.equals("motion")) {
            if (prefs.b("light", false)) { toast("Con el modo ligero no hay animaciones"); return; }
            prefs.set("motion", !prefs.b("motion", true));
            if (ui != null) ui.moves = moves();
            rebuild();
            return;
        }
        if (k.equals("light")) {
            boolean on = !prefs.b("light", false);
            prefs.set("light", on);
            if (ui != null) { ui.map.light = on; ui.moves = moves(); if (ui.map.follow) ui.map.recenter(); }
            rebuild();
            return;
        }
        if (k.equals("tidyapp")) { remove((Tidy.App) q.arg); return; }
        if (k.equals("usage")) { if (!sys(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))) toast("Esta pantalla esconde ese permiso"); return; }
        if (k.equals("storage")) { if (!sys(new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))) toast("Mira en Ajustes de Android, Almacenamiento"); return; }
        if (k.equals("anim")) {
            if (Settings.Global.getInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 0 || !sys(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)))
                toast("Primero activa las opciones de desarrollador: Ajustes de Android, Información, y toca siete veces el número de compilación");
            else toast("Busca las tres escalas de animación y ponlas en 0,5x");
            return;
        }
        if (k.equals("cover")) {
            boolean on = !prefs.b("cover", false);
            prefs.set("cover", on);
            rebuild();
            if (on && Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(c)) sys(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.getPackageName())));
            return;
        }
        if (k.equals("update")) { if (m.nav.driving) toast("Termina la ruta antes de actualizar"); else { updater.start(); rebuild(); } return; }
        if (zoneRow(q)) return;
        if (k.equals("test") || k.equals("again")) { check(); if (k.equals("test")) openPage("test", false); else rebuild(); return; }
        if (k.startsWith("pick") || k.equals("info") || k.equals("tidy") || k.equals("setup") || k.equals("offline")) { openPage(k, false); return; }
        if (k.equals("perms")) {
            if (ui != null && Build.VERSION.SDK_INT >= 23) {
                if (Guide.allowed(c) && storage()) return;
                if (prefs.i("asked", 0) >= 2) sys(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName())));
                else { prefs.set("asked", prefs.i("asked", 0) + 1); ui.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_EXTERNAL_STORAGE}, MainActivity.PERMS); }
            }
        } else if (k.equals("listener")) notificationAccess();
        else if (k.equals("appinfo")) sys(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName())));
        else if (k.equals("home")) { if (!sys(new Intent(Settings.ACTION_HOME_SETTINGS))) sys(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)); }
        else if (k.equals("overlay")) sys(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.getPackageName())));
        else if (k.equals("done")) { prefs.set("ready", true); if (prefs.s("bootPlay", "").length() == 0) prefs.set("bootPlay", "last"); closeStage(); link.connect(false); }
        else if (k.equals("connect")) { link.connect(true); rebuild(); }
        else if (k.equals("device")) { link.choose((BluetoothDevice) q.arg); link.connect(true); rebuild(); }
        else if (k.equals("pair") || k.equals("btapp")) {
            String bt = role(Apps.BLUETOOTH);
            if (link.adapter == null && bt != null) Apps.open(c, bt);
            else if (!sys(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) && bt != null) Apps.open(c, bt);
        }
        else if (k.equals("openbt")) Apps.open(c, role(Apps.BLUETOOTH));
        else if (k.equals("wifi")) { link.wifiOn(); sys(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
        else if (k.equals("android")) sys(new Intent(Settings.ACTION_SETTINGS));
        else if (k.equals("theme")) {
            String t = prefs.s("theme", "auto");
            prefs.set("theme", t.equals("auto") ? "dark" : t.equals("dark") ? "light" : "auto");
            rebuild();
            applyTheme();
        } else if (k.equals("tilt")) { prefs.set("tilt", !prefs.b("tilt", true)); if (ui != null) { ui.map.tilt = prefs.b("tilt", true); if (ui.map.follow) ui.map.recenter(); } rebuild(); }
        else if (k.equals("voice")) { act(A.MUTE, null); rebuild(); }
        else if (k.equals("fuelUnit")) { m.fuel.unit = m.fuel.nextUnit(); m.fuel.nBars = 0; prefs.set("fuelUnit", m.fuel.unit); rebuild(); }
        else if (q.type == Row.SWITCH) { prefs.set(k, !q.on); externals(); fuel(); rebuild(); }
    }

    private void notificationAccess() {
        // Desde Android 13 está bloqueado para las apps que no vienen de una tienda, y con poca memoria algunos no lo dan.
        if (!Hub.allowed(c) && (Build.VERSION.SDK_INT >= 33 || lowRam() || prefs.b("askedMusic", false)) && !page.equals("permit")) { openPage("permit", false); return; }
        prefs.set("askedMusic", true);
        Intent i = new Intent("android.settings.NOTIFICATION_LISTENER_DETAIL_SETTINGS").putExtra("android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME", new android.content.ComponentName(c, SessionListener.class).flattenToString());
        if (Build.VERSION.SDK_INT >= 30 && sys(i)) return;
        if (sys(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))) toast("Activa Ralentí en esta lista y vuelve atrás");
        else toast("Esta pantalla esconde ese permiso: mira en Ajustes de Android, Notificaciones");
    }

    private boolean lowRam() { return ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).isLowRamDevice(); }

    private boolean sys(Intent i) { return Apps.start(c, i); }

    public void permissions() {
        guide.gps(false);
        guide.gps(true);
        rebuild();
    }

    private void toast(String s) { Toast.makeText(c, s, Toast.LENGTH_LONG).show(); }
}
