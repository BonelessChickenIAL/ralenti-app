package es.ralenti.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * Base de todas las zonas de la pantalla: se dibuja a mano en un único View, sin
 * jerarquías ni librerías, para que vaya fluido en hardware flojo.
 * Todo se mide en unidades de diseño (la pantalla mide unas 600 de alto).
 */
public abstract class Pane extends View {
    public static Typeface medium = Typeface.DEFAULT, semi = Typeface.DEFAULT_BOLD;
    public static final int LEFT = 0, CENTER = 1, RIGHT = 2;

    public float u = 1;
    protected float w, h;
    protected final Host host;
    protected final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    protected final Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
    protected final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    protected final Paint bp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    protected final RectF r = new RectF();

    // Zonas pulsables: se registran al dibujar.
    private int nHit;
    private int[] hid = new int[64];
    private Object[] harg = new Object[64];
    private float[] hbox = new float[256];
    private float clipT = -1e6f, clipB = 1e6f;
    protected int pressed = 0;
    protected Object pressedArg;

    // Lista con desplazamiento
    protected float scroll, scrollMax;
    private float scrT = 1, scrB = 0, vel, downX, downY, lastY;
    private long lastT;
    private boolean scrolling;

    protected Pane(Context c, Host host) {
        super(c);
        this.host = host;
        sp.setStyle(Paint.Style.STROKE);
        sp.setStrokeCap(Paint.Cap.ROUND);
        sp.setStrokeJoin(Paint.Join.ROUND);
    }

    protected abstract void paint(Canvas c);

    protected void tap(int id, Object arg) { host.act(id, arg); }

    @Override protected void onDraw(Canvas c) {
        w = getWidth() / u;
        h = getHeight() / u;
        begin();
        c.save();
        c.scale(u, u);
        paint(c);
        c.restore();
        fling();
    }

    protected final void begin() {
        for (int i = 0; i < nHit; i++) harg[i] = null;
        nHit = 0;
        clipT = -1e6f;
        clipB = 1e6f;
        scrT = 1;
        scrB = 0;
    }

    private void fling() {
        if (scrolling || Math.abs(vel) < 0.4f) return;
        scroll += vel;
        vel *= 0.93f;
        clampScroll();
        postInvalidateDelayed(16);
    }

    private void clampScroll() {
        if (scroll > scrollMax) { scroll = scrollMax; vel = 0; }
        if (scroll < 0) { scroll = 0; vel = 0; }
    }

    // ---- pulsaciones ----
    protected final void hit(int id, Object arg, float x, float y, float ww, float hh) {
        float t = Math.max(y, clipT), b = Math.min(y + hh, clipB);
        if (b <= t) return;
        if (nHit == hid.length) {
            hid = java.util.Arrays.copyOf(hid, nHit * 2);
            harg = java.util.Arrays.copyOf(harg, nHit * 2);
            hbox = java.util.Arrays.copyOf(hbox, nHit * 8);
        }
        hid[nHit] = id;
        harg[nHit] = arg;
        hbox[nHit * 4] = x;
        hbox[nHit * 4 + 1] = t;
        hbox[nHit * 4 + 2] = x + ww;
        hbox[nHit * 4 + 3] = b;
        nHit++;
    }

    protected final boolean isPressed(int id, Object arg) {
        return pressed == id && id != 0 && (pressedArg == arg || pressedArg != null && pressedArg.equals(arg));
    }

    /** Todo lo que se pinte hasta endScroll() se desplaza con el dedo. */
    protected final void beginScroll(Canvas c, float top, float bottom, float contentHeight) {
        scrollMax = Math.max(0, contentHeight - (bottom - top));
        clampScroll();
        scrT = clipT = top;
        scrB = clipB = bottom;
        c.save();
        c.clipRect(0, top, w, bottom);
        c.translate(0, 0);
    }

    protected final void endScroll(Canvas c) {
        c.restore();
        clipT = -1e6f;
        clipB = 1e6f;
        if (scrollMax > 0) {
            float vis = scrB - scrT, len = Math.max(40, vis * vis / (vis + scrollMax));
            p.setColor(Theme.alpha(0xFF8899A0, 0.45f));
            r.set(w - 6, scrT + (vis - len) * scroll / scrollMax, w - 3, scrT + (vis - len) * scroll / scrollMax + len);
            c.drawRoundRect(r, 1.5f, 1.5f, p);
        }
    }

    public void resetScroll() { scroll = 0; vel = 0; }

    protected final boolean pick(float x, float y) {
        for (int i = nHit - 1; i >= 0; i--)
            if (x >= hbox[i * 4] && y >= hbox[i * 4 + 1] && x < hbox[i * 4 + 2] && y < hbox[i * 4 + 3]) {
                pressed = hid[i];
                pressedArg = harg[i];
                return true;
            }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX() / u, y = e.getY() / u;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = lastY = y;
                lastT = e.getEventTime();
                boolean moving = Math.abs(vel) > 2;
                vel = 0;
                scrolling = false;
                if (!moving) pick(x, y);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!scrolling && scrollMax > 0 && downY >= scrT && downY < scrB && Math.abs(y - downY) > 10) {
                    scrolling = true;
                    pressed = 0;
                    lastY = y;
                }
                if (scrolling) {
                    float d = lastY - y;
                    long dt = Math.max(1, e.getEventTime() - lastT);
                    scroll += d;
                    vel = vel * 0.4f + (d * 16f / dt) * 0.6f;
                    clampScroll();
                    lastY = y;
                    lastT = e.getEventTime();
                    invalidate();
                } else if (pressed != 0 && Math.abs(x - downX) + Math.abs(y - downY) > 48) { pressed = 0; invalidate(); }
                return true;
            case MotionEvent.ACTION_UP:
                if (scrolling) {
                    scrolling = false;
                    if (e.getEventTime() - lastT > 80) vel = 0;
                } else if (pressed != 0) {
                    int id = pressed;
                    Object a = pressedArg;
                    pressed = 0;
                    pressedArg = null;
                    tap(id, a);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = 0;
                scrolling = false;
                invalidate();
                return true;
        }
        return true;
    }

    // ---- dibujo ----
    protected final void box(Canvas c, float x, float y, float ww, float hh, float rad, int color) {
        p.setColor(color);
        r.set(x, y, x + ww, y + hh);
        if (rad <= 0) c.drawRect(r, p); else c.drawRoundRect(r, rad, rad, p);
    }

    protected final void dot(Canvas c, float x, float y, float rad, int color) {
        p.setColor(color);
        c.drawCircle(x, y, rad, p);
    }

    /** Icono centrado en (cx, cy). */
    protected final void icon(Canvas c, int id, float cx, float cy, float size, int color, float weight) {
        float s = size / 24f;
        c.save();
        c.translate(cx - size / 2, cy - size / 2);
        c.scale(s, s);
        sp.setColor(color);
        sp.setStrokeWidth(weight);
        c.drawPath(Icons.get(id), sp);
        c.restore();
    }

    protected final void icon(Canvas c, int id, float cx, float cy, float size, int color) { icon(c, id, cx, cy, size, color, 2f); }

    /** Igual, pero relleno (play, pausa, siguiente…). */
    protected final void solid(Canvas c, int id, float cx, float cy, float size, int color) {
        float s = size / 24f;
        Path q = Icons.get(id);
        c.save();
        c.translate(cx - size / 2, cy - size / 2);
        c.scale(s, s);
        p.setColor(color);
        c.drawPath(q, p);
        sp.setColor(color);
        sp.setStrokeWidth(2f);
        c.drawPath(q, sp);
        c.restore();
    }

    protected final float measure(String s, float size, boolean bold) {
        tp.setTypeface(bold ? semi : medium);
        tp.setTextSize(size);
        return tp.measureText(s);
    }

    /** Texto en una línea; se corta con … si no cabe. Devuelve el ancho usado. */
    protected final float text(Canvas c, String s, float x, float base, float size, boolean bold, int color, int align, float max) {
        if (s == null || s.length() == 0) return 0;
        s = fit(s, size, bold, max);
        float tw = tp.measureText(s);
        tp.setColor(color);
        c.drawText(s, align == LEFT ? x : align == CENTER ? x - tw / 2 : x - tw, base, tp);
        return tw;
    }

    protected final String fit(String s, float size, boolean bold, float max) {
        tp.setTypeface(bold ? semi : medium);
        tp.setTextSize(size);
        if (max <= 0 || tp.measureText(s) <= max) return s;
        float dots = tp.measureText("…");
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int m = (lo + hi + 1) / 2;
            if (tp.measureText(s, 0, m) + dots <= max) lo = m; else hi = m - 1;
        }
        while (lo > 0 && (s.charAt(lo - 1) == ' ' || Character.isHighSurrogate(s.charAt(lo - 1)))) lo--;
        return s.substring(0, lo) + "…";
    }

    /** Reparte el texto en varias líneas y devuelve la altura ocupada. */
    protected final float wrap(Canvas c, String s, float x, float base, float size, boolean bold, int color, int align, float max, int maxLines) {
        float lh = size * 1.28f;
        int n = 0;
        String[] ws = s.split(" ");
        StringBuilder l = new StringBuilder();
        for (int i = 0; i < ws.length; i++) {
            String t = l.length() == 0 ? ws[i] : l + " " + ws[i];
            if (l.length() > 0 && measure(t, size, bold) > max) {
                if (n == maxLines - 1) {
                    StringBuilder rest = new StringBuilder(l);
                    for (int k = i; k < ws.length; k++) rest.append(' ').append(ws[k]);
                    if (c != null) text(c, rest.toString(), x, base + n * lh, size, bold, color, align, max);
                    return (n + 1) * lh;
                }
                if (c != null) text(c, l.toString(), x, base + n * lh, size, bold, color, align, max);
                n++;
                l.setLength(0);
                l.append(ws[i]);
            } else { l.setLength(0); l.append(t); }
        }
        if (c != null) text(c, l.toString(), x, base + n * lh, size, bold, color, align, max);
        return (n + 1) * lh;
    }

    /** Imagen recortada para llenar el hueco. */
    protected final void image(Canvas c, Bitmap b, float x, float y, float ww, float hh, float rad) {
        if (b == null || b.isRecycled()) return;
        float s = Math.max(ww / b.getWidth(), hh / b.getHeight());
        BitmapShader sh = shaderFor(b);
        Matrix m = new Matrix();
        m.setScale(s, s);
        m.postTranslate(x + (ww - b.getWidth() * s) / 2, y + (hh - b.getHeight() * s) / 2);
        sh.setLocalMatrix(m);
        bp.setShader(sh);
        r.set(x, y, x + ww, y + hh);
        if (rad <= 0) c.drawRect(r, bp); else c.drawRoundRect(r, rad, rad, bp);
        bp.setShader(null);
    }

    private BitmapShader shaderFor(Bitmap b) { return new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); }

    /** Botón de texto con o sin icono. */
    protected final void button(Canvas c, int id, Object arg, String label, int ic, float x, float y, float ww, float hh, int bg, int fg) {
        if (isPressed(id, arg)) bg = Theme.mix(bg, fg, 0.18f);
        box(c, x, y, ww, hh, hh / 2, bg);
        float tw = Math.min(measure(label, 19, true), ww - 28 - (ic >= 0 ? 32 : 0)), tot = tw + (ic >= 0 ? 32 : 0), sx = x + (ww - tot) / 2;
        if (ic >= 0) { icon(c, ic, sx + 11, y + hh / 2, 22, fg); sx += 32; }
        text(c, label, sx, y + hh / 2 + 6.6f, 19, true, fg, LEFT, tw + 1);
        hit(id, arg, x, y, ww, hh);
    }

    protected final void round(Canvas c, int id, Object arg, int ic, float cx, float cy, float rad, int bg, int fg) {
        if (isPressed(id, arg)) bg = Theme.mix(bg, fg, 0.2f);
        dot(c, cx, cy, rad, bg);
        icon(c, ic, cx, cy, rad * 0.92f, fg);
        hit(id, arg, cx - rad - 4, cy - rad - 4, rad * 2 + 8, rad * 2 + 8);
    }
}
