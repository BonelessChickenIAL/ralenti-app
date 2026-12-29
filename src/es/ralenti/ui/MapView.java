package es.ralenti.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import es.ralenti.map.Geo;
import es.ralenti.map.Nav;
import es.ralenti.map.Traffic;
import es.ralenti.map.TileData;
import es.ralenti.map.TileStore;

/** El mapa y todo lo que va encima: buscador, guiado, velocidad y botones. */
public final class MapView extends Pane implements TileStore.Listener {
    private static final float MIN = 3.2f, MAX = 17.4f;
    private static final int FRAME = 45;            // unos 20 fotogramas por segundo: suficiente y barato

    private final TileStore store;
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final Paint tile = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Path arrow = new Path();

    // Cámara
    private double cx = Geo.wx(-3.7038), cy = Geo.wy(40.4168);
    private float zoom = 14.6f, bearing;
    public boolean follow = true, headingUp;
    private boolean userZoom;
    private float zoomTo = 14.6f;
    private float ax, ay;                           // punto de la pantalla donde cae la cámara
    private double sc, cos = 1, sin;

    // Inclinación: 0 es a vista de pájaro
    private static final float LEAN = 52;
    public boolean light;                          // modo ligero: plano y a la mitad de fotogramas
    public boolean tilt = true;                     // inclinar al girar el mapa con la marcha
    private float pitch, pitchTo, anchor = 0.5f;    // anchor: a qué altura de la pantalla va el coche
    private boolean userPitch, north;
    private double pc = 1, ps, dist = 1;

    // Coche
    private boolean has;
    private double px, py, fx, fy, tx, ty;
    private float pb, fb, tb;
    private long t0;
    private static final long MOVE = 1050;
    public float speed;
    private boolean moved;

    // Gestos
    private int mode;                               // 0 nada, 1 botón, 2 arrastrar, 3 pellizco
    private float lx, ly, sx, sy, span;
    private int two;                                // con dos dedos: 0 por decidir, 1 mover, acercar y girar, 2 inclinar
    private float turn0, turn, span0, xa, ya, xb, yb;
    private boolean turning;
    private long lastTouch, lastTap;
    private final Runnable longPress = new Runnable() {
        public void run() {
            if (mode != 2 || moved) return;
            double[] g = world(sx, sy);
            mode = 0;
            host.act(A.DROP_PIN, new double[]{Geo.lat(g[1]), Geo.lon(g[0])});
        }
    };

    // Rótulos ya colocados
    private static final class Mark { TileData.Label l; String text; float size, tw; }
    private final List<Mark> marks = new ArrayList<Mark>();
    private boolean relabel = true;
    private double lcx, lcy;
    private float lz, lb, lp;
    private float[] boxes = new float[400];
    private int nBox;
    private float[] pts = new float[2048];
    private long[] order = new long[64];
    private Set<Long> wanted = new HashSet<Long>();

    public MapView(Context c, Host host, TileStore store) {
        super(c, host);
        this.store = store;
        store.listener = this;
        arrow.moveTo(0, -17);
        arrow.lineTo(13, 14);
        arrow.lineTo(0, 7);
        arrow.lineTo(-13, 14);
        arrow.close();
    }

    @Override public void onTiles() { relabel = true; if (isShown()) invalidate(); }

    public void themeChanged() { store.setNight(Theme.get().night); relabel = true; invalidate(); }

    // ---- posición ----
    public void setStart(double lat, double lon) {
        px = fx = tx = cx = Geo.wx(lon);
        py = fy = ty = cy = Geo.wy(lat);
        invalidate();
    }

    public void setFix(double lat, double lon, float brg, float spd) {
        double x = Geo.wx(lon), y = Geo.wy(lat);
        speed = spd;
        Nav n = host.model().nav;
        boolean snap = n.driving && n.onRoute;
        if (snap) { x = n.snapX; y = n.snapY; if (spd > 1.5f) brg = n.snapBearing; }
        if (spd > 1.5f) {
            // El GPS llega con retraso: se adelanta un poco para que el coche no vaya por detrás.
            double k = spd * 0.8 / Geo.metersPerWorld(y), a = Math.toRadians(brg);
            x += Math.sin(a) * k;
            y -= Math.cos(a) * k;
        } else brg = has ? tb : brg;
        long now = SystemClock.uptimeMillis();
        if (!has || Math.hypot(x - px, y - py) * Geo.metersPerWorld(y) > 400) {
            px = x;
            py = y;
            pb = brg;
            if (follow) { cx = x; cy = y; }
        }
        has = true;
        fx = px;
        fy = py;
        fb = pb;
        tx = x;
        ty = y;
        tb = brg;
        t0 = now;
        if (follow && !userZoom) zoomTo = auto(spd) + (lean() ? 0.7f : 0);
        if (!follow && spd > 2 && now - lastTouch > 14000 && !n.preview) recenter();
        invalidate();
    }

    private static float auto(float spd) {
        float k = spd * 3.6f;
        return k < 25 ? 16.2f : k > 125 ? 13.9f : 16.2f - (k - 25) * 0.023f;
    }

    public void recenter() {
        follow = true;
        userZoom = userPitch = north = false;
        zoomTo = auto(speed) + (lean() ? 0.7f : 0);
        relabel = true;
        invalidate();
    }

    public void zoomBy(float d) {
        userZoom = true;
        zoomTo = Math.max(MIN, Math.min(MAX, Math.round((zoomTo + d) * 2) / 2f));
        lastTouch = SystemClock.uptimeMillis();
        invalidate();
    }

    private boolean lean() { return headingUp && tilt && !light; }

    /** ¿Lo ha girado o inclinado la persona con los dedos? */
    public boolean turned() { return !follow && (Math.abs(Geo.turn(0, bearing)) > 1 || pitch > 1); }

    /** Endereza el mapa sin moverlo de sitio. */
    public void north() { north = true; pitchTo = 0; lastTouch = SystemClock.uptimeMillis(); invalidate(); }

    public void toggleHeading() { headingUp = !headingUp; relabel = true; invalidate(); }

    /** Encaja la ruta entera en el hueco libre. */
    public void showRoute(Nav.Route rt) {
        double x0 = 9, y0 = 9, x1 = -9, y1 = -9;
        for (int i = 0; i < rt.wx.length; i++) {
            x0 = Math.min(x0, rt.wx[i]);
            x1 = Math.max(x1, rt.wx[i]);
            y0 = Math.min(y0, rt.wy[i]);
            y1 = Math.max(y1, rt.wy[i]);
        }
        fit(x0, y0, x1, y1);
    }

    public void showPoint(double lat, double lon) {
        double x = Geo.wx(lon), y = Geo.wy(lat);
        if (has) fit(Math.min(x, px), Math.min(y, py), Math.max(x, px), Math.max(y, py)); else fit(x, y, x, y);
    }

    private void fit(double x0, double y0, double x1, double y1) {
        follow = false;
        lastTouch = SystemClock.uptimeMillis();
        float top = 70, bottom = cardH(host.model().nav) + 36;
        float pw = Math.max(60, getWidth() - 110 * u), ph = Math.max(60, getHeight() - (top + bottom) * u);
        double z = Math.min(Math.log(pw / 512 / Math.max(1e-9, x1 - x0)), Math.log(ph / 512 / Math.max(1e-9, y1 - y0))) / Math.log(2);
        zoom = zoomTo = (float) Math.max(MIN, Math.min(15.5, z));
        bearing = pitch = pitchTo = 0;
        anchor = 0.5f;
        north = false;
        cx = (x0 + x1) / 2;
        cy = (y0 + y1) / 2 + (bottom - top) / 2 * u / (512 * Math.pow(2, zoom));
        relabel = true;
        invalidate();
    }

    /** Ha cambiado el hueco del mapa: se recolocan los nombres y, si se está viendo una ruta, se vuelve a encajar. */
    public void resized() {
        relabel = true;
        Nav n = host.model().nav;
        if (n.preview && n.route != null && !follow) showRoute(n.route);
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { relabel = true; }

    // ---- dibujo ----
    @Override protected void onDraw(Canvas c) {
        int W = getWidth(), H = getHeight();
        w = W / u;
        h = H / u;
        begin();
        store.density = u;
        boolean again = step();
        project(W, H);
        c.drawColor(Theme.get().map.land);
        tiles(c, W, H);
        Nav n = host.model().nav;
        Theme th = Theme.get();
        if (n.preview) for (Nav.Route o : n.options) if (o != n.route) route(c, n, o, W, H, th.night ? 0xFF6C7E8C : 0xFF8FA3B5, th.night ? 0xFF27343D : 0xFF6F8496, 0.72f);
        route(c, n, n.route, W, H, th.route, th.routeEdge, 1);
        haze(c, W, H);
        if (relabel || Math.abs(zoom - lz) > 0.12f || Math.abs(pitch - lp) > 4 || Math.abs(Geo.turn(bearing, lb)) > 9
                || Math.hypot(cx - lcx, cy - lcy) * sc > 90 * u) labels(W, H);
        drawLabels(c);
        incidents(c, n, W, H);
        overlay(c, n);
        c.save();
        c.scale(u, u);
        chrome(c, n);
        c.restore();
        if (again) postInvalidateDelayed(light && mode == 0 ? FRAME * 2 : FRAME);
        else if (store.waiting()) postInvalidateDelayed(9000);
    }

    private boolean step() {
        boolean again = false;
        long now = SystemClock.uptimeMillis();
        if (has) {
            float t = Math.min(1f, (now - t0) / (float) MOVE);
            px = fx + (tx - fx) * t;
            py = fy + (ty - fy) * t;
            float bt = Math.min(1f, t * 1.6f);
            pb = fb + Geo.turn(fb, tb) * bt;
            if (t < 1 && (Math.abs(tx - fx) + Math.abs(ty - fy) > 1e-10 || Math.abs(Geo.turn(fb, tb)) > 0.5f)) again = true;
        }
        float dz = zoomTo - zoom;
        if (Math.abs(dz) > 0.01f) { zoom += dz * 0.22f; again = true; } else zoom = zoomTo;
        if (follow) {
            float want = headingUp ? pb : 0, d = Geo.turn(bearing, want);
            if (Math.abs(d) > 0.4f) { bearing += d * 0.3f; again = true; } else bearing = want;
            if (has) { cx = px; cy = py; }
            float to = lean() ? 0.72f : headingUp ? 0.68f : host.model().nav.driving ? 0.55f : 0.5f;
            if (Math.abs(to - anchor) > 0.004f) { anchor += (to - anchor) * 0.2f; again = true; } else anchor = to;
            if (!userPitch) pitchTo = lean() ? LEAN : 0;
        } else if (north) {
            float d = Geo.turn(bearing, 0);
            if (Math.abs(d) > 0.4f) { bearing += d * 0.3f; again = true; } else { bearing = 0; north = false; }
        }
        float dp = pitchTo - pitch;
        if (Math.abs(dp) > 0.2f) { pitch += dp * 0.18f; again = true; } else pitch = pitchTo;
        return again;
    }

    private void project(int W, int H) {
        ax = W / 2f;
        ay = H * anchor;
        pc = Math.cos(Math.toRadians(pitch));
        ps = Math.sin(Math.toRadians(pitch));
        dist = 1.4 * Math.max(H, W * 0.7);
        sc = 512 * Math.pow(2, zoom);
        cos = Math.cos(Math.toRadians(-bearing));
        sin = Math.sin(Math.toRadians(-bearing));
    }

    // Sobre el suelo, en píxeles y con el coche (o el centro) en el 0
    private double gx(double x, double y) { return ((x - cx) * cos - (y - cy) * sin) * sc; }

    private double gy(double x, double y) { return ((x - cx) * sin + (y - cy) * cos) * sc; }

    /** Cuánto se encoge lo que está lejos. Negativo si queda por detrás de la cámara. */
    private double far(double x, double y) { double d = dist - gy(x, y) * ps; return d < dist * 0.1 ? -1 : dist / d; }

    private float sx(double x, double y) { double k = far(x, y); return k < 0 ? -1e5f : (float) (ax + gx(x, y) * k); }

    private float sy(double x, double y) { double k = far(x, y); return k < 0 ? 1e5f : (float) (ay + gy(x, y) * pc * k); }

    private double[] world(float x, float y) {
        double q = y - ay, den = Math.max(dist * 0.08, pc * dist + q * ps), g = q * dist / den;
        double dx = (x - ax) * (dist - g * ps) / dist / sc, dy = g / sc;
        return new double[]{cx + dx * cos + dy * sin, cy - dx * sin + dy * cos};
    }

    private void tiles(Canvas c, int W, int H) { if (ps < 0.01) flat(c, W, H); else leaned(c, W, H); }

    private void want(Set<Long> w) { if (!w.equals(wanted)) { wanted = w; store.setWanted(w); relabel = true; } }

    private void flat(Canvas c, int W, int H) {
        int z = Math.max(3, Math.min(17, Math.round(zoom)));
        int nT = 1 << z;
        float s = (float) (sc / (512.0 * nT));              // escala de la tesela en pantalla
        double midX = world(W / 2f, H / 2f)[0] * nT, midY = world(W / 2f, H / 2f)[1] * nT;
        double rad = Math.hypot(W, H) / 2 / (512 * s) + 0.7;
        int x0 = (int) Math.floor(midX - rad), x1 = (int) Math.floor(midX + rad);
        int y0 = Math.max(0, (int) Math.floor(midY - rad)), y1 = Math.min(nT - 1, (int) Math.floor(midY + rad));
        int n = 0;
        float half = 256 * s;
        double ex = Math.abs(cos) * half + Math.abs(sin) * half;
        for (int y = y0; y <= y1; y++)
            for (int x = x0; x <= x1; x++) {
                if (x < 0 || x >= nT) continue;
                float mx = sx((x + 0.5) / nT, (y + 0.5) / nT), my = sy((x + 0.5) / nT, (y + 0.5) / nT);
                if (mx + ex < 0 || mx - ex > W || my + ex < 0 || my - ex > H) continue;
                if (n == order.length) order = Arrays.copyOf(order, n * 2);
                double d = Math.hypot(x + 0.5 - midX, y + 0.5 - midY);
                order[n++] = (long) (d * 100) << 48 | (long) x << 24 | y;
            }
        Arrays.sort(order, 0, n);
        Set<Long> want = new HashSet<Long>(n * 2);
        for (int i = 0; i < n; i++) want.add(TileStore.key(z, (int) (order[i] >> 24 & 0xFFFFFF), (int) (order[i] & 0xFFFFFF)));
        want(want);

        c.save();
        c.translate(ax, ay);
        c.rotate(-bearing);
        c.scale(s, s);
        for (int i = 0; i < n; i++) {
            int x = (int) (order[i] >> 24 & 0xFFFFFF), y = (int) (order[i] & 0xFFFFFF);
            float ox = (float) ((x - cx * nT) * 512), oy = (float) ((y - cy * nT) * 512);
            dst.set(ox, oy, ox + 512 + 0.6f / s, oy + 512 + 0.6f / s);
            Bitmap b = store.get(z, x, y, true);
            if (b != null) { src.set(0, 0, 512, 512); c.drawBitmap(b, src, dst, tile); continue; }
            for (int k = 1; k <= 4 && z - k >= 3; k++) {
                Bitmap q = store.get(z - k, x >> k, y >> k, false);
                if (q == null) continue;
                int part = 512 >> k, m = (1 << k) - 1;
                src.set((x & m) * part, (y & m) * part, (x & m) * part + part, (y & m) * part + part);
                c.drawBitmap(q, src, dst, tile);
                break;
            }
        }
        c.restore();
    }

    // ---- vista inclinada ----
    private final int[] tz = new int[40], tx3 = new int[40], ty3 = new int[40];
    private int nT3;
    private double floor;                           // hasta dónde llega el suelo por abajo de la pantalla
    private final Matrix lean = new Matrix();
    private final float[] lv = new float[9];

    /** El mapa como si se mirara desde detrás del coche: cerca, teselas con detalle; lejos, más generales. */
    private void leaned(Canvas c, int W, int H) {
        floor = (H - ay) * dist / (pc * dist + (H - ay) * ps);
        nT3 = 0;
        int z0 = Math.max(3, Math.min(17, Math.round(zoom)) - 4), n0 = 1 << z0;
        double[] a = world(0, 0), b = world(W, 0), d = world(W, H), e = world(0, H);
        double x0 = Math.min(Math.min(a[0], b[0]), Math.min(d[0], e[0])), x1 = Math.max(Math.max(a[0], b[0]), Math.max(d[0], e[0]));
        double y0 = Math.min(Math.min(a[1], b[1]), Math.min(d[1], e[1])), y1 = Math.max(Math.max(a[1], b[1]), Math.max(d[1], e[1]));
        for (int y = Math.max(0, (int) (y0 * n0)); y <= Math.min(n0 - 1, (int) (y1 * n0)); y++)
            for (int x = Math.max(0, (int) (x0 * n0)); x <= Math.min(n0 - 1, (int) (x1 * n0)); x++) split(z0, x, y, W, H);
        // Primero lo que está cerca del coche
        for (int i = 1; i < nT3; i++)
            for (int k = i; k > 0 && near(k) < near(k - 1); k--) { swap(tz, k); swap(tx3, k); swap(ty3, k); }
        Set<Long> w = new HashSet<Long>(nT3 * 2);
        for (int i = 0; i < nT3; i++) w.add(TileStore.key(tz[i], tx3[i], ty3[i]));
        want(w);

        float s = (float) ps, k = (float) dist;
        lv[0] = 1; lv[1] = -ax * s / k; lv[2] = ax;
        lv[3] = 0; lv[4] = (float) pc - ay * s / k; lv[5] = ay;
        lv[6] = 0; lv[7] = -s / k; lv[8] = 1;
        lean.setValues(lv);
        c.save();
        c.concat(lean);
        c.rotate(-bearing);
        for (int i = nT3 - 1; i >= 0; i--) {
            int z = tz[i], x = tx3[i], y = ty3[i], n = 1 << z;
            float size = (float) (sc / n), ox = (float) ((x - cx * n) * size), oy = (float) ((y - cy * n) * size);
            Bitmap m = store.get(z, x, y, true);
            if (m != null) { piece(c, m, 0, 0, 512, ox, oy, size); continue; }
            for (int q = 1; q <= 4 && z - q >= 3; q++) {
                m = store.get(z - q, x >> q, y >> q, false);
                if (m == null) continue;
                int part = 512 >> q, mask = (1 << q) - 1;
                piece(c, m, (x & mask) * part, (y & mask) * part, part, ox, oy, size);
                break;
            }
        }
        c.restore();
    }

    private double near(int i) { double n = 1 << tz[i]; return Math.hypot((tx3[i] + 0.5) / n - cx, (ty3[i] + 0.5) / n - cy); }

    private static void swap(int[] a, int k) { int t = a[k]; a[k] = a[k - 1]; a[k - 1] = t; }

    /** Añade la tesela si se ve, o sus cuatro hijas si de cerca se vería borrosa. */
    private void split(int z, int x, int y, int W, int H) {
        double n = 1 << z, low = -1e18;
        int l = 0, r = 0, t = 0, b = 0;
        for (int i = 0; i < 4; i++) {
            double dx = (x + (i & 1)) / n - cx, dy = (y + (i >> 1)) / n - cy;
            double gx = (dx * cos - dy * sin) * sc, gy = (dx * sin + dy * cos) * sc, den = dist - gy * ps;
            if (gx * dist + ax * den < 0) l++;
            if (gx * dist - (W - ax) * den > 0) r++;
            if (gy * pc * dist + ay * den < 0) t++;
            if (gy > floor) b++;
            low = Math.max(low, gy);
        }
        if (l == 4 || r == 4 || t == 4 || b == 4) return;
        double scale = sc / (512 * n) * dist / (dist - Math.min(low, floor) * ps);
        if (scale > 1.5 && z < 17) { for (int i = 0; i < 4; i++) split(z + 1, x * 2 + (i & 1), y * 2 + (i >> 1), W, H); return; }
        if (nT3 < tz.length) { tz[nT3] = z; tx3[nT3] = x; ty3[nT3++] = y; }
    }

    /** Dibuja un trozo de tesela. Lo que queda por detrás de la cámara no se puede proyectar: se parte y se salta. */
    private void piece(Canvas c, Bitmap b, int sx0, int sy0, int part, float ox, float oy, float size) {
        double hi = -1e18, lo = 1e18;
        for (int i = 0; i < 4; i++) {
            double gy = (ox + (i & 1) * size) * sin + (oy + (i >> 1) * size) * cos;
            hi = Math.max(hi, gy);
            lo = Math.min(lo, gy);
        }
        if (lo > floor) return;
        if (hi > dist * 0.75 && part > 16) {
            int q = part / 2;
            float g = size / 2;
            for (int i = 0; i < 4; i++) piece(c, b, sx0 + (i & 1) * q, sy0 + (i >> 1) * q, q, ox + (i & 1) * g, oy + (i >> 1) * g, g);
            return;
        }
        src.set(sx0, sy0, sx0 + part, sy0 + part);
        dst.set(ox, oy, ox + size + 1.2f, oy + size + 1.2f);
        c.drawBitmap(b, src, dst, tile);
    }

    private LinearGradient haze;
    private int hazeC;
    private float hazeH;

    /** Bruma en el horizonte: disimula lo que aún no ha llegado. */
    private void haze(Canvas c, int W, int H) {
        if (ps < 0.01) return;
        int land = Theme.get().map.land;
        float e = H * 0.2f * Math.min(1, pitch / LEAN);
        if (haze == null || hazeC != land || Math.abs(hazeH - e) > 2) {
            haze = new LinearGradient(0, 0, 0, e, new int[]{land | 0xFF000000, land & 0xFFFFFF}, new float[]{0, 1}, Shader.TileMode.CLAMP);
            hazeC = land;
            hazeH = e;
        }
        p.setColor(0xFF000000);
        p.setShader(haze);
        r.set(0, 0, W, e);
        c.drawRect(r, p);
        p.setShader(null);
    }

    /** Hacia dónde apunta en la pantalla una calle, contando con la inclinación. */
    private float angle(TileData.Label q) {
        float a = q.angle - bearing;
        if (ps < 0.01) return a;
        double g = 40 / sc, t = Math.toRadians(q.angle), x = q.wx + Math.cos(t) * g, y = q.wy + Math.sin(t) * g;
        return (float) Math.toDegrees(Math.atan2(sy(x, y) - sy(q.wx, q.wy), sx(x, y) - sx(q.wx, q.wy)));
    }

    // ---- ruta ----
    private final float[][] band = {pts, new float[256], new float[256], new float[256], new float[256], new float[256], new float[256], new float[256]};     // de cerca a lejos: cada vez más fina
    private final int[] bn = new int[8];

    private void route(Canvas c, Nav n, Nav.Route rt, int W, int H, int color, int edge, float k) {
        if (rt == null) return;
        int from = n.driving && n.onRoute ? n.seg + 1 : 1;
        Arrays.fill(bn, 0);
        double wx = n.driving && n.onRoute ? px : rt.wx[0], wy = n.driving && n.onRoute ? py : rt.wy[0];
        double qx = gx(wx, wy), qy = gy(wx, wy);
        float g = 60 * u;
        double lim = ps < 0.01 ? 1e18 : dist * 0.75;                // por detrás de la cámara no hay nada que pintar
        for (int i = from; i < rt.wx.length; i++) {
            double x = gx(rt.wx[i], rt.wy[i]), y = gy(rt.wx[i], rt.wy[i]);
            if (i < rt.wx.length - 1 && Math.abs(x - qx) + Math.abs(y - qy) < 2.5) continue;
            double ex = x, ey = y;
            if (qy > lim || y > lim) {
                if (qy > lim && y > lim) { qx = ex; qy = ey; continue; }
                double f = (lim - qy) / (y - qy), mx = qx + (x - qx) * f;
                if (qy > lim) { qx = mx; qy = lim; } else { x = mx; y = lim; }
            }
            int cut = ps < 0.01 ? 1 : (int) Math.max(1, Math.min(24, Math.hypot(x - qx, y - qy) / (dist * 0.12)));
            double lx = qx, ly = qy;
            for (int j = 1; j <= cut; j++) {
                double nx = qx + (x - qx) * j / cut, ny = qy + (y - qy) * j / cut;
                double ka = dist / (dist - ly * ps), kb = dist / (dist - ny * ps);
                float x1 = (float) (ax + lx * ka), y1 = (float) (ay + ly * pc * ka), x2 = (float) (ax + nx * kb), y2 = (float) (ay + ny * pc * kb);
                lx = nx;
                ly = ny;
                if (Math.max(x1, x2) < -g || Math.min(x1, x2) > W + g || Math.max(y1, y2) < -g || Math.min(y1, y2) > H + g) continue;
                double m = (ka + kb) / 2;
                int b = ps < 0.01 ? 0 : (int) Math.max(0, Math.min(7, (1.04 - m) / 0.08));
                if (bn[b] + 4 > band[b].length) band[b] = Arrays.copyOf(band[b], band[b].length * 2);
                float[] o = band[b];
                o[bn[b]++] = x1;
                o[bn[b]++] = y1;
                o[bn[b]++] = x2;
                o[bn[b]++] = y2;
            }
            qx = ex;
            qy = ey;
        }
        float wd = Math.max(7, Math.min(15, 7 + (zoom - 13) * 2.4f)) * u * k;
        for (int pass = 0; pass < 2; pass++) {
            sp.setColor(pass == 0 ? edge : color);
            for (int b = 7; b >= 0; b--) {
                if (bn[b] == 0) continue;
                float f = 1 - b * 0.08f;
                sp.setStrokeWidth((wd + (pass == 0 ? 4 * u : 0)) * f);
                c.drawLines(band[b], 0, bn[b], sp);
            }
        }
    }

    // ---- tráfico ----
    private final float[] inX = new float[60], inY = new float[60];

    private void incidents(Canvas c, Nav n, int W, int H) {
        List<Traffic.Incident> l = host.model().traffic;
        if (l.isEmpty() || n.route == null) return;
        int k = 0;
        for (Traffic.Hit h : n.route.hits) k = incident(c, h.inc, k, W, H);     // primero lo que está en la ruta
        if (zoom > 8) for (Traffic.Incident q : l) if (q.kind < Traffic.LANE || zoom > 11) k = incident(c, q, k, W, H);
    }

    private int incident(Canvas c, Traffic.Incident q, int k, int W, int H) {
        if (k >= inX.length) return k;
        float x = sx(q.wx, q.wy), y = sy(q.wx, q.wy);
        if (x < -20 || y < -20 || x > W + 20 || y > H + 20) return k;
        for (int i = 0; i < k; i++) if (Math.abs(inX[i] - x) < 24 * u && Math.abs(inY[i] - y) < 24 * u) return k;
        inX[k] = x;
        inY[k] = y;
        c.save();
        c.scale(u, u);
        x /= u;
        y /= u;
        dot(c, x, y, 17, 0xFFFFFFFF);
        dot(c, x, y, 14.5f, q.color());
        icon(c, q.icon(), x, y, 17, 0xFFFFFFFF, 2.4f);
        hit(A.INCIDENT, q, x - 21, y - 21, 42, 42);
        c.restore();
        return k + 1;
    }

    // ---- rótulos ----
    private void labels(int W, int H) {
        relabel = false;
        lz = zoom;
        lb = bearing;
        lp = pitch;
        lcx = cx;
        lcy = cy;
        marks.clear();
        nBox = 0;
        List<TileData.Label> all = new ArrayList<TileData.Label>();
        Set<Long> seen = new HashSet<Long>();
        for (Long k : wanted) {
            int z = (int) (k >> 56), x = (int) (k >> 28 & 0xFFFFFFF), y = (int) (k & 0xFFFFFFF), dz = Math.min(14, z);
            x >>= z - dz;
            y >>= z - dz;
            if (!seen.add(TileStore.key(dz, x, y))) continue;
            TileData.Label[] l = store.labels(dz, x, y);
            if (l == null) continue;
            for (TileData.Label q : l) if (visible(q)) {
                float a = sx(q.wx, q.wy), b = sy(q.wx, q.wy);
                if (a > -40 && b > -40 && a < W + 40 && b < H + 40) all.add(q);
            }
        }
        java.util.Collections.sort(all, new java.util.Comparator<TileData.Label>() {
            public int compare(TileData.Label a, TileData.Label b) {
                if (a.rank != b.rank) return a.rank < b.rank ? -1 : 1;
                if (a.len != b.len) return a.len > b.len ? -1 : 1;
                return a.text.compareTo(b.text);
            }
        });
        for (TileData.Label q : all) {
            if (marks.size() >= 46) break;
            float a = sx(q.wx, q.wy), b = sy(q.wx, q.wy);
            double k = far(q.wx, q.wy);
            if (ps > 0.01 && (b < 26 * u || k < 0.5 && q.kind != TileData.L_PLACE)) continue;       // en el horizonte solo pueblos
            Mark m = new Mark();
            m.l = q;
            m.text = q.text;
            boolean dup = false;
            float gap = (q.kind == TileData.L_ROAD ? 230 : q.kind == TileData.L_SHIELD ? 190 : 120) * u;
            for (Mark o : marks) if (o.l.kind == q.kind && o.l.text.equals(q.text) && q.kind != TileData.L_FUEL
                    && Math.hypot(sx(o.l.wx, o.l.wy) - a, sy(o.l.wx, o.l.wy) - b) < gap) { dup = true; break; }
            if (dup) continue;
            float hw, hh;
            if (q.kind == TileData.L_FUEL) { hw = hh = 13 * u; }
            else {
                m.size = (q.kind == TileData.L_PLACE ? (q.rank < 14 ? 21 : q.rank < 20 ? 18 : 15.5f) : q.kind == TileData.L_SHIELD ? 13 : 14.5f) * u;
                m.tw = measure(m.text, m.size, q.kind != TileData.L_ROAD);
                hw = m.tw / 2 + 5 * u;
                hh = m.size * 0.7f;
                if (q.kind == TileData.L_ROAD) {
                    if (m.tw > q.len * sc * 1.1 * k) continue;
                    double an = Math.toRadians(angle(q));
                    float ca = (float) Math.abs(Math.cos(an)), sa = (float) Math.abs(Math.sin(an));
                    float hw2 = hw * ca + hh * sa;
                    hh = hw * sa + hh * ca;
                    hw = hw2;
                }
            }
            if (!free(a - hw, b - hh, a + hw, b + hh)) continue;
            marks.add(m);
        }
    }

    private boolean visible(TileData.Label q) {
        float z = zoom;
        if (q.kind == TileData.L_PLACE)
            return q.rank < 14 ? z < 13.6f && (q.rank <= 4 || z > 5.5f) : q.rank < 20 ? z > 7.5f && z < 14.6f
                    : q.rank < 26 ? z > 9.5f && z < 15.2f : q.rank == 26 ? z > 11 && z < 15 : z > 13.2f && z < 15.9f;
        if (q.kind == TileData.L_ROAD) return z > (q.rank <= 50 - TileData.SECONDARY ? 13.2f : 14.7f);
        if (q.kind == TileData.L_SHIELD) return z > (q.rank <= 40 - TileData.TRUNK ? 8 : 11) && z < 16.6f;
        return z > 13.8f;
    }

    private boolean free(float a, float b, float c, float d) {
        for (int i = 0; i < nBox; i += 4)
            if (a < boxes[i + 2] && c > boxes[i] && b < boxes[i + 3] && d > boxes[i + 1]) return false;
        if (nBox + 4 > boxes.length) boxes = Arrays.copyOf(boxes, boxes.length * 2);
        boxes[nBox++] = a;
        boxes[nBox++] = b;
        boxes[nBox++] = c;
        boxes[nBox++] = d;
        return true;
    }

    private void drawLabels(Canvas c) {
        Theme.Map m = Theme.get().map;
        for (int i = 0; i < marks.size(); i++) {
            Mark k = marks.get(i);
            float x = sx(k.l.wx, k.l.wy), y = sy(k.l.wx, k.l.wy);
            if (k.l.kind == TileData.L_FUEL) {
                dot(c, x, y, 11 * u, m.shield);
                icon(c, Icons.FUEL, x, y, 13 * u, m.shieldText);
                continue;
            }
            boolean bold = k.l.kind != TileData.L_ROAD;
            tp.setTypeface(bold ? semi : medium);
            tp.setTextSize(k.size);
            if (k.l.kind == TileData.L_SHIELD) {
                box(c, x - k.tw / 2 - 5 * u, y - 9.5f * u, k.tw + 10 * u, 19 * u, 4 * u, m.shield);
                tp.setColor(m.shieldText);
                c.drawText(k.text, x - k.tw / 2, y + k.size * 0.35f, tp);
                continue;
            }
            boolean rot = k.l.kind == TileData.L_ROAD;
            if (rot) {
                float a = Geo.turn(0, angle(k.l));
                if (a > 90) a -= 180;
                if (a < -90) a += 180;
                c.save();
                c.translate(x, y);
                c.rotate(a);
                x = 0;
                y = 0;
            }
            tp.setStyle(Paint.Style.STROKE);
            tp.setStrokeJoin(Paint.Join.ROUND);
            tp.setStrokeWidth(3.4f * u);
            tp.setColor(m.halo);
            c.drawText(k.text, x - k.tw / 2, y + k.size * 0.34f, tp);
            tp.setStyle(Paint.Style.FILL);
            tp.setColor(m.label);
            c.drawText(k.text, x - k.tw / 2, y + k.size * 0.34f, tp);
            if (rot) c.restore();
        }
    }

    private void overlay(Canvas c, Nav n) {
        Theme t = Theme.get();
        if (n.dest != null) {
            float x = sx(Geo.wx(n.dest.lon), Geo.wy(n.dest.lat)), y = sy(Geo.wx(n.dest.lon), Geo.wy(n.dest.lat));
            dot(c, x, y, 17 * u, t.text);
            dot(c, x, y, 14 * u, t.route);
            dot(c, x, y, 5 * u, 0xFFFFFFFF);
        }
        if (!has) return;
        float x = sx(px, py), y = sy(px, py);
        c.save();
        c.translate(x, y);
        c.scale(1, (float) Math.min(1, pc * 1.15));                 // tumbada sobre el suelo
        dot(c, 0, 0, 25 * u, Theme.alpha(t.route, 0.24f));
        c.rotate(pb - bearing);
        c.scale(u * 1.12f, u * 1.12f);
        sp.setColor(0xFFFFFFFF);
        sp.setStrokeWidth(5.5f);
        c.drawPath(arrow, sp);
        p.setColor(t.night ? 0xFF2F86EE : t.accent);
        c.drawPath(arrow, p);
        c.restore();
    }

    // ---- controles sobre el mapa ----
    private void chrome(Canvas c, Nav n) {
        Theme t = Theme.get();
        Model m = host.model();
        int panel = t.night ? 0xFF25323A : t.raised;
        float right = w - 46;

        text(c, "© OpenStreetMap · OpenMapTiles · OpenFreeMap", w - 8, h - 6, 11, false, Theme.alpha(t.map.label, 0.75f), RIGHT, w - 20);

        if (n.driving) banner(c, n, panel);
        else if (!n.preview) {
            float bw = Math.min(380, w - 108);
            box(c, 16, 16, bw, 60, 30, isPressed(A.SEARCH, null) ? t.raised : panel);
            icon(c, Icons.SEARCH, 46, 46, 25, t.dim);
            text(c, "¿A dónde vamos?", 74, 53, 21, false, t.text, LEFT, bw - 80);
            hit(A.SEARCH, null, 16, 16, bw, 60);
        }

        // Brújula: norte arriba o sentido de la marcha
        dot(c, right, 46, 30, isPressed(A.NORTH, null) ? t.raised : panel);
        c.save();
        c.translate(right, 46);
        c.rotate(-bearing);
        p.setColor(0xFFE5484D);
        Path nd = needle();
        c.drawPath(nd, p);
        c.rotate(180);
        p.setColor(t.dim);
        c.drawPath(nd, p);
        c.restore();
        hit(A.NORTH, null, right - 34, 12, 68, 68);

        if (!n.preview) {
            float zy = Math.max(118, h * 0.5f - 62);
            box(c, right - 30, zy, 60, 124, 30, panel);
            if (isPressed(A.ZOOM_IN, null)) dot(c, right, zy + 31, 27, t.raised);
            if (isPressed(A.ZOOM_OUT, null)) dot(c, right, zy + 93, 27, t.raised);
            icon(c, Icons.PLUS, right, zy + 32, 27, t.text);
            icon(c, Icons.MINUS, right, zy + 92, 27, t.text);
            hit(A.ZOOM_IN, null, right - 38, zy, 76, 62);
            hit(A.ZOOM_OUT, null, right - 38, zy + 62, 76, 62);
        }

        float foot = n.driving ? h - 92 : h - 16;
        if (!n.preview) {
            if (!follow) button(c, A.CENTER, null, "Centrar", Icons.LOCATE, right + 30 - 142, foot - (w < 420 ? 150 : 60), 142, 60, t.accent, t.onAccent);
            if (has && speed > 0.9f && n.offer == null) {
                String s = String.valueOf(Math.round(speed * 3.6f));
                box(c, 16, foot - 78, 104, 78, 24, panel);
                text(c, s, 68, foot - 31, 42, true, t.text, CENTER, 96);
                text(c, "km/h", 68, foot - 11, 15, false, t.dim, CENTER, 90);
            }
            if (m.fuelChip && n.offer == null) fuelChip(c, m, foot, panel);
            if (m.fuelOpen && n.offer == null) fuelCard(c, m, foot - 88, panel);
        }
        if (n.driving) { footer(c, n, panel); warning(c, n, panel); }
        if (n.preview) card(c, n);

        String note = m.mapNote;
        if (note.length() > 0 && !n.preview) {
            float tw = Math.min(measure(note, 17, false), w - 80), y = n.driving ? (alert(n) != null ? 190 : 136) : 92;
            box(c, 16, y, tw + 32, 38, 19, panel);
            text(c, note, 32, y + 25, 17, false, t.dim, LEFT, tw + 1);
        }
    }

    // ---- consumo ----
    private void fuelChip(Canvas c, Model m, float foot, int panel) {
        Theme t = Theme.get();
        Fuel f = m.fuel;
        float x = has && speed > 0.9f ? 128 : 16;
        boolean num = f.state == Fuel.OK && (f.now >= 0 || f.avg >= 0);
        box(c, x, foot - 78, 104, 78, 24, isPressed(A.FUEL, null) || m.fuelOpen ? t.raised : panel);
        if (num) {
            boolean live = f.now >= 0;
            text(c, Fuel.text(live ? f.now : f.avg), x + 52, foot - 31, live ? 36 : 30, true, live ? level(f, f.now) : t.text, CENTER, 98);
            text(c, live ? "l/100 km" : "media", x + 52, foot - 11, 15, false, t.dim, CENTER, 98);
        } else {
            icon(c, Icons.FUEL, x + 52, foot - 50, 30, t.dim);
            text(c, "Consumo", x + 52, foot - 13, 15, false, t.dim, CENTER, 98);
        }
        hit(A.FUEL, null, x, foot - 82, 108, 86);
    }

    /** Verde por debajo de tu media, ámbar cuando la pasas de largo. */
    private static int level(Fuel f, float l) {
        Theme t = Theme.get();
        float ref = f.avg > 0 ? f.avg : 6.5f;
        return l <= ref * 1.05f ? t.good : l <= ref * 1.6f ? t.text : t.warn;
    }

    private void fuelCard(Canvas c, Model m, float bottom, int panel) {
        Theme t = Theme.get();
        Fuel f = m.fuel;
        boolean ok = f.state == Fuel.OK;
        float bw = Math.min(344, w - 100), ch = ok ? (m.hasTrips ? 286 : 226) : m.hasTrips || f.state == Fuel.OFF ? 212 : 150, x = 16, y = Math.max(8, bottom - ch);
        box(c, x, y, bw, ch, 28, panel);
        hit(0, null, x, y, bw, ch);                     // que un toque en la ficha no mueva el mapa
        text(c, "Consumo", x + 24, y + 38, 20, true, t.dim, LEFT, bw - 100);
        round(c, A.FUEL, null, Icons.X, x + bw - 38, y + 32, 22, t.night ? 0xFF36454E : 0xFFE6EBEA, t.text);
        if (!ok) {
            String s = f.state == Fuel.OFF ? "Ralentí puede leer el consumo que el coche manda a esta pantalla. Hazlo con el coche parado."
                    : f.state == Fuel.CONNECTING ? "Preguntando al coche…"
                    : f.state == Fuel.NO_DATA ? "Conectado, pero el coche aún no manda el consumo. Arranca el motor y circula un poco."
                    : "Esta pantalla no comparte el consumo con otras apps. Puedes verlo en la pantalla original del coche.";
            wrap(c, s, x + 24, y + 72, 18, false, t.text, LEFT, bw - 48, 4);
            float by = y + ch - 62;
            if (f.state == Fuel.OFF) button(c, A.FUEL_READ, null, "Leer el consumo", Icons.FUEL, x + 18, by, bw - 36, 50, t.accent, t.onAccent);
            else if (m.hasTrips) button(c, A.FUEL_SCREEN, null, "Ver viajes del coche", Icons.OPEN, x + 18, by, bw - 36, 50, t.night ? 0xFF36454E : 0xFFE6EBEA, t.text);
            return;
        }
        float tw = text(c, Fuel.text(f.now), x + 24, y + 96, 58, true, f.now >= 0 ? level(f, f.now) : t.dim, LEFT, 150);
        text(c, f.now >= 0 ? "l/100 km" : "Se mide desde 30 km/h", x + 34 + tw, y + 95, f.now >= 0 ? 20 : 17, false, t.dim, LEFT, bw - tw - 56);
        // Últimos minutos: cada barra son unos dos segundos
        float gx = x + 24, gw = bw - 48, gy = y + 152, st = gw / Fuel.BARS, top = Math.max(12, f.avg * 2.2f);
        for (int i = 0; i < Fuel.BARS; i++) {
            int k = i - (Fuel.BARS - f.nBars);
            float l = k < 0 ? 0 : Math.min(top, f.bars[k]);
            float bh = Math.max(3, 40 * l / top);
            box(c, gx + i * st, gy - bh, st - 2, bh, 1.5f, k < 0 ? Theme.alpha(t.dim, 0.25f) : level(f, f.bars[k]));
        }
        float col = gw / 3;
        cell(c, "Media", Fuel.text(f.avg), gx, y + 180, col);
        cell(c, "Autonomía", f.range > 0 ? f.range + " km" : "–", gx + col, y + 180, col);
        cell(c, "Este viaje", String.format(java.util.Locale.ROOT, "%.1f", m.tripKm).replace('.', ',') + " km", gx + col * 2, y + 180, col);
        if (m.hasTrips) button(c, A.FUEL_SCREEN, null, "Ver viajes del coche", Icons.OPEN, x + 18, y + ch - 62, bw - 36, 50, t.night ? 0xFF36454E : 0xFFE6EBEA, t.text);
    }

    private void cell(Canvas c, String a, String b, float x, float y, float ww) {
        Theme t = Theme.get();
        text(c, a, x, y, 15.5f, false, t.dim, LEFT, ww - 6);
        text(c, b, x, y + 27, 22, true, t.text, LEFT, ww - 6);
    }

    private Path needleP;

    private Path needle() {
        if (needleP == null) {
            needleP = new Path();
            needleP.moveTo(0, -17);
            needleP.lineTo(6.5f, 0);
            needleP.lineTo(-6.5f, 0);
            needleP.close();
        }
        return needleP;
    }

    private void banner(Canvas c, Nav n, int panel) {
        Theme t = Theme.get();
        float bw = Math.min(460, w - 108);
        box(c, 16, 16, bw, 108, 28, panel);
        if (n.arrived) {
            icon(c, Icons.FLAG, 66, 70, 46, t.good);
            text(c, "Has llegado", 114, 66, 28, true, t.text, LEFT, bw - 110);
            text(c, n.dest == null ? "" : n.dest.name, 114, 96, 20, false, t.dim, LEFT, bw - 110);
            return;
        }
        if (n.next == null || n.loading) {
            icon(c, Icons.REFRESH, 66, 70, 40, t.dim);
            text(c, "Calculando otra ruta", 114, 78, 23, true, t.text, LEFT, bw - 110);
            return;
        }
        icon(c, n.next.icon, 66, 70, 58, t.accent, 2.4f);
        if (n.next.exit > 0) text(c, String.valueOf(n.next.exit), 66, 79, 23, true, t.text, CENTER, 40);
        text(c, Nav.metres(n.toNext), 114, 62, 35, true, t.text, LEFT, bw - 110);
        text(c, n.next.street.length() > 0 ? n.next.street : n.next.text, 114, 98, w < 420 ? 19 : 22, false, t.dim, LEFT, bw - (w < 420 ? 124 : 112));
    }

    private void footer(Canvas c, Nav n, int panel) {
        Theme t = Theme.get();
        Model m = host.model();
        float y = h - 82, bw = w - 32;
        box(c, 16, y, bw, 62, 31, panel);
        long now = System.currentTimeMillis();
        float x = 40;
        x += text(c, Nav.arrival(n.leftSecs, now), x, y + 41, 28, true, t.text, LEFT, 90) + 18;
        x += text(c, Nav.minutes(n.leftSecs), x, y + 40, 21, false, t.good, LEFT, 130) + 18;
        if (measure(Nav.metres(n.left), 21, false) <= w - 150 - x) text(c, Nav.metres(n.left), x, y + 40, 21, false, t.dim, LEFT, w - 150 - x);
        icon(c, m.voice ? Icons.VOL : Icons.MUTE, w - 112, y + 31, 26, m.voice ? t.text : t.dim);
        hit(A.MUTE, null, w - 146, y - 4, 66, 70);
        round(c, A.NAV_STOP, null, Icons.X, w - 48, y + 31, 25, t.raised, t.text);
    }

    /** Lo próximo que hay en la ruta: un corte se avisa desde lejos; lo demás, a 15 km. */
    private static Traffic.Hit alert(Nav n) {
        if (n.route == null || !n.onRoute) return null;
        double at = n.route.total - n.left;
        Traffic.Hit best = null;
        for (Traffic.Hit h : n.route.hits) {
            double d = h.end - at;
            if (d < 0 || h.inc.kind == Traffic.WORKS && d > 2000) continue;
            if (h.inc.kind == Traffic.CLOSED) return h;
            if (best == null && h.at - at < 15000) best = h;
        }
        return best;
    }

    private void warning(Canvas c, Nav n, int panel) {
        Theme t = Theme.get();
        Traffic.Hit h = n.arrived ? null : alert(n);
        if (h != null) {
            double d = h.at - (n.route.total - n.left);
            String s = h.inc.title() + (d > 60 ? " a " + Nav.metres(d) : "") + (h.inc.road.length() > 0 ? " · " + h.inc.road : "");
            float tw = Math.min(measure(s, 18, true), w - 96);
            box(c, 16, 134, tw + 66, 46, 23, isPressed(A.INCIDENT, h.inc) ? t.raised : panel);
            dot(c, 39, 157, 17, h.inc.color());
            icon(c, h.inc.icon(), 39, 157, 19, 0xFFFFFFFF, 2.4f);
            text(c, s, 64, 163.5f, 18, true, t.text, LEFT, tw + 1);
            hit(A.INCIDENT, h.inc, 16, 130, tw + 66, 54);
        }
        if (n.offer == null) return;
        float bw = Math.min(480, w - 32), y = this.h - 92 - 158;
        box(c, 16, y, bw, 150, 28, t.surface);
        text(c, n.offerText, 40, y + 36, 21, true, t.text, LEFT, bw - 48);
        long more = Math.round((n.offer.secs - n.leftSecs) / 60);
        text(c, "Otro camino: " + (more > 0 ? "+" + more + " min" : "sin perder tiempo") + " · " + Nav.metres(n.offer.total), 40, y + 64, 18.5f, false, t.dim, LEFT, bw - 48);
        float half = (bw - 46) / 2;
        button(c, A.OFFER_YES, null, "Cambiar", Icons.COMPASS, 34, y + 80, half, 56, t.accent, t.onAccent);
        button(c, A.OFFER_NO, null, "Seguir", -1, 34 + half + 10, y + 80, half, 56, t.raised, t.text);
    }

    /** Alto de la ficha, según lo que haya que enseñar. */
    private static float cardH(Nav n) { return 218 + (n.route != null || failed(n) ? 46 : 0) + (n.traffic != Nav.T_OFF ? 28 : 0) + (n.options.size() > 1 ? 66 : 0); }

    private static boolean failed(Nav n) { return n.route == null && !n.loading && n.error.length() > 0; }

    private void card(Canvas c, Nav n) {
        Theme t = Theme.get();
        Model m = host.model();
        boolean ready = n.route != null;
        float ch = cardH(n), y = h - ch - 16, bw = Math.min(560, w - 32), x = 16;
        box(c, x, y, bw, ch, 30, t.surface);
        text(c, n.dest.name, x + 26, y + 42, 26, true, t.text, LEFT, bw - 110);
        String l2 = n.loading ? "Calculando la ruta…" : ready ? Nav.minutes(n.route.secs) + " · " + Nav.metres(n.route.total)
                + (w < 420 ? " · " : " · llegas a las ") + Nav.arrival(n.route.secs, System.currentTimeMillis()) : n.error;
        text(c, l2, x + 26, y + 74, 20, false, n.error.length() > 0 && !ready ? t.warn : t.dim, LEFT, bw - 52);
        round(c, A.NAV_STOP, null, Icons.X, x + bw - 42, y + 38, 25, t.raised, t.text);

        float by = y + 94, bx = x + 22, full = bw - 44;
        if (n.traffic != Nav.T_OFF) {
            boolean cut = ready && n.route.closure(0) != null, any = ready && !n.route.hits.isEmpty();
            String s = n.fromDisk ? "Ruta guardada. Sin internet no hay avisos de tráfico" : n.traffic == Nav.T_WAIT ? "Mirando el tráfico…" : n.traffic == Nav.T_FAIL ? "Sin datos de tráfico ahora mismo" : Traffic.summary(n.route.hits);
            int col = cut ? 0xFFD0342C : any ? t.warn : t.dim;
            if (cut && t.night) col = 0xFFFF8A7F;
            text(c, s, x + 26, by + 8, 18, cut, n.traffic == Nav.T_OK ? col : t.dim, LEFT, bw - 52);
            by += 28;
        }
        if (n.options.size() > 1) {
            int k = n.options.size();
            float cw = (full - 10 * (k - 1)) / k;
            for (int i = 0; i < k; i++) {
                Nav.Route o = n.options.get(i);
                boolean on = o == n.route, cut = o.closure(0) != null;
                float ox = bx + i * (cw + 10);
                box(c, ox, by, cw, 56, 16, on ? t.accent : t.line);
                box(c, ox + 2, by + 2, cw - 4, 52, 14, isPressed(A.NAV_OPTION, i) ? t.raised : t.surface);
                text(c, Nav.minutes(o.secs), ox + cw / 2, by + 25, 19, true, t.text, CENTER, cw - 12);
                text(c, cut ? "Cortada" : Nav.metres(o.total), ox + cw / 2, by + 45, 15.5f, cut, cut ? (t.night ? 0xFFFF8A7F : 0xFFD0342C) : t.dim, CENTER, cw - 12);
                hit(A.NAV_OPTION, i, ox, by, cw, 58);
            }
            by += 66;
        }
        int ext = (m.hasGmaps ? 1 : 0) + (m.hasWaze ? 1 : 0);
        float first = ext == 0 ? full : ext == 1 ? full * 0.5f - 5 : full * 0.36f - 7;
        boolean bad = failed(n);
        button(c, A.NAV_GO, null, bad ? "Reintentar" : "Empezar", bad ? Icons.REFRESH : Icons.COMPASS, bx, by, first, 58, ready || bad ? t.accent : t.raised, ready || bad ? t.onAccent : t.dim);
        bx += first + 10;
        float each = ext == 0 ? 0 : (full - first - 10 * ext) / ext;
        if (m.hasGmaps) { button(c, A.NAV_EXTERNAL, "gmaps", ext == 2 ? "Google" : "Google Maps", Icons.OPEN, bx, by, each, 58, t.raised, t.text); bx += each + 10; }
        if (m.hasWaze) button(c, A.NAV_EXTERNAL, "waze", "Waze", Icons.OPEN, bx, by, each, 58, t.raised, t.text);

        float hy = by + 68, half = full / 2;
        if (ready) {
            int sv = m.save;
            boolean all = sv == 100 || n.fromDisk;
            String s = all ? "Ruta guardada para ir sin internet" : sv == -2 ? "Sin internet. Sigue sola cuando vuelva" : sv >= 0 ? "Guardando la ruta · " + sv + " %" : w < 420 ? "Guardar ruta y mapa" : "Guardar la ruta y su mapa sin internet";
            link(c, all || sv != -1 ? 0 : A.SAVE_ROUTE, all ? Icons.CHECK : Icons.SAVE, s, x + 22, hy, full);
            hy += 46;
        }
        if (bad) { link(c, A.NET_TEST, Icons.WIFI, "Probar la conexión y ver qué falla", x + 22, hy, full); hy += 46; }
        link(c, A.SAVE_HOME, Icons.HOME, half < 220 ? "Casa" : "Guardar como casa", x + 22, hy, half);
        link(c, A.SAVE_WORK, Icons.WORK, half < 220 ? "Trabajo" : "Guardar como trabajo", x + 22 + half, hy, half);
    }

    private void link(Canvas c, int id, int ic, String s, float x, float y, float ww) {
        Theme t = Theme.get();
        int col = isPressed(id, null) ? t.accent : t.dim;
        icon(c, ic, x + 16, y + 22, 21, col);
        text(c, s, x + 36, y + 28, 18, false, col, LEFT, ww - 44);
        hit(id, null, x, y - 6, ww, 56);
    }

    // ---- gestos ----
    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (pick(x / u, y / u)) mode = 1;     // incluye zonas sin acción (id 0)
                else {
                    mode = 2;
                    moved = false;
                    sx = lx = x;
                    sy = ly = y;
                    postDelayed(longPress, 600);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(longPress);
                pressed = 0;
                if (e.getPointerCount() >= 2) {
                    mode = 3;
                    span = span0 = dist(e);
                    turn0 = turn = twist(e);
                    turning = false;
                    two = 0;
                    xa = e.getX(0);
                    ya = e.getY(0);
                    xb = e.getX(1);
                    yb = e.getY(1);
                    lx = (e.getX(0) + e.getX(1)) / 2;
                    ly = (e.getY(0) + e.getY(1)) / 2;
                    zoomTo = zoom;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mode == 2) {
                    if (!moved && Math.hypot(x - sx, y - sy) < 12 * u) return true;
                    if (!moved) { moved = true; removeCallbacks(longPress); release(); }
                    drag(x - lx, y - ly);
                    lx = x;
                    ly = y;
                } else if (mode == 3 && e.getPointerCount() >= 2) {
                    float s = dist(e), mx = (e.getX(0) + e.getX(1)) / 2, my = (e.getY(0) + e.getY(1)) / 2, a = twist(e);
                    if (two == 0) {
                        // Los dos dedos a la vez hacia arriba o hacia abajo: inclinar. Cualquier otra cosa: mover, acercar y girar.
                        float d0 = e.getY(0) - ya, d1 = e.getY(1) - yb, side = Math.max(Math.abs(e.getX(0) - xa), Math.abs(e.getX(1) - xb));
                        boolean flat = Math.abs(xa - xb) > Math.abs(ya - yb) * 1.2f;
                        if (Math.abs(s - span0) > 12 * u || Math.abs(Geo.turn(turn0, a)) > 6 || side > 16 * u || !flat && Math.abs(my - ly) > 12 * u) two = 1;
                        else if (flat && d0 * d1 > 0 && Math.min(Math.abs(d0), Math.abs(d1)) > 14 * u) two = 2;
                        else return true;
                        if (two == 1) release();
                        ly = my;
                        lx = mx;
                        span = s;
                        north = false;
                    }
                    if (two == 2) {
                        userPitch = true;
                        pitch = pitchTo = Math.max(0, Math.min(60, pitchTo - (my - ly) / u * 0.3f));
                        lx = mx;
                        ly = my;
                        lastTouch = SystemClock.uptimeMillis();
                        invalidate();
                        return true;
                    }
                    userZoom = true;
                    double[] before = world(lx, ly);
                    if (!turning && Math.abs(Geo.turn(turn0, a)) > 6) { turning = true; turn = a; }
                    if (turning) { bearing = Geo.turn(0, bearing - Geo.turn(turn, a)); turn = a; }
                    zoom = zoomTo = Math.max(MIN, Math.min(MAX, zoom + (float) (Math.log(Math.max(0.2f, s / Math.max(1, span))) / Math.log(2))));
                    project(getWidth(), getHeight());
                    double[] after = world(mx, my);
                    cx += before[0] - after[0];
                    cy += before[1] - after[1];
                    span = s;
                    lx = mx;
                    ly = my;
                }
                lastTouch = SystemClock.uptimeMillis();
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (mode == 3 && !follow && Math.abs(Geo.turn(0, bearing)) < 6) { north = true; invalidate(); }     // casi al norte: se endereza
                mode = 0;
                return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                if (mode == 1 && pressed != 0) {
                    int id = pressed;
                    Object a = pressedArg;
                    pressed = 0;
                    pressedArg = null;
                    tap(id, a);
                } else if (mode == 2 && !moved) {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastTap < 320) { zoomBy(1); lastTap = 0; } else lastTap = now;
                }
                mode = 0;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                pressed = 0;
                mode = 0;
                invalidate();
                return true;
        }
        return true;
    }

    /** Suelta el seguimiento sin que el mapa dé un salto. */
    private void release() {
        follow = false;
    }

    private void drag(float dx, float dy) {
        double[] a = world(lx, ly), b = world(lx + dx, ly + dy);
        cx += a[0] - b[0];
        cy += a[1] - b[1];
        cy = Math.max(0, Math.min(1, cy));
        cx = Math.max(0, Math.min(1, cx));
    }

    private static float twist(MotionEvent e) {
        return (float) Math.toDegrees(Math.atan2(e.getY(1) - e.getY(0), e.getX(1) - e.getX(0)));
    }

    private static float dist(MotionEvent e) {
        return (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
    }

    @Override protected void paint(Canvas c) {}
}
