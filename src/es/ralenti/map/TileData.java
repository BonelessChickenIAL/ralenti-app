package es.ralenti.map;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Lector mínimo de teselas vectoriales (esquema OpenMapTiles). Guarda la geometría en
 * matrices compactas para no crear miles de objetos en pantallas con poca memoria.
 */
public final class TileData {
    // Clases de dibujo, en orden de pintado.
    public static final int WOOD = 0, GRASS = 1, URBAN = 2, WATER = 3, STREAM = 4, AIRPORT = 5, BUILDING = 6,
            PATH = 7, MINOR = 8, TERTIARY = 9, SECONDARY = 10, PRIMARY = 11, TRUNK = 12, MOTORWAY = 13,
            RAIL = 14, BORDER = 15, CLASSES = 16;

    public static final int L_PLACE = 0, L_ROAD = 1, L_SHIELD = 2, L_FUEL = 3;

    public static final class Label {
        public int kind, rank;
        public String text;
        public double wx, wy;       // posición en el mundo
        public float angle;         // grados, solo calles
        public double len;          // tramo recto disponible, en unidades de mundo
    }

    public int extent = 4096;
    public short[] xy = new short[8192];
    public int nxy;
    public int[] part = new int[512];           // índice en xy donde empieza cada trazo
    public int nPart;
    public int[] first = new int[512], count = new int[512];
    public byte[] cls = new byte[512];
    public boolean[] ramp = new boolean[512];
    public short[] box = new short[2048];
    public int n;
    public Label[] labels;

    private byte[] b;
    private final double ox, oy, size;          // origen y tamaño de la tesela en el mundo
    private final List<Label> lab = new ArrayList<Label>();

    public TileData(byte[] data, int z, int x, int y) {
        b = data;
        size = 1.0 / (1L << z);
        ox = x * size;
        oy = y * size;
        int p = 0;
        while (p < b.length) {
            long[] r = varint(p);
            int tag = (int) r[0];
            p = (int) r[1];
            if (tag == 26) {
                r = varint(p);
                p = (int) r[1];
                layer(p, p + (int) r[0]);
                p += (int) r[0];
            } else p = skip(p, tag & 7);
        }
        labels = lab.toArray(new Label[lab.size()]);
        b = null;
    }

    public int partEnd(int i) { return i + 1 < nPart ? part[i + 1] : nxy; }

    // ---- protobuf ----
    private int vp;                             // puntero del último varint rápido

    private long vi(int p) {
        long v = 0;
        int s = 0;
        while (true) {
            byte c = b[p++];
            v |= (long) (c & 127) << s;
            if (c >= 0) break;
            s += 7;
        }
        vp = p;
        return v;
    }

    private long[] varint(int p) { long v = vi(p); return new long[]{v, vp}; }

    private int skip(int p, int wire) {
        if (wire == 0) { vi(p); return vp; }
        if (wire == 1) return p + 8;
        if (wire == 5) return p + 4;
        if (wire == 2) { int l = (int) vi(p); return vp + l; }
        throw new IllegalArgumentException("tesela dañada");
    }

    private String str(int p, int e) { return new String(b, p, e - p, StandardCharsets.UTF_8); }

    private void layer(int p, int end) {
        String name = null;
        List<String> keys = new ArrayList<String>();
        List<Object> vals = new ArrayList<Object>();
        List<int[]> feats = new ArrayList<int[]>();
        int ext = 4096;
        while (p < end) {
            int tag = (int) vi(p);
            p = vp;
            int f = tag >> 3;
            if ((tag & 7) == 2) {
                int l = (int) vi(p);
                p = vp;
                if (f == 1) { name = str(p, p + l); if (!wanted(name)) return; }
                else if (f == 2) feats.add(new int[]{p, p + l});
                else if (f == 3) keys.add(str(p, p + l));
                else if (f == 4) vals.add(value(p, p + l));
                p += l;
            } else if (f == 5) { ext = (int) vi(p); p = vp; }
            else p = skip(p, tag & 7);
        }
        if (name == null || !wanted(name)) return;
        extent = ext;
        for (int[] f : feats) feature(name, keys, vals, f[0], f[1]);
    }

    private static boolean wanted(String n) {
        return n.equals("water") || n.equals("landcover") || n.equals("landuse") || n.equals("park")
                || n.equals("building") || n.equals("transportation") || n.equals("transportation_name")
                || n.equals("place") || n.equals("poi") || n.equals("waterway") || n.equals("aeroway")
                || n.equals("boundary");
    }

    private Object value(int p, int e) {
        while (p < e) {
            int tag = (int) vi(p);
            p = vp;
            int f = tag >> 3;
            if (f == 1) { int l = (int) vi(p); return str(vp, vp + l); }
            if (f == 4 || f == 5) return vi(p);
            if (f == 6) { long v = vi(p); return (v >>> 1) ^ -(v & 1); }
            if (f == 7) return vi(p);
            if (f == 3) {
                long v = 0;
                for (int i = 0; i < 8; i++) v |= (long) (b[p + i] & 255) << (8 * i);
                return (long) Double.longBitsToDouble(v);
            }
            if (f == 2) {
                int v = 0;
                for (int i = 0; i < 4; i++) v |= (b[p + i] & 255) << (8 * i);
                return (long) Float.intBitsToFloat(v);
            }
            p = skip(p, tag & 7);
        }
        return 0L;
    }

    private void feature(String layer, List<String> keys, List<Object> vals, int p, int e) {
        int type = 0, gs = 0, ge = 0;
        String klass = "", nm = null, ref = null, brunnel = "", sub = "";
        long rank = 99, admin = 9, isRamp = 0, maritime = 0;
        while (p < e) {
            int tag = (int) vi(p);
            p = vp;
            int f = tag >> 3;
            if (f == 2 && (tag & 7) == 2) {
                int l = (int) vi(p);
                int q = vp, qe = vp + l;
                while (q < qe) {
                    int k = (int) vi(q);
                    int v = (int) vi(vp);
                    q = vp;
                    if (k >= keys.size() || v >= vals.size()) continue;
                    String key = keys.get(k);
                    Object o = vals.get(v);
                    if (key.equals("class")) klass = String.valueOf(o);
                    else if (key.equals("name")) nm = String.valueOf(o);
                    else if (key.equals("ref")) ref = String.valueOf(o);
                    else if (key.equals("brunnel")) brunnel = String.valueOf(o);
                    else if (key.equals("subclass")) sub = String.valueOf(o);
                    else if (o instanceof Long) {
                        long n = (Long) o;
                        if (key.equals("rank")) rank = n;
                        else if (key.equals("admin_level")) admin = n;
                        else if (key.equals("ramp")) isRamp = n;
                        else if (key.equals("maritime")) maritime = n;
                    }
                }
                p = qe;
            } else if (f == 3) { type = (int) vi(p); p = vp; }
            else if (f == 4) { int l = (int) vi(p); gs = vp; ge = vp + l; p = ge; }
            else p = skip(p, tag & 7);
        }
        if (ge == 0) return;

        if (layer.equals("place")) {
            if (type != 1 || nm == null) return;
            int r = klass.equals("country") || klass.equals("continent") ? -1 : klass.equals("state") || klass.equals("province") ? -1
                    : klass.equals("city") ? (int) Math.min(rank, 12) : klass.equals("town") ? 14 + (int) Math.min(rank, 14) / 3
                    : klass.equals("village") ? 20 + (int) Math.min(rank, 20) / 4 : klass.equals("suburb") ? 26
                    : klass.equals("quarter") || klass.equals("neighbourhood") ? 30 : klass.equals("hamlet") ? 31 : -1;
            if (r >= 0) point(L_PLACE, nm, r, gs, ge);
            return;
        }
        if (layer.equals("poi")) {
            if (type == 1 && (klass.equals("fuel") || sub.equals("fuel"))) point(L_FUEL, nm == null ? "" : nm, 60, gs, ge);
            return;
        }
        if (layer.equals("transportation_name")) {
            if (type != 2) return;
            int c = road(klass);
            if (c < 0 || c == PATH) return;
            boolean big = c >= PRIMARY && ref != null && ref.length() > 0 && ref.length() <= 8;
            if (big) line(L_SHIELD, ref, 40 - c, gs, ge);
            if (nm != null && nm.length() > 0) line(L_ROAD, nm, 50 - c, gs, ge);
            return;
        }

        int c = -1;
        boolean rmp = false;
        if (layer.equals("water")) c = type == 3 && !brunnel.equals("tunnel") ? WATER : -1;
        else if (layer.equals("landcover")) c = klass.equals("wood") ? WOOD : klass.equals("grass") ? GRASS : -1;
        else if (layer.equals("park")) c = type == 3 ? GRASS : -1;
        else if (layer.equals("landuse")) c = klass.equals("residential") || klass.equals("commercial") || klass.equals("industrial") ? URBAN
                : klass.equals("cemetery") || klass.equals("pitch") ? GRASS : -1;
        else if (layer.equals("building")) c = BUILDING;
        else if (layer.equals("waterway")) c = type == 2 && !brunnel.equals("tunnel") ? STREAM : -1;
        else if (layer.equals("aeroway")) c = AIRPORT;
        else if (layer.equals("boundary")) c = admin <= 4 && maritime == 0 ? BORDER : -1;
        else if (layer.equals("transportation")) {
            if (type != 2) return;
            c = road(klass);
            rmp = isRamp == 1;
        }
        if (c < 0) return;
        geometry(c, rmp, type == 3, gs, ge);
    }

    private static int road(String k) {
        if (k.equals("motorway")) return MOTORWAY;
        if (k.equals("trunk")) return TRUNK;
        if (k.equals("primary")) return PRIMARY;
        if (k.equals("secondary")) return SECONDARY;
        if (k.equals("tertiary")) return TERTIARY;
        if (k.equals("minor") || k.equals("service") || k.equals("minor_road")) return MINOR;
        if (k.equals("path") || k.equals("track") || k.equals("pedestrian")) return PATH;
        if (k.equals("rail")) return RAIL;
        return -1;
    }

    private static int zz(long v) { return (int) ((v >>> 1) ^ -(v & 1)); }

    private void geometry(int c, boolean rmp, boolean poly, int p, int e) {
        if (n == first.length) grow();
        int f0 = nPart, x = 0, y = 0;
        int x0 = 32767, y0 = 32767, x1 = -32768, y1 = -32768;
        while (p < e) {
            int cmd = (int) vi(p);
            p = vp;
            int id = cmd & 7, rep = cmd >> 3;
            if (id == 7) {                      // cerrar: repetir el primer punto
                if (nPart > f0) add(xy[part[nPart - 1]], xy[part[nPart - 1] + 1]);
                continue;
            }
            for (int i = 0; i < rep; i++) {
                x += zz(vi(p));
                y += zz(vi(vp));
                p = vp;
                if (id == 1) {
                    if (nPart == part.length) part = java.util.Arrays.copyOf(part, nPart * 2);
                    part[nPart++] = nxy;
                }
                add(x, y);
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
            }
        }
        if (nPart == f0) return;
        first[n] = f0;
        count[n] = nPart - f0;
        cls[n] = (byte) (poly || c >= PATH || c == STREAM ? c : c);
        ramp[n] = rmp;
        box[n * 4] = (short) x0;
        box[n * 4 + 1] = (short) y0;
        box[n * 4 + 2] = (short) x1;
        box[n * 4 + 3] = (short) y1;
        if (c == AIRPORT && !poly) ramp[n] = true;      // pista dibujada como línea
        n++;
    }

    private void add(int x, int y) {
        if (nxy + 2 > xy.length) xy = java.util.Arrays.copyOf(xy, xy.length * 2);
        xy[nxy++] = (short) Math.max(-32768, Math.min(32767, x));
        xy[nxy++] = (short) Math.max(-32768, Math.min(32767, y));
    }

    private void grow() {
        int m = n * 2;
        first = java.util.Arrays.copyOf(first, m);
        count = java.util.Arrays.copyOf(count, m);
        cls = java.util.Arrays.copyOf(cls, m);
        ramp = java.util.Arrays.copyOf(ramp, m);
        box = java.util.Arrays.copyOf(box, m * 4);
    }

    private void point(int kind, String t, int rank, int p, int e) {
        vi(p);
        int x = zz(vi(vp));
        int y = zz(vi(vp));
        if (x < 0 || y < 0 || x >= extent || y >= extent) return;
        put(kind, t, rank, x, y, 0, 0);
    }

    private void put(int kind, String t, int rank, double x, double y, float ang, double len) {
        Label l = new Label();
        l.kind = kind;
        l.text = t;
        l.rank = rank;
        l.wx = ox + x / extent * size;
        l.wy = oy + y / extent * size;
        l.angle = ang;
        l.len = len / extent * size;
        lab.add(l);
    }

    /** Busca el tramo recto más largo de la calle para poner ahí el nombre. */
    private void line(int kind, String t, int rank, int p, int e) {
        int[] px = new int[64], py = new int[64];
        int m = 0, x = 0, y = 0;
        double bl = 0, bx = 0, by = 0;
        float ba = 0;
        while (true) {
            boolean endPart = p >= e;
            int id = 0, rep = 0;
            if (!endPart) {
                int cmd = (int) vi(p);
                p = vp;
                id = cmd & 7;
                rep = cmd >> 3;
            }
            if ((endPart || id == 1) && m > 1) {
                int s = 0;
                while (s < m - 1) {
                    double a0 = Math.atan2(py[s + 1] - py[s], px[s + 1] - px[s]);
                    int k = s + 1;
                    while (k < m - 1) {
                        double a = Math.atan2(py[k + 1] - py[k], px[k + 1] - px[k]);
                        double d = Math.abs(Math.atan2(Math.sin(a - a0), Math.cos(a - a0)));
                        if (d > 0.22) break;
                        k++;
                    }
                    double dx = px[k] - px[s], dy = py[k] - py[s], l = Math.sqrt(dx * dx + dy * dy);
                    double mx = (px[k] + px[s]) / 2.0, my = (py[k] + py[s]) / 2.0;
                    if (l > bl && mx >= 0 && my >= 0 && mx < extent && my < extent) {
                        bl = l;
                        // punto real de la línea más cercano al centro de la cuerda
                        double best = 1e18;
                        for (int i = s; i < k; i++) {
                            double ex = px[i + 1] - px[i], ey = py[i + 1] - py[i], q = ex * ex + ey * ey;
                            double u = q == 0 ? 0 : Math.max(0, Math.min(1, ((mx - px[i]) * ex + (my - py[i]) * ey) / q));
                            double hx = px[i] + ex * u, hy = py[i] + ey * u;
                            double dd = (hx - mx) * (hx - mx) + (hy - my) * (hy - my);
                            if (dd < best) { best = dd; bx = hx; by = hy; }
                        }
                        ba = (float) Math.toDegrees(Math.atan2(dy, dx));
                    }
                    s = k;
                }
                m = 0;
            }
            if (endPart) break;
            if (id == 7) continue;
            if (id == 1) m = 0;
            for (int i = 0; i < rep; i++) {
                x += zz(vi(p));
                y += zz(vi(vp));
                p = vp;
                if (m == px.length) { px = java.util.Arrays.copyOf(px, m * 2); py = java.util.Arrays.copyOf(py, m * 2); }
                px[m] = x;
                py[m++] = y;
            }
        }
        if (bl > 0) put(kind, t, rank, bx, by, ba, bl);
    }
}
