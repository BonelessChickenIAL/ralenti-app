package es.ralenti.media;

import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

import es.ralenti.Http;

/**
 * Buscador de YouTube Music, sin cuenta ni clave: las mismas peticiones que hace music.youtube.com.
 * No es una API pública y puede cambiar, así que aquí nada depende del idioma ni de dónde esté cada cosa:
 * se recorre la respuesta entera y lo que no se entiende se salta.
 */
public final class Ytm {
    private Ytm() {}

    public static final int ALL = 0, SONGS = 1, LISTS = 2, ALBUMS = 3;
    public static final int SONG = 1, LIST = 2, ALBUM = 3, VIDEO = 4;

    private static final String HOME = "https://music.youtube.com", API = HOME + "/youtubei/v1/";
    /** Filtros de los botones de la web, tal cual los manda el servidor (28-12-2026). */
    private static final String F_SONGS = "EgWKAQIIAWoSEAUQBBADEAoQCRAQEA4QFRAR", F_ALBUMS = "EgWKAQIYAWoSEAUQBBADEAoQCRAQEA4QFRAR",
            F_COMMUNITY = "EgeKAQQoAEABahIQBRAEEAMQChAJEBAQDhAVEBE%3D", F_FEATURED = "EgeKAQQoADgBahIQBRAEEAMQChAJEBAQDhAVEBE%3D";
    private static final long BUILT = 1798416000000L;       // 28-12-2026

    public static final class Hit {
        public int kind;
        public String video = "", list = "", title = "", sub = "", thumb = "";
        public String in = "";          // lista de la que forma parte: al acabar sigue con la siguiente

        /** Una canción se abre con su mezcla (RDAMVM…, lo mismo que «Iniciar mix» en la web) para que al acabar siga sonando algo parecido. */
        public String link() {
            return HOME + "/watch?" + (video.length() > 0 ? "v=" + video + "&list=" + (in.length() > 0 ? in : "RDAMVM" + video) : "list=" + list);
        }

        public String save() {
            try {
                return new JSONObject().put("k", kind).put("v", video).put("l", list).put("t", title).put("s", sub).put("i", thumb).put("n", in).toString();
            } catch (JSONException e) { return ""; }
        }

        public static Hit from(String s) {
            if (s == null || s.length() == 0) return null;
            try {
                JSONObject j = new JSONObject(s);
                Hit h = new Hit();
                h.kind = j.optInt("k");
                h.video = str(j, "v");
                h.list = str(j, "l");
                h.title = str(j, "t");
                h.sub = str(j, "s");
                h.thumb = str(j, "i");
                h.in = id(str(j, "n")) ? str(j, "n") : "";
                if (!h.thumb.startsWith("https://")) h.thumb = "";
                return h.valid() ? h : null;
            } catch (JSONException e) { return null; }
        }

        private boolean valid() {
            if (title.length() == 0) return false;
            if (kind == SONG || kind == VIDEO) return video.length() == 11 && id(video) && list.length() == 0;
            return (kind == LIST || kind == ALBUM) && id(list) && video.length() == 0;
        }
    }

    /** Blocking; call off the UI thread. Never returns null. Throws IOException on network/HTTP/format trouble. */
    public static List<Hit> search(String query, int what) throws IOException {
        String q = query == null ? "" : query.trim();
        if (q.length() == 0) return new ArrayList<Hit>();
        if (q.length() > 200) q = q.substring(0, 200);
        if (what == SONGS) return mix(ask(q, F_SONGS, SONGS).only(SONG, VIDEO), 50);       // también llegan canciones que solo están en vídeo
        if (what == ALBUMS) return mix(ask(q, F_ALBUMS, ALBUMS).only(ALBUM, ALBUM), 50);
        if (what == LISTS) return lists(q);

        Page p = ask(q, "", ALL);
        List<Hit> songs = p.only(SONG, SONG), lists = p.only(LIST, LIST);
        // En algunos países, o si cambian la mezcla, puede venir sin canciones o sin listas: se piden aparte
        if (songs.isEmpty()) try { songs = ask(q, F_SONGS, SONGS).only(SONG, VIDEO); } catch (IOException e) { /* vale con lo que hay */ }
        if (lists.isEmpty()) try { lists = ask(q, F_COMMUNITY, LISTS).only(LIST, LIST); } catch (IOException e) { /* vale con lo que hay */ }
        List<Hit> l = new ArrayList<Hit>();
        if (p.top != null) l.add(p.top);
        for (int i = 0; i < 6; i += 3) {        // de tres en tres, para que en la primera pantalla haya de las dos cosas
            l.addAll(part(songs, i, i + 3));
            l.addAll(part(lists, i, i + 3));
        }
        l.addAll(part(p.only(ALBUM, ALBUM), 0, 3));
        l.addAll(part(p.only(VIDEO, VIDEO), 0, songs.isEmpty() ? 8 : 3));
        return mix(l, 50);
    }

    /** Las de la gente y las de YouTube Music son dos filtros distintos. Se alternan; de las suyas, a partir de unas pocas ya no vienen a cuento. */
    private static List<Hit> lists(String q) throws IOException {
        List<Hit> a = null, b = null;
        IOException why = null;
        try { a = ask(q, F_COMMUNITY, LISTS).only(LIST, LIST); }
        catch (IOException e) { if (Http.unreachable(e)) throw e; why = e; }
        try { b = part(ask(q, F_FEATURED, LISTS).only(LIST, LIST), 0, 6); }
        catch (IOException e) { if (a == null) throw why; }
        List<Hit> l = new ArrayList<Hit>();
        for (int i = 0; i < 50; i++) {
            if (a != null) l.addAll(part(a, i, i + 1));
            if (b != null) l.addAll(part(b, i, i + 1));
        }
        return mix(l, 50);
    }

    /** Canciones de una lista pública o de un álbum, en su orden. Si es privada, lista vacía. name[0]: cómo se llama. */
    public static List<Hit> tracks(String list, String[] name) throws IOException {
        List<Hit> l = new ArrayList<Hit>();
        JSONObject j;
        try { j = new JSONObject(post("next", "playlistId", list, "", 12000)); }
        catch (JSONException e) { throw new IOException("respuesta rara de YouTube Music"); }
        songs(j.opt("contents"), list, l, name, 0);
        return l;
    }

    private static void songs(Object o, String list, List<Hit> l, String[] name, int deep) {
        if (deep > 40 || l.size() >= 200) return;
        if (o instanceof JSONArray) { JSONArray a = (JSONArray) o; for (int i = 0; i < a.length(); i++) songs(a.opt(i), list, l, name, deep + 1); }
        if (!(o instanceof JSONObject)) return;
        JSONObject j = (JSONObject) o;
        for (Iterator<String> it = j.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject v = j.optJSONObject(k);
            if (k.equals("musicQueueHeaderRenderer") && v != null) name[0] = runs(v.optJSONObject("subtitle"));
            else if (k.equals("playlistPanelVideoRenderer") && v != null) {
                Hit h = new Hit();
                h.kind = SONG;
                h.video = str(v, "videoId");
                h.title = runs(v.optJSONObject("title"));
                h.sub = runs(v.optJSONObject("shortBylineText"));
                h.thumb = thumb(v.opt("thumbnail"));
                h.in = list;
                if (h.valid()) l.add(h);
            } else if (!k.equals("counterpart") && !k.equals("menu")) songs(j.opt(k), list, l, name, deep + 1);       // counterpart: la misma en vídeo
        }
    }

    /** Optional: search suggestions while typing. Blocking. Empty list on any failure. */
    public static List<String> suggest(String prefix) {
        List<String> l = new ArrayList<String>();
        String q = prefix == null ? "" : prefix.trim();
        if (q.length() == 0 || q.length() > 200) return l;
        try { words(new JSONObject(post("music/get_search_suggestions", "input", q, "", 6000)).opt("contents"), l, 0); }
        catch (IOException e) { l.clear(); }
        catch (JSONException e) { l.clear(); }
        catch (RuntimeException e) { l.clear(); }
        return l;
    }

    private static void words(Object o, List<String> l, int deep) {
        if (deep > 20 || l.size() >= 8) return;
        if (o instanceof JSONArray) { JSONArray a = (JSONArray) o; for (int i = 0; i < a.length(); i++) words(a.opt(i), l, deep + 1); }
        if (!(o instanceof JSONObject)) return;
        JSONObject j = (JSONObject) o;
        for (Iterator<String> it = j.keys(); it.hasNext(); ) {
            String k = it.next();
            if (!k.endsWith("uggestionRenderer")) { words(j.opt(k), l, deep + 1); continue; }
            JSONObject r = j.optJSONObject(k);
            String s = r == null ? "" : find(r.opt("navigationEndpoint"), "query", "", 0);
            if (s.length() == 0 && r != null) s = runs(r.optJSONObject("suggestion"));
            if (s.length() > 0 && l.size() < 8 && !l.contains(s)) l.add(s);
        }
    }

    // ---- petición ----

    /** Con muchas búsquedas seguidas Google contesta 403 a toda la red un rato. Insistir lo alarga: se deja en paz un minuto. */
    private static volatile long calm, hush;       // hush: solo las sugerencias, que no deben frenar una búsqueda de verdad

    private static String post(String path, String key, String q, String params, int timeout) throws IOException {
        // La web pone la fecha de su versión. Si la pantalla ha perdido la hora, la de esta clase
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        String v = "1." + f.format(new Date(Math.max(BUILT, System.currentTimeMillis()))) + ".01.00";
        String body;
        try {
            JSONObject c = new JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", v).put("hl", "es").put("gl", "ES");
            JSONObject b = new JSONObject().put("context", new JSONObject().put("client", c)).put(key, q);
            if (params.length() > 0) b.put("params", params);
            if (path.equals("next")) b.put("enablePersistentPlaylistPanel", true).put("isAudioOnly", true);
            body = b.toString();
        } catch (JSONException e) { throw new IOException(e.toString()); }
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Origin", HOME);
        h.put("Referer", HOME + "/");
        h.put("X-YouTube-Client-Name", "67");
        h.put("X-YouTube-Client-Version", v);
        h.put("Accept-Language", "es-ES,es;q=0.9");
        boolean hint = key.equals("input");
        if (Math.max(calm, hint ? hush : 0) > SystemClock.elapsedRealtime()) throw new IOException("YouTube Music pide esperar un poco");
        try { return Http.post(API + path + "?prettyPrint=false", body, h, timeout); }
        catch (IOException e) {
            if ("HTTP 403".equals(e.getMessage()) || "HTTP 429".equals(e.getMessage())) { if (hint) hush = SystemClock.elapsedRealtime() + 60000; else calm = SystemClock.elapsedRealtime() + 60000; }
            throw e;
        } catch (RuntimeException e) { throw new IOException(e.toString()); }     // fallos raros de la conexión en Android antiguos
    }

    private static Page ask(String q, String params, int what) throws IOException {
        JSONObject j;
        try { j = new JSONObject(post("search", "query", q, params, 12000)); }
        catch (JSONException e) { throw new IOException("respuesta rara de YouTube Music"); }
        JSONObject bad = j.optJSONObject("error");
        if (bad != null) throw new IOException("YouTube Music: error " + bad.optInt("code"));
        if (!j.has("contents")) {
            if (j.has("responseContext")) return new Page(what);
            throw new IOException("respuesta rara de YouTube Music");
        }
        Page p = new Page(what);
        p.walk(j.opt("contents"), "", 0);
        // Sin resultados siempre viene un aviso. Si no hay ni eso, o no se entiende ninguno, es que han cambiado el formato
        if (p.hits.isEmpty() && (p.items == 0 ? !p.note : p.odd == p.items)) throw new IOException("YouTube Music ha cambiado");
        return p;
    }

    // ---- respuesta ----

    private static final class Page {
        final int what;
        final List<Hit> hits = new ArrayList<Hit>();
        Hit top;
        int items, odd;
        boolean note;

        Page(int what) { this.what = what; }

        List<Hit> only(int a, int b) {
            List<Hit> l = new ArrayList<Hit>();
            for (Hit h : hits) if (h.kind == a || h.kind == b) l.add(h);
            return l;
        }

        void walk(Object o, String artist, int deep) {
            if (deep > 40) return;
            if (o instanceof JSONArray) { JSONArray a = (JSONArray) o; for (int i = 0; i < a.length(); i++) walk(a.opt(i), artist, deep + 1); return; }
            if (!(o instanceof JSONObject)) return;
            JSONObject j = (JSONObject) o;
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = j.opt(k);
                if (k.equals("messageRenderer")) note = true;
                else if (k.equals("musicResponsiveListItemRenderer") && v instanceof JSONObject) add((JSONObject) v, false, artist);
                else if (k.equals("musicCardShelfRenderer") && v instanceof JSONObject) {
                    JSONObject c = (JSONObject) v;
                    Hit h = add(c, true, "");
                    if (top == null) top = h;
                    // En la tarjeta de un artista sus canciones vienen sin el nombre
                    walk(c.opt("contents"), browse(c, true).startsWith("UC") ? runs(c.optJSONObject("title")) : "", deep + 1);
                } else if (!k.equals("menu") && !k.equals("header")) walk(v, artist, deep + 1);
            }
        }

        private Hit add(JSONObject r, boolean card, String artist) {
            items++;
            try {
                Hit h = hit(r, card, artist);
                if (h != null) hits.add(h);
                return h;
            } catch (RuntimeException e) { odd++; return null; }
        }

        private Hit hit(JSONObject r, boolean card, String artist) {
            Hit h = new Hit();
            JSONObject name = card ? r.optJSONObject("title") : column(r, 0);
            h.title = runs(name);
            Object nav = nav(r, card, name), play = card ? r.opt("buttons") : r.opt("overlay");
            String b = browse(r, card), page = find(nav, "pageType", "", 0);
            if (h.title.length() == 0) { odd++; return null; }
            if (str(r, "musicItemRendererDisplayPolicy").contains("GREY_OUT")) return null;     // no se puede escuchar aquí
            if (b.length() > 0) {
                if (page.endsWith("_ALBUM") || b.startsWith("MPRE")) {
                    h.kind = ALBUM;
                    h.list = find(play, "playlistId", "OLAK5uy_", 0);
                    if (h.list.length() == 0) h.list = find(r.opt("menu"), "playlistId", "OLAK5uy_", 0);
                    if (h.list.length() == 0) h.list = find(play, "playlistId", "", 0);
                } else if (page.endsWith("_PLAYLIST") || b.startsWith("VL")) {
                    h.kind = LIST;
                    h.list = b.startsWith("VL") ? b.substring(2) : find(play, "playlistId", "", 0);
                } else return null;         // artista, perfil, pódcast o episodio
            } else {
                JSONObject d = r.optJSONObject("playlistItemData");
                h.video = d == null ? "" : str(d, "videoId");
                if (h.video.length() == 0) h.video = find(nav, "videoId", "", 0);
                if (h.video.length() == 0) h.video = find(play, "videoId", "", 0);
                String t = find(nav, "musicVideoType", "", 0);
                if (t.length() == 0) t = find(play, "musicVideoType", "", 0);
                if (t.contains("PODCAST")) return null;
                h.kind = t.endsWith("_ATV") || t.length() == 0 && what == SONGS ? SONG : VIDEO;
            }
            h.sub = sub(card ? r.optJSONObject("subtitle") : column(r, 1), h.kind, artist);
            h.thumb = thumb(r.opt("thumbnail"));
            if (h.valid()) return h;
            odd++;
            return null;
        }
    }

    private static Object nav(JSONObject r, boolean card, JSONObject name) {
        Object n = r.opt(card ? "onTap" : "navigationEndpoint");
        if (n instanceof JSONObject) return n;
        JSONArray a = name == null ? null : name.optJSONArray("runs");
        JSONObject x = a == null ? null : a.optJSONObject(0);
        return x == null ? null : x.opt("navigationEndpoint");
    }

    /** Página a la que lleva. VL… lista, MPRE… álbum, UC… artista o perfil, MPSP… pódcast, MPED… episodio. Las canciones no llevan a ninguna. */
    private static String browse(JSONObject r, boolean card) {
        Object n = nav(r, card, card ? r.optJSONObject("title") : column(r, 0));
        JSONObject b = n instanceof JSONObject ? ((JSONObject) n).optJSONObject("browseEndpoint") : null;
        return b == null ? "" : str(b, "browseId");
    }

    private static JSONObject column(JSONObject r, int i) {
        JSONArray a = r.optJSONArray("flexColumns");
        JSONObject c = a == null ? null : a.optJSONObject(i);
        if (c == null) return null;
        for (Iterator<String> it = c.keys(); it.hasNext(); ) {
            JSONObject x = c.optJSONObject(it.next());
            if (x != null && x.optJSONObject("text") != null) return x.optJSONObject("text");
        }
        return null;
    }

    private static String runs(JSONObject t) {
        if (t == null) return "";
        JSONArray a = t.optJSONArray("runs");
        if (a == null) return clean(str(t, "simpleText"));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length(); i++) { JSONObject x = a.optJSONObject(i); if (x != null) b.append(str(x, "text")); }
        return clean(b.toString());
    }

    /** «Canción • Maná • 4:25» queda en «Maná»; «Lista de reproducción • Ana • 50 canciones», en «Lista · Ana · 50 canciones». */
    private static String sub(JSONObject t, int kind, String artist) {
        List<String> l = new ArrayList<String>();
        for (String s : runs(t).split("•")) { s = s.trim(); if (s.length() > 0) l.add(s); }
        String w = l.isEmpty() ? "" : l.get(0).toLowerCase(Locale.ROOT);
        if (kind == LIST ? w.equals("lista de reproducción") || w.equals("lista") || w.equals("playlist")
                : kind != ALBUM && (w.equals("canción") || w.equals("song") || w.equals("vídeo") || w.equals("video"))) l.remove(0);
        if (kind == LIST) l.add(0, "Lista");
        if (kind == SONG && !l.isEmpty() && l.get(l.size() - 1).matches("\\d+(:\\d\\d)+")) l.remove(l.size() - 1);
        if (l.isEmpty() && artist.length() > 0) l.add(artist);
        StringBuilder b = new StringBuilder();
        for (String s : l) b.append(b.length() == 0 ? "" : " · ").append(s);
        return b.toString();
    }

    /** La más pequeña que llegue a unos 120 px. Las de vídeos y algunas listas son apaisadas: hay que recortarlas al pintar. */
    private static String thumb(Object o) {
        JSONArray a = thumbs(o, 0);
        String best = "";
        int size = 0;
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject t = a.optJSONObject(i);
            if (t == null) continue;
            String u = str(t, "url");
            if (u.startsWith("//")) u = "https:" + u;
            int s = Math.min(t.optInt("width"), t.optInt("height"));
            if (u.startsWith("https://") && (best.length() == 0 || (size < 110 ? s > size : s >= 110 && s < size))) { best = u; size = s; }
        }
        return best;
    }

    private static JSONArray thumbs(Object o, int deep) {
        if (!(o instanceof JSONObject) || deep > 6) return null;
        JSONObject j = (JSONObject) o;
        JSONArray a = j.optJSONArray("thumbnails");
        for (Iterator<String> it = j.keys(); a == null && it.hasNext(); ) a = thumbs(j.opt(it.next()), deep + 1);
        return a;
    }

    /** Primer texto con esa clave, a cualquier profundidad, que empiece así. */
    private static String find(Object o, String key, String start, int deep) {
        if (deep > 20) return "";
        String s = "";
        if (o instanceof JSONArray) { JSONArray a = (JSONArray) o; for (int i = 0; i < a.length() && s.length() == 0; i++) s = find(a.opt(i), key, start, deep + 1); }
        if (!(o instanceof JSONObject)) return s;
        JSONObject j = (JSONObject) o;
        s = str(j, key);
        if (!s.startsWith(start)) s = "";
        for (Iterator<String> it = j.keys(); s.length() == 0 && it.hasNext(); ) s = find(j.opt(it.next()), key, start, deep + 1);
        return s;
    }

    private static List<Hit> part(List<Hit> l, int from, int to) { return from >= l.size() ? new ArrayList<Hit>() : l.subList(from, Math.min(to, l.size())); }

    private static List<Hit> mix(List<Hit> l, int max) {
        List<Hit> r = new ArrayList<Hit>();
        Set<String> had = new HashSet<String>();
        for (Hit h : l) if (r.size() < max && had.add(h.video + "/" + h.list)) r.add(h);
        return r;
    }

    private static String str(JSONObject j, String k) { Object v = j.opt(k); return v instanceof String ? (String) v : ""; }

    private static String clean(String s) { return s.replace('\u00a0', ' ').replace('\n', ' ').trim(); }

    private static boolean id(String s) {
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_')) return false; }
        return s.length() > 1 && s.length() < 100;
    }
}
