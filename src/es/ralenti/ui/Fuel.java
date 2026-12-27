package es.ralenti.ui;

/** Consumo que manda el coche, ya en litros a los 100 km. */
public final class Fuel {
    public static final int OFF = 0, CONNECTING = 1, OK = 2, NO_SERVICE = 3, NO_DATA = 4;
    public static final int BARS = 48;

    public int state = OFF;
    public float now = -1, avg = -1;        // -1: no disponible
    public int range = -1;
    public final float[] bars = new float[BARS];
    public int nBars;
    public String unit = "auto";            // auto, 1, 10, 100, kml
    public int[] raw = new int[0];          // solo campos de consumo, para la pantalla de datos
    private float div = 10;
    private int empty, tick;

    /** Campos de la lista del coche: 10 unidad, 11 medio, 12 instantáneo, 13 autonomía, 14 distancia. */
    public void read(int[] v, float kmh) {
        if (v == null || v.length < 42) return;
        raw = new int[]{v[10], v[11], v[12], v[13], v[14], v[39], v[40], v[41]};
        int a = v[11], i = v[12];
        boolean any = ok(a) || ok(i) || v[13] > 0;
        if (!any) { if (++empty > 5) { state = NO_DATA; now = avg = -1; range = -1; } return; }
        empty = 0;
        state = OK;
        if (unit.equals("auto")) { if (ok(a)) div = a >= 300 ? 100 : a >= 30 ? 10 : 1; }
        else if (unit.equals("1")) div = 1;
        else if (unit.equals("100")) div = 100;
        else div = 10;
        avg = litres(a);
        // Por debajo de unos 30 km/h el coche no lo calcula; un cero a más velocidad es real (soltando gas).
        now = i == 0 ? (kmh >= 30 && ok(a) ? 0 : -1) : litres(i);
        range = v[13] > 0 && v[13] < 2500 ? v[13] : -1;
        if (now >= 0 && ++tick % 2 == 0) {
            if (nBars == BARS) System.arraycopy(bars, 1, bars, 0, BARS - 1); else nBars++;
            bars[nBars - 1] = now;
        }
    }

    private static boolean ok(int r) { return r > 0 && r < 0xFF00; }

    private float litres(int r) {
        if (!ok(r)) return -1;
        float x = r / div;
        if (unit.equals("kml")) x = 100 / x;
        return x > 60 ? -1 : x;
    }

    public static String text(float l) {
        if (l < 0) return "–";
        int t = Math.round(l * 10);
        return t / 10 + "," + t % 10;
    }

    public String unitName() {
        return unit.equals("auto") ? "Automática" : unit.equals("1") ? "Tal cual" : unit.equals("10") ? "Entre 10" : unit.equals("100") ? "Entre 100" : "Viene en km/l";
    }

    public String nextUnit() {
        return unit.equals("auto") ? "10" : unit.equals("10") ? "1" : unit.equals("1") ? "100" : unit.equals("100") ? "kml" : "auto";
    }
}
