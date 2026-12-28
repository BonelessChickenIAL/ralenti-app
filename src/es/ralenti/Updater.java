package es.ralenti;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.zip.GZIPInputStream;

/**
 * Actualizar con un toque: mira version.json en GitHub, baja el APK, lo comprueba y se lo da a Android.
 * Una app normal no puede instalarse sin que la persona diga que sí: el último toque es en el aviso del sistema.
 * Todo lo público se llama desde el hilo de la pantalla.
 */
public final class Updater {
    public interface Listener {
        void onUpdate();
        /** ¿Se puede sacar ahora el aviso de instalar? */
        boolean free();
    }

    public static final int IDLE = 0, CHECKING = 1, LATEST = 2, AVAILABLE = 3, DOWNLOADING = 4, CONFIRM = 5, INSTALLING = 6, FAILED = 7, NEEDS_PERMISSION = 8;

    /** version.json y los APK. Cada versión tiene su propio archivo, que no cambia nunca: no se puede mezclar una con otra. */
    static final String BASE = "https://raw.githubusercontent.com/" + Http.REPO + "/main/";

    private static final int NOTE = 2;
    private static final long EVERY = 6 * 3600, MB = 1024 * 1024;

    public int state;
    public int percent;
    public String version = "", notes = "", why = "";

    private static Updater live;            // a quien avisar cuando conteste Android
    private final Context c;
    private final Prefs p;
    private final Listener out;
    private News news;
    private volatile int run;               // lo que llegue de un encargo anterior no cuenta
    private volatile long nextLook;
    private int misses;                     // cada fallo seguido espera el doble: 1 min, 2, 4… hasta una hora
    private boolean asked;
    private Intent ask;                     // el aviso «¿Quieres instalar?» de Android
    private volatile int session = -1;

    /** Lo publicado en GitHub. */
    private static final class News {
        final int code, minSdk;
        final long size;
        final String name, sha, path, notes;

        News(String s) throws IOException {
            try {
                JSONObject j = new JSONObject(s);
                code = j.getInt("code");
                name = j.getString("name");
                sha = j.getString("sha256");
                size = j.getLong("size");
                minSdk = j.getInt("minSdk");
                path = j.getString("apk");
                String n = j.optString("notes", "").trim();
                notes = n.length() > 400 ? n.substring(0, 400) : n;
            } catch (JSONException e) { throw new IOException("version.json raro"); }
            if (code < 1 || name.length() == 0 || name.length() > 20 || !sha.matches("[0-9a-f]{64}") || size < 1 || size > 60 * MB || !path.matches("descargas/[A-Za-z0-9._-]{1,80}\\.apk"))
                throw new IOException("version.json raro");
        }
    }

    /** No se puede seguir, y repetir no lo arregla. El texto es para la persona. */
    private static final class Stop extends Exception { Stop(String s) { super(s); } }

    public Updater(Context c, Prefs p, Listener out) {
        this.c = c;
        this.p = p;
        this.out = out;
        live = this;
        try {
            News n = new News(p.s("updNews", ""));
            if (fresh(n)) { put(n); state = AVAILABLE; }
            else if (n.code == code(c) && recent()) { put(n); state = LATEST; }
        } catch (IOException e) { /* aún no se ha mirado nunca */ }
    }

    public String installed() {
        try { return String.valueOf(c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName); }
        catch (PackageManager.NameNotFoundException e) { return ""; }
    }

    /** Lo que se pone debajo del botón. */
    String text() {
        if (why.length() > 0) return why;
        if (state == CHECKING) return "Mirando si hay una versión nueva…";
        if (state == LATEST) return "Al día: tienes la " + installed();
        if (state == DOWNLOADING) return "Bajando la " + version + " · " + percent + " %";
        if (state == CONFIRM) return "Toca Instalar en el aviso de Android";
        if (state == INSTALLING) return "Instalando la " + version + ". Se cierra y se abre sola";
        if (state == AVAILABLE) return notes.length() > 0 ? notes : "Tienes la " + installed();
        return "Tienes la " + installed();
    }

    private static int code(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; }
        catch (PackageManager.NameNotFoundException e) { return Integer.MAX_VALUE; }
    }

    private boolean fresh(News n) { return n.code > code(c) && n.minSdk <= Build.VERSION.SDK_INT; }

    /** ¿Se ha mirado hace poco? El reloj del coche puede saltar, por eso el valor absoluto. */
    private boolean recent() { return System.currentTimeMillis() > 1798416000000L && Math.abs(System.currentTimeMillis() / 1000 - p.i("updAt", 0)) < EVERY; }

    private void put(News n) { news = n; version = n.name; notes = n.notes; }

    private void set(int s, String w) { state = s; why = w; out.onUpdate(); }

    // ---- mirar ----
    public void look() {
        if (busy() || state == NEEDS_PERMISSION || SystemClock.elapsedRealtime() < nextLook || recent()) return;
        nextLook = SystemClock.elapsedRealtime() + 600000;
        final int r = ++run;
        App.io.execute(new Runnable() {
            public void run() {
                if (r != run) return;
                clean();
                String was = Http.trouble;
                final News n;
                try { n = fetch(); } catch (IOException e) { Http.trouble = was; nextLook = SystemClock.elapsedRealtime() + (60000L << Math.min(6, misses++)); return; }
                App.ui.post(new Runnable() { public void run() { if (r == run) found(n); } });
            }
        });
    }

    private boolean busy() { return state == CHECKING || state == DOWNLOADING || state == CONFIRM || state == INSTALLING; }

    private static News fetch() throws IOException { return new News(Http.text(BASE + "version.json", 12000)); }

    /** Apunta lo que hay en GitHub. Verdadero si es más nuevo que lo instalado. */
    private boolean found(News n) {
        misses = 0;
        put(n);
        p.set("updAt", (int) (System.currentTimeMillis() / 1000));
        try {
            p.set("updNews", new JSONObject().put("code", n.code).put("name", n.name).put("sha256", n.sha).put("size", n.size).put("minSdk", n.minSdk).put("apk", n.path).put("notes", n.notes).toString());
        } catch (JSONException e) { /* no puede pasar */ }
        boolean f = fresh(n);
        set(f ? AVAILABLE : LATEST, "");
        return f;
    }

    // ---- el botón ----
    public void start() {
        if (state == CONFIRM && ask != null) { open(ask); return; }        // el aviso se quedó detrás
        if (busy()) return;
        final int r = ++run;
        percent = 0;
        set(CHECKING, "");
        App.io.execute(new Runnable() {
            public void run() {
                try {
                    final News n = fetch();
                    App.ui.post(new Runnable() { public void run() { if (r == run) checked(n); } });
                } catch (IOException e) { fail(r, net(e)); }
            }
        });
    }

    private static String net(IOException e) {
        String s = String.valueOf(e.getMessage());
        if (Http.unreachable(e)) return "Sin internet. Conéctalo y toca otra vez.";
        if (s.startsWith("HTTP 404")) return "Se está publicando ahora mismo. Prueba en unos minutos.";
        if (s.startsWith("version.json")) return "Lo que ha llegado no se entiende. Mira si hay que entrar en la wifi, o prueba en unos minutos.";
        return "La conexión se ha cortado. Toca otra vez.";
    }

    private void checked(News n) {
        if (n.code > code(c) && n.minSdk > Build.VERSION.SDK_INT) { put(n); set(FAILED, "La " + n.name + " necesita un Android más nuevo que el de esta pantalla."); return; }
        if (!found(n)) return;
        if (!allowed() && permission()) return;
        p.set("updAsk", "");
        download(n);
    }

    private void fail(final int r, final String w) {
        App.ui.post(new Runnable() { public void run() { if (r == run) set(FAILED, w); } });
    }

    // ---- permiso para instalar ----
    private boolean allowed() {
        try {
            if (Build.VERSION.SDK_INT >= 26) return (Boolean) PackageManager.class.getMethod("canRequestPackageInstalls").invoke(c.getPackageManager());
            return Settings.Secure.getInt(c.getContentResolver(), "install_non_market_apps", 0) == 1;
        } catch (Exception e) { return true; }      // no se sabe: que lo diga Android
    }

    /** Abre la pantalla exacta del permiso. Falso si no la hay: entonces lo explica el propio instalador. */
    private boolean permission() {
        boolean one = Build.VERSION.SDK_INT >= 26;
        if (!one && asked) return false;            // hay aparatos que dicen que no aunque sea que sí
        asked = true;
        // En Android 11 dar este permiso cierra la app: hay que acordarse de seguir.
        p.keep("updAsk", String.valueOf(System.currentTimeMillis()));
        set(NEEDS_PERMISSION, one ? "Activa el permiso para Ralentí y vuelve atrás. Solo una vez." : "Activa «Orígenes desconocidos» y vuelve atrás. Solo una vez.");
        return one ? open(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES", Uri.parse("package:" + c.getPackageName()))) || open(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES"))
                : open(new Intent(Settings.ACTION_SECURITY_SETTINGS));
    }

    private boolean open(Intent i) {
        try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true; } catch (RuntimeException e) { return false; }
    }

    private static boolean near(String t, long ms) {
        try { return Math.abs(System.currentTimeMillis() - Long.parseLong(t)) < ms; } catch (NumberFormatException e) { return false; }
    }

    public void resume() {
        NotificationManager m = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (m != null) m.cancel(NOTE);
        if (state == NEEDS_PERMISSION || !busy() && near(p.s("updAsk", ""), 600000)) {
            if (allowed()) { p.set("updAsk", ""); if (out.free()) start(); else set(AVAILABLE, WAIT.replace("Ya está bajada. ", "")); }
            else if (state == NEEDS_PERMISSION) set(NEEDS_PERMISSION, "Falta el permiso para instalar. Toca para darlo.");
        } else if (state == CONFIRM) {
            // El aviso se ha cerrado. Si ha dicho que no, Android lo cuenta enseguida; si ha dicho que sí, está instalando.
            ask = null;
            set(INSTALLING, "");
            watch(40000);
        }
    }

    // ---- bajar y comprobar ----
    private File dir() { return new File(c.getCacheDir(), "actualizar"); }

    /** Borra descargas a medias o de versiones que ya no hacen falta. */
    private void clean() {
        News n = news;
        File[] l = dir().listFiles();
        if (l != null) for (File f : l) if (n == null || !fresh(n) || !f.getName().equals(n.sha + ".apk")) f.delete();
    }

    private void download(final News n) {
        final int r = run;
        set(DOWNLOADING, "");
        App.io.execute(new Runnable() {
            public void run() {
                try {
                    clean();
                    File f = new File(dir(), n.sha + ".apk");
                    // Sitio para la descarga, la copia de Android y lo que compila al instalar.
                    long need = n.size * 4 + 20 * MB;
                    if (c.getCacheDir().getUsableSpace() < need) throw new Stop("Queda poco sitio: hacen falta " + (need / MB + 1) + " MB libres.");
                    for (int i = 1; !(f.length() == n.size && hash(f).equals(n.sha)); i++) {
                        try { pull(r, n, f); } catch (IOException e) {
                            if (i == 3 || String.valueOf(e.getMessage()).startsWith("HTTP 4")) throw e;
                            Thread.sleep(700 * i);
                        }
                    }
                    try { check(f, n); } catch (Stop e) { f.delete(); throw e; }
                    if (!out.free()) { later(r); return; }
                    App.ui.post(new Runnable() { public void run() { if (r == run) set(INSTALLING, ""); } });
                    try { install(n, f); } catch (IOException e) { throw new Stop("No se ha podido preparar la instalación. Mira si queda sitio."); }
                    App.ui.post(new Runnable() { public void run() { if (r == run && state == INSTALLING) watch(90000); } });
                } catch (Stop e) { fail(r, e.getMessage()); }
                catch (IOException e) { fail(r, net(e)); }
                catch (InterruptedException e) { fail(r, "Toca otra vez."); }
                catch (RuntimeException e) { fail(r, "Android no ha dejado instalar: " + e.getMessage()); }
            }
        });
    }

    private static final String WAIT = "Ya está bajada. Toca aquí al terminar la ruta";

    private void later(final int r) { App.ui.post(new Runnable() { public void run() { if (r == run) set(AVAILABLE, WAIT); } }); }

    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static String hex(MessageDigest d) {
        StringBuilder s = new StringBuilder();
        for (byte b : d.digest()) s.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
        return s.toString();
    }

    private static String hash(File f) throws IOException {
        MessageDigest d = sha();
        InputStream in = new FileInputStream(f);
        try {
            byte[] b = new byte[16384];
            int k;
            while ((k = in.read(b)) > 0) d.update(b, 0, k);
        } finally { in.close(); }
        return hex(d);
    }

    /** Baja a un archivo aparte y solo le pone su nombre cuando está entero y en el disco: la corriente se puede ir a mitad. */
    private void pull(final int r, final News n, File f) throws IOException, Stop {
        File t = new File(dir(), n.sha + ".part");
        dir().mkdirs();
        long end = SystemClock.elapsedRealtime() + 600000, got = 0;
        MessageDigest d = sha();
        Http.Reply a = Http.ask(BASE + n.path, 15000, "");
        try {
            if (a.code != 200) throw new IOException("HTTP " + a.code);
            InputStream in = new BufferedInputStream(a.in, 16384);
            in.mark(4);
            boolean zip = in.read() == 0x1f && in.read() == 0x8b;       // Http pide gzip y no lo deshace
            in.reset();
            if (zip) in = new GZIPInputStream(in);
            FileOutputStream o = new FileOutputStream(t);
            try {
                byte[] b = new byte[16384];
                int k, last = -1;
                while ((k = in.read(b)) > 0) {
                    got += k;
                    if (got > n.size) break;
                    o.write(b, 0, k);
                    d.update(b, 0, k);
                    final int q = (int) (got * 100 / n.size);
                    if (q != last) {
                        last = q;
                        App.ui.post(new Runnable() { public void run() { if (r == run && state == DOWNLOADING) { percent = q; out.onUpdate(); } } });
                    }
                    if (SystemClock.elapsedRealtime() > end) throw new IOException("demasiado lento");
                }
                o.getFD().sync();
            } finally { o.close(); }
            if (got < n.size) throw new IOException("descarga cortada");
            if (got > n.size || !hex(d).equals(n.sha)) throw new Stop("La descarga no coincide con lo publicado. No se ha instalado nada; prueba en unos minutos.");
            if (!t.renameTo(f)) throw new IOException("no se puede guardar");
        } finally { a.close(); t.delete(); }
    }

    /** Lo mismo que mirará Android, pero antes de molestar a nadie. */
    private void check(File f, News n) throws Stop {
        PackageManager m = c.getPackageManager();
        PackageInfo a = m.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES), b;
        try { b = m.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES); } catch (PackageManager.NameNotFoundException e) { b = null; }
        if (a == null || b == null || !c.getPackageName().equals(a.packageName)) throw new Stop("Lo publicado no es Ralentí. No se ha instalado nada.");
        if (a.versionCode != n.code || a.versionCode <= b.versionCode) throw new Stop("Lo publicado no es más nuevo que lo que tienes. No se ha instalado nada.");
        if (a.signatures == null || a.signatures.length == 0 || b.signatures == null || !new HashSet<Signature>(Arrays.asList(a.signatures)).equals(new HashSet<Signature>(Arrays.asList(b.signatures))))
            throw new Stop("Lo publicado no lleva la firma de tu Ralentí. No se ha instalado nada.");
    }

    // ---- instalar ----
    private void install(News n, File f) throws IOException {
        PackageInstaller q = c.getPackageManager().getPackageInstaller();
        session = 0;            // lo que Android cuente de las viejas ya no interesa
        for (PackageInstaller.SessionInfo s : q.getMySessions()) drop(q, s.getSessionId());
        PackageInstaller.SessionParams w = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        w.setAppPackageName(c.getPackageName());
        w.setSize(n.size);
        if (Build.VERSION.SDK_INT >= 31) try {      // sin preguntar, donde Android lo consienta; si no, pregunta igual
            PackageInstaller.SessionParams.class.getMethod("setRequireUserAction", int.class).invoke(w, 2);
        } catch (Exception e) { /* preguntará */ }
        int id = q.createSession(w);
        session = id;
        boolean ok = false;
        try {
            PackageInstaller.Session s = q.openSession(id);
            try {
                OutputStream o = s.openWrite("ralenti", 0, n.size);
                try {
                    InputStream in = new FileInputStream(f);
                    try {
                        byte[] b = new byte[16384];
                        int k;
                        while ((k = in.read(b)) > 0) o.write(b, 0, k);
                    } finally { in.close(); }
                    s.fsync(o);
                } finally { o.close(); }
                // Se escribe ya: Android cerrará la app en cuanto instale. Con esto llegan también al disco los ajustes pendientes.
                p.keep("updGo", n.code + " " + System.currentTimeMillis());
                Intent i = new Intent(c, Done.class);
                s.commit(PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? 0x02000000 : 0)).getIntentSender());
                ok = true;
            } finally { s.close(); }
        } finally { if (!ok) drop(q, id); }
    }

    private static void drop(PackageInstaller q, int id) {
        try { q.abandonSession(id); } catch (RuntimeException e) { /* ya no existe */ }
    }

    /** Si Android no dice nada en un rato, se puede volver a tocar. Soltar una sesión que ya se está instalando no la para. */
    private void watch(long ms) {
        App.ui.removeCallbacks(late);
        App.ui.postDelayed(late, ms);
    }

    private final Runnable late = new Runnable() {
        public void run() {
            if (state != INSTALLING) return;
            drop(c.getPackageManager().getPackageInstaller(), session);
            set(AVAILABLE, "No se ha instalado. Toca otra vez.");
        }
    };

    /** Lo que va contando Android de la instalación. */
    public static final class Done extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (live != null) live.status(s, i);
            else if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) try {
                Intent q = i.getParcelableExtra(Intent.EXTRA_INTENT);
                c.startActivity(q.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (RuntimeException e) { /* se repite con el botón */ }
        }
    }

    private void status(int s, Intent i) {
        int id = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        if (session >= 0 && id != session) return;       // de un intento anterior
        if (s == PackageInstaller.STATUS_SUCCESS) return;           // Android cierra la app; sigue BootReceiver
        App.ui.removeCallbacks(late);
        if (s == PackageInstaller.STATUS_PENDING_USER_ACTION && !out.free()) {
            session = 0;
            p.keep("updGo", "");
            drop(c.getPackageManager().getPackageInstaller(), id);
            set(AVAILABLE, WAIT);
            return;
        }
        if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
            set(CONFIRM, "");
            if (ask != null && open(ask)) return;
            session = 0;            // al soltarla dirá «cancelada», y no es eso lo que ha pasado
            drop(c.getPackageManager().getPackageInstaller(), id);
        }
        ask = null;
        p.keep("updGo", "");
        if (s == PackageInstaller.STATUS_FAILURE_ABORTED) set(AVAILABLE, "No se ha instalado. Toca cuando quieras.");
        else set(FAILED, s == PackageInstaller.STATUS_FAILURE_STORAGE ? "Queda poco sitio para instalar."
                : s == PackageInstaller.STATUS_FAILURE_CONFLICT ? "Lo publicado no lleva la firma de tu Ralentí. No se ha instalado nada."
                : s == PackageInstaller.STATUS_FAILURE_BLOCKED || s == PackageInstaller.STATUS_PENDING_USER_ACTION ? "Esta pantalla no deja instalar desde aquí."
                : "Android no ha podido instalarla. Sigues con la " + installed() + ".");
    }

    // ---- después de actualizar ----
    /** Recién cambiada la versión. Verdadero si fue con el botón: entonces hay que volver a abrirse. */
    static boolean replaced(Context c, Prefs p) {
        String[] g = p.s("updGo", "").split(" ");
        p.keep("updGo", "");
        File[] l = new File(c.getCacheDir(), "actualizar").listFiles();
        if (l != null) for (File f : l) f.delete();
        return g.length == 2 && g[0].equals(String.valueOf(code(c))) && near(g[1], 3600000);
    }

    /** Desde Android 10 una app no siempre puede abrirse sola. Si no puede, deja un aviso que la abre con un toque. */
    static void knock(Context c) {
        if (Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(c)) return;
        ResolveInfo h = c.getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        if (h != null && h.activityInfo != null && c.getPackageName().equals(h.activityInfo.packageName)) return;      // la pantalla de inicio la abre Android
        NotificationManager m = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (m == null) return;
        Notification.Builder b;
        try {
            Class<?> k = Class.forName("android.app.NotificationChannel");
            NotificationManager.class.getMethod("createNotificationChannel", k).invoke(m, k.getConstructor(String.class, CharSequence.class, int.class).newInstance("update", "Actualizaciones", 4));
            b = Notification.Builder.class.getConstructor(Context.class, String.class).newInstance(c, "update");
        } catch (Exception e) { return; }
        m.notify(NOTE, b.setSmallIcon(R.drawable.ic_note).setContentTitle("Ralentí se ha actualizado").setContentText("Toca para abrirla").setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(c, NOTE, new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), 0x04000000)).build());
    }
}
