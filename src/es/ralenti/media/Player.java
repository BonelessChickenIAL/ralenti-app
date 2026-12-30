package es.ralenti.media;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import es.ralenti.App;
import es.ralenti.Prefs;

/** Reproductor propio: emisoras por internet, la antena FM y música guardada en el aparato, USB o tarjeta. */
public final class Player implements MediaPlayer.OnPreparedListener, MediaPlayer.OnErrorListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnInfoListener, AudioManager.OnAudioFocusChangeListener {
    public static final class Track {
        public String path, title, artist;
        public long dur;

        /** Carpeta en la que está, sin el punto de montaje: el USB puede cambiar de sitio de un arranque a otro. */
        public String dir() {
            int k = path.lastIndexOf('/');
            String d = k < 0 ? "" : path.substring(0, k);
            String in = d.replaceFirst("^/storage/emulated/[0-9]+|^/sdcard|^/storage/sdcard0", "");
            if (!in.equals(d)) return "i:" + in;
            return "u:" + d.replaceFirst("^/mnt/media_rw/[^/]+|^/storage/[^/]+|^/mnt/[^/]+", "");
        }
    }

    public static String dirName(String id) {
        if (id.length() <= 2) return id.startsWith("i") ? "Sueltas en la pantalla" : "Sueltas en el USB";
        return id.substring(id.lastIndexOf('/') + 1);
    }

    public interface Listener { void onPlayer(); }

    public static final int NONE = 0, LOCAL = 1, RADIO = 2, FM = 3;

    private final Context c;
    private final Prefs prefs;
    private final Listener out;
    private final AudioManager am;
    public final Fm fm;
    private MediaPlayer mp;
    private boolean prepared, wantPlay, focus, resumeOnFocus;
    private int gen, seekTo, retries;
    private MediaSession session;

    public int mode = NONE;
    public boolean playing, busy;
    public String title = "", artist = "", url = "";
    public Bitmap art;
    public long dur;
    public List<Track> queue = new ArrayList<Track>();
    private int[] order = new int[0];
    private int at;

    public Player(Context c, Prefs prefs, Listener out) {
        this.c = c;
        this.prefs = prefs;
        this.out = out;
        am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        fm = new Fm(c, prefs, new Fm.Listener() { public void onFm() { fmNow(); } });
    }

    // ---- antena FM: el sonido no pasa por aquí, solo se cuenta como lo que está sonando ----
    private void toFm() {
        drop();
        gen++;
        wantPlay = resumeOnFocus = false;
        if (focus) { am.abandonAudioFocus(this); focus = false; }     // si no, el programa de fábrica no puede tomar el altavoz
        mode = FM;
        url = "";
        art = null;
        dur = 0;
        seekTo = 0;
    }

    public void playFm(int khz) { toFm(); fm.play(khz); }

    public void scanFm() { toFm(); fm.scan(); }

    private void fmNow() {
        if (mode != FM) { out.onPlayer(); return; }
        playing = fm.on && !fm.busy;
        busy = fm.on && fm.busy;
        title = fm.khz > 0 ? fm.title() : "Radio FM";
        artist = fm.state == Fm.FAILED ? "No puedo manejar la antena" : fm.khz > 0 ? fm.info() : "";
        tell();
    }

    // ---- biblioteca ----
    public static List<Track> library(Context c) {
        List<Track> l = new ArrayList<Track>();
        if (Build.VERSION.SDK_INT >= 23 && c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) return l;
        Cursor q = null;
        try {
            q = c.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION},
                    MediaStore.Audio.Media.DURATION + " > 45000", null, MediaStore.Audio.Media.DATA);
            while (q != null && q.moveToNext()) {
                Track t = new Track();
                t.path = q.getString(0);
                if (t.path == null) continue;
                t.title = q.getString(1) == null ? "" : q.getString(1);
                t.artist = q.getString(2) == null || q.getString(2).startsWith("<") ? "" : q.getString(2);
                t.dur = q.getLong(3);
                l.add(t);
            }
        } catch (RuntimeException e) { /* tarjeta quitada a medias */ }
        finally { if (q != null) q.close(); }
        return l;
    }

    /** start < 0: seguir donde se quedó. */
    public void playLocal(List<Track> l, int start, boolean shuffle) {
        if (l.isEmpty()) return;
        queue = l;
        mode = LOCAL;
        seekTo = 0;
        order = new int[l.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        at = Math.max(0, start);
        if (start < 0) {
            shuffle = prefs.b("shuffle", false);
            String p = prefs.s("track", "");
            boolean found = false;
            for (int i = 0; i < l.size(); i++) if (l.get(i).path.equals(p)) { at = i; seekTo = prefs.i("trackPos", 0); found = true; }
            if (!found) start = 0;           // en otra carpeta: empieza de cero, y en aleatorio por cualquiera
        }
        prefs.set("shuffle", shuffle);
        if (shuffle) {
            int first = start < 0 || start > 0 ? at : new Random().nextInt(order.length);
            Random r = new Random();
            for (int i = order.length - 1; i > 0; i--) { int k = r.nextInt(i + 1), t = order[i]; order[i] = order[k]; order[k] = t; }
            for (int i = 0; i < order.length; i++) if (order[i] == first) { order[i] = order[0]; order[0] = first; break; }
            at = 0;
        }
        load();
    }

    public void playRadio(String name, String info, String stream) {
        mode = RADIO;
        url = stream;
        title = name;
        artist = info;
        art = null;
        dur = 0;
        seekTo = 0;
        retries = 0;
        open(stream);
    }

    private void load() {
        final Track t = queue.get(order[at]);
        title = t.title;
        artist = t.artist;
        dur = t.dur;
        art = null;
        url = t.path;
        prefs.set("track", t.path);
        open(t.path);
        final int g = gen;
        App.io.execute(new Runnable() {
            public void run() {
                Bitmap b = null;
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try {
                    r.setDataSource(t.path);
                    byte[] d = r.getEmbeddedPicture();
                    if (d != null) {
                        BitmapFactory.Options o = new BitmapFactory.Options();
                        o.inJustDecodeBounds = true;
                        BitmapFactory.decodeByteArray(d, 0, d.length, o);
                        o.inSampleSize = Math.max(1, Math.min(o.outWidth, o.outHeight) / 420);
                        o.inJustDecodeBounds = false;
                        b = BitmapFactory.decodeByteArray(d, 0, d.length, o);
                    }
                } catch (Throwable e) { /* sin carátula */ }
                finally { try { r.release(); } catch (Exception e) { /* nada */ } }
                final Bitmap f = b;
                App.ui.post(new Runnable() { public void run() { if (g == gen && f != null) { art = f; tell(); } } });
            }
        });
    }

    private void open(String src) {
        if (fm.on || fm.busy) fm.yield();
        drop();
        gen++;
        wantPlay = true;
        busy = true;
        if (!takeFocus()) { busy = false; wantPlay = false; tell(); return; }
        mp = new MediaPlayer();
        try {
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setWakeMode(c, PowerManager.PARTIAL_WAKE_LOCK);
            mp.setOnPreparedListener(this);
            mp.setOnErrorListener(this);
            mp.setOnCompletionListener(this);
            mp.setOnInfoListener(this);
            if (mode == RADIO) mp.setDataSource(c, Uri.parse(src)); else mp.setDataSource(src);
            mp.prepareAsync();
            // Hay emisoras que aceptan la conexión y luego no mandan nada: a los 15 s cuenta como fallo.
            if (mode == RADIO) {
                final MediaPlayer now = mp;
                App.ui.postDelayed(new Runnable() { public void run() { if (now == mp && !prepared) onError(now, 0, 0); } }, 15000);
            }
        } catch (Exception e) { onError(mp, 0, 0); return; }
        tell();
    }

    private void drop() {
        prepared = playing = busy = false;
        if (mp != null) {
            try { mp.setOnErrorListener(null); mp.setOnCompletionListener(null); mp.setOnPreparedListener(null); mp.reset(); mp.release(); }
            catch (RuntimeException e) { /* ya estaba suelto */ }
            mp = null;
        }
    }

    // ---- mandos ----
    public void toggle() { if (playing || busy) pause(); else play(); }

    public void play() {
        if (mode == NONE) return;
        if (mode == FM) { fm.play(fm.khz); return; }
        wantPlay = true;
        if (mode == RADIO) { retries = 0; open(url); return; }       // el directo se retoma en directo
        if (mp == null || !prepared) { if (!busy) load(); return; }
        if (!takeFocus()) return;
        mp.start();
        playing = true;
        tell();
    }

    public void pause() {
        if (mode == FM) { fm.pause(); return; }
        wantPlay = false;
        resumeOnFocus = false;
        if (mode == RADIO) drop();
        else if (mp != null && prepared) { try { mp.pause(); } catch (RuntimeException e) { /* nada */ } savePos(); }
        playing = busy = false;
        tell();
    }

    public void stop() {
        if (mode == FM) fm.pause();
        savePos();
        drop();
        wantPlay = false;
        mode = NONE;
        if (focus) { am.abandonAudioFocus(this); focus = false; }
        tell();
    }

    public void next() { if (mode == LOCAL && order.length > 0) { at = (at + 1) % order.length; seekTo = 0; load(); } }

    public boolean mixed() { return prefs.b("shuffle", false); }

    /** Cambia el orden de lo que queda sin cortar lo que suena. */
    public void mix(boolean on) {
        if (mode != LOCAL || order.length == 0) return;
        prefs.set("shuffle", on);
        int now = order[at];
        for (int i = 0; i < order.length; i++) order[i] = i;
        at = now;
        if (!on) return;
        Random r = new Random();
        for (int i = order.length - 1; i > 0; i--) { int k = r.nextInt(i + 1), t = order[i]; order[i] = order[k]; order[k] = t; }
        for (int i = 0; i < order.length; i++) if (order[i] == now) { order[i] = order[0]; order[0] = now; break; }
        at = 0;
    }

    public Track after() { return mode == LOCAL && order.length > 1 ? queue.get(order[(at + 1) % order.length]) : null; }

    /** Canción de la cola que suena, y saltar a otra sin cambiar el orden. */
    public int track() { return mode == LOCAL && at < order.length ? order[at] : -1; }

    public void jump(int i) {
        for (int k = 0; k < order.length; k++) if (order[k] == i) { at = k; seekTo = 0; wantPlay = true; load(); return; }
    }

    public void prev() {
        if (mode != LOCAL || order.length == 0) return;
        if (position() > 5000) { seek(0); return; }
        at = (at + order.length - 1) % order.length;
        seekTo = 0;
        load();
    }

    public void seek(long ms) {
        if (mode == LOCAL && mp != null && prepared) { try { mp.seekTo((int) ms); } catch (RuntimeException e) { /* nada */ } tell(); }
    }

    public long position() {
        if (mode != LOCAL || mp == null || !prepared) return seekTo;
        try { return mp.getCurrentPosition(); } catch (RuntimeException e) { return 0; }
    }

    public void savePos() { if (mode == LOCAL && prepared) prefs.set("trackPos", (int) position()); }

    /** La emisora lleva varios intentos sin contestar. Se sigue probando, pero conviene decirlo. */
    public boolean stuck() { return mode == RADIO && busy && retries >= 3; }

    // ---- MediaPlayer ----
    @Override public void onPrepared(MediaPlayer m) {
        if (m != mp) return;
        prepared = true;
        busy = false;
        retries = 0;
        if (mode == LOCAL) {
            if (m.getDuration() > 0) dur = m.getDuration();
            if (seekTo > 0 && seekTo < dur - 3000) m.seekTo(seekTo);
            seekTo = 0;
        }
        if (wantPlay) { m.start(); playing = true; }
        tell();
    }

    @Override public boolean onError(MediaPlayer m, int what, int extra) {
        if (m != mp) return true;
        drop();
        if (!wantPlay) { tell(); return true; }
        if (mode == RADIO) {                        // túneles y arranques sin cobertura: seguir probando
            busy = true;
            final int g = gen;
            long wait = Math.min(15000, 2000L << Math.min(3, retries++));
            App.ui.postDelayed(new Runnable() { public void run() { if (g == gen && wantPlay && mode == RADIO) open(url); } }, wait);
        } else if (retries++ < Math.min(5, order.length)) {
            at = (at + 1) % order.length;
            seekTo = 0;
            load();
            return true;
        }
        tell();
        return true;
    }

    @Override public void onCompletion(MediaPlayer m) {
        if (m != mp) return;
        if (mode == RADIO) onError(m, 0, 0); else next();
    }

    @Override public boolean onInfo(MediaPlayer m, int what, int extra) {
        if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) { busy = true; tell(); }
        else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) { busy = false; tell(); }
        return false;
    }

    // ---- foco de audio: ceder el altavoz a llamadas y a otras apps ----
    private boolean takeFocus() {
        focus = am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        return focus;
    }

    @Override public void onAudioFocusChange(int f) {
        if (f == AudioManager.AUDIOFOCUS_GAIN) {
            focus = true;
            if (mp != null) try { mp.setVolume(1, 1); } catch (RuntimeException e) { /* nada */ }
            if (resumeOnFocus) { resumeOnFocus = false; play(); }
        } else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (mp != null) try { mp.setVolume(0.25f, 0.25f); } catch (RuntimeException e) { /* nada */ }
        } else {
            boolean was = playing || busy;
            pause();
            resumeOnFocus = was && f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT;
            if (f == AudioManager.AUDIOFOCUS_LOSS) focus = false;
        }
    }

    // ---- sesión: botones del volante y otras apps ----
    private void tell() {
        try { publish(); } catch (RuntimeException e) { /* la sesión es un extra */ }
        out.onPlayer();
    }

    private void publish() {
        if (mode == NONE) { if (session != null) session.setActive(false); return; }
        if (session == null) {
            session = new MediaSession(c, "Ralenti");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { Player.this.play(); }
                @Override public void onPause() { Player.this.pause(); }
                @Override public void onStop() { Player.this.pause(); }
                @Override public void onSkipToNext() { App.ctl().next(); }
                @Override public void onSkipToPrevious() { App.ctl().prev(); }
                @Override public void onSeekTo(long p) { Player.this.seek(p); }
            }, App.ui);
        }
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist).putLong(MediaMetadata.METADATA_KEY_DURATION, dur).build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(playing ? PlaybackState.STATE_PLAYING : busy ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_PAUSED,
                        position(), 1, SystemClock.elapsedRealtime()).build());
        session.setActive(true);
    }
}
