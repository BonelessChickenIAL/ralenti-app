package es.ralenti.map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Un sitio: resultado de búsqueda, casa, trabajo o reciente. */
public final class Place {
    public static final int NORMAL = 0, HOME = 1, WORK = 2, RECENT = 3;

    public String name = "", detail = "";
    public double lat, lon;
    public int kind;
    public boolean unset;               // casa o trabajo aún sin guardar

    public Place() {}

    public Place(String name, String detail, double lat, double lon) {
        this.name = name;
        this.detail = detail;
        this.lat = lat;
        this.lon = lon;
    }

    public JSONObject json() {
        try { return new JSONObject().put("n", name).put("d", detail).put("a", lat).put("o", lon); }
        catch (JSONException e) { return new JSONObject(); }
    }

    public static Place from(String s) {
        if (s == null || s.length() == 0) return null;
        try {
            JSONObject o = new JSONObject(s);
            return new Place(o.optString("n"), o.optString("d"), o.getDouble("a"), o.getDouble("o"));
        } catch (JSONException e) { return null; }
    }

    /** Respuesta de Photon (buscador de OpenStreetMap). */
    public static List<Place> photon(String body) throws JSONException {
        List<Place> out = new ArrayList<Place>();
        JSONArray f = new JSONObject(body).getJSONArray("features");
        for (int i = 0; i < f.length(); i++) {
            JSONObject o = f.getJSONObject(i), q = o.getJSONObject("properties");
            JSONArray c = o.getJSONObject("geometry").getJSONArray("coordinates");
            String street = q.optString("street"), num = q.optString("housenumber"), name = q.optString("name");
            String addr = street.length() > 0 ? street + (num.length() > 0 ? ", " + num : "") : "";
            Place p = new Place();
            p.name = name.length() > 0 ? name : addr;
            if (p.name.length() == 0) continue;
            StringBuilder d = new StringBuilder();
            if (name.length() > 0) add(d, addr, p.name);
            add(d, q.optString("city"), p.name);
            if (q.optString("city").length() == 0) add(d, q.optString("county"), p.name);
            add(d, q.optString("state"), p.name);
            p.detail = d.toString();
            p.lon = c.getDouble(0);
            p.lat = c.getDouble(1);
            boolean dup = false;
            for (Place e : out) if (e.name.equals(p.name) && e.detail.equals(p.detail)) dup = true;
            if (!dup) out.add(p);
        }
        return out;
    }

    /** Respuesta de Nominatim, el buscador oficial de OpenStreetMap. */
    public static List<Place> nominatim(String body) throws JSONException {
        List<Place> out = new ArrayList<Place>();
        JSONArray a = new JSONArray(body);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i), q = o.optJSONObject("address");
            if (q == null) q = new JSONObject();
            String road = q.optString("road"), num = q.optString("house_number"), addr = road + (num.length() > 0 ? ", " + num : "");
            Place p = new Place();
            p.name = o.optString("name").length() > 0 && num.length() == 0 ? o.optString("name") : addr;
            if (p.name.length() == 0) p.name = o.optString("display_name").split(",")[0];
            StringBuilder d = new StringBuilder();
            if (road.length() > 0) add(d, addr, p.name);
            for (String k : new String[]{"city", "town", "village", "municipality", "province", "state"}) if (d.length() < 60) add(d, q.optString(k), p.name);
            p.detail = d.toString();
            p.lat = Double.parseDouble(o.getString("lat"));
            p.lon = Double.parseDouble(o.getString("lon"));
            out.add(p);
        }
        return out;
    }

    private static void add(StringBuilder d, String s, String name) {
        if (s.length() == 0 || s.equals(name) || d.indexOf(s) >= 0) return;
        if (d.length() > 0) d.append(" · ");
        d.append(s);
    }
}
