package es.ralenti.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;

import java.util.List;

import es.ralenti.map.Place;
import es.ralenti.media.Ytm;

/** Lo que tapa el mapa cuando hace falta: buscador, apps, conexión y ajustes. */
public final class StageView extends Pane {
    private boolean digits;

    public StageView(Context c, Host h) { super(c, h); }

    @Override protected void paint(Canvas c) {
        Model m = host.model();
        c.drawColor(Theme.get().surface);
        if (m.stage == Model.SEARCH) search(c, m); else if (m.stage == Model.APPS) apps(c, m); else if (m.stage == Model.PAGE) page(c, m);
    }

    private void head(Canvas c, String title, boolean back) {
        Theme t = Theme.get();
        float x = 28;
        if (back) {
            if (isPressed(A.CLOSE, "back")) dot(c, 40, 44, 28, t.raised);
            icon(c, Icons.BACK, 40, 44, 28, t.text);
            x = 80;
        }
        text(c, title, x, 54, 29, true, t.text, LEFT, w - x - 90);
        if (back) hit(A.CLOSE, "back", 0, 0, w - 90, 84);
        round(c, A.CLOSE, null, Icons.X, w - 46, 44, 27, t.raised, t.text);
    }

    // ---- apps ----
    private void apps(Canvas c, Model m) {
        Theme t = Theme.get();
        head(c, "Aplicaciones", false);
        int cols = Math.max(4, (int) (w / 118));
        float cw = (w - 24) / cols, ch = 122, top = 84;
        int rows = (m.apps.size() + cols - 1) / cols;
        beginScroll(c, top, h, rows * ch + 16);
        for (int i = 0; i < m.apps.size(); i++) {
            float x = 12 + (i % cols) * cw, y = top + 6 + (i / cols) * ch - scroll;
            if (y > h || y + ch < top) continue;
            Row a = m.apps.get(i);
            if (isPressed(A.APP, a)) box(c, x + 4, y, cw - 8, ch - 6, 20, t.raised);
            if (a.bmp != null) image(c, a.bmp, x + cw / 2 - 31, y + 10, 62, 62, 16);
            text(c, a.title, x + cw / 2, y + 98, 16.5f, false, t.text, CENTER, cw - 10);
            hit(A.APP, a, x, y, cw, ch);
        }
        endScroll(c);
    }

    // ---- ajustes, teléfono, primera vez ----
    private float rowH(Row q) {
        if (q.type == Row.HEADER) return 54;
        if (q.type == Row.BIG) return 92;
        if (q.type == Row.NOTE) return wrap(null, q.title, 0, 0, 18.5f, false, 0, LEFT, w - 56, 8) + 20;
        if (q.type != Row.STEP) return 76;
        int n = 0;
        for (Row s : host.model().page) if (s.type == Row.STEP) n++;
        return n > 6 ? 61 : 72;         // la puesta a punto debe caber entera, con su botón
    }

    private void page(Canvas c, Model m) {
        List<Row> l = m.page;
        float tot = 16, top = 84;
        for (Row q : l) tot += rowH(q);
        beginScroll(c, top, h, tot);
        float y = top - scroll;
        for (int i = 0; i < l.size(); i++) {
            Row q = l.get(i);
            float rh = rowH(q);
            if (y < h && y + rh > top) row(c, q, y, rh);
            y += rh;
        }
        endScroll(c);
        head(c, m.pageTitle, m.pageBack);
    }

    private void row(Canvas c, Row q, float y, float rh) {
        Theme t = Theme.get();
        if (q.type == Row.HEADER) { text(c, q.title, 28, y + 36, 17, true, t.accent, LEFT, w - 56); return; }
        if (q.type == Row.NOTE) { wrap(c, q.title, 28, y + 26, 18.5f, false, q.on ? t.warn : t.dim, LEFT, w - 56, 8); return; }
        if (q.type == Row.BIG) { button(c, A.ROW, q, q.title, q.icon, 28, y + 10, w - 56, 70, q.on ? t.accent : t.raised, q.on ? t.onAccent : t.text); return; }
        if (isPressed(A.ROW, q)) box(c, 12, y + 2, w - 24, rh - 4, 20, t.raised);
        float x = 28, mid = y + rh / 2, right = w - 32;
        if (q.type == Row.STEP) {
            dot(c, x + 19, mid, 19, q.on ? Theme.alpha(t.good, 0.2f) : t.raised);
            icon(c, q.on ? Icons.CHECK : q.icon, x + 19, mid, 21, q.on ? t.good : t.text, 2.3f);
            x += 56;
        } else if (q.bmp != null) { image(c, q.bmp, x, mid - 20, 40, 40, 10); x += 58; }
        else if (q.icon >= 0) { icon(c, q.icon, x + 17, mid, 27, t.dim); x += 54; }
        if (q.type == Row.SWITCH) {
            box(c, right - 58, mid - 16, 58, 32, 16, q.on ? t.accent : t.line);
            dot(c, q.on ? right - 16 : right - 42, mid, 12, q.on ? t.onAccent : t.dim);
            right -= 76;
        } else if (q.side >= 0) { icon(c, q.side, right - 11, mid, 23, t.dim); right -= 40; }
        if (q.value.length() > 0) {
            float vw = text(c, q.value, right, mid + 6.5f, 18.5f, false, t.dim, RIGHT, (right - x) * 0.5f);
            right -= vw + 18;
        }
        boolean two = q.sub.length() > 0;
        text(c, q.title, x, mid + (two ? -3 : 7), 21, true, t.text, LEFT, right - x);
        if (two) text(c, q.sub, x, mid + 21, 17, false, t.dim, LEFT, right - x);
        hit(A.ROW, q, 0, y, w, rh);
        box(c, x, y + rh - 0.5f, w - x - 28, 1, 0, Theme.alpha(t.line, 0.7f));
    }

    // ---- buscador con teclado propio ----
    private static final String[][] KEYS = {{"1234567890", "qwertyuiop", "asdfghjklñ", "zxcvbnm"}};

    private void search(Canvas c, Model m) {
        Theme t = Theme.get();
        if (isPressed(A.CLOSE, null)) dot(c, 42, 44, 28, t.raised);
        icon(c, Icons.BACK, 42, 44, 28, t.text);
        hit(A.CLOSE, null, 0, 0, 80, 86);
        float fx = 82, fw = w - fx - 18;
        box(c, fx, 14, fw, 60, 30, t.raised);
        boolean empty = m.query.length() == 0;
        float max = fw - 60;
        String shown = m.query;
        while (measure(shown, 23, false) > max && shown.length() > 1) shown = shown.substring(1);
        float tw = text(c, empty ? m.tunes ? "Canción, artista o lista" : "Calle, sitio o ciudad" : shown, fx + 26, 52, 23, false, empty ? t.dim : t.text, LEFT, 0);
        if (!m.tunes || m.typing) box(c, fx + 26 + (empty ? -3 : tw + 3), 30, 2.5f, 28, 1, t.accent);
        if (m.tunes) {
            hit(A.TYPE, null, fx, 8, fw, 72);
            if (!empty) { icon(c, Icons.X, fx + fw - 32, 44, 22, t.dim); hit(A.WIPE, null, fx + fw - 64, 8, 64, 72); }
            kinds(c, m, 86);
            float end = m.typing ? h - kh() * 5 - 14 : h;
            if (m.typing && !m.hints.isEmpty()) hints(c, m, 138, end); else hits(c, m, 138, end);
            if (m.typing) keyboard(c, m, h - kh() * 5 - 10, kh());
            return;
        }

        float kh = kh(), kt = h - kh * 5 - 10;
        results(c, m, 84, kt - 4);
        keyboard(c, m, kt, kh);
    }

    private static float kh() { return 54; }

    // ---- buscador de música ----
    private static final String[] KINDS = {"Todo", "Canciones", "Listas", "Álbumes"};

    private void kinds(Canvas c, Model m, float y) {
        Theme t = Theme.get();
        float x = 18, cw = (w - 36 - 24) / 4;
        for (int i = 0; i < 4; i++) {
            boolean on = i == m.hitKind;
            box(c, x, y, cw, 44, 22, on ? t.accent : isPressed(A.HIT_KIND, i) ? t.line : t.raised);
            text(c, KINDS[i], x + cw / 2, y + 28.5f, 17.5f, true, on ? t.onAccent : t.text, CENTER, cw - 10);
            hit(A.HIT_KIND, i, x - 4, y - 5, cw + 8, 54);
            x += cw + 8;
        }
    }

    private void hints(Canvas c, Model m, float top, float bottom) {
        Theme t = Theme.get();
        float rh = 56;
        beginScroll(c, top, bottom, m.hints.size() * rh + 4);
        for (int i = 0; i < m.hints.size(); i++) {
            float y = top + i * rh - scroll;
            if (y > bottom || y + rh < top) continue;
            String q = m.hints.get(i);
            if (isPressed(A.HINT, q)) box(c, 12, y + 2, w - 24, rh - 4, 16, t.raised);
            icon(c, Icons.SEARCH, 44, y + rh / 2, 21, t.dim);
            text(c, q, 80, y + rh / 2 + 7, 20.5f, false, t.text, LEFT, w - 110);
            hit(A.HINT, q, 0, y, w, rh);
        }
        endScroll(c);
    }

    private void hits(Canvas c, Model m, float top, float bottom) {
        Theme t = Theme.get();
        if (m.looking || m.hits.isEmpty()) {
            String s = m.looking ? "Buscando…" : m.searchNote;
            if (s.length() > 0) wrap(c, s, w / 2, top + Math.min(60, (bottom - top) / 2), 20, false, t.dim, CENTER, w - 80, 3);
            scrollMax = 0;
            return;
        }
        float rh = 76, y, tot = 6;
        for (Ytm.Hit q : m.hits) tot += q.kind == 0 ? 42 : rh;
        beginScroll(c, top, bottom, tot);
        y = top - scroll;
        for (int i = 0; i < m.hits.size(); i++, y += rh) {
            Ytm.Hit q = m.hits.get(i);
            if (q.kind == 0) {
                if (y < bottom && y + 42 > top) text(c, q.title, 28, y + 29, 17, true, t.accent, LEFT, w - 56);
                y += 42 - rh;
                continue;
            }
            if (y > bottom || y + rh < top) continue;
            if (isPressed(A.HIT, q)) box(c, 12, y + 2, w - 24, rh - 4, 18, t.raised);
            Bitmap b = m.thumbs.get(q.thumb);
            if (b != null) image(c, b, 26, y + 9, 58, 58, 10);
            else { box(c, 26, y + 9, 58, 58, 10, t.raised); icon(c, q.kind == Ytm.LIST ? Icons.LIST : Icons.MUSIC, 55, y + rh / 2, 25, t.dim); }
            text(c, q.title, 100, y + rh / 2 - 3, 20.5f, true, t.text, LEFT, w - 190);
            text(c, q.sub, 100, y + rh / 2 + 21, 16.5f, false, t.dim, LEFT, w - 190);
            hit(A.HIT, q, 0, y, w - 84, rh);
            boolean fav = m.hitFavs.contains(q.link());
            if (isPressed(A.HIT_FAV, q)) dot(c, w - 46, y + rh / 2, 27, t.raised);
            if (fav) solid(c, Icons.STAR, w - 46, y + rh / 2, 24, 0xFFFFB02E); else icon(c, Icons.STAR, w - 46, y + rh / 2, 24, t.dim);
            hit(A.HIT_FAV, q, w - 84, y, 84, rh);
        }
        endScroll(c);
    }

    private void results(Canvas c, Model m, float top, float bottom) {
        Theme t = Theme.get();
        float rh = 68;
        if (m.results.isEmpty()) {
            if (m.searchNote.length() > 0) wrap(c, m.searchNote, w / 2, top + 50, 20, false, t.dim, CENTER, w - 80, 3);
            scrollMax = 0;
            return;
        }
        beginScroll(c, top, bottom, m.results.size() * rh + 6);
        for (int i = 0; i < m.results.size(); i++) {
            float y = top + i * rh - scroll;
            if (y > bottom || y + rh < top) continue;
            Place q = m.results.get(i);
            if (isPressed(A.RESULT, q)) box(c, 12, y + 2, w - 24, rh - 4, 18, t.raised);
            int ic = q.kind == Place.HOME ? Icons.HOME : q.kind == Place.WORK ? Icons.WORK : q.kind == Place.RECENT ? Icons.CLOCK : Icons.PIN;
            icon(c, ic, 44, y + rh / 2, 26, q.unset ? t.dim : t.accent);
            boolean two = q.detail.length() > 0;
            text(c, q.name, 80, y + rh / 2 + (two ? -3 : 7), 21, true, q.unset ? t.dim : t.text, LEFT, w - 110);
            if (two) text(c, q.detail, 80, y + rh / 2 + 20, 17, false, t.dim, LEFT, w - 110);
            hit(A.RESULT, q, 0, y, w, rh);
        }
        endScroll(c);
    }

    private void keyboard(Canvas c, Model m, float top, float kh) {
        Theme t = Theme.get();
        box(c, 0, top - 6, w, h - top + 6, 0, t.bg);
        float kw = (w - 12) / 10;
        for (int row = 0; row < 4; row++) {
            String s = KEYS[0][row];
            float x = 6 + (row == 3 ? kw : 0), y = top + row * kh;
            for (int i = 0; i < s.length(); i++) key(c, s.substring(i, i + 1), s.substring(i, i + 1), -1, x + i * kw, y, kw, kh, row == 0);
        }
        float y = top + 3 * kh;
        key(c, ",", ",", -1, 6, y, kw, kh, false);
        key(c, "back", "", Icons.BKSP, 6 + kw * 8, y, kw * 2, kh, true);
        y += kh;
        float x = 6;
        if (m.mic) {
            float mw = kw * 1.6f;
            if (isPressed(A.MIC, null)) box(c, x + 2.5f, y + 2.5f, mw - 5, kh - 5, 12, t.line);
            else box(c, x + 2.5f, y + 2.5f, mw - 5, kh - 5, 12, t.surface);
            icon(c, Icons.MIC, x + mw / 2, y + kh / 2, 25, t.text);
            hit(A.MIC, null, x, y, mw, kh);
            x += mw;
        }
        float go = kw * 2.6f, sw = w - 6 - x - go;
        key(c, " ", "espacio", -1, x, y, sw, kh, false);
        x += sw;
        boolean pr = isPressed(A.KEY, "go");
        box(c, x + 2.5f, y + 2.5f, go - 5, kh - 5, 12, pr ? Theme.mix(t.accent, t.onAccent, 0.2f) : t.accent);
        text(c, "Buscar", x + go / 2, y + kh / 2 + 7, 20, true, t.onAccent, CENTER, go - 12);
        hit(A.KEY, "go", x, y, go, kh);
    }

    private void key(Canvas c, String id, String label, int ic, float x, float y, float kw, float kh, boolean soft) {
        Theme t = Theme.get();
        boolean pr = isPressed(A.KEY, id);
        box(c, x + 2.5f, y + 2.5f, kw - 5, kh - 5, 12, pr ? t.line : soft ? t.surface : t.raised);
        if (ic >= 0) icon(c, ic, x + kw / 2, y + kh / 2, 26, t.text);
        else text(c, label, x + kw / 2, y + kh / 2 + (label.length() > 1 ? 6 : 8), label.length() > 1 ? 17 : 24, false, label.length() > 1 ? t.dim : t.text, CENTER, kw);
        hit(A.KEY, id, x, y, kw, kh);
    }
}
