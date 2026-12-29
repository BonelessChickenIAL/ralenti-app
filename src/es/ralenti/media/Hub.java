package es.ralenti.media;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import es.ralenti.App;
import es.ralenti.Http;
import es.ralenti.SessionListener;
import es.ralenti.car.Apps;
import es.ralenti.ui.Icons;
import es.ralenti.ui.Model;
import es.ralenti.ui.Theme;

/** Junta en un solo panel lo que suena, venga de Spotify, YouTube Music, el móvil o el reproductor propio. */
public final class Hub implements MediaSessionManager.OnActiveSessionsChangedListener {
    public interface Listener { void onMusic(); void onSource(String key); }

    private final Context c;
    private final Model m;
    private final Player own;
    private final Listener out;
    private final ComponentName comp;
    private MediaSessionManager msm;
    private boolean listening;
    private final List<MediaController> list = new ArrayList<MediaController>();
    private final List<MediaController.Callback> cbs = new ArrayList<MediaController.Callback>();
    private MediaController cur;
    private boolean ownLast;
    private String artKey = "", iconPkg = "", srcKey = "";

    public Hub(Context c, Model m, Player own, Listener out) {
        this.c = c;
        this.m = m;
        this.own = own;
        this.out = out;
        comp = new ComponentName(c, SessionListener.class);
    }

    public static boolean allowed(Context c) {
        String s = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(c.getPackageName() + "/");
    }

    private int again;
    private final Runnable retry = new Runnable() { public void run() { look(); } };

    public void refresh() { again = 0; look(); }

    /** La persona ha elegido una app: la radio propia deja de ocupar el panel. */
    public void leave() { ownLast = false; publish(); }

    private void look() {
        App.ui.removeCallbacks(retry);
        if (!allowed(c)) { listening = false; publish(); return; }
        // Recién dado el permiso, o con la app aún abriéndose, Android tarda unos segundos en enseñar lo que suena.
        if (list.isEmpty() && again++ < 15) App.ui.postDelayed(retry, 1000);
        try {
            if (msm == null) msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (!listening) {
                msm.removeOnActiveSessionsChangedListener(this);
                msm.addOnActiveSessionsChangedListener(this, comp, App.ui);
                listening = true;
            }
            onActiveSessionsChanged(msm.getActiveSessions(comp));
        } catch (RuntimeException e) { listening = false; publish(); }      // el permiso aún no está listo
    }

    @Override public void onActiveSessionsChanged(List<MediaController> l) {
        for (int i = 0; i < list.size(); i++) try { list.get(i).unregisterCallback(cbs.get(i)); } catch (RuntimeException e) { /* sesión muerta */ }
        list.clear();
        cbs.clear();
        songsOf = null;
        blink();
        if (l != null) for (MediaController k : l) {
            if (k.getPackageName().equals(c.getPackageName())) continue;
            watch(k);
        }
        merge();
        publish();
    }

    private boolean watch(final MediaController k) {
        MediaController.Callback cb = new MediaController.Callback() {
            @Override public void onPlaybackStateChanged(PlaybackState s) { publish(); }
            @Override public void onMetadataChanged(MediaMetadata d) { publish(); }
            @Override public void onQueueChanged(List<MediaSession.QueueItem> l) { if (k == cur) { songs = l; songsOf = k; queued++; publish(); } }
            @Override public void onSessionDestroyed() {
                int i = list.indexOf(k);
                if (i >= 0) { list.remove(i); cbs.remove(i); }
                if (k == eyeing) blink();
                refresh();
            }
        };
        try { k.registerCallback(cb, App.ui); } catch (RuntimeException e) { return false; }
        list.add(k);
        cbs.add(cb);
        return true;
    }

    // ---- sin el permiso de ver la música ----
    private android.media.browse.MediaBrowser eye;
    private MediaController eyeing;
    private String eyeFor = "";
    private long eyeAt;

    /**
     * Sin ese permiso aún se le puede preguntar a la propia app, como hace Android Auto. Morphe 2.4 y otras contestan;
     * las que no, dicen que no enseguida y todo sigue como estaba.
     */
    public void peek(final String pkg) {
        if (allowed(c) || of(pkg) != null) return;
        long now = SystemClock.elapsedRealtime();
        if (eyeFor.equals(pkg) && now - eyeAt < 30000) return;
        blink();
        ComponentName s = YtPlay.service(c, pkg);
        if (s == null) return;
        eyeFor = pkg;
        eyeAt = now;
        final android.media.browse.MediaBrowser[] me = new android.media.browse.MediaBrowser[1];
        try {
            me[0] = eye = new android.media.browse.MediaBrowser(c, s, new android.media.browse.MediaBrowser.ConnectionCallback() {
                @Override public void onConnected() {
                    if (me[0] != eye) return;
                    try {
                        MediaController k = new MediaController(c, me[0].getSessionToken());
                        if (watch(k)) eyeing = k;
                    } catch (RuntimeException e) { blink(); }
                    publish();
                }
                @Override public void onConnectionFailed() { if (me[0] == eye) eye = null; }
            }, null);
            eye.connect();
        } catch (RuntimeException e) { eye = null; }
    }

    private void blink() {
        android.media.browse.MediaBrowser b = eye;
        MediaController k = eyeing;
        eye = null;
        eyeing = null;
        int i = k == null ? -1 : list.indexOf(k);
        if (i >= 0) { try { k.unregisterCallback(cbs.get(i)); } catch (RuntimeException e) { /* sesión muerta */ } list.remove(i); cbs.remove(i); }
        if (b != null) try { b.disconnect(); } catch (RuntimeException e) { /* ya estaba suelto */ }
    }

    // ---- canciones de lo que suena ----
    private List<MediaSession.QueueItem> songs;
    private MediaController songsOf;
    public int queued;                      // cambia cuando la app cambia su cola

    /** Cola que publica la app que suena; vacía si no la enseña. */
    public List<MediaSession.QueueItem> songs() {
        if (ownLast || cur == null) return new ArrayList<MediaSession.QueueItem>();
        if (songsOf != cur) {
            songsOf = cur;
            try { songs = cur.getQueue(); } catch (RuntimeException e) { songs = null; }
        }
        return songs == null ? new ArrayList<MediaSession.QueueItem>() : songs;
    }

    public CharSequence songsTitle() {
        try { return ownLast || cur == null ? null : cur.getQueueTitle(); } catch (RuntimeException e) { return null; }
    }

    /** Identificador de la que suena dentro de la cola, o -1. */
    public long songNow() {
        PlaybackState s = ownLast || cur == null ? null : cur.getPlaybackState();
        return s == null ? -1 : s.getActiveQueueItemId();
    }

    // ---- aleatorio ----
    private static final String MODE = "android.support.v4.media.session.action.SET_SHUFFLE_MODE", MODE_ARG = "android.support.v4.media.session.action.ARGUMENT_SHUFFLE_MODE";
    private String mixPkg = "";
    private boolean mixOn;

    /** Botón de aleatorio que la propia app ofrece a los coches, o null. */
    private static PlaybackState.CustomAction mixer(MediaController k) {
        PlaybackState s = k.getPlaybackState();
        if (s != null && s.getCustomActions() != null) for (PlaybackState.CustomAction a : s.getCustomActions()) {
            String t = (a.getAction() + " " + a.getName()).toLowerCase(java.util.Locale.ROOT);
            if (t.contains("shuffle") || t.contains("aleator")) return a;
        }
        return null;
    }

    /** Android no dice si otra app va en aleatorio: se recuerda lo último que se le pidió desde aquí. */
    public void mix() {
        if (ownLast) { own.mix(!own.mixed()); publish(); return; }
        if (cur == null) return;
        boolean on = !(mixPkg.equals(cur.getPackageName()) && mixOn);
        PlaybackState.CustomAction a = Apps.isYtm(cur.getPackageName()) ? null : mixer(cur);
        if (a != null) cur.getTransportControls().sendCustomAction(a, null);
        else {
            android.os.Bundle b = new android.os.Bundle();
            b.putInt(MODE_ARG, on ? 1 : 0);
            cur.getTransportControls().sendCustomAction(MODE, b);
        }
        mixPkg = cur.getPackageName();
        mixOn = on;
        publish();
    }

    /** {título, artista} de la siguiente, o null si la app no lo dice. */
    public String[] after() {
        if (ownLast) { Player.Track t = own.after(); return t == null ? null : new String[]{t.title, t.artist}; }
        List<MediaSession.QueueItem> l = songs();
        long now = songNow();
        for (int i = 0; i + 1 < l.size(); i++) if (l.get(i).getQueueId() == now) {
            android.media.MediaDescription d = l.get(i + 1).getDescription();
            return d == null || d.getTitle() == null ? null : new String[]{d.getTitle().toString(), d.getSubtitle() == null ? "" : d.getSubtitle().toString()};
        }
        return null;
    }

    public void jump(long id) { if (!ownLast && cur != null) cur.getTransportControls().skipToQueueItem(id); }

    public MediaController of(String pkg) {
        for (MediaController k : list) if (k.getPackageName().equals(pkg)) return k;
        return null;
    }

    /**
     * En muchas pantallas la música del móvil tiene sesión pero nunca se marca como activa, y Android no la lista.
     * Se le pide directamente al servicio de Bluetooth.
     */
    private android.media.browse.MediaBrowser browser;
    private MediaController bt;
    private MediaController.Callback btCb;

    public void phoneOn() {
        if (browser != null) return;
        ComponentName s = null;
        for (ResolveInfo r : c.getPackageManager().queryIntentServices(new Intent("android.media.browse.MediaBrowserService"), 0))
            if (r.serviceInfo.packageName.contains("bluetooth")) s = new ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
        if (s == null) return;
        try {
            browser = new android.media.browse.MediaBrowser(c, s, new android.media.browse.MediaBrowser.ConnectionCallback() {
                @Override public void onConnected() {
                    try {
                        bt = new MediaController(c, browser.getSessionToken());
                        btCb = new MediaController.Callback() {
                            @Override public void onPlaybackStateChanged(PlaybackState p) { publish(); }
                            @Override public void onMetadataChanged(MediaMetadata d) { publish(); }
                            @Override public void onSessionDestroyed() { phoneOff(); }
                        };
                        bt.registerCallback(btCb, App.ui);
                        merge();
                        publish();
                    } catch (RuntimeException e) { phoneOff(); }
                }
                @Override public void onConnectionSuspended() { phoneOff(); }
                @Override public void onConnectionFailed() { browser = null; }
            }, null);
            browser.connect();
        } catch (RuntimeException e) { browser = null; }
    }

    public void phoneOff() {
        if (bt != null) { try { bt.unregisterCallback(btCb); } catch (RuntimeException e) { /* sesión muerta */ } int i = list.indexOf(bt); if (i >= 0) { list.remove(i); cbs.remove(i); } bt = null; }
        if (browser != null) { try { browser.disconnect(); } catch (RuntimeException e) { /* nada */ } browser = null; }
        publish();
    }

    private void merge() {
        if (bt == null) return;
        for (MediaController k : list) if (k.getPackageName().contains("bluetooth")) return;
        list.add(bt);
        cbs.add(btCb);
    }

    public MediaController phone() {
        for (MediaController k : list) if (k.getPackageName().contains("bluetooth") || k.getPackageName().contains(".bt")) return k;
        return null;
    }

    public static boolean isPlaying(MediaController k) {
        if (k == null) return false;
        PlaybackState s = k.getPlaybackState();
        return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
    }

    public boolean anyPlaying() {
        if (own.playing || own.busy) return true;
        for (MediaController k : list) if (isPlaying(k)) return true;
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        return am.isMusicActive();
    }

    private MediaController pickCurrent() {
        // Mientras la antena la lleva Ralentí, la sesión del programa de fábrica es la misma radio, no otra app.
        for (MediaController k : list) if (isPlaying(k) && !same(k)) return k;
        if (cur != null) for (MediaController k : list) if (k.getPackageName().equals(cur.getPackageName())) return k;
        for (MediaController k : list) if (k.getMetadata() != null && !same(k)) return k;
        return null;
    }

    private boolean same(MediaController k) { return own.mode == Player.FM && Fm.maker(k.getPackageName()); }

    /** Vuelca al modelo lo que está sonando. */
    public void publish() {
        cur = pickCurrent();
        boolean ext = isPlaying(cur);
        // Otra app ha empezado a sonar por su cuenta: la FM ya no se oye. Al principio se deja un margen a que la otra pare.
        if (ext && own.mode == Player.FM && own.fm.on && SystemClock.elapsedRealtime() - own.fm.since > 5000) { own.fm.lost(); return; }
        if (own.mode == Player.NONE) ownLast = false;
        else if (own.playing || own.busy) ownLast = true;
        else if (ext) ownLast = false;
        m.live = false;
        m.mixable = ownLast ? own.mode == Player.LOCAL : cur != null && (Apps.isYtm(cur.getPackageName()) || mixer(cur) != null);
        m.mixed = ownLast ? own.mixed() : cur != null && mixOn && mixPkg.equals(cur.getPackageName());
        m.listed = ownLast ? own.mode == Player.LOCAL : cur != null && (Apps.isYtm(cur.getPackageName()) || !songs().isEmpty());
        m.fm = ownLast && own.mode == Player.FM ? own.fm.khz : 0;
        m.fmFav = m.fm > 0 && own.fm.isFav(m.fm);
        m.fmFound = own.fm.scanning ? own.fm.found : -1;
        if (ownLast) {
            boolean fm = own.mode == Player.FM, radio = own.mode == Player.RADIO || fm;
            m.active = true;
            m.title = own.title;
            m.artist = own.artist;
            m.playing = own.playing;
            m.busy = own.busy && !own.playing;
            m.stuck = own.stuck();
            m.live = radio;
            m.dur = own.dur;
            m.canSeek = !radio;
            m.pos = own.position();
            m.posAt = SystemClock.elapsedRealtime();
            m.srcName = fm ? "Radio FM" : radio ? "Radio" : "Mi música";
            m.srcIcon = null;
            iconPkg = "";
            m.srcGlyph = radio ? Icons.RADIO : Icons.FOLDER;
            art(own.art, radio ? "r" + own.title : "l" + own.url, radio ? own.title : own.artist + own.title);
            source(fm ? "fm" : radio ? "radio" : "local", own.playing);
        } else if (cur != null) {
            MediaMetadata d = cur.getMetadata();
            PlaybackState s = cur.getPlaybackState();
            String pkg = cur.getPackageName();
            boolean phone = cur == phone();
            CharSequence t = d == null ? null : d.getText(MediaMetadata.METADATA_KEY_TITLE);
            CharSequence a = d == null ? null : d.getText(MediaMetadata.METADATA_KEY_ARTIST);
            if (d != null && (t == null || t.length() == 0)) t = d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            if (d != null && (a == null || a.length() == 0)) a = d.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            m.active = t != null && t.length() > 0 || ext;
            m.title = t == null ? "" : t.toString();
            m.artist = a == null ? "" : a.toString();
            m.playing = s != null && s.getState() == PlaybackState.STATE_PLAYING;
            m.busy = s != null && (s.getState() == PlaybackState.STATE_BUFFERING || s.getState() == PlaybackState.STATE_CONNECTING);
            m.dur = d == null ? 0 : Math.max(0, d.getLong(MediaMetadata.METADATA_KEY_DURATION));
            m.pos = s == null ? 0 : Math.max(0, s.getPosition());
            m.posAt = s == null || s.getLastPositionUpdateTime() <= 0 ? SystemClock.elapsedRealtime() : s.getLastPositionUpdateTime();
            m.canSeek = s != null && (s.getActions() & PlaybackState.ACTION_SEEK_TO) != 0;
            m.srcGlyph = phone ? Icons.PHONE : Icons.MUSIC;
            if (!pkg.equals(iconPkg)) {
                iconPkg = pkg;
                m.srcName = phone ? "Móvil" : Apps.label(c, pkg);
                m.srcIcon = phone ? null : Apps.icon(c, pkg);
            }
            if (m.title.length() == 0) m.title = m.srcName;
            Bitmap b = d == null ? null : d.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (b == null && d != null) b = d.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (b == null && d != null) b = d.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            String k = pkg + m.title + "|" + m.artist;
            if (b == null && d != null) {
                String u = d.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
                if (u == null) u = d.getString(MediaMetadata.METADATA_KEY_ART_URI);
                if (u != null && !k.equals(artKey)) { art(null, k, k); fetch(u, k); }
                else if (u == null) art(null, k, k);
            } else art(b, k, k);
            source(phone ? "phone" : "app:" + pkg, m.playing);
        } else {
            m.active = m.playing = m.busy = false;
            art(null, "", "ralentí");
        }
        if (m.playing) m.note = "";
        out.onMusic();
    }

    private void source(String key, boolean playing) {
        if (!playing) return;
        srcKey = key;
        out.onSource(key);
    }

    private Bitmap lastRaw;

    private void art(Bitmap raw, String key, String tintName) {
        if (key.equals(artKey) && raw == lastRaw) return;
        // Al cambiar de canción algunas apps mandan primero el título y luego la carátula.
        artKey = key;
        lastRaw = raw;
        if (raw == null) { m.art = null; m.tint = Theme.tint(tintName); return; }
        try {
            int s = Math.min(raw.getWidth(), raw.getHeight());
            Bitmap b = raw;
            if (s > 460) b = Bitmap.createScaledBitmap(raw, raw.getWidth() * 440 / s, raw.getHeight() * 440 / s, true);
            Bitmap t = Bitmap.createScaledBitmap(b, 24, 24, true);
            int[] px = new int[576];
            t.getPixels(px, 0, 24, 0, 0, 24, 24);
            m.art = b;
            m.tint = Theme.tint(px);
        } catch (RuntimeException e) { m.art = null; m.tint = Theme.tint(tintName); }
        catch (OutOfMemoryError e) { m.art = null; m.tint = Theme.tint(tintName); }
    }

    private void fetch(final String uri, final String key) {
        App.io.execute(new Runnable() {
            public void run() {
                Bitmap b = null;
                try {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    if (uri.startsWith("http")) {
                        byte[] d = Http.get(uri, 9000);
                        o.inJustDecodeBounds = true;
                        BitmapFactory.decodeByteArray(d, 0, d.length, o);
                        o.inSampleSize = Math.max(1, Math.min(o.outWidth, o.outHeight) / 420);
                        o.inJustDecodeBounds = false;
                        b = BitmapFactory.decodeByteArray(d, 0, d.length, o);
                    } else {
                        InputStream in = c.getContentResolver().openInputStream(Uri.parse(uri));
                        o.inSampleSize = 1;
                        b = BitmapFactory.decodeStream(in, null, o);
                        if (in != null) in.close();
                    }
                } catch (Throwable e) { /* sin carátula */ }
                final Bitmap f = b;
                if (f != null) App.ui.post(new Runnable() { public void run() { if (key.equals(artKey)) { art(f, key, key); out.onMusic(); } } });
            }
        });
    }

    // ---- mandos ----
    public boolean ownActive() { return ownLast; }

    public String currentPkg() { return ownLast || cur == null ? null : cur.getPackageName(); }

    /** Devuelve false si no hay nada a lo que darle al play. */
    public boolean toggle() {
        if (ownLast) { own.toggle(); return true; }
        if (cur == null) {
            if (((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).isMusicActive()) { key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); return true; }
            return false;
        }
        if (isPlaying(cur)) cur.getTransportControls().pause(); else cur.getTransportControls().play();
        return true;
    }

    public void next() { if (cur != null) cur.getTransportControls().skipToNext(); else key(KeyEvent.KEYCODE_MEDIA_NEXT); }

    public void prev() { if (cur != null) cur.getTransportControls().skipToPrevious(); else key(KeyEvent.KEYCODE_MEDIA_PREVIOUS); }

    public void seek(long ms) {
        if (ownLast) own.seek(ms); else if (cur != null) cur.getTransportControls().seekTo(ms);
        m.pos = ms;
        m.posAt = SystemClock.elapsedRealtime();
    }

    public void key(int code) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    /** Pide a una app cerrada que siga con lo último que sonaba, sin abrir su pantalla. */
    public boolean wake(String pkg) {
        Intent q = new Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(pkg);
        List<ResolveInfo> l = c.getPackageManager().queryBroadcastReceivers(q, 0);
        if (l == null || l.isEmpty()) return false;
        for (int a : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            Intent i = new Intent(Intent.ACTION_MEDIA_BUTTON);
            i.setComponent(new ComponentName(pkg, l.get(0).activityInfo.name));
            i.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(a, KeyEvent.KEYCODE_MEDIA_PLAY));
            try { c.sendBroadcast(i); } catch (RuntimeException e) { return false; }
        }
        return true;
    }
}
