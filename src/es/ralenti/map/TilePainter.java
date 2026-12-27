package es.ralenti.map;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

import es.ralenti.ui.Theme;

/** Pinta una tesela vectorial en un mapa de bits. Se usa siempre desde un único hilo. */
public final class TilePainter {
    public static final int SIZE = 512;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    //                                    path minor tert  sec  prim trunk mway
    private static final float[] WIDTH = {0.7f, 1.7f, 2.6f, 3.1f, 3.8f, 4.3f, 4.8f};

    public TilePainter() {
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
    }

    public static float roadWidth(int cls, float z, float ds) {
        float w = WIDTH[cls - TileData.PATH] * (float) Math.pow(z >= 14 ? 1.62 : 1.28, z - 14);
        return Math.max(cls >= TileData.SECONDARY ? 1.3f : 0.7f, w) * ds;
    }

    public void paint(TileData d, int z, int x, int y, Bitmap out, Theme.Map m, float ds) {
        int dz = Math.min(14, z);
        int k = 1 << (z - dz);
        float ex = d.extent;
        float s = SIZE * k / ex;
        float ox = (x & (k - 1)) * ex / k, oy = (y & (k - 1)) * ex / k;
        Canvas c = new Canvas(out);
        c.drawColor(m.land);
        area(c, d, TileData.URBAN, m.urban, s, ox, oy);
        area(c, d, TileData.WOOD, m.wood, s, ox, oy);
        area(c, d, TileData.GRASS, m.grass, s, ox, oy);
        area(c, d, TileData.WATER, m.water, s, ox, oy);
        if (z >= 11) stroke(c, d, TileData.STREAM, false, m.water, (z >= 14 ? 2f : 1.2f) * ds, s, ox, oy);
        area(c, d, TileData.AIRPORT, m.building, s, ox, oy);
        if (z >= 15) area(c, d, TileData.BUILDING, m.building, s, ox, oy);
        if (z >= 11) stroke(c, d, TileData.AIRPORT, true, m.building, roadWidth(TileData.MOTORWAY, z, ds) * 1.5f, s, ox, oy);
        if (z >= 13) stroke(c, d, TileData.RAIL, false, m.rail, 1.3f * ds, s, ox, oy);
        stroke(c, d, TileData.BORDER, false, m.border, 1.2f * ds, s, ox, oy);
        if (z >= 14) stroke(c, d, TileData.PATH, false, m.path, roadWidth(TileData.PATH, z, ds), s, ox, oy);
        if (m.casing != 0 && z >= 12)
            for (int r = TileData.MINOR; r <= TileData.MOTORWAY; r++)
                if (r > TileData.MINOR || z >= 14) road(c, d, r, m.casing, roadWidth(r, z, ds) + 2f * ds, z, ds, s, ox, oy);
        for (int r = TileData.MINOR; r <= TileData.MOTORWAY; r++)
            road(c, d, r, m.road[r - TileData.MINOR], roadWidth(r, z, ds), z, ds, s, ox, oy);
    }

    private void road(Canvas c, TileData d, int cls, int color, float w, int z, float ds, float s, float ox, float oy) {
        if (cls >= TileData.PRIMARY) stroke(c, d, cls, true, color, Math.max(1f, w * 0.62f), s, ox, oy);
        stroke(c, d, cls, false, color, w, s, ox, oy);
    }

    private void area(Canvas c, TileData d, int cls, int color, float s, float ox, float oy) {
        float lim = SIZE / s;
        path.rewind();
        boolean any = false;
        for (int i = 0; i < d.n; i++) {
            if (d.cls[i] != cls || (cls == TileData.AIRPORT && d.ramp[i])) continue;
            if (d.box[i * 4] > ox + lim || d.box[i * 4 + 2] < ox || d.box[i * 4 + 1] > oy + lim || d.box[i * 4 + 3] < oy) continue;
            add(d, i, s, ox, oy, true);
            any = true;
        }
        if (!any) return;
        fill.setColor(color);
        c.drawPath(path, fill);
    }

    private void stroke(Canvas c, TileData d, int cls, boolean ramps, int color, float w, float s, float ox, float oy) {
        float lim = SIZE / s, g = w / s + 2;
        path.rewind();
        boolean any = false;
        boolean split = cls >= TileData.PRIMARY && cls <= TileData.MOTORWAY || cls == TileData.AIRPORT;
        for (int i = 0; i < d.n; i++) {
            if (d.cls[i] != cls || (split && d.ramp[i] != ramps)) continue;
            if (d.box[i * 4] > ox + lim + g || d.box[i * 4 + 2] < ox - g || d.box[i * 4 + 1] > oy + lim + g || d.box[i * 4 + 3] < oy - g) continue;
            add(d, i, s, ox, oy, false);
            any = true;
        }
        if (!any) return;
        line.setColor(color);
        line.setStrokeWidth(w);
        c.drawPath(path, line);
    }

    private void add(TileData d, int f, float s, float ox, float oy, boolean close) {
        for (int p = d.first[f]; p < d.first[f] + d.count[f]; p++) {
            int a = d.part[p], e = d.partEnd(p);
            float lx = (d.xy[a] - ox) * s, ly = (d.xy[a + 1] - oy) * s;
            path.moveTo(lx, ly);
            for (int i = a + 2; i < e; i += 2) {
                float nx = (d.xy[i] - ox) * s, ny = (d.xy[i + 1] - oy) * s;
                if (i + 2 < e && Math.abs(nx - lx) + Math.abs(ny - ly) < 0.9f) continue;
                path.lineTo(nx, ny);
                lx = nx;
                ly = ny;
            }
            if (close) path.close();
        }
    }
}
