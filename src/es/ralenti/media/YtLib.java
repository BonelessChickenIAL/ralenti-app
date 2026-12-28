package es.ralenti.media;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaDescription;
import android.media.browse.MediaBrowser;

import java.util.ArrayList;
import java.util.List;

import es.ralenti.App;

/**
 * Las listas de la biblioteca de quien conduce, pedidas a YouTube Music como haría Android Auto.
 * Solo contesta con Morphe 2.4.0 o posterior y su parche "Android Auto third-party apps". Si no, lista vacía y sin ruido.
 */
public final class YtLib {
    public static final class Item { public String title = "", sub = "", link = "", art = ""; }

    /** Se llama una sola vez, en el hilo de la pantalla. */
    public interface Out { void lists(List<Item> l); }

    private static final String LISTS = "morphe-aa-library://collection/PLAYLISTS";

    private final Context c;
    private MediaBrowser b;
    private Out out;

    public YtLib(Context c) { this.c = c; }

    public void load(String pkg, Out o) {
        cancel();
        out = o;
        App.ui.postDelayed(late, 12000);
        ComponentName s = YtPlay.service(c, pkg);
        if (s == null) { end(new ArrayList<Item>()); return; }
        final MediaBrowser[] me = new MediaBrowser[1];
        try {
            me[0] = b = new MediaBrowser(c, s, new MediaBrowser.ConnectionCallback() {
                @Override public void onConnected() { if (me[0] == b) ask(); }
                @Override public void onConnectionFailed() { if (me[0] == b) end(new ArrayList<Item>()); }
            }, null);
            b.connect();
        } catch (RuntimeException e) { end(new ArrayList<Item>()); }
    }

    public void cancel() {
        out = null;
        App.ui.removeCallbacks(late);
        MediaBrowser x = b;
        b = null;
        if (x != null) try { x.disconnect(); } catch (RuntimeException e) { /* ya estaba suelto */ }
    }

    private final Runnable late = new Runnable() { public void run() { end(new ArrayList<Item>()); } };

    private void ask() {
        final MediaBrowser me = b;
        try {
            me.subscribe(LISTS, new MediaBrowser.SubscriptionCallback() {
                @Override public void onChildrenLoaded(String id, List<MediaBrowser.MediaItem> l) { if (me == b) end(read(l)); }
                @Override public void onError(String id) { if (me == b) end(new ArrayList<Item>()); }
            });
        } catch (RuntimeException e) { end(new ArrayList<Item>()); }
    }

    private static List<Item> read(List<MediaBrowser.MediaItem> l) {
        List<Item> r = new ArrayList<Item>();
        if (l != null) for (MediaBrowser.MediaItem m : l) {
            MediaDescription d = m.getDescription();
            String u = m.getMediaId() == null ? null : YtPlay.link(m.getMediaId());
            if (u == null || d.getTitle() == null) continue;
            Item i = new Item();
            i.title = d.getTitle().toString();
            i.sub = d.getSubtitle() == null ? "" : d.getSubtitle().toString();
            i.art = d.getIconUri() == null ? "" : d.getIconUri().toString();
            i.link = u;
            r.add(i);
        }
        return r;
    }

    private void end(List<Item> l) {
        Out o = out;
        cancel();
        if (o != null) o.lists(l);
    }
}
