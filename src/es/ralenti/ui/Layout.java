package es.ralenti.ui;

/** Reparto de la pantalla: música a la izquierda y mapa a la derecha, o al revés. */
public final class Layout {
    private Layout() {}

    /** Tamaños predefinidos, de menos a más música. */
    public static final int NORMAL = 1, SIZES = 4;
    public static final String[] NAMES = {"Mapa grande", "Normal", "Mitad y mitad", "Música grande"};

    public static float unit(int w, int h) { return h > w ? w / 600f : Math.min(h / 600f, w / 1024f); }

    private static int bar(int w, int h, float u) { return Math.round((h > w ? 92 : 88) * u); }

    /** Lo que ocupa la música, en píxeles, con cada tamaño predefinido. */
    public static int music(int w, int h, float u, int size) {
        float free = (h > w ? h : w) - bar(w, h, u), mus;
        if (h > w) {
            float base = Math.min(h * 0.34f, 330 * u);
            mus = size <= NORMAL ? base : size == 2 ? Math.max(base, free * 0.42f) : Math.max(base, free * 0.5f);
        } else {
            float base = Math.max(336 * u, Math.min(410 * u, w * 0.33f));
            mus = size == 0 ? 236 * u : size == NORMAL ? base : size == 2 ? Math.max(base, free * 0.5f) : Math.max(base, Math.min(free * 0.62f, free - 356 * u));
        }
        return Math.round(mus);
    }

    /** El tamaño predefinido más parecido a lo que mide ahora la música. */
    public static int nearest(int w, int h, float u, float mus) {
        int best = NORMAL;
        float d = Float.MAX_VALUE;
        for (int i = 0; i < SIZES; i++) {
            float q = Math.abs(music(w, h, u, i) - mus);
            if (q < d) { d = q; best = i; }
        }
        return best;
    }

    /** x, y, ancho y alto de la barra, la música y el mapa, en ese orden. */
    public static int[] of(int w, int h, float u, int mus, boolean swap) {
        int bar = bar(w, h, u);
        if (h > w) {
            int map = h - bar - mus;
            return new int[]{0, h - bar, w, bar, 0, map, w, mus, 0, 0, w, map};
        }
        if (swap) return new int[]{0, 0, bar, h, w - mus, 0, mus, h, bar, 0, w - bar - mus, h};
        return new int[]{0, 0, bar, h, bar, 0, mus, h, bar + mus, 0, w - bar - mus, h};
    }
}
