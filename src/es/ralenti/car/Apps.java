package es.ralenti.car;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Apps instaladas y reconocimiento de las propias de la pantalla (radio, Bluetooth, Android Auto). */
public final class Apps {
    public static final class Item {
        public String label, pkg, cls;
        public boolean system;
        public Bitmap icon;
        public String id() { return pkg + "/" + cls; }
    }

    public static final String SPOTIFY = "com.spotify.music", YTM = "com.google.android.apps.youtube.music";

    private Apps() {}

    public static List<Item> all(Context c) {
        PackageManager pm = c.getPackageManager();
        List<Item> out = new ArrayList<Item>();
        int size = 128;
        // Junsun y parecidos esconden Radio, Bluetooth y demás en una categoría propia: MYLAUNCHER.
        List<ResolveInfo> found = new ArrayList<ResolveInfo>(pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0));
        found.addAll(pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.MYLAUNCHER"), 0));
        Set<String> seen = new HashSet<String>();
        for (ResolveInfo r : found) {
            if (r.activityInfo == null || r.activityInfo.packageName.equals(c.getPackageName())) continue;
            if (!seen.add(r.activityInfo.packageName + "/" + r.activityInfo.name)) continue;
            Item a = new Item();
            a.pkg = r.activityInfo.packageName;
            a.cls = r.activityInfo.name;
            try { a.label = String.valueOf(r.loadLabel(pm)).trim(); } catch (RuntimeException e) { a.label = a.pkg; }
            a.system = (r.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            try { a.icon = bitmap(r.loadIcon(pm), size); } catch (RuntimeException e) { a.icon = null; }
            catch (OutOfMemoryError e) { a.icon = null; }
            out.add(a);
        }
        final Collator col = Collator.getInstance(new Locale("es"));
        Collections.sort(out, new Comparator<Item>() { public int compare(Item a, Item b) { return col.compare(a.label, b.label); } });
        return out;
    }

    public static Bitmap bitmap(Drawable d, int size) {
        if (d == null) return null;
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, size, size);
        d.draw(new Canvas(b));
        return b;
    }

    public static Bitmap icon(Context c, String pkg) {
        try { return bitmap(c.getPackageManager().getApplicationIcon(pkg), 72); }
        catch (PackageManager.NameNotFoundException e) { return null; }
        catch (RuntimeException e) { return null; }
    }

    public static String label(Context c, String pkg) {
        PackageManager pm = c.getPackageManager();
        try { return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))); }
        catch (PackageManager.NameNotFoundException e) { return pkg; }
    }

    public static boolean installed(Context c, String pkg) {
        try { c.getPackageManager().getPackageInfo(pkg, 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    /** El YouTube Music que haya: si hay uno modificado (Morphe, ReVanced...), ese; si no, el oficial. */
    public static String ytm(Context c) {
        for (String p : players(c)) if (!p.equals(YTM) && p.endsWith("youtube.music")) return p;
        return YTM;
    }

    public static boolean isYtm(String pkg) { return pkg != null && pkg.endsWith("youtube.music"); }

    /** Apps de música y pódcast: las que ofrecen el servicio que usa Android Auto. */
    public static List<String> players(Context c) {
        Set<String> seen = new HashSet<String>();
        List<String> out = new ArrayList<String>();
        for (String p : new String[]{SPOTIFY, YTM}) if (installed(c, p)) { seen.add(p); out.add(p); }
        for (ResolveInfo r : c.getPackageManager().queryIntentServices(new Intent("android.media.browse.MediaBrowserService"), 0)) {
            String p = r.serviceInfo.packageName;
            if (p.equals(c.getPackageName()) || p.contains("bluetooth") || !seen.add(p)) continue;
            if (c.getPackageManager().getLaunchIntentForPackage(p) != null) out.add(p);
        }
        return out;
    }

    public static final int RADIO = 0, BLUETOOTH = 1, AUTO = 2;

    /** Las marcas chinas llaman a sus apps de mil maneras: se puntúan nombre, paquete y clase. */
    public static Item guess(List<Item> all, int what) {
        Item best = null;
        int bs = 0;
        for (Item a : all) {
            String l = a.label.toLowerCase(Locale.ROOT), k = (a.pkg + "/" + a.cls).toLowerCase(Locale.ROOT);
            int s = 0;
            if (what == RADIO) {
                if (l.equals("radio") || l.equals("fm") || l.equals("радио") || l.equals("收音机") || l.equals("fm radio") || l.equals("radio fm")) s += 6;
                else if (l.contains("radio")) s += 2;
                if (k.contains("radio")) s += 3;
                if (k.contains("fmradio") || k.contains(".fm")) s += 1;
                if (!a.system) s -= 4;
            } else if (what == BLUETOOTH) {
                if (l.equals("bluetooth") || l.equals("bt") || l.equals("蓝牙")) s += 6;
                else if (l.contains("bluetooth") || l.contains("teléfono bt")) s += 3;
                if (k.contains("bluetooth") || k.contains(".bt")) s += 3;
                if (!a.system) s -= 4;
            } else {
                String[] ks = {"zlink", "tlink", "carlink", "carletter", "autokit", "headunit", "carbit", "carplay", "gb.xxy.hr", "easyconn"};
                for (String q : ks) if (k.contains(q)) { s += 5; break; }
                if (l.contains("android auto") || l.equals("auto") || l.contains("zlink") || l.contains("tlink")) s += 4;
                if (l.contains("carplay")) s += 1;
                if (k.contains("projection.gearhead")) s = 0;
            }
            if (s > bs) { bs = s; best = a; }
        }
        return bs >= 3 ? best : null;
    }

    /** Si la app no aparece en ninguna lista, se prueba con el nombre conocido de estos equipos. */
    public static String fallback(Context c, int what) {
        String id = what == RADIO ? "com.ts.MainUI/com.ts.main.radio.RadioMainActivity" : what == BLUETOOTH ? "com.ts.MainUI/com.ts.bt.BtMusicActivity" : null;
        return id != null && CarBox.hasScreen(c, id) ? id : null;
    }

    public static boolean open(Context c, String id) {
        int i = id.indexOf('/');
        Intent n;
        if (i > 0) n = new Intent(Intent.ACTION_MAIN).setComponent(new ComponentName(id.substring(0, i), id.substring(i + 1)));
        else n = c.getPackageManager().getLaunchIntentForPackage(id);
        return n != null && start(c, n);
    }

    public static boolean start(Context c, Intent n) {
        n.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try { c.startActivity(n); return true; }
        catch (RuntimeException e) { return false; }        // no existe o no se deja abrir
    }
}
