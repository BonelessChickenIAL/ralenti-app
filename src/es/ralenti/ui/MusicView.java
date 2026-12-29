package es.ralenti.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;

import java.util.List;
import java.util.Locale;

/** Panel de música. Toma el color de la carátula que esté sonando. */
public final class MusicView extends Pane {
    private static final int W = 0xFFFFFFFF, SOFT = 0xFFC9D2D6;
    private int shown = Theme.tint("ralentí");
    private LinearGradient fade;
    private int fadeColor;
    private float fadeY, fadeH, barX, barW, barY;
    private boolean seeking, touching, dialing;
    private float downX, dialX, dialY, dialW, dialH;
    private int dialFrom, dialAt;
    private float seekAt;

    public MusicView(Context c, Host h) { super(c, h); }

    @Override protected void paint(Canvas c) {
        Model m = host.model();
        if (shown != m.tint) {
            shown = Theme.mix(shown, m.tint, 0.25f);
            int d = Math.abs((shown >> 16 & 255) - (m.tint >> 16 & 255)) + Math.abs((shown >> 8 & 255) - (m.tint >> 8 & 255)) + Math.abs((shown & 255) - (m.tint & 255));
            if (d < 8) shown = m.tint; else postInvalidateDelayed(40);
        }
        c.drawColor(shown);
        if (m.musicMode == Model.LIST) list(c, m); else if (w > h * 1.05f && h < 440) wide(c, m); else tall(c, m);
        if (m.playing && m.dur > 0 && m.musicMode == Model.NOW) postInvalidateDelayed(1000);
    }

    private long position(Model m) {
        long p = m.pos + (m.playing ? SystemClock.elapsedRealtime() - m.posAt : 0);
        return Math.max(0, m.dur > 0 ? Math.min(p, m.dur) : p);
    }

    // ---- sonando ----
    private void tall(Canvas c, Model m) {
        // Con el panel ancho la carátula va de fondo, entera, y se funde hacia abajo; si es estrecho, arriba y cuadrada.
        boolean full = w > h - 252 + 60;
        float art = full ? h - 238 : Math.min(w, h - 252);
        if (full && m.art != null) cover(c, m, 0, 0, w, h, 0.3f, 0.56f); else cover(c, m, 0, 0, w, art, 0.52f, 0.81f);
        songs(c, m, 0, 0, w, art);
        source(c, m, 14, 14, w - (m.fm > 0 || m.canTunes ? 84 : 28));
        if (m.fm > 0) star(c, m, w - 38, 38); else tunes(c, m, w - 38, 38);
        float y = art + 34;
        boolean idle = !m.active;
        boolean ask = idle && m.blind;
        String title = dialing ? dialed() : ask ? blind(m) : idle ? "Nada sonando" : m.title;
        // Con la música estrecha sobra alto: el título puede ocupar dos líneas.
        if (w < 300 && h - 172 - y > 60) y += wrap(c, title, 24, y, 25, true, W, LEFT, w - 48, 2) - 32;
        else text(c, title, 24, y, 27, true, W, LEFT, w - 48);
        String sub = dialing ? "Suelta para oírla" : m.note.length() > 0 ? m.note : ask ? "Toca aquí para ver título y carátula" : idle ? (m.srcName.length() > 0 ? "Toca play para seguir" : "Elige qué quieres escuchar") : m.artist;
        text(c, sub, 24, y + 29, 19, false, m.note.length() > 0 || ask ? 0xFFFFD08A : SOFT, LEFT, w - 48);
        if (ask) hit(A.ALLOW, null, 0, art - 10, w, 84);
        bar(c, m, 24, h - 146, w - 48);
        controls(c, m, w / 2, h - 58, Math.min(92, w / 2 - 38));
    }

    /** Sin el permiso para ver qué suena, la música va igual: que no parezca una avería. */
    private static String blind(Model m) { return m.sounding ? "Sonando en " + m.srcName : m.srcName; }

    private void wide(Canvas c, Model m) {
        // Panel bajo y ancho (pantalla en vertical): carátula cuadrada y entera a un lado.
        float sq = Math.min(h - 32, w * 0.42f), top = (h - sq) / 2, art = sq + 16;
        if (m.art != null) { dialW = 0; image(c, m.art, 16, top, sq, sq, 20); } else cover(c, m, 0, 0, art, h, 0.52f, 0.81f);
        songs(c, m, 16, top, sq, sq);
        float x = art + 28, ww = w - x - 24, y = Math.max(96, h * 0.36f);
        source(c, m, x - 10, 14, ww + (m.canTunes ? -46 : 10));
        star(c, m, art - 38, 38);
        tunes(c, m, w - 38, 38);
        boolean idle = !m.active;
        boolean ask = idle && m.blind;
        if (ask) hit(A.ALLOW, null, x - 10, y - 24, ww + 20, 80);
        text(c, dialing ? dialed() : ask ? blind(m) : idle ? "Nada sonando" : m.title, x, y + 14, 27, true, W, LEFT, ww);
        text(c, dialing ? "Suelta para oírla" : m.note.length() > 0 ? m.note : ask ? "Toca aquí para ver título y carátula" : idle ? "Toca play para seguir" : m.artist, x, y + 42, 19, false, ask ? 0xFFFFD08A : SOFT, LEFT, ww);
        bar(c, m, x, y + 66, ww);
        controls(c, m, x + ww / 2, h - 52, 88);
    }

    /** Guarda o quita la emisora que suena. */
    private void star(Canvas c, Model m, float x, float y) {
        if (m.fm == 0 || m.fmFound >= 0) return;
        dot(c, x, y, 24, isPressed(A.FM_STAR, null) ? 0xE6303A40 : 0xB3101619);
        if (m.fmFav) solid(c, Icons.STAR, x, y, 23, 0xFFFFC65C); else icon(c, Icons.STAR, x, y, 23, W);
        hit(A.FM_STAR, null, x - 34, y - 34, 68, 68);
    }

    /** Tocar la carátula enseña las canciones de la lista que suena. */
    private void songs(Canvas c, Model m, float x, float y, float ww, float hh) {
        if (!m.active || m.fm > 0) return;
        if (m.listed) hit(A.COVER, null, x, y, ww, hh);
        if (m.mixable) {
            float sx = x + 38, sy = y + hh - 40;
            dot(c, sx, sy, 24, isPressed(A.SHUFFLE, null) ? 0xE6303A40 : m.mixed ? W : 0xB3101619);
            icon(c, Icons.SHUFFLE, sx, sy, 22, m.mixed && !isPressed(A.SHUFFLE, null) ? 0xFF101619 : W);
            hit(A.SHUFFLE, null, x, y + hh - 78, 78, 78);
        }
        if (!m.listed) return;
        float cx = x + ww - 38, cy = y + hh - 40;
        dot(c, cx, cy, 24, isPressed(A.COVER, null) ? 0xE6303A40 : 0xB3101619);
        icon(c, Icons.LIST, cx, cy, 23, W);
        if (m.after.length() == 0) return;
        // La siguiente, al mantener pulsada la carátula. Tocarla pasa a ella.
        float top = y + Math.max(80, hh / 2 - 48);
        box(c, x + 14, top, ww - 28, 96, 20, 0xF0101619);
        text(c, "A continuación", x + 32, top + 28, 15, true, 0xFFFFD08A, LEFT, ww - 64);
        text(c, m.after, x + 32, top + 55, 21, true, W, LEFT, ww - 64);
        text(c, m.afterBy, x + 32, top + 79, 16, false, SOFT, LEFT, ww - 64);
        hit(A.NEXT, null, x + 14, top, ww - 28, 96);
    }

    /** Buscar canciones y listas sin salir de aquí. */
    private void tunes(Canvas c, Model m, float x, float y) {
        if (!m.canTunes) return;
        dot(c, x, y, 24, isPressed(A.TUNES, null) ? 0xE6303A40 : 0xB3101619);
        icon(c, Icons.SEARCH, x, y, 23, W);
        hit(A.TUNES, null, x - 34, y - 34, 68, 68);
    }

    /** El fundido empieza en la fracción a del alto y ya casi tapa en b. */
    private void cover(Canvas c, Model m, float x, float y, float ww, float hh, float a, float b) {
        dialW = 0;
        c.save();
        c.clipRect(x, y, x + ww, y + hh);
        if (m.art != null) image(c, m.art, x, y, ww, hh, 0);
        else if (m.fm > 0) tuner(c, m, x, y, ww, hh);
        else dial(c, m, x, y, ww, hh);
        c.restore();
        if (fade == null || fadeColor != shown || fadeY != y || fadeH != hh) {
            fade = new LinearGradient(0, y + hh * a, 0, y + hh, new int[]{shown & 0xFFFFFF, Theme.alpha(shown, 0.66f), shown}, new float[]{0, (b - a) / (1 - a), 1}, Shader.TileMode.CLAMP);
            fadeColor = shown;
            fadeY = y;
            fadeH = hh;
        }
        p.setColor(0xFF000000);
        p.setShader(fade);
        r.set(x, y + hh * a, x + ww, y + hh + 1);
        c.drawRect(r, p);
        p.setShader(null);
    }

    private String dialed() { return dialAt / 1000 + "," + dialAt % 1000 / 100 + " MHz"; }

    private static final float PX = 62;      // ancho de 1 MHz en el dial

    /** Con la antena puesta el dial es de verdad: la aguja no se mueve y la escala corre por debajo, como el dedo. */
    private void tuner(Canvas c, Model m, float x, float y, float ww, float hh) {
        dialX = x; dialY = y; dialW = ww; dialH = hh;
        box(c, x, y, ww, hh, 0, Theme.mix(shown, W, 0.05f));
        int f = dialing ? dialAt : m.fm;
        float cx = x + ww / 2, mid = y + Math.max(hh * 0.5f, Math.min(122, hh - 66)), top = Math.max(mid - 58, y + 70);
        for (int k = 87400; k <= 108000; k += 200) {
            float q = cx + (k - f) / 1000f * PX;
            if (q < x - 20 || q > x + ww + 20) continue;
            boolean big = k % 1000 == 0;
            float a = Math.max(0.12f, 0.72f - Math.abs(q - cx) / ww * 1.2f);
            sp.setStrokeWidth(2);
            sp.setColor(Theme.alpha(W, big ? a : a * 0.6f));
            c.drawLine(q, mid - (big ? 28 : 14), q, mid + (big ? 28 : 14), sp);
            if (big) text(c, String.valueOf(k / 1000), q, mid + 54, 16, false, Theme.alpha(W, a), CENTER, 60);
        }
        for (int k : m.fmDots) {
            float q = cx + (k - f) / 1000f * PX;
            if (q > x - 6 && q < x + ww + 6) dot(c, q, Math.max(mid - 42, y + 74), 3.5f, 0xFFFFC65C);
        }
        sp.setStrokeWidth(3.5f);
        sp.setColor(0xFFFF6B4A);
        c.drawLine(cx, top, cx, mid + 34, sp);
    }

    /** Sin carátula: el dial de una radio antigua, con la aguja en un punto propio de cada nombre. */
    private void dial(Canvas c, Model m, float x, float y, float ww, float hh) {
        box(c, x, y, ww, hh, 0, Theme.mix(shown, W, 0.05f));
        String key = m.live ? m.title : m.srcName;
        int k = key.hashCode() * 0x9E3779B9;
        float at = 0.2f + ((k >>> 9) % 1000) / 1000f * 0.6f, mid = y + hh * 0.5f;
        sp.setStrokeWidth(2);
        int n = (int) (ww / 11);
        for (int i = 1; i < n; i++) {
            float q = x + i * ww / n, dist = Math.abs(q - (x + at * ww)) / ww;
            float len = i % 5 == 0 ? 30 : 16;
            sp.setColor(Theme.alpha(W, Math.max(0.12f, 0.62f - dist * 1.5f)));
            c.drawLine(q, mid - len, q, mid + len, sp);
        }
        sp.setStrokeWidth(3.5f);
        sp.setColor(0xFFFF6B4A);
        c.drawLine(x + at * ww, mid - 62, x + at * ww, mid + 62, sp);
    }

    private void source(Canvas c, Model m, float x, float y, float max) {
        String s = m.srcName.length() > 0 ? m.srcName : "Música";
        if (m.fm > 0 && measure(s, 18, true) > max - 102) s = "FM";
        float tw = Math.min(measure(s, 18, true), max - 102);
        box(c, x, y, tw + 88, 48, 24, isPressed(A.SOURCES, null) ? 0xE6303A40 : 0xB3101619);
        if (m.srcIcon != null) image(c, m.srcIcon, x + 12, y + 11, 26, 26, 6); else icon(c, m.srcGlyph, x + 25, y + 24, 22, W);
        text(c, s, x + 48, y + 30.5f, 18, true, W, LEFT, tw + 1);
        icon(c, Icons.DOWN, x + tw + 66, y + 25, 20, SOFT);
        hit(A.SOURCES, null, x - 8, y - 8, tw + 110, 66);
    }

    private void bar(Canvas c, Model m, float x, float y, float ww) {
        barW = 0;
        if (!m.active) return;
        if (m.fm > 0) {
            dot(c, x + 6, y, 5, m.playing ? 0xFFFF6B4A : SOFT);
            text(c, m.fmFound >= 0 ? "Buscando · " + m.fmFound + (m.fmFound == 1 ? " emisora" : " emisoras") : m.busy ? "Sintonizando…" : m.playing ? "En directo" : "En pausa", x + 20, y + 6, 17, false, SOFT, LEFT, ww - 20);
            return;
        }
        if (m.live) {
            if (m.busy && m.stuck && !m.net && m.fmHere) {
                box(c, x, y - 22, ww, 44, 22, isPressed(A.FM_INSTEAD, null) ? 0x4DFFFFFF : 0x26FFFFFF);
                icon(c, Icons.RADIO, x + 24, y, 21, 0xFFFFD08A);
                text(c, "Sin internet · Poner la FM", x + 44, y + 6, 17, true, 0xFFFFD08A, LEFT, ww - 56);
                hit(A.FM_INSTEAD, null, x, y - 28, ww, 56);
                return;
            }
            dot(c, x + 6, y, 5, m.playing ? 0xFFFF6B4A : SOFT);
            boolean bad = m.busy && m.stuck;
            text(c, bad ? m.net ? "No responde. Prueba otra" : "Sin internet. Reintentando" : m.busy ? "Conectando…" : m.playing ? "En directo" : "En pausa", x + 20, y + 6, 17, false, bad ? 0xFFFFD08A : SOFT, LEFT, ww - 20);
            return;
        }
        if (m.dur <= 0) return;
        long pos = seeking ? (long) (seekAt * m.dur) : position(m);
        float f = pos / (float) m.dur;
        box(c, x, y - 2.5f, ww, 5, 2.5f, 0x40FFFFFF);
        box(c, x, y - 2.5f, Math.max(5, ww * f), 5, 2.5f, W);
        if (m.canSeek) dot(c, x + ww * f, y, seeking ? 11 : 7, W);
        text(c, time(pos), x, y + 24, 15.5f, false, SOFT, LEFT, 90);
        text(c, time(m.dur), x + ww, y + 24, 15.5f, false, SOFT, RIGHT, 90);
        barX = x;
        barW = m.canSeek ? ww : 0;
        barY = y;
    }

    private static String time(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    private void controls(Canvas c, Model m, float cx, float cy, float gap) {
        boolean pr = isPressed(A.PLAY, null);
        dot(c, cx, cy, pr ? 39 : 42, W);
        if (m.busy) {
            for (int i = -1; i <= 1; i++) dot(c, cx + i * 14, cy, 4.2f, shown);
        } else if (m.playing || !m.active && m.blind && m.sounding) solid(c, Icons.PAUSE, cx, cy, 32, shown); else solid(c, Icons.PLAY, cx + 2, cy, 32, shown);
        hit(A.PLAY, null, cx - 48, cy - 48, 96, 96);
        skip(c, A.PREV, Icons.PREV, cx - gap, cy);
        skip(c, A.NEXT, Icons.NEXT, cx + gap, cy);
    }

    private void skip(Canvas c, int id, int ic, float x, float y) {
        if (isPressed(id, null)) dot(c, x, y, 34, 0x26FFFFFF);
        solid(c, ic, x, y, 30, W);
        hit(id, null, x - 42, y - 44, 84, 88);
    }

    // ---- listas: fuentes, emisoras, canciones ----
    private void list(Canvas c, Model m) {
        List<Row> rows = m.musicRows;
        float rh = 72, top = 76;
        beginScroll(c, top, h, rows.size() * rh + 12);
        for (int i = 0; i < rows.size(); i++) {
            float y = top + i * rh - scroll;
            if (y > h || y + rh < top) continue;
            row(c, rows.get(i), y, rh);
        }
        endScroll(c);
        if (isPressed(A.MUSIC_BACK, null)) dot(c, 38, 38, 28, 0x26FFFFFF);
        icon(c, Icons.BACK, 38, 38, 28, W);
        text(c, m.musicTitle, 76, 47, 25, true, W, LEFT, w - 90);
        hit(A.MUSIC_BACK, null, 0, 0, w, 74);
    }

    /** Deja a la vista la fila i, con una por encima. */
    public void show(int i) { resetScroll(); scroll = Math.max(0, (i - 1) * 72); }

    private void row(Canvas c, Row q, float y, float rh) {
        if (q.type == Row.HEADER) { text(c, q.title, 24, y + rh - 14, 17, true, SOFT, LEFT, w - 40); return; }
        if (q.type == Row.NOTE) { wrap(c, q.title, 24, y + 28, 18, false, SOFT, LEFT, w - 48, 4); return; }
        if (isPressed(A.MUSIC_ROW, q)) box(c, 8, y + 2, w - 16, rh - 4, 18, 0x1FFFFFFF);
        else if (q.on && q.side != Icons.STAR) box(c, 8, y + 2, w - 16, rh - 4, 18, 0x14FFFFFF);
        float x = 24;
        Bitmap b = q.bmp != null ? q.bmp : q.thumb.length() > 0 ? host.model().thumbs.get(q.thumb) : null;
        if (b != null) { image(c, b, x, y + rh / 2 - 21, 42, 42, 10); x += 58; }
        else if (q.icon >= 0) { dot(c, x + 21, y + rh / 2, 21, 0x24FFFFFF); icon(c, q.icon, x + 21, y + rh / 2, 23, W); x += 58; }
        float max = w - x - (q.side >= 0 ? 66 : 20);
        boolean two = q.sub.length() > 0;
        text(c, q.title, x, y + rh / 2 + (two ? -3 : 7), 20, true, W, LEFT, max);
        if (two) text(c, q.sub, x, y + rh / 2 + 20, 16, false, SOFT, LEFT, max);
        hit(A.MUSIC_ROW, q, 0, y, w, rh);
        if (q.side >= 0) {
            boolean star = q.side == Icons.STAR;
            if (isPressed(A.MUSIC_SIDE, q)) dot(c, w - 38, y + rh / 2, 26, 0x26FFFFFF);
            if (star && q.on) solid(c, q.side, w - 38, y + rh / 2, 23, 0xFFFFC65C); else icon(c, q.side, w - 38, y + rh / 2, 23, SOFT);
            hit(A.MUSIC_SIDE, q, w - 72, y, 72, rh);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX() / u, y = e.getY() / u;
        Model m = host.model();
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            touching = m.musicMode == Model.NOW && m.fm > 0 && m.fmFound < 0 && dialW > 0 && x > dialX && x < dialX + dialW && y > dialY + 78 && y < dialY + dialH;
            dialing = false;
            downX = x;
            dialFrom = m.fm;
        } else if (touching && !dialing && a == MotionEvent.ACTION_MOVE && Math.abs(x - downX) > 9) {
            dialing = true;
            downX = x;
        }
        if (dialing) {
            dialAt = Math.max(87500, Math.min(108000, Math.round((dialFrom - (x - downX) / PX * 1000) / 100f) * 100));
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                dialing = touching = false;
                if (a == MotionEvent.ACTION_UP && dialAt != m.fm) { m.fm = dialAt; tap(A.FM_TUNE, dialAt); }
            }
            invalidate();
            return true;
        }
        if (a == MotionEvent.ACTION_DOWN && m.musicMode == Model.NOW && barW > 0 && Math.abs(y - barY) < 22 && x > barX - 16 && x < barX + barW + 16) seeking = true;
        if (seeking) {
            seekAt = Math.max(0, Math.min(1, (x - barX) / barW));
            if (a == MotionEvent.ACTION_UP) { seeking = false; tap(A.SEEK, (long) (seekAt * m.dur)); }
            if (a == MotionEvent.ACTION_CANCEL) seeking = false;
            invalidate();
            return true;
        }
        boolean r = super.onTouchEvent(e);
        if (a == MotionEvent.ACTION_DOWN) { removeCallbacks(hold); if (pressed == A.COVER) postDelayed(hold, 500); }
        else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL || pressed != A.COVER) removeCallbacks(hold);
        return r;
    }

    private final Runnable hold = new Runnable() { public void run() {
        if (pressed != A.COVER) return;
        pressed = 0;                        // al soltar ya no abre la lista
        host.act(A.UP_NEXT, null);
        invalidate();
    } };
}
