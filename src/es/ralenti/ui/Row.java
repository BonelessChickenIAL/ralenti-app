package es.ralenti.ui;

import android.graphics.Bitmap;

/** Fila de lista, usada en música, radio, ajustes y teléfono. */
public final class Row {
    public static final int NORMAL = 0, SWITCH = 1, HEADER = 2, BIG = 3, STEP = 4, NOTE = 5;

    public int type = NORMAL;
    public String key = "", title = "", sub = "", value = "";
    public int icon = -1;               // Icons.*
    public Bitmap bmp;                  // icono de app
    public int side = -1;               // icono pulsable a la derecha
    public boolean on;                  // interruptor, paso hecho, favorito o fila activa
    public Object arg;
    public String thumb = "";           // carátula que se baja aparte

    public Row(String key, String title) { this.key = key; this.title = title; }

    public Row type(int t) { type = t; return this; }
    public Row sub(String s) { sub = s == null ? "" : s; return this; }
    public Row value(String s) { value = s == null ? "" : s; return this; }
    public Row icon(int i) { icon = i; return this; }
    public Row bmp(Bitmap b) { bmp = b; return this; }
    public Row side(int i) { side = i; return this; }
    public Row on(boolean b) { on = b; return this; }
    public Row thumb(String s) { thumb = s == null ? "" : s; return this; }
    public Row arg(Object o) { arg = o; return this; }
}
