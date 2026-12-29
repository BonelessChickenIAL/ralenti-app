package es.ralenti.ui;

/** Acciones que puede pedir la interfaz. */
public final class A {
    private A() {}

    // Barra lateral
    public static final int MAP = 1, PHONE = 2, RADIO = 3, APPS = 4, SETTINGS = 5, AUTO = 6;
    // Música
    public static final int PLAY = 10, NEXT = 11, PREV = 12, SOURCES = 13, MUSIC_BACK = 14, SEEK = 15, MUSIC_ROW = 16, MUSIC_SIDE = 17, OPEN_SOURCE = 18, SPLIT = 19, ALLOW = 20,
            FM_TUNE = 21, FM_STAR = 22, FM_INSTEAD = 23, TUNES = 24, COVER = 25, SWAP = 26, SHUFFLE = 27, UP_NEXT = 28;
    // Mapa
    public static final int SEARCH = 30, CENTER = 31, ZOOM_IN = 32, ZOOM_OUT = 33, NORTH = 34, NAV_STOP = 35, NAV_GO = 36,
            NAV_EXTERNAL = 37, SAVE_HOME = 38, SAVE_WORK = 39, DROP_PIN = 40, MUTE = 41,
            NAV_OPTION = 60, SAVE_ROUTE = 61, OFFER_YES = 62, OFFER_NO = 63, INCIDENT = 64, NET_TEST = 65,
            FUEL = 42, FUEL_READ = 43, FUEL_SCREEN = 44;
    // Panel derecho
    public static final int CLOSE = 50, ROW = 51, APP = 52, KEY = 53, RESULT = 54, MIC = 55,
            HIT = 56, HIT_FAV = 57, HIT_KIND = 58, HINT = 59, TYPE = 66, WIPE = 67;
}
