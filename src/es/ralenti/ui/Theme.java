package es.ralenti.ui;

/** Colores de toda la interfaz. Hay dos juegos: noche y día. */
public final class Theme {
    public static final class Map {
        public int land, urban, wood, grass, water, building, path, rail, border, casing;
        public int[] road;              // minor, tertiary, secondary, primary, trunk, motorway
        public int label, halo, shield, shieldText;
    }

    public boolean night;
    public int bg, surface, raised, line, text, dim, accent, onAccent, good, warn, route, routeEdge;
    public Map map;

    public static final Theme NIGHT = night();
    public static final Theme DAY = day();
    private static Theme now = NIGHT;

    public static Theme get() { return now; }

    public static void set(boolean night) { now = night ? NIGHT : DAY; }

    private static Theme night() {
        Theme t = new Theme();
        t.night = true;
        t.bg = 0xFF0D1316;
        t.surface = 0xFF182227;
        t.raised = 0xFF314049;
        t.line = 0xFF34424A;
        t.text = 0xFFF3F1EB;
        t.dim = 0xFF9FADB2;
        t.accent = 0xFF6DB3FF;
        t.onAccent = 0xFF06182B;
        t.good = 0xFF6FD39A;
        t.warn = 0xFFF0B35A;
        t.route = 0xFF4FA3FF;
        t.routeEdge = 0xFF0E2C4B;
        Map m = new Map();
        m.land = 0xFF151D21;
        m.urban = 0xFF182126;
        m.wood = 0xFF16251F;
        m.grass = 0xFF182A22;
        m.water = 0xFF0C2B3D;
        m.building = 0xFF1F2A30;
        m.path = 0xFF253036;
        m.rail = 0xFF303C43;
        m.border = 0xFF47545A;
        m.casing = 0;
        m.road = new int[]{0xFF2E3B42, 0xFF394850, 0xFF43545D, 0xFF51656F, 0xFF5E7580, 0xFF6C8591};
        m.label = 0xFFC3CDD0;
        m.halo = 0xFF151D21;
        m.shield = 0xFF2C4A66;
        m.shieldText = 0xFFE9F2FA;
        t.map = m;
        return t;
    }

    private static Theme day() {
        Theme t = new Theme();
        t.bg = 0xFFE3E8E8;
        t.surface = 0xFFF1F4F3;
        t.raised = 0xFFFFFFFF;
        t.line = 0xFFD2DAD9;
        t.text = 0xFF121B1F;
        t.dim = 0xFF52626A;
        t.accent = 0xFF1463CF;
        t.onAccent = 0xFFFFFFFF;
        t.good = 0xFF1C7F4B;
        t.warn = 0xFF9A5B00;
        t.route = 0xFF1F78EA;
        t.routeEdge = 0xFF0C479A;
        Map m = new Map();
        m.land = 0xFFEBEFED;
        m.urban = 0xFFE6EAE8;
        m.wood = 0xFFCDE0CC;
        m.grass = 0xFFD8E8D2;
        m.water = 0xFFAED2E3;
        m.building = 0xFFDBE0DE;
        m.path = 0xFFD5DBD8;
        m.rail = 0xFFC2CACB;
        m.border = 0xFF9BA7AB;
        m.casing = 0xFFCDD5D3;
        m.road = new int[]{0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFF3D2, 0xFFFBE2A6, 0xFFF6CE7C};
        m.label = 0xFF34434A;
        m.halo = 0xFFF7F9F8;
        m.shield = 0xFF1F5FA8;
        m.shieldText = 0xFFFFFFFF;
        t.map = m;
        return t;
    }

    public static int alpha(int color, float a) {
        return (color & 0xFFFFFF) | (Math.round((color >>> 24) * a) << 24);
    }

    public static int mix(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int l = Math.round((a & 255) * (1 - t) + (b & 255) * t);
        return 0xFF000000 | r << 16 | g << 8 | l;
    }

    /** Color del panel de música: el tono dominante de la carátula, siempre oscuro para leer en blanco. */
    public static int tint(int[] px) {
        float[] w = new float[24], sat = new float[24];
        double tot = 0, grey = 0;
        for (int p : px) {
            float r = ((p >> 16) & 255) / 255f, g = ((p >> 8) & 255) / 255f, b = (p & 255) / 255f;
            float mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b)), d = mx - mn;
            tot++;
            if (d < 0.08f || mx < 0.12f) { grey++; continue; }
            float h = mx == r ? ((g - b) / d + 6) % 6 : mx == g ? (b - r) / d + 2 : (r - g) / d + 4;
            int i = Math.min(23, (int) (h * 4));
            float v = d * (0.35f + mx);
            w[i] += v;
            sat[i] += v * d / mx;
        }
        if (tot == 0 || grey / tot > 0.93) return hsl(200, 0.10f);
        int best = 0;
        float bv = -1;
        for (int i = 0; i < 24; i++) {
            float v = w[i] + 0.5f * (w[(i + 1) % 24] + w[(i + 23) % 24]);
            if (v > bv) { bv = v; best = i; }
        }
        float s = w[best] > 0 ? sat[best] / w[best] : 0.3f;
        return hsl(best * 15 + 7, Math.max(0.22f, Math.min(0.52f, s * 0.75f)));
    }

    /** Color estable a partir de un nombre, para emisoras y música sin carátula. */
    public static int tint(String name) {
        if ("ralentí".equals(name)) return hsl(202, 0.36f);
        int h = name == null ? 0 : name.hashCode() * 0x9E3779B9;
        return hsl(((h >>> 8) % 360 + 360) % 360, 0.34f);
    }

    private static int hsl(float h, float s) {
        float l = h > 40 && h < 190 ? 0.17f : 0.21f;      // verdes y amarillos parecen más claros
        float c = (1 - Math.abs(2 * l - 1)) * s, x = c * (1 - Math.abs((h / 60) % 2 - 1)), m = l - c / 2;
        float r = 0, g = 0, b = 0;
        if (h < 60) { r = c; g = x; } else if (h < 120) { r = x; g = c; } else if (h < 180) { g = c; b = x; }
        else if (h < 240) { g = x; b = c; } else if (h < 300) { r = x; b = c; } else { r = c; b = x; }
        return 0xFF000000 | Math.round((r + m) * 255) << 16 | Math.round((g + m) * 255) << 8 | Math.round((b + m) * 255);
    }
}
