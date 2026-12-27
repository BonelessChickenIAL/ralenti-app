package es.ralenti.media;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import es.ralenti.App;
import es.ralenti.Http;
import es.ralenti.Prefs;

/** Emisoras por internet del directorio libre radio-browser.info, con favoritas. */
public final class Radio {
    public static final class Station {
        public String name = "", info = "", url = "";

        public String json() {
            try { return new JSONObject().put("n", name).put("i", info).put("u", url).toString(); }
            catch (JSONException e) { return "{}"; }
        }

        public static Station from(String s) {
            try {
                JSONObject o = new JSONObject(s);
                Station t = new Station();
                t.name = o.optString("n");
                t.info = o.optString("i");
                t.url = o.optString("u");
                return t.url.length() == 0 ? null : t;
            } catch (JSONException e) { return null; }
        }
    }

    public interface Listener { void onStations(); }

    private final Prefs prefs;
    private final Listener out;
    public List<Station> favs = new ArrayList<Station>(), all = new ArrayList<Station>();
    public boolean loading, failed;

    public Radio(Prefs p, Listener out) {
        prefs = p;
        this.out = out;
        favs = read(p.s("radioFavs", ""));
        all = read(p.s("radioAll", ""));
    }

    private static List<Station> read(String s) {
        List<Station> l = new ArrayList<Station>();
        if (s.length() == 0) return l;
        try {
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) { Station t = Station.from(a.getString(i)); if (t != null) l.add(t); }
        } catch (JSONException e) { /* lista dañada: se vuelve a bajar */ }
        return l;
    }

    private static String write(List<Station> l) {
        JSONArray a = new JSONArray();
        for (Station s : l) a.put(s.json());
        return a.toString();
    }

    public boolean isFav(Station s) {
        for (Station f : favs) if (f.url.equals(s.url)) return true;
        return false;
    }

    public void toggleFav(Station s) {
        for (int i = 0; i < favs.size(); i++) if (favs.get(i).url.equals(s.url)) { favs.remove(i); prefs.keep("radioFavs", write(favs)); return; }
        favs.add(s);
        prefs.keep("radioFavs", write(favs));
    }

    /** Orden de salto con los botones ⏮ ⏭: favoritas y, si no hay, todas. */
    public Station step(String url, int d) {
        List<Station> l = favs.size() > 1 ? favs : all;
        if (l.isEmpty()) return null;
        int k = -1;
        for (int i = 0; i < l.size(); i++) if (l.get(i).url.equals(url)) k = i;
        if (k < 0) return l.get(0);
        return l.get((k + d + l.size()) % l.size());
    }

    public void load() {
        if (loading) return;
        loading = true;
        failed = false;
        App.io.execute(new Runnable() {
            public void run() {
                List<Station> got = null;
                for (String h : hosts()) {
                    try {
                        got = parse(Http.text(h + "/json/stations/search?countrycode=ES&order=clickcount&reverse=true&hidebroken=true&limit=140", 12000));
                        if (!got.isEmpty()) break;
                    } catch (IOException e) { /* siguiente servidor */ }
                    catch (JSONException e) { /* siguiente servidor */ }
                }
                final List<Station> r = got;
                App.ui.post(new Runnable() {
                    public void run() {
                        loading = false;
                        if (r != null && !r.isEmpty()) { all = r; prefs.set("radioAll", write(r)); } else failed = true;
                        out.onStations();
                    }
                });
            }
        });
    }

    private static List<String> hosts() {
        List<String> l = new ArrayList<String>();
        try {
            for (InetAddress a : InetAddress.getAllByName("all.api.radio-browser.info")) {
                String n = a.getCanonicalHostName();
                if (n.endsWith("radio-browser.info") && !l.contains("https://" + n)) l.add("https://" + n);
                if (l.size() >= 2) break;
            }
        } catch (IOException e) { /* sin DNS: se prueban los conocidos */ }
        for (String h : new String[]{"https://de1.api.radio-browser.info", "https://de2.api.radio-browser.info", "https://fi1.api.radio-browser.info"})
            if (!l.contains(h)) l.add(h);
        return l;
    }

    static List<Station> parse(String body) throws JSONException {
        JSONArray a = new JSONArray(body);
        List<Station> l = new ArrayList<Station>();
        Set<String> seen = new HashSet<String>();
        for (int i = 0; i < a.length() && l.size() < 80; i++) {
            JSONObject o = a.getJSONObject(i);
            Station s = new Station();
            s.name = clean(o.optString("name"));
            s.url = o.optString("url_resolved");
            if (s.url.length() == 0) s.url = o.optString("url");
            if (s.name.length() == 0 || !s.url.startsWith("http") || !seen.add(s.name.toLowerCase(Locale.ROOT))) continue;
            String tags = o.optString("tags");
            String t = tags.split(",")[0].trim();
            String st = o.optString("state");
            s.info = t.length() > 0 && t.length() < 24 ? t.substring(0, 1).toUpperCase(Locale.ROOT) + t.substring(1) : st.length() > 0 ? st : "En directo";
            l.add(s);
        }
        return l;
    }

    private static String clean(String n) {
        return n.replaceAll("[\\t\\n_]+", " ").replaceAll("(?i)\\s*[\\(\\[]?\\d+\\s*k(bps)?[\\)\\]]?\\s*$", "").replaceAll("\\s+", " ").trim();
    }
}
