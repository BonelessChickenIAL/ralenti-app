package es.ralenti.map;

/** Proyección Mercator normalizada: el mundo entero va de 0 a 1 en ambos ejes. */
public final class Geo {
    private Geo() {}

    public static double wx(double lon) { return (lon + 180.0) / 360.0; }

    public static double wy(double lat) {
        double r = Math.toRadians(Math.max(-85.05, Math.min(85.05, lat)));
        return 0.5 - Math.log(Math.tan(Math.PI / 4 + r / 2)) / (2 * Math.PI);
    }

    public static double lon(double wx) { return wx * 360.0 - 180.0; }

    public static double lat(double wy) {
        return Math.toDegrees(2 * Math.atan(Math.exp((0.5 - wy) * 2 * Math.PI)) - Math.PI / 2);
    }

    /** Metros que mide el mundo (0..1) a esa altura del mapa. */
    /** Metros entre dos puntos en línea recta. */
    public static double meters(double la1, double lo1, double la2, double lo2) {
        double a = Math.sin(Math.toRadians(la2 - la1) / 2), b = Math.sin(Math.toRadians(lo2 - lo1) / 2);
        double h = a * a + Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * b * b;
        return 12742000 * Math.asin(Math.min(1, Math.sqrt(h)));
    }

    public static double metersPerWorld(double wy) {
        return 40075016.686 * Math.cos(Math.toRadians(lat(wy)));
    }

    /** Diferencia de ángulos con signo, entre -180 y 180. */
    public static float turn(float from, float to) {
        float d = (to - from) % 360f;
        if (d > 180) d -= 360;
        if (d < -180) d += 360;
        return d;
    }

    /** ¿Es de noche en ese punto y momento? Precisión de unos minutos. */
    public static boolean isNight(double lat, double lon, long utcMs) {
        double days = utcMs / 86400000.0 + 2440587.5 - 2451545.0;
        double g = Math.toRadians((357.529 + 0.98560028 * days) % 360);
        double q = 280.459 + 0.98564736 * days;
        double l = Math.toRadians((q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g)) % 360);
        double e = Math.toRadians(23.439);
        double ra = Math.toDegrees(Math.atan2(Math.cos(e) * Math.sin(l), Math.cos(l)));
        double dec = Math.asin(Math.sin(e) * Math.sin(l));
        double gmst = (280.46061837 + 360.98564736629 * days) % 360;
        double ha = Math.toRadians(gmst + lon - ra);
        double la = Math.toRadians(lat);
        double alt = Math.asin(Math.sin(la) * Math.sin(dec) + Math.cos(la) * Math.cos(dec) * Math.cos(ha));
        return Math.toDegrees(alt) < -1.5;
    }
}
