package es.ralenti.car;

import android.content.Context;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import es.ralenti.map.Place;

/** Pueblos, pedanías, estaciones y aeropuertos de España dentro de la app: se encuentran sin internet. */
public final class Gazetteer {
    private static String[] raw, key;

    private Gazetteer() {}

    public static String norm(String s) {
        return Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "").replace('-', ' ').replace('\'', ' ').trim();
    }

    private static synchronized void load(Context c) throws IOException {
        if (raw != null) return;
        List<String> l = new ArrayList<String>(40000), k = new ArrayList<String>(40000);
        BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("lugares.txt"), StandardCharsets.UTF_8), 32768);
        try {
            String s;
            while ((s = r.readLine()) != null) { l.add(s); k.add(norm(s.substring(0, s.indexOf('\t')))); }
        } finally { r.close(); }
        key = k.toArray(new String[k.size()]);
        raw = l.toArray(new String[l.size()]);
    }

    public static synchronized void free() { raw = null; key = null; }

    /** El pueblo más cercano, para poner nombre a una zona. */
    public static String near(Context c, double lat, double lon) {
        try { load(c); } catch (IOException e) { return ""; }
        String[] rs;
        synchronized (Gazetteer.class) { rs = raw; }
        if (rs == null) return "";
        double best = 12, k = Math.cos(Math.toRadians(lat));
        String name = "";
        for (String s : rs) {
            String[] f = s.split("\t");
            double dy = Integer.parseInt(f[2]) / 1e4 - lat, dx = (Integer.parseInt(f[3]) / 1e4 - lon) * k;
            // Pesa algo el tamaño: mejor la ciudad que una pedanía pegada.
            double d = Math.hypot(dx, dy) * 111 - Math.log10(Integer.parseInt(f[4]) + 1.0) * 1.2;
            if (d < best) { best = d; name = f[0]; }
        }
        return name;
    }

    /** Los mejores resultados: primero el nombre exacto, luego por tamaño y cercanía. */
    public static List<Place> find(Context c, String query, boolean known, double lat, double lon, int max) {
        List<Place> out = new ArrayList<Place>();
        String[] part = query.split(",");
        String q = norm(part[0]), where = part.length > 1 ? norm(part[1]) : "";
        if (q.length() < 2) return out;
        String[] rs, ks;
        try { load(c); } catch (IOException e) { return out; }
        synchronized (Gazetteer.class) { rs = raw; ks = key; }
        if (rs == null) return out;
        double[] best = new double[max];
        int[] at = new int[max];
        int n = 0;
        for (int i = 0; i < ks.length; i++) {
            String k = ks[i];
            int p = k.indexOf(q);
            if (p < 0 || p > 0 && k.charAt(p - 1) != ' ') continue;
            String[] f = rs[i].split("\t");
            if (where.length() > 0 && !norm(f[1]).contains(where)) continue;
            double s = k.length() == q.length() ? 60 : p == 0 ? 30 : 12;
            s += Math.log10(Integer.parseInt(f[4]) + 1.0) * 6;
            if (known) {
                double dy = Integer.parseInt(f[2]) / 1e4 - lat, dx = (Integer.parseInt(f[3]) / 1e4 - lon) * Math.cos(Math.toRadians(lat));
                s -= Math.min(30, Math.hypot(dx, dy) * 111 / 12);          // un punto cada 12 km
            }
            int j = n < max ? n++ : max - 1;
            if (n == max && j == max - 1 && at[j] != 0 && best[j] >= s) continue;
            while (j > 0 && best[j - 1] < s) { best[j] = best[j - 1]; at[j] = at[j - 1]; j--; }
            best[j] = s;
            at[j] = i + 1;
        }
        for (int i = 0; i < n; i++) if (at[i] > 0) {
            String[] f = rs[at[i] - 1].split("\t");
            out.add(new Place(f[0], f[1], Integer.parseInt(f[2]) / 1e4, Integer.parseInt(f[3]) / 1e4));
        }
        return out;
    }
}
