package es.ralenti;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import es.ralenti.car.Apps;
import es.ralenti.media.YtLib;
import es.ralenti.media.Ytm;
import es.ralenti.ui.Model;

/** Buscador de YouTube Music: lo que se escribe, lo que sale, las favoritas y lo último puesto. */
final class Tunes {
    interface Out { void redraw(boolean top); void lists(); boolean online(); }

    private static final int RECENT = 12, FAVS = 60;

    private final Context c;
    private final Model m;
    private final YtLib lib;
    private List<Ytm.Hit> mine = new ArrayList<Ytm.Hit>();       // sus listas, si YouTube Music las quiere enseñar
    private long mineAt;
    private final Prefs prefs;
    private final Out out;
    private final List<Ytm.Hit> favs, recent;
    private volatile int turn;
    private final Map<String, List<Ytm.Hit>> had = new LinkedHashMap<String, List<Ytm.Hit>>();        // lo ya buscado: cambiar de pestaña no vuelve a preguntar
    private String done = "";              // última búsqueda pedida, para no repetirla al cambiar de pestaña y volver

    Tunes(Context c, Model m, Prefs p, Out o) {
        this.c = c;
        lib = new YtLib(c);
        this.m = m;
        prefs = p;
        out = o;
        favs = read("tuneFavs");
        recent = read("tuneLast");
        mine = read("tuneMine");
        mark();
    }

    private List<Ytm.Hit> read(String key) {
        List<Ytm.Hit> l = new ArrayList<Ytm.Hit>();
        for (String s : prefs.s(key, "").split("\n")) { Ytm.Hit h = s.length() == 0 ? null : Ytm.Hit.from(s); if (h != null) l.add(h); }
        return l;
    }

    private void write(String key, List<Ytm.Hit> l) {
        StringBuilder b = new StringBuilder();
        for (Ytm.Hit h : l) b.append(b.length() == 0 ? "" : "\n").append(h.save());
        prefs.set(key, b.toString());
    }

    private void mark() { m.hitFavs.clear(); for (Ytm.Hit h : favs) m.hitFavs.add(h.link()); }

    private static int find(List<Ytm.Hit> l, Ytm.Hit h) {
        for (int i = 0; i < l.size(); i++) if (l.get(i).kind != 0 && l.get(i).link().equals(h.link())) return i;
        return -1;
    }

    void open() {
        m.tunes = true;
        m.typing = true;
        m.query = "";
        m.hitKind = Ytm.ALL;
        home();
        library();
    }

    /** Las listas de su biblioteca. Solo las da Morphe con el parche para otras apps de coche; si no, no se nota nada. */
    void library() {
        if (mineAt > 0 && SystemClock.elapsedRealtime() - mineAt < 600000) return;
        lib.load(Apps.ytm(c), new YtLib.Out() { public void lists(List<YtLib.Item> l) {
            if (l.isEmpty()) return;
            mineAt = SystemClock.elapsedRealtime();
            List<Ytm.Hit> r = new ArrayList<Ytm.Hit>();
            for (YtLib.Item i : l) {
                int k = i.link.indexOf("?list=");
                if (k < 0) continue;
                Ytm.Hit h = new Ytm.Hit();
                h.kind = Ytm.LIST;
                h.list = i.link.substring(k + 6);
                h.title = i.title;
                h.sub = i.sub.length() > 0 ? i.sub : "Lista";
                h.thumb = i.art.startsWith("https://") ? i.art : "";
                r.add(h);
            }
            mine = r;
            write("tuneMine", mine);            // la próxima vez salen al momento, también sin internet
            out.lists();
            if (m.tunes && m.query.trim().length() == 0) home();
        } });
    }

    void close() {
        turn++;
        m.tunes = m.looking = false;
        m.hits = new ArrayList<Ytm.Hit>();
        m.hints = new ArrayList<String>();
        had.clear();
        done = "";
    }

    /** Sin nada escrito: lo guardado y lo último que se puso. */
    private void home() {
        turn++;
        done = "";
        m.looking = false;
        m.hints = new ArrayList<String>();
        List<Ytm.Hit> l = new ArrayList<Ytm.Hit>();
        section(l, "Tus favoritas", favs);
        section(l, "Tus listas de YouTube Music", mine);
        section(l, "Lo último que has puesto", recent);
        m.hits = l;
        m.searchNote = "Escribe una canción, un artista o una lista";
        out.redraw(true);
        thumbs();
    }

    private void section(List<Ytm.Hit> l, String title, List<Ytm.Hit> from) {
        int n = l.size();
        for (Ytm.Hit h : from) if (fits(h) && find(l, h) < 0) l.add(h);
        if (l.size() == n) return;
        Ytm.Hit h = new Ytm.Hit();          // kind 0: es un rótulo
        h.title = title;
        l.add(n, h);
    }

    private boolean fits(Ytm.Hit h) {
        return m.hitKind == Ytm.ALL || m.hitKind == Ytm.LISTS && h.kind == Ytm.LIST || m.hitKind == Ytm.ALBUMS && h.kind == Ytm.ALBUM || m.hitKind == Ytm.SONGS && (h.kind == Ytm.SONG || h.kind == Ytm.VIDEO);
    }

    void key(String k) {
        if (k.equals("go")) { search(m.query); return; }
        if (k.equals("back")) { if (m.query.length() > 0) m.query = m.query.substring(0, m.query.length() - 1); }
        else if (m.query.length() < 80 && !(k.equals(" ") && (m.query.length() == 0 || m.query.endsWith(" ")))) m.query += m.query.length() == 0 ? k.toUpperCase(new Locale("es")) : k;
        typed();
    }

    void wipe() { m.query = ""; m.typing = true; home(); }

    void type() { if (!m.typing) { m.typing = true; out.redraw(false); } }

    /** Mientras se escribe solo se piden sugerencias, que pesan muy poco. */
    private void typed() {
        final String q = m.query.trim();
        if (q.length() == 0) { home(); return; }
        final int id = ++turn;
        done = "";
        m.looking = false;
        if (q.length() < 3) m.hints = new ArrayList<String>();
        out.redraw(false);
        if (q.length() < 3) return;
        App.ui.postDelayed(new Runnable() { public void run() {
            if (id != turn) return;
            App.io.execute(new Runnable() { public void run() {
                if (id != turn) return;
                final List<String> l = Ytm.suggest(q);
                App.ui.post(new Runnable() { public void run() {
                    if (id != turn || !m.tunes) return;
                    m.hints = l;
                    out.redraw(true);
                } });
            } });
        } }, 750);
    }

    void kind(int k) {
        m.hitKind = k;
        if (m.query.trim().length() == 0) home(); else search(m.query);
    }

    void search(String text) {
        final String q = text.trim();
        if (q.length() == 0) { home(); return; }
        m.query = q;
        m.typing = false;
        m.hints = new ArrayList<String>();
        final int what = m.hitKind;
        if (done.equals(what + q) && (m.looking || !m.hits.isEmpty())) { out.redraw(false); return; }
        done = what + q;
        final int id = ++turn;
        List<Ytm.Hit> old = had.get(done);
        if (old != null) {
            m.looking = false;
            m.hits = old;
            out.redraw(true);
            thumbs();
            return;
        }
        m.looking = true;
        m.hits = new ArrayList<Ytm.Hit>();
        out.redraw(true);
        App.io.execute(new Runnable() { public void run() {
            if (id != turn) return;
            List<Ytm.Hit> l = null;
            String why = "";
            try { l = Ytm.search(q, what); }
            catch (IOException e) { why = why(e); }
            catch (RuntimeException e) { why = "YouTube Music ha contestado algo que no entiendo."; }
            catch (OutOfMemoryError e) { why = "No queda memoria para la búsqueda. Prueba otra vez."; }
            final List<Ytm.Hit> r = l;
            final String w = why;
            App.ui.post(new Runnable() { public void run() {
                if (id != turn || !m.tunes) return;
                m.looking = false;
                if (r == null) { done = ""; m.searchNote = w; m.typing = true; }
                else if (r.isEmpty()) { m.searchNote = "No encuentro «" + q + "»"; m.typing = true; }
                else {
                    m.hits = r;
                    if (had.size() >= 12) had.clear();
                    had.put(what + q, r);
                }
                out.redraw(true);
                thumbs();
            } });
        } });
    }

    private static String why(IOException e) {
        String s = String.valueOf(e.getMessage());
        if (Http.unreachable(e)) return "Sin internet. Conecta la pantalla a la zona Wi-Fi del móvil.";
        if (s.contains("esperar") || s.equals("HTTP 403") || s.equals("HTTP 429")) return "YouTube Music pide ir más despacio. Prueba dentro de un minuto.";
        if (s.contains("ha cambiado") || s.contains("rara")) return "YouTube Music ha cambiado y no lo entiendo. Mira en Ajustes si hay una versión nueva.";
        return "YouTube Music no responde. Toca Buscar otra vez.";
    }

    /** Carátulas pequeñas, de una en una para no quitarle la red al mapa. */
    private void thumbs() {
        List<String> l = new ArrayList<String>();
        for (Ytm.Hit h : m.hits) l.add(h.thumb);
        fetch(l);
    }

    void fetch(List<String> want) {
        List<String> l = new ArrayList<String>();
        for (String t : want) if (t.startsWith("https") && l.size() < 60 && !m.thumbs.containsKey(t) && !l.contains(t)) l.add(t);
        final int id = ++pass;
        if (!l.isEmpty() && out.online()) next(l, 0, id);
    }

    private volatile int pass;
    private void next(final List<String> l, final int i, final int id) {
        App.io.execute(new Runnable() { public void run() {
            if (id != pass) return;
            Bitmap b = null;
            try {
                byte[] d = Http.get(l.get(i), 7000);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(d, 0, d.length, o);
                o.inSampleSize = Math.max(1, Math.min(o.outWidth, o.outHeight) / 90);
                o.inJustDecodeBounds = false;
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                b = BitmapFactory.decodeByteArray(d, 0, d.length, o);
            } catch (IOException e) { /* se queda el dibujo */ }
            catch (RuntimeException e) { /* se queda el dibujo */ }
            catch (OutOfMemoryError e) { /* se queda el dibujo */ }
            final Bitmap f = b;
            App.ui.post(new Runnable() { public void run() {
                if (f != null) { m.thumbs.put(l.get(i), f); out.redraw(false); }
                if (id == pass && i + 1 < l.size()) next(l, i + 1, id);
            } });
        } });
    }

    void favourite(Ytm.Hit h) {
        int i = find(favs, h);
        if (i >= 0) favs.remove(i); else { favs.add(0, h); while (favs.size() > FAVS) favs.remove(FAVS); }
        write("tuneFavs", favs);
        mark();
        out.redraw(false);
        out.lists();
    }

    /** Listas para el panel de música: las suyas, las favoritas y lo último. */
    List<Ytm.Hit> home(boolean favourites, boolean last) {
        List<Ytm.Hit> l = new ArrayList<Ytm.Hit>();
        int kind = m.hitKind;
        m.hitKind = Ytm.ALL;
        if (favourites) section(l, "Tus favoritas", favs); else if (!last) section(l, "Tus listas", mine); else section(l, "Lo último que has puesto", recent);
        m.hitKind = kind;
        return l;
    }

    /** ¿Viene ya entre las suyas la de «Me gusta»? */
    boolean likes() { for (Ytm.Hit h : mine) if (h.list.equals("LM")) return true; return false; }

    boolean hasLists() { return !mine.isEmpty(); }

    /** Lista compartida desde YouTube Music: se guarda entre las favoritas. */
    void keep(Ytm.Hit h) { if (find(favs, h) < 0) favourite(h); }

    void rename(Ytm.Hit h, String title) {
        int i = find(favs, h);
        if (i < 0 || title.length() == 0) return;
        favs.get(i).title = title;
        write("tuneFavs", favs);
        out.lists();
    }

    void played(Ytm.Hit h) {
        int i = find(recent, h);
        if (i >= 0) recent.remove(i);
        recent.add(0, h);
        while (recent.size() > RECENT) recent.remove(RECENT);
        write("tuneLast", recent);
    }
}
