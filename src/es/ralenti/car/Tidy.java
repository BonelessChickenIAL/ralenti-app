package es.ralenti.car;

import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Qué hay instalado y qué sobra. Solo mira y aconseja: quitar algo lo decide la persona en el aviso de Android. */
public final class Tidy {
    public static final int DROP = 0, YOURS = 1, KEEP = 2;
    private static final long DAY = 86400000L;

    public static final class App {
        public String pkg, label, why = "";
        public int kind = YOURS;
        public boolean boot;
        public long size;
        public Bitmap icon;
    }

    public static final class Report {
        public final List<App> apps = new ArrayList<App>();
        public int factory, boots;
        public long free, total;
        public boolean usage;               // se sabe cuándo se usó cada una
        public int heat = -1;               // grados del procesador, o -1 si la pantalla no lo dice
    }

    private Tidy() {}

    /** Tarda: fuera del hilo de la pantalla. need: apps que Ralentí usa, con el motivo. */
    public static Report scan(Context c, Map<String, String> need, boolean home) {
        Report r = new Report();
        PackageManager pm = c.getPackageManager();
        try {
            StatFs f = new StatFs(Environment.getDataDirectory().getPath());
            r.free = f.getAvailableBytes();
            r.total = f.getTotalBytes();
        } catch (RuntimeException e) { /* no lo dice */ }
        r.heat = heat();
        Set<String> boots = new HashSet<String>(), homes = new HashSet<String>(), keys = new HashSet<String>();
        try { for (ResolveInfo i : pm.queryBroadcastReceivers(new Intent(Intent.ACTION_BOOT_COMPLETED), 0)) if (i.activityInfo != null) boots.add(i.activityInfo.packageName); } catch (RuntimeException e) { /* sin datos */ }
        try { for (ResolveInfo i : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)) if (i.activityInfo != null) homes.add(i.activityInfo.packageName); } catch (RuntimeException e) { /* sin datos */ }
        try { for (InputMethodInfo i : ((InputMethodManager) c.getSystemService(Context.INPUT_METHOD_SERVICE)).getEnabledInputMethodList()) keys.add(i.getPackageName()); } catch (RuntimeException e) { /* sin datos */ }
        Map<String, Long> used = used(c);
        r.usage = !used.isEmpty();
        long now = System.currentTimeMillis();
        String ytm = Apps.ytm(c);
        List<ApplicationInfo> all;
        try { all = pm.getInstalledApplications(0); } catch (RuntimeException e) { return r; }
        for (ApplicationInfo i : all) {
            if (i.packageName.equals(c.getPackageName())) continue;
            // Cámara, radio, volante o canbus pueden colgar de cualquiera de las de fábrica: ni se enseñan.
            if ((i.flags & ApplicationInfo.FLAG_SYSTEM) != 0) { r.factory++; continue; }
            App a = new App();
            a.pkg = i.packageName;
            a.label = String.valueOf(pm.getApplicationLabel(i)).trim();
            a.boot = boots.contains(a.pkg);
            if (a.boot) r.boots++;
            a.size = size(i);
            a.icon = Apps.icon(c, a.pkg);
            judge(a, i, need, homes, keys, home, ytm, used, now, pm);
            r.apps.add(a);
        }
        final Collator col = Collator.getInstance(new Locale("es"));
        Collections.sort(r.apps, new Comparator<App>() { public int compare(App a, App b) {
            if (a.kind != b.kind) return a.kind - b.kind;
            if (a.boot != b.boot) return a.boot ? -1 : 1;
            return a.size == b.size ? col.compare(a.label, b.label) : a.size > b.size ? -1 : 1;
        } });
        return r;
    }

    private static void judge(App a, ApplicationInfo i, Map<String, String> need, Set<String> homes, Set<String> keys, boolean home, String ytm, Map<String, Long> used, long now, PackageManager pm) {
        String k = a.pkg.toLowerCase(Locale.ROOT), l = a.label.toLowerCase(Locale.ROOT);
        String why = need.get(a.pkg);
        if (why != null) { keep(a, why); return; }
        if (k.contains("microg") || k.endsWith("android.gms") || l.contains("microg") || k.startsWith("com.google.android.gsf")) { keep(a, "YouTube Music la necesita para tu cuenta"); return; }
        if (keys.contains(a.pkg)) { keep(a, "Es un teclado que está activado"); return; }
        if (has(k, "zlink", "tlink", "carlink", "autokit", "carplay", "easyconn", "canbus", "com.syu.", "com.ts.", "com.hcn.", "com.nwd.", "webview", "tts")) { keep(a, "Puede ser parte de la pantalla o del móvil en el coche"); return; }
        if (homes.contains(a.pkg)) {
            if (home) drop(a, "Otra pantalla de inicio. Ya usas Ralentí"); else keep(a, "Puede ser tu pantalla de inicio");
            return;
        }
        if (a.pkg.equals(Apps.YTM) && !ytm.equals(Apps.YTM)) { drop(a, "Repetida: ya tienes otro YouTube Music"); return; }
        if (has(k, "cleanmaster", "booster", "cleaner", "speedup", "antivirus", "junkclean", "taskkiller", "batterysaver") || has(l, "booster", "cleaner", "limpiador", "antivirus", "acelerador")) { drop(a, "Las que limpian o aceleran suelen gastar más"); return; }
        if ((i.flags & ApplicationInfo.FLAG_IS_GAME) != 0 || game(i)) { drop(a, "Es un juego"); return; }
        if (!used.isEmpty()) {
            Long t = used.get(a.pkg);
            long in = now;
            try { PackageInfo p = pm.getPackageInfo(a.pkg, 0); in = p.firstInstallTime; } catch (PackageManager.NameNotFoundException e) { /* recién quitada */ }
            // El reloj de estas pantallas salta de año al quedarse sin corriente: una fecha rara no cuenta.
            if (t != null && now - t > 60 * DAY && now - t < 400 * DAY) { drop(a, "Sin abrir desde hace " + (now - t) / DAY + " días"); return; }
            if (t == null && now - in > 60 * DAY) a.why = "No consta que la hayas abierto";
        }
    }

    /** category existe desde Android 8. */
    private static boolean game(ApplicationInfo i) {
        if (Build.VERSION.SDK_INT < 26) return false;
        try { return ApplicationInfo.class.getField("category").getInt(i) == 0; } catch (Exception e) { return false; }
    }

    private static void keep(App a, String why) { a.kind = KEEP; a.why = why; }
    private static void drop(App a, String why) { a.kind = DROP; a.why = why; }
    private static boolean has(String s, String... l) { for (String q : l) if (s.contains(q)) return true; return false; }

    private static long size(ApplicationInfo i) {
        long n = i.sourceDir == null ? 0 : new File(i.sourceDir).length();
        if (i.splitSourceDirs != null) for (String s : i.splitSourceDirs) n += new File(s).length();
        return n;
    }

    /** Vacío si no se ha dado el permiso, que es opcional. */
    private static Map<String, Long> used(Context c) {
        Map<String, Long> m = new HashMap<String, Long>();
        try {
            long now = System.currentTimeMillis();
            List<UsageStats> l = ((UsageStatsManager) c.getSystemService("usagestats")).queryUsageStats(UsageStatsManager.INTERVAL_YEARLY, now - 365 * DAY, now);
            if (l != null) for (UsageStats s : l) {
                Long old = m.get(s.getPackageName());
                if (s.getLastTimeUsed() > DAY * 365 && (old == null || old < s.getLastTimeUsed())) m.put(s.getPackageName(), s.getLastTimeUsed());
            }
        } catch (RuntimeException e) { m.clear(); }
        return m;
    }

    /** Muchos equipos no dejan leerlo; entonces no se dice nada. */
    private static int heat() {
        int max = -1;
        for (int i = 0; i < 12; i++) {
            String t = line("/sys/class/thermal/thermal_zone" + i + "/type"), v = line("/sys/class/thermal/thermal_zone" + i + "/temp");
            if (!has(t.toLowerCase(Locale.ROOT), "cpu", "soc", "ap")) continue;
            try {
                int n = Integer.parseInt(v);
                if (n > 1000) n /= 1000;
                if (n >= 15 && n <= 120) max = Math.max(max, n);
            } catch (NumberFormatException e) { /* no es un número */ }
        }
        return max;
    }

    private static String line(String f) {
        try {
            BufferedReader b = new BufferedReader(new FileReader(f));
            try { String s = b.readLine(); return s == null ? "" : s.trim(); } finally { b.close(); }
        } catch (IOException e) { return ""; } catch (RuntimeException e) { return ""; }
    }

    public static String bytes(long n) { return n >= 1000000000L ? String.format(new Locale("es"), "%.1f GB", n / 1e9) : Math.max(1, n / 1000000) + " MB"; }
}
