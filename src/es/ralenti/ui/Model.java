package es.ralenti.ui;

import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.List;

import es.ralenti.map.Nav;
import es.ralenti.map.Place;

/** Estado que se ve en pantalla. Solo se toca desde el hilo de interfaz. */
public final class Model {
    public String clock = "";

    // Música
    public static final int NOW = 0, LIST = 1;
    public int musicMode = NOW;
    public String musicTitle = "";
    public List<Row> musicRows = new ArrayList<Row>();
    public String title = "", artist = "", srcName = "", note = "";
    public Bitmap art, srcIcon;
    public int srcGlyph = Icons.MUSIC;
    public int tint = Theme.tint("ralentí");
    public boolean blind;                   // hay una app elegida, pero falta el permiso para ver qué suena
    public boolean active, playing, busy, stuck, live, canSeek;
    public long dur, pos, posAt;
    public int fm;                          // kHz que marca la antena; 0 si no es la FM lo que se ve
    public int fmFound = -1;                // buscando emisoras: cuántas van
    public boolean fmFav, fmHere;           // guardada; esta pantalla tiene una antena que Ralentí sabe manejar
    public int[] fmDots = new int[0];       // emisoras conocidas, para pintarlas en el dial

    // Teléfono
    public static final int BT_OFF = 0, BT_SEARCH = 1, BT_ON = 2, BT_FAIL = 3;
    public int bt = BT_OFF;
    public boolean net;
    public boolean hasAuto;

    // Panel derecho
    public static final int MAP = 0, SEARCH = 1, APPS = 2, PAGE = 3;
    public int stage = MAP;
    public int tab = A.MAP;             // botón marcado en la barra
    public String pageTitle = "";
    public boolean pageBack;
    public List<Row> page = new ArrayList<Row>();
    public List<Row> apps = new ArrayList<Row>();
    public String query = "";
    public List<Place> results = new ArrayList<Place>();
    public String searchNote = "";
    public boolean mic;

    // Mapa
    public final Nav nav = new Nav();
    public boolean gps, located, voice = true;
    public String mapNote = "";
    public java.util.List<es.ralenti.map.Traffic.Incident> traffic = java.util.Collections.emptyList();
    public int save = -1;                   // % guardado del mapa de la ruta; -1 sin pedir, 100 guardado, -2 a la espera de red
    public boolean hasGmaps, hasWaze;       // instaladas y con sus botones activados en Ajustes

    // Consumo
    public final Fuel fuel = new Fuel();
    public boolean fuelChip, fuelOpen, hasTrips;
    public float tripKm;
    public long tripMs;
}
