package es.ralenti.ui;

import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import es.ralenti.map.Nav;
import es.ralenti.map.Place;
import es.ralenti.media.Ytm;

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
    public boolean sounding;                // sin ese permiso solo se sabe si se oye algo
    public boolean mixable, mixed;          // se puede poner en aleatorio, y si lo está (en otras apps, lo último que se pidió)
    public String after = "", afterBy = ""; // la siguiente canción, mientras se enseña
    public boolean listed;                  // se pueden enseñar las canciones de lo que suena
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
    public boolean swap;                    // en horizontal, el mapa a la izquierda y la música a la derecha
    public boolean fresh;                   // hay una versión nueva de Ralentí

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

    // Buscador de YouTube Music: comparte pantalla y teclado con el del mapa
    public boolean canTunes;                // hay un YouTube Music instalado
    public boolean tunes;                   // lo que se busca es música, no un sitio
    public boolean typing = true;           // con el teclado a la vista
    public boolean looking;                 // esperando la respuesta
    public int hitKind;                     // Ytm.ALL, SONGS, LISTS o ALBUMS
    /** Lo que se lista; los de clase 0 son rótulos. */
    public List<Ytm.Hit> hits = new ArrayList<Ytm.Hit>();
    public List<String> hints = new ArrayList<String>();
    public final Set<String> hitFavs = new HashSet<String>();
    public final Map<String, Bitmap> thumbs = new LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) { return size() > 90; }
    };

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
