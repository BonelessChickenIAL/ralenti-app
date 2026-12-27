package es.ralenti.map;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

import es.ralenti.ui.Theme;

/**
 * Teselas en memoria, en disco y en la red. Lo que ya se ha visto queda guardado, así que
 * las zonas habituales se dibujan aunque no haya internet.
 */
public final class TileStore {
    public interface Source {
        /** Devuelve la tesela tal cual llega (puede venir comprimida). Lanza IOException si no hay red. */
        byte[] fetch(int z, int x, int y) throws IOException;
    }

    public interface Listener { void onTiles(); }

    private static final int MAX_BITMAPS = 32;
    private static final long MAX_DISK = 350L * 1024 * 1024;
    private static final long REFRESH = 45L * 86400000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final File dir;
    private final Source source;
    private final TilePainter painter = new TilePainter();
    private final ThreadPoolExecutor draw = pool(1), net = pool(2);
    public Listener listener;
    public float density = 1;

    // Solo hilo de interfaz
    private final LinkedHashMap<Long, Bitmap> bitmaps = new LinkedHashMap<Long, Bitmap>(32, 0.75f, true);
    private final Set<Long> pending = new HashSet<Long>();
    private final Map<Long, Long> failed = new HashMap<Long, Long>();
    private final LinkedHashMap<Long, TileData.Label[]> labels = new LinkedHashMap<Long, TileData.Label[]>(32, 0.75f, true);
    private final ArrayList<Bitmap> spare = new ArrayList<Bitmap>();
    private boolean night = true;

    // Compartido
    private volatile Set<Long> wanted = Collections.emptySet();
    private final LinkedHashMap<Long, TileData> parsed = new LinkedHashMap<Long, TileData>(8, 0.75f, true);

    private static ThreadPoolExecutor pool(int n) {
        ThreadPoolExecutor e = new ThreadPoolExecutor(n, n, 20, TimeUnit.SECONDS, new LinkedBlockingDeque<Runnable>());
        e.allowCoreThreadTimeOut(true);
        return e;
    }

    public TileStore(File dir, Source source) {
        this.dir = dir;
        this.source = source;
    }

    // ---- zonas y rutas guardadas a propósito ----
    /** Límites que pone OpenFreeMap a cada descarga para usar sin conexión. */
    public static final int MAX_TILES = 3000;
    public static final long MAX_BYTES = 50L * 1024 * 1024;

    /** Zonas {lat, lon, km} que no se borran ni se renuevan solas. */
    private volatile double[][] pins = new double[0][];

    public void begin(double[][] zones) {
        pins = zones;
        net.execute(new Runnable() { public void run() { prune(); } });
    }

    public void pin(double[][] zones) { pins = zones; }

    /** Descarga pedida por la persona: una zona o el camino de una ruta. */
    public static final class Job {
        public static final int RUN = 0, WAIT = 1, DONE = 2, FULL = 3, SPACE = 4;
        public final List<long[]> tiles;
        public final long renew;        // se vuelve a bajar lo anterior a este momento
        public volatile int done, state = RUN;
        public volatile long bytes;     // lo que ocupa
        private long down;
        private int next, live;
        private boolean cancelled;

        public Job(List<long[]> t, long renew) { tiles = t.size() > MAX_TILES ? t.subList(0, MAX_TILES) : t; this.renew = renew; }

        public int percent() { return tiles.isEmpty() ? 100 : done * 100 / tiles.size(); }
    }

    private final ThreadPoolExecutor bulk = pool(3);
    private Job job;

    public void cancel(Job j) { synchronized (this) { if (j != null) { j.cancelled = true; if (job == j) job = null; } } }

    /** La pone en marcha o la reanuda. Avisa por done en el hilo de interfaz. */
    public void save(final Job j, final Runnable tick) {
        synchronized (this) {
            if (job != null && job != j) job.cancelled = true;
            job = j;
            if (j.live > 0) return;
            j.cancelled = false;
            j.state = Job.RUN;
            j.live = 3;
        }
        for (int i = 0; i < 3; i++) bulk.execute(new Runnable() { public void run() { low(); work(j, tick); } });
    }

    private void work(Job j, Runnable tick) {
        int stop = Job.DONE;
        while (true) {
            long[] t;
            synchronized (this) {
                if (j.cancelled || j.state != Job.RUN || j.next >= j.tiles.size()) break;
                t = j.tiles.get(j.next++);
            }
            File f = file((int) t[0], (int) t[1], (int) t[2]);
            boolean ok = f.exists() && f.lastModified() >= j.renew;
            for (int n = 0; !ok && n < 3; n++) {
                try {
                    byte[] d = source.fetch((int) t[0], (int) t[1], (int) t[2]);
                    write(f, d);
                    synchronized (this) { j.down += d.length; }
                    ok = true;
                } catch (IOException e) {
                    // El servidor dice que no existe (mar, borde del mapa): se salta. La primera vez puede ser que haya cambiado la dirección.
                    if (n > 0 && String.valueOf(e.getMessage()).startsWith("HTTP 4")) { ok = true; break; }
                    try { Thread.sleep(1200L * (n + 1)); } catch (InterruptedException x) { n = 9; }
                } catch (RuntimeException e) { n = 9; }
            }
            synchronized (this) {
                if (!ok) { if (j.state == Job.RUN) j.state = Job.WAIT; break; }
                j.done++;
                j.bytes += f.length();
                if (j.down >= MAX_BYTES && j.state == Job.RUN) j.state = Job.FULL;
                else if (j.done % 40 == 0 && dir.getUsableSpace() < 60L * 1024 * 1024 && j.state == Job.RUN) j.state = Job.SPACE;
            }
            if (j.done % 5 == 0) ui.post(tick);
        }
        synchronized (this) {
            if (--j.live > 0) return;
            if (j.cancelled) return;
            if (j.state == Job.WAIT) { j.next = j.done = 0; j.bytes = 0; }      // al volver la red se repasa entera; lo bajado ya está
            else if (j.state == Job.RUN) j.state = Job.DONE;
        }
        ui.post(tick);
    }

    /** Todas las teselas a esa distancia o menos, de las lejanas a las de detalle y del centro hacia fuera. */
    public static List<long[]> around(double lat, double lon, double km) {
        final double x = Geo.wx(lon), y = Geo.wy(lat);
        double rad = km * 1000 / Geo.metersPerWorld(y);
        List<long[]> out = new ArrayList<long[]>();
        for (int z = 0; z <= 14; z++) {
            final int n = 1 << z;
            List<long[]> l = new ArrayList<long[]>();
            for (int tx = (int) Math.max(0, (x - rad) * n); tx <= Math.min(n - 1, (x + rad) * n); tx++)
                for (int ty = (int) Math.max(0, (y - rad) * n); ty <= Math.min(n - 1, (y + rad) * n); ty++)
                    if (touches(z, tx, ty, x, y, rad)) l.add(new long[]{z, tx, ty});
            Collections.sort(l, new Comparator<long[]>() {
                public int compare(long[] a, long[] b) { return Double.compare(far(a), far(b)); }
                private double far(long[] t) { return Math.hypot((t[1] + 0.5) / n - x, (t[2] + 0.5) / n - y); }
            });
            out.addAll(l);
        }
        return out;
    }

    private static boolean touches(int z, long tx, long ty, double x, double y, double rad) {
        double n = 1 << z, dx = Math.max(0, Math.max(tx / n - x, x - (tx + 1) / n)), dy = Math.max(0, Math.max(ty / n - y, y - (ty + 1) / n));
        return Math.hypot(dx, dy) <= rad;
    }

    /** El camino entero de una ruta, con un margen a los lados. */
    public static List<long[]> along(Nav.Route r) {
        List<long[]> out = new ArrayList<long[]>();
        Set<Long> seen = new HashSet<Long>();
        double m = 900 / Geo.metersPerWorld(r.wy[0]);
        for (int z = 5; z <= 14; z++) {
            int n = 1 << z;
            for (int i = 0; i < r.wx.length; i++) {
                double x = r.wx[i], y = r.wy[i], px = i > 0 ? r.wx[i - 1] : x, py = i > 0 ? r.wy[i - 1] : y;
                int cut = Math.max(1, (int) Math.ceil(Math.hypot(x - px, y - py) / m));     // rectas largas: puntos intermedios
                for (int k = 1; k <= cut; k++) {
                    double qx = px + (x - px) * k / cut, qy = py + (y - py) * k / cut;
                    for (int a = -1; a <= 1; a += 2) for (int b = -1; b <= 1; b += 2) {
                        int tx = (int) ((qx + a * m) * n), ty = (int) ((qy + b * m) * n);
                        if (tx >= 0 && ty >= 0 && tx < n && ty < n && seen.add(key(z, tx, ty))) out.add(new long[]{z, tx, ty});
                    }
                }
            }
        }
        return out;
    }

    /** Libera una zona, salvo lo que comparta con otra guardada. */
    public void drop(final double lat, final double lon, final double km) {
        net.execute(new Runnable() { public void run() {
            low();
            for (long[] t : around(lat, lon, km)) { File f = file((int) t[0], (int) t[1], (int) t[2]); if (t[0] > 9 && !pinned(f)) f.delete(); }
        } });
    }

    private boolean pinned(File f) {
        double[][] l = pins;
        if (l.length == 0) return false;
        String[] q = f.getPath().split("/");
        int n = q.length;
        try {
            int z = Integer.parseInt(q[n - 3]);
            long x = Long.parseLong(q[n - 2]), y = Long.parseLong(q[n - 1]);
            for (double[] p : l) if (touches(z, x, y, Geo.wx(p[1]), Geo.wy(p[0]), p[2] * 1000 / Geo.metersPerWorld(Geo.wy(p[0])))) return true;
        } catch (RuntimeException e) { return false; }
        return false;
    }

    public static long key(int z, int x, int y) { return (long) z << 56 | (long) x << 28 | y; }

    public void setNight(boolean n) {
        if (n == night) return;
        night = n;
        for (Bitmap b : bitmaps.values()) if (spare.size() < 6) spare.add(b);
        bitmaps.clear();
    }

    /** Devuelve la tesela si está lista; si no, la encarga. */
    public Bitmap get(int z, int x, int y, boolean request) {
        long k = key(z, x, y);
        Bitmap b = bitmaps.get(k);
        if (b == null && request && !pending.contains(k)) {
            Long f = failed.get(k);
            if (f == null || System.currentTimeMillis() - f > 8000) {
                pending.add(k);
                submit(z, x, y, k, night);
            }
        }
        return b;
    }

    public void setWanted(Set<Long> keys) { wanted = keys; }

    public boolean waiting() { return !pending.isEmpty() || !failed.isEmpty(); }

    public TileData.Label[] labels(int z, int x, int y) { return labels.get(key(z, x, y)); }

    private void submit(final int z, final int x, final int y, final long k, final boolean nt) {
        draw.execute(new Runnable() {
            public void run() {
                low();
                if (!wanted.contains(k)) { finish(k, null, 0, null, false, nt); return; }
                final int dz = Math.min(14, z), dx = x >> (z - dz), dy = y >> (z - dz);
                final long dk = key(dz, dx, dy);
                TileData d = parsedGet(dk);
                if (d == null) {
                    byte[] raw = read(file(dz, dx, dy));
                    if (raw == null) { download(z, x, y, k, dz, dx, dy, nt); return; }
                    d = parse(raw, dz, dx, dy, dk);
                    if (d == null) { file(dz, dx, dy).delete(); finish(k, null, 0, null, true, nt); return; }
                }
                render(d, z, x, y, k, dk, nt);
            }
        });
    }

    private void download(final int z, final int x, final int y, final long k, final int dz, final int dx, final int dy, final boolean nt) {
        net.execute(new Runnable() {
            public void run() {
                low();
                if (!wanted.contains(k)) { finish(k, null, 0, null, false, nt); return; }
                File f = file(dz, dx, dy);
                if (!f.exists()) {
                    try { write(f, source.fetch(dz, dx, dy)); }
                    catch (IOException e) { finish(k, null, 0, null, true, nt); return; }
                    catch (RuntimeException e) { finish(k, null, 0, null, true, nt); return; }
                }
                submit(z, x, y, k, nt);
            }
        });
    }

    private void render(TileData d, int z, int x, int y, long k, long dk, boolean nt) {
        Bitmap b = null;
        synchronized (spare) { if (!spare.isEmpty()) b = spare.remove(spare.size() - 1); }
        try {
            if (b == null) b = Bitmap.createBitmap(TilePainter.SIZE, TilePainter.SIZE, Bitmap.Config.RGB_565);
            painter.paint(d, z, x, y, b, (nt ? Theme.NIGHT : Theme.DAY).map, density);
        } catch (OutOfMemoryError e) {
            synchronized (parsed) { parsed.clear(); }
            finish(k, null, 0, null, true, nt);
            return;
        }
        finish(k, b, dk, d.labels, false, nt);
    }

    private void finish(final long k, final Bitmap b, final long dk, final TileData.Label[] l, final boolean fail, final boolean nt) {
        ui.post(new Runnable() {
            public void run() {
                pending.remove(k);
                if (fail) failed.put(k, System.currentTimeMillis()); else failed.remove(k);
                if (failed.size() > 200) failed.clear();
                if (b != null) {
                    if (nt != night) { synchronized (spare) { spare.add(b); } }
                    else {
                        bitmaps.put(k, b);
                        labels.put(dk, l);
                        while (bitmaps.size() > MAX_BITMAPS) {
                            Iterator<Map.Entry<Long, Bitmap>> it = bitmaps.entrySet().iterator();
                            Bitmap old = it.next().getValue();
                            it.remove();
                            // No se reutiliza al instante: la GPU aún puede estar leyéndola.
                            recycleLater(old);
                        }
                        while (labels.size() > 40) { Iterator<Long> it = labels.keySet().iterator(); it.next(); it.remove(); }
                    }
                }
                if (listener != null) listener.onTiles();
            }
        });
    }

    private void recycleLater(final Bitmap b) {
        ui.postDelayed(new Runnable() {
            public void run() { synchronized (spare) { if (spare.size() < 6) spare.add(b); } }
        }, 200);
    }

    /** Baja por adelantado las teselas del camino para no quedarse sin mapa si falla la cobertura. */
    public void prefetch(final List<long[]> tiles) {
        net.execute(new Runnable() {
            public void run() {
                low();
                for (long[] t : tiles) {
                    File f = file((int) t[0], (int) t[1], (int) t[2]);
                    if (f.exists()) continue;
                    try { write(f, source.fetch((int) t[0], (int) t[1], (int) t[2])); }
                    catch (IOException e) { return; }
                    catch (RuntimeException e) { return; }
                }
            }
        });
    }

    public void trim() {
        synchronized (parsed) { parsed.clear(); }
        synchronized (spare) { spare.clear(); }
    }

    private static void low() {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); } catch (RuntimeException e) { /* sin permiso: da igual */ }
    }

    private TileData parsedGet(long k) { synchronized (parsed) { return parsed.get(k); } }

    private TileData parse(byte[] raw, int z, int x, int y, long k) {
        try {
            TileData d = new TileData(gunzip(raw), z, x, y);
            synchronized (parsed) {
                parsed.put(k, d);
                while (parsed.size() > 5) { Iterator<Long> it = parsed.keySet().iterator(); it.next(); it.remove(); }
            }
            return d;
        } catch (IOException e) { return null; }
        catch (RuntimeException e) { return null; }
    }

    static byte[] gunzip(byte[] d) throws IOException {
        if (d.length < 2 || (d[0] & 255) != 0x1f || (d[1] & 255) != 0x8b) return d;
        return all(new GZIPInputStream(new ByteArrayInputStream(d), 8192));
    }

    static byte[] all(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(32768);
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close();
        return o.toByteArray();
    }

    private File file(int z, int x, int y) { return new File(dir, z + "/" + x + "/" + y); }

    private static byte[] read(File f) {
        if (!f.exists()) return null;
        try { return all(new FileInputStream(f)); } catch (IOException e) { return null; }
    }

    private static void write(File f, byte[] d) throws IOException {
        f.getParentFile().mkdirs();
        File t = new File(f.getPath() + "." + Thread.currentThread().getId() + ".tmp");
        FileOutputStream o = new FileOutputStream(t);
        try { o.write(d); } finally { o.close(); }
        if (!t.renameTo(f)) t.delete();
    }

    private void prune() {
        low();
        ArrayList<File> fs = new ArrayList<File>();
        walk(dir, fs);
        long total = 0, now = System.currentTimeMillis();
        for (File f : fs) total += f.length();
        // Un reloj mal puesto (típico al arrancar el coche) no debe borrar nada.
        if (total < MAX_DISK) {
            for (File f : fs) if (now - f.lastModified() > REFRESH && now - f.lastModified() < REFRESH * 20 && !pinned(f)) stale.add(f.getPath());
            return;
        }
        final Map<File, Long> t = new HashMap<File, Long>();
        for (File f : fs) t.put(f, f.lastModified());
        File[] a = fs.toArray(new File[fs.size()]);
        Arrays.sort(a, new Comparator<File>() { public int compare(File p, File q) { return t.get(p).compareTo(t.get(q)); } });
        for (File f : a) { if (total < MAX_DISK * 3 / 4) break; if (pinned(f)) continue; total -= f.length(); f.delete(); }
    }

    /** Teselas viejas: se renuevan poco a poco cuando hay red. */
    private final Set<String> stale = Collections.synchronizedSet(new HashSet<String>());

    public void refreshStale() {
        net.execute(new Runnable() {
            public void run() {
                low();
                String[] s;
                synchronized (stale) { s = stale.toArray(new String[stale.size()]); }
                int n = 0;
                for (String p : s) {
                    if (n++ > 60) return;
                    String[] q = p.split("/");
                    int l = q.length;
                    try {
                        write(new File(p), source.fetch(Integer.parseInt(q[l - 3]), Integer.parseInt(q[l - 2]), Integer.parseInt(q[l - 1])));
                        stale.remove(p);
                    } catch (IOException e) { return; }
                    catch (RuntimeException e) { stale.remove(p); }
                }
            }
        });
    }

    private static void walk(File d, List<File> out) {
        File[] l = d.listFiles();
        if (l == null) return;
        for (File f : l) if (f.isDirectory()) walk(f, out); else out.add(f);
    }
}
