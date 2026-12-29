package es.ralenti.ui;

import android.content.Context;
import android.graphics.Canvas;

/** Barra de accesos: a la izquierda en horizontal, abajo en vertical. */
public final class RailView extends Pane {
    public RailView(Context c, Host h) { super(c, h); }

    @Override protected void paint(Canvas c) {
        Theme t = Theme.get();
        Model m = host.model();
        c.drawColor(t.bg);
        boolean side = h > w;
        int[] ids = {A.MAP, A.PHONE, A.RADIO, A.AUTO, A.APPS, A.SETTINGS};
        int[] ics = {Icons.MAP, Icons.PHONE, Icons.RADIO, Icons.CAR, Icons.APPS, Icons.GEAR};
        String[] names = {"Mapa", "Móvil", "Radio", "Auto", "Apps", "Ajustes"};
        int n = m.hasAuto ? 6 : 5;
        float head = side ? 122 : 104;
        if (side) {
            text(c, m.clock, w / 2, 46, 28, true, t.text, CENTER, w - 6);
            // Cambiar de lado la música y el mapa
            box(c, w / 2 - 25, 66, 50, 38, 19, isPressed(A.SWAP, null) ? t.line : t.raised);
            icon(c, Icons.SWAP, w / 2, 85, 21, t.dim);
            hit(A.SWAP, null, 0, 58, w, 58);
        }
        else text(c, m.clock, 52, h / 2 + 10, 28, true, t.text, CENTER, 96);
        float room = (side ? h : w) - head - 8, step = room / n;
        int k = 0;
        for (int i = 0; i < 6; i++) {
            if (ids[i] == A.AUTO && !m.hasAuto) continue;
            float cx = side ? w / 2 : head + step * (k + 0.5f), cy = side ? head + step * (k + 0.5f) : h / 2;
            k++;
            boolean on = m.tab == ids[i], pr = isPressed(ids[i], null);
            if (on || pr) box(c, cx - 36, cy - 34, 72, 68, 20, pr ? t.raised : t.night ? 0xFF1A2429 : 0xFFFFFFFF);
            int col = on ? t.text : t.dim;
            icon(c, ics[i], cx, cy - 9, 30, col);
            text(c, names[i], cx, cy + 25, 14.5f, on, col, CENTER, 84);
            if (ids[i] == A.PHONE) {
                int s = m.bt == Model.BT_ON ? t.good : m.bt == Model.BT_SEARCH ? t.warn : 0;
                if (s != 0) { dot(c, cx + 14, cy - 22, 8, t.bg); dot(c, cx + 14, cy - 22, 5.5f, s); }
            }
            if (ids[i] == A.SETTINGS && m.fresh) { dot(c, cx + 14, cy - 22, 8, t.bg); dot(c, cx + 14, cy - 22, 5.5f, t.accent); }
            if (side) hit(ids[i], null, 0, cy - step / 2, w, step); else hit(ids[i], null, cx - step / 2, 0, step, h);
        }
    }
}
