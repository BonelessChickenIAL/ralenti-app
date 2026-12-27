package es.ralenti.map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import es.ralenti.ui.Icons;

/** Ruta activa y guiado. Entiende las respuestas de OSRM y de CartoCiudad. */
public final class Nav {
    public static final class Step {
        public double at;               // metros desde el inicio de la ruta
        public int icon;
        public int exit;                // número de salida en rotondas
        public String text = "", street = "";
        public double secs;             // duración desde esta maniobra a la siguiente
        int said;                       // avisos ya dichos (bits)
    }

    public static final class Route {
        public double[] wx, wy, dist;   // puntos y metros acumulados
        public List<Step> steps = new ArrayList<Step>();
        public double total, secs;
        public List<Traffic.Hit> hits = new ArrayList<Traffic.Hit>();
        String src = "";                // respuesta original y puesto en ella, para poder guardarla
        int idx;
        final List<double[]> refAt = new ArrayList<double[]>();
        final List<String> refs = new ArrayList<String>();

        /** El primer corte a partir de esos metros, o null. */
        public Traffic.Hit closure(double from) {
            for (Traffic.Hit h : hits) if (h.inc.kind == Traffic.CLOSED && h.end > from + 30) return h;
            return null;
        }

        /** ¿Va la ruta por esa carretera en ese punto? null si no se sabe. */
        Boolean sameRoad(String road, double at) {
            Set<String> want = names(road);       // la DGT a veces da dos: «A-8003/A-8005»
            if (want.isEmpty()) return null;
            boolean known = false;
            for (int i = 0; i < refs.size(); i++) {
                double[] q = refAt.get(i);
                if (q[1] < at - 150 || q[0] > at + 150) continue;
                if (refs.get(i).length() == 0) continue;
                known = true;
                for (String s : names(refs.get(i))) if (want.contains(s)) return true;
            }
            return known ? Boolean.FALSE : null;
        }

        private static Set<String> names(String s) {
            Set<String> l = new HashSet<String>();
            for (String q : s.toUpperCase(Locale.ROOT).split("[;,/]")) { q = q.replaceAll("[^A-Z0-9]", ""); if (q.length() > 1) l.add(q); }
            return l;
        }

        /** Solo esta ruta, en el formato en que llegó. */
        public String json() throws JSONException {
            if (idx < 0) return src;
            return new JSONObject().put("code", "Ok").put("routes", new JSONArray().put(new JSONObject(src).getJSONArray("routes").getJSONObject(idx))).toString();
        }
    }

    public interface Voice { void say(String s); }

    public Place dest;
    public Route route;
    public List<Route> options = new ArrayList<Route>();    // caminos posibles, el elegido incluido
    public Route offer;                 // otro camino propuesto en marcha
    public String offerText = "";
    public int traffic;                 // T_OFF...
    public static final int T_OFF = 0, T_WAIT = 1, T_OK = 2, T_FAIL = 3;
    public boolean fromDisk;            // ruta guardada: sin internet
    public boolean preview, loading, driving, arrived;
    public String error = "";

    public Step next;
    public double toNext, left, leftSecs;
    public double along;                // metros recorridos sobre la ruta
    public int seg;
    public double snapX, snapY;
    public float snapBearing;
    public boolean onRoute;
    private int off;

    public void clear() {
        dest = null;
        route = null;
        options = new ArrayList<Route>();
        offer = null;
        traffic = T_OFF;
        fromDisk = false;
        preview = loading = driving = arrived = onRoute = false;
        next = null;
        error = "";
    }

    public void start(Route r) {
        route = r;
        seg = 0;
        off = 0;
        along = 0;
        left = r.total;
        leftSecs = r.secs;
        next = r.steps.size() > 1 ? r.steps.get(1) : r.steps.isEmpty() ? null : r.steps.get(0);
        toNext = next == null ? 0 : next.at;
        arrived = false;
    }

    // ---- lectura de OSRM ----
    public static List<Route> parseAll(String body) throws JSONException {
        JSONObject o = new JSONObject(body);
        if (o.has("geom")) { List<Route> q = new ArrayList<Route>(); q.add(carto(o, body)); return q; }
        if (!"Ok".equals(o.optString("code"))) throw new JSONException(o.optString("code", "sin ruta"));
        JSONArray a = o.getJSONArray("routes");
        List<Route> l = new ArrayList<Route>();
        for (int i = 0; i < a.length() && i < 3; i++) {
            Route r = parse(a.getJSONObject(i));
            r.src = body;
            r.idx = i;
            l.add(r);
        }
        if (l.isEmpty()) throw new JSONException("sin ruta");
        return l;
    }

    private static Route parse(JSONObject jr) throws JSONException {
        Route r = new Route();
        polyline(jr.getString("geometry"), r);
        r.total = r.dist[r.dist.length - 1];
        r.secs = jr.getDouble("duration");
        double scale = r.total / Math.max(1, jr.getDouble("distance"));
        double at = 0;
        JSONArray legs = jr.getJSONArray("legs");
        for (int l = 0; l < legs.length(); l++) {
            JSONArray st = legs.getJSONObject(l).getJSONArray("steps");
            for (int i = 0; i < st.length(); i++) {
                JSONObject s = st.getJSONObject(i), m = s.getJSONObject("maneuver");
                // Un punto de paso intermedio no es ni llegada ni salida.
                String mt = m.optString("type");
                boolean pass = l < legs.length() - 1 && mt.equals("arrive") || l > 0 && mt.equals("depart");
                Step t = pass ? null : describe(s, m);
                double d = s.getDouble("distance") * scale;
                r.refAt.add(new double[]{at, at + d});
                r.refs.add(s.optString("ref"));
                if (t == null && !r.steps.isEmpty()) r.steps.get(r.steps.size() - 1).secs += s.getDouble("duration");
                else if (t != null) {
                    t.at = at;
                    t.secs = s.getDouble("duration");
                    r.steps.add(t);
                }
                at += d;
            }
        }
        return r;
    }

    /** Respuesta de CartoCiudad (Instituto Geográfico Nacional): una línea y frases en español con su punto. */
    private static Route carto(JSONObject o, String body) throws JSONException {
        if (!o.optString("found").equals("true")) throw new JSONException("sin ruta");
        Route r = new Route();
        polyline(o.getString("geom"), r);
        if (r.dist.length < 2) throw new JSONException("sin ruta");
        r.src = body;
        r.idx = -1;
        r.total = r.dist[r.dist.length - 1];
        r.secs = o.optDouble("time", 0) / 1000;
        if (r.secs <= 0) r.secs = r.total / 14;
        JSONArray l = o.getJSONObject("instructionsData").getJSONArray("instruction");
        int from = 0;
        boolean round = false;
        for (int i = 0; i < l.length(); i++) {
            JSONObject q = l.getJSONObject(i);
            JSONArray p = q.getJSONArray("orig");
            double x = Geo.wx(Double.parseDouble(p.getString(0))), y = Geo.wy(Double.parseDouble(p.getString(1)));
            String text = q.optString("description");
            int k = q.optInt("indication", 0), por = text.indexOf(" por ");
            String raw = por < 0 ? "" : text.substring(por + 5);
            // El punto cae sobre la línea: el más cercano sin volver atrás
            int at = from;
            double best = 1e18;
            for (int j = from; j < r.wx.length; j++) {
                double d = Math.hypot(r.wx[j] - x, r.wy[j] - y);
                if (d < best) { best = d; at = j; }
                if (r.dist[j] > r.dist[from] + 60000) break;
            }
            from = at;
            r.refAt.add(new double[]{r.dist[at], r.total});
            if (r.refAt.size() > 1) r.refAt.get(r.refAt.size() - 2)[1] = r.dist[at];
            r.refs.add(raw.matches("[A-Z]{1,3}-?[0-9]+.*") ? raw.split(" ")[0] : "");
            Step t = new Step();
            t.at = r.dist[at];
            t.street = pretty(raw);
            boolean here = raw.contains("ROTONDA") || raw.contains("GLORIETA");
            if (i == l.length() - 1) { t.icon = Icons.FLAG; t.street = ""; t.text = "Llegas a tu destino"; t.at = r.total; }
            else if (i == 0) { t.icon = Icons.T_STRAIGHT; t.text = t.street.length() > 0 ? "Sal por " + t.street : "Empieza la ruta"; }
            else if (round && !here) {                      // salida de la rotonda: se cuenta al entrar
                round = false;
                Step e = r.steps.get(r.steps.size() - 1);
                e.street = t.street;
                continue;
            } else if (here) {
                if (round) continue;
                round = true;
                t.icon = Icons.T_ROUND;
                t.text = "Entra en la rotonda";
                t.street = "";
            } else if (k == 0) continue;
            else {
                String side = k < 0 ? "izquierda" : "derecha";
                int s = Math.abs(k);
                t.icon = s == 1 ? k < 0 ? Icons.T_SLEFT : Icons.T_SRIGHT : k < 0 ? Icons.T_LEFT : Icons.T_RIGHT;
                t.text = (s == 1 ? "Gira un poco a la " : s == 3 ? "Gira cerrado a la " : "Gira a la ") + side;
            }
            r.steps.add(t);
        }
        for (int i = 0; i < r.steps.size(); i++) {
            Step t = r.steps.get(i);
            t.secs = i == r.steps.size() - 1 ? 0 : r.secs * (r.steps.get(i + 1).at - t.at) / Math.max(1, r.total);
        }
        return r;
    }

    /** «PLAZA RELOJ, DEL» → «Plaza del Reloj»; «SENDA SIN NOMBRE» → nada. */
    static String pretty(String s) {
        s = s.trim();
        if (s.contains("SIN NOMBRE")) return "";
        int c = s.indexOf(", ");
        if (c > 0) { int sp = s.indexOf(' '); if (sp > 0 && sp < c) s = s.substring(0, sp) + " " + s.substring(c + 2) + s.substring(sp, c); else s = s.substring(0, c); }
        if (s.matches("[A-Z]{1,3}-?[0-9]+.*")) return s;
        StringBuilder b = new StringBuilder();
        String[] w = s.toLowerCase(new Locale("es")).split(" ");
        for (int i = 0; i < w.length; i++) {
            if (w[i].length() == 0) continue;
            if (b.length() > 0) b.append(' ');
            boolean small = b.length() > 0 && (w[i].matches("de|del|la|las|el|los|y|a|al|en") || w[i].length() == 1);
            if (!small && w[i].matches("[ivx]+") && i > 0) b.append(w[i].toUpperCase(Locale.ROOT));
            else b.append(small ? w[i] : w[i].substring(0, 1).toUpperCase(new Locale("es")) + w[i].substring(1));
        }
        return b.toString();
    }

    private static void polyline(String s, Route r) {
        List<double[]> pts = new ArrayList<double[]>();
        int i = 0, lat = 0, lon = 0;
        while (i < s.length()) {
            for (int k = 0; k < 2; k++) {
                int v = 0, sh = 0, c;
                do { c = s.charAt(i++) - 63; v |= (c & 31) << sh; sh += 5; } while (c >= 32);
                int d = (v & 1) != 0 ? ~(v >> 1) : v >> 1;
                if (k == 0) lat += d; else lon += d;
            }
            pts.add(new double[]{Geo.wx(lon / 1e5), Geo.wy(lat / 1e5)});
        }
        int n = pts.size();
        r.wx = new double[n];
        r.wy = new double[n];
        r.dist = new double[n];
        for (int k = 0; k < n; k++) {
            r.wx[k] = pts.get(k)[0];
            r.wy[k] = pts.get(k)[1];
            if (k > 0) r.dist[k] = r.dist[k - 1] + Math.hypot(r.wx[k] - r.wx[k - 1], r.wy[k] - r.wy[k - 1]) * Geo.metersPerWorld(r.wy[k]);
        }
    }

    /** Traduce una maniobra a una frase. Devuelve null si no hay nada que avisar. */
    static Step describe(JSONObject s, JSONObject m) {
        String type = m.optString("type"), mod = m.optString("modifier");
        String name = s.optString("name"), ref = s.optString("ref").split(";")[0].trim();
        String to = s.optString("destinations");            // "CM-5001, A-5: San Román, Madrid"
        int colon = to.lastIndexOf(": ");
        if (colon >= 0) to = to.substring(colon + 2);
        to = to.split(",")[0].trim();
        String exit = s.optString("exits").split(";")[0].trim();
        Step t = new Step();
        t.street = to.length() > 0 ? to : name.length() > 0 ? name : ref;
        String side = mod.contains("left") ? "izquierda" : "derecha";
        if (type.equals("depart")) {
            t.icon = Icons.T_STRAIGHT;
            t.text = t.street.length() > 0 ? "Sal por " + t.street : "Empieza la ruta";
            return t;
        }
        if (type.equals("arrive")) {
            t.icon = Icons.FLAG;
            t.street = "";
            t.text = "Llegas a tu destino" + (mod.equals("left") || mod.equals("right") ? ", a la " + side : "");
            return t;
        }
        if (type.equals("roundabout") || type.equals("rotary") || type.equals("roundabout turn")) {
            t.icon = Icons.T_ROUND;
            int e = t.exit = m.optInt("exit");
            t.text = e > 0 ? "En la rotonda, toma la " + ordinal(e) + " salida" : "Entra en la rotonda";
        } else if (type.startsWith("exit r")) return null;
        else if (mod.equals("uturn")) { t.icon = Icons.T_UTURN; t.text = "Cambia de sentido"; }
        else if (type.equals("off ramp")) {
            t.icon = mod.contains("left") ? Icons.T_SLEFT : Icons.T_SRIGHT;
            t.text = "Toma la salida" + (exit.length() > 0 ? " " + exit : "") + " a la " + side;
        } else if (type.equals("on ramp")) {
            t.icon = mod.contains("left") ? Icons.T_SLEFT : Icons.T_SRIGHT;
            t.text = "Incorpórate por la " + side;
        } else if (type.equals("merge")) { t.icon = Icons.T_MERGE; t.text = "Incorpórate"; }
        else if (type.equals("fork")) {
            t.icon = mod.contains("left") ? Icons.T_SLEFT : mod.contains("right") ? Icons.T_SRIGHT : Icons.T_STRAIGHT;
            t.text = mod.contains("straight") ? "Sigue recto" : "Mantente a la " + side;
        } else {
            if (mod.equals("straight") || mod.length() == 0) return null;
            if ((type.equals("new name") || type.equals("continue") || type.equals("notification")) && mod.startsWith("slight")) return null;
            if (type.equals("new name") || type.equals("notification")) return null;
            boolean left = mod.contains("left");
            if (mod.startsWith("slight")) { t.icon = left ? Icons.T_SLEFT : Icons.T_SRIGHT; t.text = (to.length() > 0 ? "Desvíate a la " : "Gira un poco a la ") + side; }
            else {
                t.icon = left ? Icons.T_LEFT : Icons.T_RIGHT;
                t.text = (type.equals("end of road") ? "Al final, gira" : "Gira") + (mod.startsWith("sharp") ? " cerrado" : "") + " a la " + side;
            }
        }
        return t;
    }

    private static String ordinal(int e) {
        String[] o = {"", "primera", "segunda", "tercera", "cuarta", "quinta", "sexta", "séptima"};
        return e < o.length ? o[e] : e + "ª";
    }

    // ---- seguimiento ----

    /** Actualiza la posición. Devuelve true si hay que pedir una ruta nueva. */
    public boolean update(double x, double y, float bearing, float speed, float acc, Voice voice) {
        if (!driving || route == null || arrived) return false;
        Route r = route;
        double mpw = Geo.metersPerWorld(y);
        double best = 1e18, bt = 0;
        int bi = seg;
        // Primero cerca de donde íbamos; si no encaja, en toda la ruta.
        for (int pass = 0; pass < 2; pass++) {
            int a = pass == 0 ? Math.max(0, seg - 3) : 0;
            for (int i = a; i < r.wx.length - 1; i++) {
                if (pass == 0 && r.dist[i] > along + 1200) break;
                double ex = r.wx[i + 1] - r.wx[i], ey = r.wy[i + 1] - r.wy[i], q = ex * ex + ey * ey;
                double t = q == 0 ? 0 : Math.max(0, Math.min(1, ((x - r.wx[i]) * ex + (y - r.wy[i]) * ey) / q));
                double hx = r.wx[i] + ex * t - x, hy = r.wy[i] + ey * t - y;
                double d = Math.hypot(hx, hy) * mpw;
                if (speed > 3 && q > 0) {
                    float seb = (float) Math.toDegrees(Math.atan2(ex, -ey));
                    if (Math.abs(Geo.turn(bearing, seb)) > 100) d += 60;     // sentido contrario
                }
                if (d < best) { best = d; bi = i; bt = t; }
            }
            if (best < 60) break;
        }
        double lim = Math.max(40, Math.min(90, acc * 1.6));
        if (best > lim) {
            onRoute = false;
            if (++off >= 4) { off = 0; return true; }
            return false;
        }
        off = 0;
        onRoute = true;
        seg = bi;
        snapX = r.wx[bi] + (r.wx[bi + 1] - r.wx[bi]) * bt;
        snapY = r.wy[bi] + (r.wy[bi + 1] - r.wy[bi]) * bt;
        snapBearing = (float) Math.toDegrees(Math.atan2(r.wx[bi + 1] - r.wx[bi], -(r.wy[bi + 1] - r.wy[bi])));
        along = r.dist[bi] + (r.dist[bi + 1] - r.dist[bi]) * bt;
        left = r.total - along;

        int ni = r.steps.size() - 1;
        for (int i = 1; i < r.steps.size(); i++) if (r.steps.get(i).at > along + 4) { ni = i; break; }
        next = r.steps.get(ni);
        toNext = Math.max(0, next.at - along);
        Step cur = r.steps.get(Math.max(0, ni - 1));
        double len = Math.max(1, next.at - cur.at);
        leftSecs = cur.secs * Math.min(1, toNext / len);
        for (int i = ni; i < r.steps.size(); i++) leftSecs += r.steps.get(i).secs;

        if (left < 30 || left < 60 && speed < 2) { // o aparcado casi en la puerta
            arrived = true;
            if (voice != null) voice.say("Has llegado a tu destino");
            return false;
        }
        announce(speed, len, voice);
        return false;
    }

    private void announce(float speed, double len, Voice v) {
        if (v == null || next == null) return;
        boolean fast = speed > 22;
        double near = Math.max(35, speed * 4.5), mid = fast ? 500 : 200, far = 2000;
        String to = next.street.length() > 0 ? (next.icon == Icons.T_LEFT || next.icon == Icons.T_RIGHT ? " por " : " hacia ") + speak(next.street) : "";
        if (toNext <= near) {
            if ((next.said & 4) == 0) { next.said = 7; if (next.icon != Icons.FLAG) v.say(next.text); }
        } else if (toNext <= mid && len > near * 1.6) {
            if ((next.said & 2) == 0) { next.said |= 3; v.say("En " + spoken(toNext) + ", " + low(next.text) + to); }
        } else if (fast && toNext <= far && toNext > 900) {
            if ((next.said & 1) == 0) { next.said |= 1; v.say("En " + spoken(toNext) + ", " + low(next.text)); }
        }
    }

    private static String speak(String s) { return s.replace("-", " ").replace("/", " "); }

    private static String low(String s) { return s.length() == 0 ? s : s.substring(0, 1).toLowerCase() + s.substring(1); }

    private static String spoken(double m) {
        if (m > 1800) return "2 kilómetros";
        if (m > 900) return "un kilómetro";
        return Math.max(50, Math.round(m / 50) * 50) + " metros";
    }

    // ---- textos ----
    public static String metres(double m) {
        if (m < 1000) return (m < 100 ? Math.round(m / 10) * 10 : Math.round(m / 50) * 50) + " m";
        if (m < 20000) return String.format(Locale.ROOT, "%.1f", m / 1000).replace('.', ',') + " km";
        return Math.round(m / 1000) + " km";
    }

    public static String minutes(double s) {
        long m = Math.max(1, Math.round(s / 60));
        return m < 60 ? m + " min" : m / 60 + " h" + (m % 60 > 0 ? " " + m % 60 + " min" : "");
    }

    public static String arrival(double s, long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now + (long) (s * 1000));
        return String.format(Locale.ROOT, "%d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }
}
