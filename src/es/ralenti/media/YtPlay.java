package es.ralenti.media;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

import es.ralenti.App;
import es.ralenti.car.Apps;

/**
 * Pone en YouTube Music lo que se ha elegido en el panel, sin enseñar esa app.
 * Primero se lo pide a su sesión, que no abre nada. Si no hace caso se abre el enlace, tapado con una foto de Ralentí.
 * Solo se da por bueno cuando suena algo distinto de lo que había. Todo en el hilo de la pantalla.
 */
public final class YtPlay {
    public interface Out {
        void playing();
        void failed(String why);
        void goHome();
    }

    /** La tapa se quita sola a los 9 s pase lo que pase: debajo podría estar la cámara de marcha atrás. */
    static final long COVER = 9000;
    private static final long TICK = 200, CONNECT = 6000, SILENT = 5000, MOVED = 12000, LINK_MAX = 15000, KEEP = 10000;
    /** Lo que tarda como mucho YouTube Music en abrir su pantalla. Si Ralentí se va detrás más tarde, ha sido otra app o la cámara. */
    private static final long OWN = 1500;
    private static final int NONE = 0, JOIN = 1, ID = 2, URI = 3, LINK = 4;

    private final Context c;
    private final Out out;
    private int step = NONE;
    private int[] plan = {};
    private int at;
    private String pkg = "", link = "", title = "", last = "", was = "";
    private String video, list;
    private MediaController k;
    private MediaBrowser browser;
    private boolean known, idle, moved, bad, kicked, music, launched, repeat, away;
    private boolean net = true;
    private long since, goodAt, wasPos, errAt;

    public YtPlay(Context c, Out out) { this.c = c; this.out = out; }

    /** Sin internet no se abre la app para nada: solo se prueba con su sesión, por si está descargada. */
    public void online(boolean yes) { net = yes; }

    public boolean busy() { return step != NONE; }

    /** pkg: YouTube Music instalado. session: su sesión, o null si está cerrado. link: https://music.youtube.com/watch?... */
    public void play(String pkg, MediaController session, String link, String title) {
        Bitmap b = snap;
        stop();
        snap = b;
        this.pkg = pkg == null ? "" : pkg;
        this.link = link == null ? "" : link;
        this.title = title == null ? "" : title;
        video = param(this.link, "v");
        list = param(this.link, "list");
        if (!Apps.installed(c, this.pkg)) { snap = null; out.failed("YouTube Music no está instalado"); return; }
        if (video == null && list == null) { snap = null; out.failed("No entiendo ese enlace"); return; }
        k = session;
        was = "";
        known = launched = away = false;
        idle = true;
        music = audio().isMusicActive();
        repeat = this.link.equals(last);
        since = SystemClock.elapsedRealtime();
        step = JOIN;
        if (k != null) ladder(); else join();
        if (busy()) App.ui.postDelayed(tick, TICK);
    }

    /** Se puede llamar en cada cambio de la sesión. */
    public void session(MediaController n) {
        if (!busy() || n == null || !n.getPackageName().equals(pkg)) return;
        k = n;
        if (step == JOIN) ladder();
        else if (error()) bad = true;          // el aviso dura un instante: aquí no se escapa entre dos vistazos
    }

    public void cancel() {
        boolean go = busy() && launched;
        stop();
        if (go) out.goHome();
    }

    /** Opcional: Ralentí pasa delante (true) o detrás (false). Permite tapar justo a tiempo y destapar antes. */
    public void front(boolean yes) {
        away = !yes;
        if (yes) { if (cover != null) App.ui.postDelayed(off, 250); }          // lo que tarda la transición
        else if (step == LINK) App.ui.removeCallbacks(off);
        else if (jumps() && (step == ID || step == URI) && SystemClock.elapsedRealtime() - since < OWN) { launched = true; up(); }
    }

    /** Sin nada cargado y sin Premium, YouTube Music abre él mismo su pantalla al pedirle una canción suelta. */
    private boolean jumps() { return idle && video != null; }

    private void stop() {
        step = NONE;
        App.ui.removeCallbacks(tick);
        down();
        leave();
        k = null;
        snap = null;
    }

    // ---- app cerrada: conectarse a su servicio la arranca sin pantalla ----

    /** Solo contesta a cualquiera si Morphe lleva el parche "Android Auto third-party apps"; si no, dice que no enseguida. */
    private void join() {
        ComponentName s = service(c, pkg);
        if (s == null) { ladder(); return; }
        final MediaBrowser[] me = new MediaBrowser[1];
        try {
            me[0] = browser = new MediaBrowser(c, s, new MediaBrowser.ConnectionCallback() {
                @Override public void onConnected() {
                    if (me[0] != browser || step != JOIN) return;
                    try { k = new MediaController(c, me[0].getSessionToken()); } catch (RuntimeException e) { k = null; }
                    ladder();
                }
                @Override public void onConnectionFailed() {
                    if (me[0] != browser) return;
                    browser = null;
                    if (step == JOIN) ladder();
                }
            }, null);
            browser.connect();
        } catch (RuntimeException e) { browser = null; ladder(); }
    }

    static ComponentName service(Context c, String pkg) {
        List<ResolveInfo> l = c.getPackageManager().queryIntentServices(new Intent("android.media.browse.MediaBrowserService").setPackage(pkg), 0);
        if (l != null) for (ResolveInfo r : l) if (r.serviceInfo != null && pkg.equals(r.serviceInfo.packageName)) return new ComponentName(pkg, r.serviceInfo.name);
        return null;
    }

    private final Runnable leaving = new Runnable() { public void run() { leave(); } };

    private void leave() {
        App.ui.removeCallbacks(leaving);
        MediaBrowser b = browser;
        browser = null;
        if (b != null) try { b.disconnect(); } catch (RuntimeException e) { /* ya estaba suelto */ }
    }

    // ---- peldaños ----

    private void ladder() {
        PlaybackState s = k == null ? null : k.getPlaybackState();
        long a = s == null ? 0 : s.getActions();
        int st = s == null ? PlaybackState.STATE_NONE : s.getState();
        was = name();
        known = was.length() > 0;
        wasPos = position(s);
        errAt = st == PlaybackState.STATE_ERROR ? s.getLastPositionUpdateTime() : -1;
        idle = st == PlaybackState.STATE_NONE || st == PlaybackState.STATE_STOPPED || st == PlaybackState.STATE_ERROR;
        boolean uri = Build.VERSION.SDK_INT >= 23 && (a & PlaybackState.ACTION_PLAY_FROM_URI) != 0;
        boolean id = (a & PlaybackState.ACTION_PLAY_FROM_MEDIA_ID) != 0;
        // Una lista por su id no necesita abrir pantalla nunca; una canción va antes por el enlace, que es lo público.
        plan = video == null ? new int[]{id ? ID : NONE, uri ? URI : NONE, LINK} : new int[]{uri ? URI : NONE, id ? ID : NONE, LINK};
        at = -1;
        next();
    }

    private void next() {
        do at++; while (at < plan.length && plan[at] == NONE);
        if (at >= plan.length) { fail(); return; }
        step = plan[at];
        since = SystemClock.elapsedRealtime();
        moved = kicked = bad = false;
        goodAt = 0;
        try {
            if (step == ID) k.getTransportControls().playFromMediaId(mediaId(video, list), new Bundle());
            else if (step == URI) k.getTransportControls().playFromUri(Uri.parse(link), new Bundle());
            else if (!net) { end(); out.failed("Sin internet. Prueba cuando lo haya"); }
            else if (away && !launched || call()) { end(); out.failed("No ha empezado. Búscala otra vez"); }       // hay otra cosa delante: no se le quita el sitio
            else {
                up();
                launched = true;
                if (!Apps.start(c, new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(pkg))) { launched = false; down(); end(); out.failed("No puedo abrir YouTube Music"); }
            }
        } catch (RuntimeException e) { next(); }          // la sesión ha muerto entre medias
    }

    private final Runnable tick = new Runnable() { public void run() {
        if (!busy()) return;
        long t = SystemClock.elapsedRealtime() - since;
        if (cover != null && call()) down();
        if (step == JOIN) { if (t > CONNECT) { leave(); ladder(); } }
        else if (heard(t)) { done(); return; }
        else if (step != LINK && (bad || error())) next();
        else if (step != LINK && t > (moved ? MOVED : SILENT)) { at = plan.length - 2; next(); }      // no contesta: directo al enlace
        else if (step == LINK && t > LINK_MAX) { fail(); return; }
        if (busy()) App.ui.postDelayed(this, TICK);
    } };

    /** Suena, y no es lo que ya sonaba. */
    private boolean heard(long t) {
        if (k == null) {
            // Sin permiso para ver la sesión solo se sabe si hay sonido.
            return step == LINK && audio().isMusicActive() && t > (music ? 6000 : Hub.allowed(c) ? 4000 : 800);
        }
        PlaybackState s = k.getPlaybackState();
        int st = s == null ? PlaybackState.STATE_NONE : s.getState();
        String now = name();
        boolean changed = now.length() > 0 && !now.equals(was), match = video != null && same(now, title), stays = step == LINK && match && same(was, title), rep = step == LINK && repeat && !changed;
        if (changed || st == PlaybackState.STATE_BUFFERING || st == PlaybackState.STATE_CONNECTING) moved = true;
        if (st != PlaybackState.STATE_PLAYING) {
            goodAt = 0;
            // Cargada pero parada: un empujón. Nunca a ciegas, que podría ser la cola de ayer.
            if (!kicked && st == PlaybackState.STATE_PAUSED && t > 1500 && (match || changed && known)) { kicked = true; k.getTransportControls().play(); }
            return false;
        }
        long p = position(s), n = SystemClock.elapsedRealtime();
        boolean again = wasPos > 8000 && p < 5000;
        if (!changed && !again && !stays && !rep) { goodAt = 0; return false; }
        if (goodAt == 0) goodAt = n;
        return n - goodAt >= (match && changed || again ? 300 : stays ? 1500 : rep ? 4000 : 800);
    }

    /** Un error nuevo, no uno que ya estuviera ahí. */
    private boolean error() {
        PlaybackState s = k == null ? null : k.getPlaybackState();
        return s != null && s.getState() == PlaybackState.STATE_ERROR && s.getLastPositionUpdateTime() != errAt;
    }

    private void done() {
        last = link;
        end();
        out.playing();
    }

    private void fail() {
        PlaybackState s = k == null ? null : k.getPlaybackState();
        CharSequence m = s == null || s.getState() != PlaybackState.STATE_ERROR ? null : s.getErrorMessage();
        boolean old = s != null && s.getState() == PlaybackState.STATE_PLAYING;
        end();
        out.failed(m != null && m.length() > 0 && m.length() < 80 ? "YouTube Music: " + m : old ? "Sigue sonando lo de antes. Prueba otra vez" : "No ha empezado. Búscala otra vez");
    }

    /** Fin de la espera: se vuelve a casa y la tapa aguanta lo justo para que no se vea el cambio. */
    private void end() {
        step = NONE;
        App.ui.removeCallbacks(tick);
        k = null;
        snap = null;
        if (browser != null) App.ui.postDelayed(leaving, KEEP);        // soltarlo ya podría cerrar su servicio recién arrancado
        if (cover != null) App.ui.postDelayed(off, 1200);
        if (launched && !call()) out.goHome();
    }

    private String name() {
        MediaMetadata d = k == null ? null : k.getMetadata();
        if (d == null) return "";
        CharSequence t = d.getText(MediaMetadata.METADATA_KEY_TITLE), a = d.getText(MediaMetadata.METADATA_KEY_ARTIST);
        return t == null || t.length() == 0 ? "" : t + "\n" + (a == null ? "" : a);
    }

    private static long position(PlaybackState s) {
        if (s == null) return 0;
        long p = s.getPosition(), u = s.getLastPositionUpdateTime();
        return s.getState() == PlaybackState.STATE_PLAYING && u > 0 ? p + SystemClock.elapsedRealtime() - u : p;
    }

    /** El buscador y la sesión no escriben igual los títulos: mayúsculas, acentos, "(feat. ...)". */
    public static boolean same(String name, String title) {
        int i = name.indexOf('\n');
        String a = plain(i < 0 ? name : name.substring(0, i)), b = plain(title);
        return a.length() > 0 && b.length() > 0 && (a.equals(b) || Math.min(a.length(), b.length()) > 3 && (a.startsWith(b) || b.startsWith(a)));
    }

    private static String plain(String s) {
        s = Normalizer.normalize(s, Normalizer.Form.NFD).toLowerCase(Locale.ROOT);
        StringBuilder o = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch == '(' || ch == '[') && o.length() > 0) break;
            if (Character.isLetterOrDigit(ch)) o.append(ch);
        }
        return o.toString();
    }

    private AudioManager audio() { return (AudioManager) c.getSystemService(Context.AUDIO_SERVICE); }

    private boolean call() { return audio().getMode() != AudioManager.MODE_NORMAL; }

    // ---- id de YouTube Music para Android Auto: un mensaje protobuf en base64 con la orden de reproducir ----

    private static final int WATCH = 48687757, WATCH_LIST = 52666186;

    static String mediaId(String video, String list) {
        byte[] in = video == null ? field(1, list.getBytes()) : join(field(1, video.getBytes()), list == null ? new byte[0] : field(2, list.getBytes()));
        return Base64.encodeToString(field(3, field(video == null ? WATCH_LIST : WATCH, in)), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    /** Lo contrario: de un id de su biblioteca al enlace de siempre. null si no se entiende. */
    static String link(String id) {
        try {
            byte[] cmd = find(Base64.decode(id, Base64.URL_SAFE), 3), w = find(cmd, WATCH), l = find(cmd, WATCH_LIST);
            byte[] v = w == null ? null : find(w, 1), p = w != null ? find(w, 2) : l == null ? null : find(l, 1);
            if (v == null && p == null) return null;
            String s = "https://music.youtube.com/watch?" + (v == null ? "" : "v=" + new String(v)) + (v != null && p != null ? "&" : "") + (p == null ? "" : "list=" + new String(p));
            return s.matches("[\\w:/.?=&-]+") ? s : null;
        } catch (RuntimeException e) { return null; }
    }

    private static byte[] field(int n, byte[] b) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        varint(o, (long) n << 3 | 2);
        varint(o, b.length);
        o.write(b, 0, b.length);
        return o.toByteArray();
    }

    private static void varint(ByteArrayOutputStream o, long v) {
        while (v > 127) { o.write((int) (v & 127 | 128)); v >>= 7; }
        o.write((int) v);
    }

    private static byte[] join(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static byte[] find(byte[] b, int n) {
        int[] i = {0};
        while (b != null && i[0] < b.length) {
            long t = read(b, i);
            int w = (int) (t & 7);
            if (w == 0) read(b, i);
            else if (w == 1) i[0] += 8;
            else if (w == 5) i[0] += 4;
            else if (w == 2) {
                int l = (int) read(b, i);
                if (l < 0 || l > b.length - i[0]) return null;
                if (t >> 3 == n) { byte[] r = new byte[l]; System.arraycopy(b, i[0], r, 0, l); return r; }
                i[0] += l;
            } else return null;
        }
        return null;
    }

    private static long read(byte[] b, int[] i) {
        long v = 0;
        for (int s = 0; s < 64; s += 7) { int x = b[i[0]++]; v |= (long) (x & 127) << s; if (x >= 0) break; }
        return v;
    }

    private static String param(String u, String n) {
        for (String p : u.substring(u.indexOf('?') + 1).split("[&#]")) if (p.startsWith(n + "=") && p.length() > n.length() + 1) return p.substring(n.length() + 1);
        return null;
    }

    // ---- la tapa ----

    private Bitmap snap;
    private View cover;
    private final Runnable off = new Runnable() { public void run() { down(); } };
    private final Runnable limit = new Runnable() { public void run() {
        down();
        if (step == LINK) out.goHome();
    } };

    /** Foto de Ralentí para el próximo play(). null: sin tapa. */
    public void cover(Bitmap b) { snap = b; }

    private void up() {
        if (cover != null || snap == null || call() || Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(c)) return;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                Build.VERSION.SDK_INT >= 26 ? 2038 /* TYPE_APPLICATION_OVERLAY */ : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.OPAQUE);
        View v = new Cover(c, snap);
        v.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        // El límite va por su cuenta y antes de nada: si lo demás falla, la tapa se quita igual.
        App.ui.postDelayed(limit, COVER);
        try { ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).addView(v, p); cover = v; }
        catch (RuntimeException e) { App.ui.removeCallbacks(limit); }          // hay equipos que no dejan: se ve el salto y ya está
    }

    private void down() {
        App.ui.removeCallbacks(limit);
        App.ui.removeCallbacks(off);
        View v = cover;
        cover = null;
        if (v != null) try { ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).removeViewImmediate(v); } catch (RuntimeException e) { /* ya no estaba */ }
    }

    /** Se come el primer toque y se quita: así nadie pulsa a ciegas en YouTube Music y siempre hay salida. */
    private final class Cover extends View {
        private final Bitmap b;
        private final Rect from = new Rect();
        private final RectF to = new RectF();
        private final Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);

        Cover(Context c, Bitmap b) { super(c); this.b = b; from.set(0, 0, b.getWidth(), b.getHeight()); }

        @Override protected void onDraw(Canvas g) {
            to.set(0, 0, getWidth(), getHeight());
            g.drawBitmap(b, from, to, p);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) App.ui.post(off);
            return true;
        }
    }
}
