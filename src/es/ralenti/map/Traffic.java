package es.ralenti.map;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPInputStream;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

import es.ralenti.Http;
import es.ralenti.ui.Icons;

/**
 * Incidencias de tráfico de la DGT (Punto de Acceso Nacional, licencia CC BY): cortes, accidentes,
 * retenciones, averías, obras y peligros. Es un único archivo DATEX II para toda España salvo
 * Cataluña y País Vasco; no se envía la posición a nadie.
 */
public final class Traffic {
    public static final String URL = "https://nap.dgt.es/datex2/v3/dgt/SituationPublication/datex2_v36.xml";
    public static final int CLOSED = 0, ACCIDENT = 1, JAM = 2, BREAKDOWN = 3, HAZARD = 4, LANE = 5, WORKS = 6;
    private static final String[] NAME = {"Carretera cortada", "Accidente", "Retención", "Vehículo averiado", "Peligro", "Carril cortado", "Obras"};

    public static final class Incident {
        public String id = "", road = "", what = "";
        public int kind;
        public double lat = Double.NaN, lon, lat2 = Double.NaN, lon2;   // punto, o principio y final del tramo
        public double wx, wy;
        public String km = "";
        public boolean both = true;

        public String title() { return what.length() > 0 ? what : NAME[kind]; }

        public String place() { return road.length() == 0 ? "" : road + (km.length() > 0 ? " km " + km : ""); }

        public int icon() {
            switch (kind) {
                case CLOSED: return Icons.BAN;
                case ACCIDENT: return Icons.SIREN;
                case JAM: return Icons.CAR;
                case BREAKDOWN: return Icons.WRENCH;
                case HAZARD: return Icons.WARN;
                default: return Icons.CONE;
            }
        }

        public int color() { return kind == CLOSED ? 0xFFD0342C : kind == ACCIDENT ? 0xFFD9541E : kind == WORKS || kind == LANE ? 0xFF9A7416 : 0xFFC77A12; }
    }

    /** Una incidencia que cae sobre la ruta, con los metros desde la salida. */
    public static final class Hit {
        public Incident inc;
        public double at, end;
    }

    // ---- descarga ----
    private String since = "";
    public volatile List<Incident> all = Collections.emptyList();
    public volatile boolean loaded;

    /** Baja y lee el archivo. Si la DGT no lo ha cambiado, no gasta datos. */
    public synchronized void refresh() throws IOException {
        Http.Reply c = Http.ask(URL, 20000, loaded ? since : "");
        try {
            if (c.code == 304) return;
            if (c.code != 200) throw new IOException("HTTP " + c.code);
            InputStream in = new BufferedInputStream(c.in, 16384);
            in.mark(4);
            int a = in.read(), b = in.read();
            in.reset();
            if (a == 0x1f && b == 0x8b) in = new BufferedInputStream(new GZIPInputStream(in, 16384), 16384);
            List<Incident> l = parse(in);
            in.close();
            all = l;
            loaded = true;
            String m = c.head.get("last-modified");
            since = m == null ? "" : m;
        } finally { c.close(); }
    }

    static List<Incident> parse(InputStream in) throws IOException {
        Reader r = new Reader();
        try {
            SAXParserFactory f = SAXParserFactory.newInstance();
            f.setNamespaceAware(true);
            f.newSAXParser().parse(new InputSource(in), r);
        } catch (SAXException e) { throw new IOException("tráfico: " + e.getMessage()); }
        catch (ParserConfigurationException e) { throw new IOException("tráfico"); }
        return r.out;
    }

    /** Lee el XML sobre la marcha: solo se guarda lo que interesa de cada incidencia. */
    private static final class Reader extends DefaultHandler {
        final List<Incident> out = new ArrayList<Incident>();
        private final StringBuilder text = new StringBuilder();
        private final Set<String> said = new HashSet<String>(), cars = new HashSet<String>();
        private boolean in, inFrom, inTo;
        private String id, status, road, cause, manage, kmFrom, kmTo, kmAny, dir;
        private double lat, latA, lonA, latB, lonB, latP, lonP;

        private static String local(String l, String q) {
            if (l != null && l.length() > 0) return l;
            return q.substring(q.indexOf(':') + 1);
        }

        @Override public void startElement(String u, String l, String q, Attributes a) {
            String n = local(l, q);
            text.setLength(0);
            if (n.equals("situationRecord")) {
                in = true;
                inFrom = inTo = false;
                said.clear();
                cars.clear();
                id = a.getValue("id") == null ? "" : a.getValue("id");
                status = road = cause = manage = kmFrom = kmTo = kmAny = dir = "";
                lat = latA = lonA = latB = lonB = latP = lonP = Double.NaN;
            } else if (n.equals("from")) inFrom = true;
            else if (n.equals("to")) inTo = true;
        }

        @Override public void characters(char[] c, int s, int n) { if (in && text.length() < 200) text.append(c, s, n); }

        @Override public void endElement(String u, String l, String q) {
            if (!in) return;
            String n = local(l, q), t = text.toString().trim();
            text.setLength(0);
            if (n.equals("from")) inFrom = false;
            else if (n.equals("to")) inTo = false;
            else if (n.equals("situationRecord")) { in = false; close(); }
            else if (t.length() == 0) return;
            else if (n.equals("latitude")) lat = num(t);
            else if (n.equals("longitude")) {
                double o = num(t);
                if (inFrom) { latA = lat; lonA = o; } else if (inTo) { latB = lat; lonB = o; } else { latP = lat; lonP = o; }
            } else if (n.equals("kilometerPoint")) { if (inFrom) kmFrom = t; else if (inTo) kmTo = t; else kmAny = t; }
            else if (n.equals("roadName") || n.equals("roadNumber")) { if (road.length() == 0) road = t; }
            else if (n.equals("validityStatus")) status = t;
            else if (n.equals("causeType")) cause = t;
            else if (n.contains("irection")) dir = t;
            else if (n.equals("vehicleType")) cars.add(t);
            else if (n.endsWith("ManagementType")) manage = t;
            else if (n.endsWith("Type")) said.add(t);
        }

        private static double num(String t) { try { return Double.parseDouble(t); } catch (NumberFormatException e) { return Double.NaN; } }

        private boolean has(String... w) { for (String s : w) if (said.contains(s)) return true; return false; }

        private void close() {
            if (status.length() > 0 && !status.equals("active")) return;
            Incident i = new Incident();
            i.id = id;
            i.road = road;
            i.both = dir.length() == 0 || dir.equals("both") || dir.equals("unknown");
            if (!Double.isNaN(latA)) { i.lat = latA; i.lon = lonA; if (!Double.isNaN(latB)) { i.lat2 = latB; i.lon2 = lonB; } }
            else if (!Double.isNaN(latP)) { i.lat = latP; i.lon = lonP; }
            else if (!Double.isNaN(latB)) { i.lat = latB; i.lon = lonB; }
            if (Double.isNaN(i.lat) || Double.isNaN(i.lon) || i.lat == 0) return;
            String k = kmFrom.length() > 0 ? kmFrom : kmAny.length() > 0 ? kmAny : kmTo;
            if (k.length() > 0 && !Double.isNaN(num(k))) i.km = String.valueOf(Math.round(num(k)));
            // Un corte solo para camiones no afecta a un turismo.
            boolean mine = cars.isEmpty() || cars.contains("anyVehicle") || cars.contains("car") || cars.contains("carOrLightVehicle");
            if (!mine) return;
            boolean crash = cause.equals("accident") || has("accident");
            boolean stuck = cause.equals("vehicleObstruction") || has("vehicleStuck", "brokenDownVehicle", "vehicleOnFire");
            String fog = has("snowfall", "heavySnowfall", "snowdrifts", "blizzard") || has("snowOnTheRoad", "icyPatches", "ice", "iceBuildUp", "blackIce", "freshSnow", "deepSnow", "packedSnow") ? "Nieve o hielo"
                    : has("fog", "denseFog", "patchyFog", "freezingFog", "badWeather") && !has("badWeather") ? "Niebla" : has("strongWinds", "crosswinds", "galeForceWinds", "gustyWinds", "stormForceWinds") ? "Viento fuerte"
                    : has("flooding", "flashFloods", "heavyRain", "surfaceWaterHazard") ? "Agua en la calzada" : has("rockfalls", "landslips", "fallenTrees") ? "Desprendimientos"
                    : has("animalsOnTheRoad", "largeAnimalsOnTheRoad", "herdOfAnimalsOnTheRoad") ? "Animales en la vía" : has("objectOnTheRoad", "obstructionOnTheRoad", "shedLoad", "spillageOnTheRoad") ? "Obstáculo en la vía" : "";
            boolean works = cause.equals("roadMaintenance") || cause.equals("constructionWork") || has("roadworks", "maintenanceWork", "resurfacingWork", "constructionWork");
            if (manage.equals("roadClosed") || manage.equals("carriagewayClosures")) {
                i.kind = CLOSED;
                i.what = "Carretera cortada" + (crash ? " por accidente" : works ? " por obras" : fog.length() > 0 ? " por " + fog.toLowerCase(Locale.ROOT) : "");
            } else if (crash) i.kind = ACCIDENT;
            else if (cause.equals("abnormalTraffic") || has("stationaryTraffic", "queuingTraffic", "slowTraffic", "heavyTraffic")) {
                i.kind = JAM;
                i.what = has("stationaryTraffic") ? "Tráfico parado" : has("heavyTraffic") ? "Tráfico denso" : "Retención";
            } else if (stuck) i.kind = BREAKDOWN;
            else if (fog.length() > 0) { i.kind = HAZARD; i.what = fog; }
            else if (cause.equals("obstruction") || cause.equals("poorEnvironment") || cause.equals("infrastructureDamageObstruction") || cause.equals("animalPresence")) i.kind = HAZARD;
            else if (manage.equals("laneClosures") || manage.equals("narrowLanes") || manage.equals("singleAlternateLineTraffic")) { i.kind = LANE; if (!manage.equals("laneClosures")) i.what = manage.startsWith("single") ? "Paso alternativo" : "Carriles estrechos"; }
            else if (works) i.kind = WORKS;
            else return;
            i.wx = Geo.wx(i.lon);
            i.wy = Geo.wy(i.lat);
            out.add(i);
        }
    }

    // ---- cruce con la ruta ----
    /** Las incidencias que caen sobre la ruta, en orden de paso. */
    public static List<Hit> match(Nav.Route r, List<Incident> l) {
        List<Hit> out = new ArrayList<Hit>();
        if (r == null || r.wx.length < 2) return out;
        double x0 = 9, y0 = 9, x1 = -9, y1 = -9;
        for (int i = 0; i < r.wx.length; i++) { x0 = Math.min(x0, r.wx[i]); x1 = Math.max(x1, r.wx[i]); y0 = Math.min(y0, r.wy[i]); y1 = Math.max(y1, r.wy[i]); }
        double g = 200 / Geo.metersPerWorld(y0);
        double[] a = new double[2], b = new double[2];
        for (Incident q : l) {
            boolean seg = !Double.isNaN(q.lat2);
            double bx = seg ? Geo.wx(q.lon2) : q.wx, by = seg ? Geo.wy(q.lat2) : q.wy;
            if (!(inside(q.wx, q.wy, x0 - g, y0 - g, x1 + g, y1 + g) || inside(bx, by, x0 - g, y0 - g, x1 + g, y1 + g))) continue;
            near(r, q.wx, q.wy, a);
            if (seg) near(r, bx, by, b); else { b[0] = a[0]; b[1] = a[1]; }
            boolean na = a[0] < 45, nb = b[0] < 45;
            if (!na && !nb) continue;
            // Un tramo que solo toca la ruta en un cruce es de otra carretera, salvo que el nombre coincida.
            Boolean same = r.sameRoad(q.road, na ? a[1] : b[1]);
            if (Boolean.FALSE.equals(same)) continue;
            if (seg && !(na && nb) && !Boolean.TRUE.equals(same)) continue;
            // De un solo sentido y al revés de como vamos: es la calzada contraria.
            if (seg && na && nb && !q.both && b[1] < a[1] - 60) continue;
            Hit h = new Hit();
            h.inc = q;
            h.at = na && nb ? Math.min(a[1], b[1]) : na ? a[1] : b[1];
            h.end = na && nb ? Math.max(a[1], b[1]) : h.at;
            out.add(h);
        }
        Collections.sort(out, new Comparator<Hit>() { public int compare(Hit p, Hit q) { return p.at != q.at ? Double.compare(p.at, q.at) : p.inc.kind - q.inc.kind; } });
        return out;
    }

    private static boolean inside(double x, double y, double x0, double y0, double x1, double y1) { return x >= x0 && x <= x1 && y >= y0 && y <= y1; }

    /** out = {metros hasta la ruta, metros desde la salida}. */
    public static void near(Nav.Route r, double x, double y, double[] out) {
        double best = 1e18, at = 0;
        for (int i = 0; i < r.wx.length - 1; i++) {
            double ex = r.wx[i + 1] - r.wx[i], ey = r.wy[i + 1] - r.wy[i], q = ex * ex + ey * ey;
            double t = q == 0 ? 0 : Math.max(0, Math.min(1, ((x - r.wx[i]) * ex + (y - r.wy[i]) * ey) / q));
            double hx = r.wx[i] + ex * t - x, hy = r.wy[i] + ey * t - y, d = hx * hx + hy * hy;
            if (d < best) { best = d; at = r.dist[i] + (r.dist[i + 1] - r.dist[i]) * t; }
        }
        out[0] = Math.sqrt(best) * Geo.metersPerWorld(y);
        out[1] = at;
    }

    /** Resumen de una línea para la ficha de la ruta. */
    public static String summary(List<Hit> l) {
        int n = 0;
        Hit top = null;
        for (Hit h : l) { n++; if (top == null || h.inc.kind < top.inc.kind) top = h; }
        if (top == null) return "Sin incidencias en la ruta";
        String s = top.inc.title() + (top.inc.place().length() > 0 ? " · " + top.inc.place() : "");
        return n == 1 ? s : s + " y " + (n - 1) + " más";
    }
}
