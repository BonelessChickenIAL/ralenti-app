package es.ralenti;

import android.content.res.AssetManager;
import android.os.Build;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/** Descargas sencillas. En Android antiguos añade los certificados raíz que les faltan. */
public final class Http {
    private Http() {}

    private static SSLSocketFactory factory;
    private static X509TrustManager trust;
    private static boolean tried;

    /** Respuesta de un servidor, venga por la conexión de Android o por la nuestra. */
    public static final class Reply {
        public int code;
        public final Map<String, String> head = new HashMap<String, String>();
        public InputStream in;
        private HttpURLConnection con;

        public void close() {
            if (con != null) { con.disconnect(); return; }
            try { if (in != null) in.close(); } catch (IOException e) { /* ya estaba cerrado */ }
        }
    }

    /** Servidores que solo hablan TLS 1.3. Hasta Android 9 no se puede entrar con lo que trae el sistema. */
    private static final Set<String> modern = Collections.synchronizedSet(new HashSet<String>(Arrays.asList("router.project-osrm.org", "routing.openstreetmap.de")));

    /** Último fallo de conexión con internet, para la página de datos de la pantalla. */
    public static volatile String trouble = "";

    /** Página pública del proyecto, «usuario/repositorio». Vacía si se compila por libre. */
    public static final String REPO = "BonelessChickenIAL/ralenti-app";
    private static final String AGENT = "Ralenti/1.12 (launcher de coche para Android" + (REPO.length() > 0 ? "; https://github.com/" + REPO : "") + ")";

    /**
     * Servicios que se han apagado desde la página del proyecto (apagados.txt, un servidor por línea).
     * Los gratuitos piden poder dejar de usarlos sin que nadie tenga que actualizar la app.
     */
    private static volatile Set<String> off = Collections.emptySet();

    public static void off(String list) {
        Set<String> s = new HashSet<String>();
        for (String l : list.split("\n")) { l = l.trim(); if (l.length() > 0 && !l.startsWith("#")) s.add(l); }
        off = s;
    }

    /** Lista nueva de apagados, o null si no se puede leer. */
    public static String switches() {
        String was = trouble;
        try {
            String s = text("https://raw.githubusercontent.com/" + REPO + "/main/apagados.txt", 9000);
            return s.startsWith("#") && s.length() < 4000 ? s : null;
        } catch (IOException e) { trouble = was; return null; }
    }

    public static Reply ask(String url, int timeout, String since) throws IOException {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("User-Agent", AGENT);
        h.put("Accept-Encoding", "gzip");
        if (since != null && since.length() > 0) h.put("If-Modified-Since", since);
        URL u = new URL(url);
        if (off.contains(u.getHost())) throw new IOException("servicio apagado");
        boolean old = Build.VERSION.SDK_INT < 29 && u.getProtocol().equals("https");
        try {
            if (old && modern.contains(u.getHost())) return good(Tls.ask(u, timeout, h, trust()));
            try { return good(plain(u, timeout, h)); }
            catch (UnknownHostException e) { throw e; }
            catch (ConnectException e) { throw e; }
            catch (SocketTimeoutException e) { throw e; }
            catch (IOException e) {
                if (!old) throw e;
                Reply r;
                try { r = Tls.ask(u, timeout, h, trust()); } catch (IOException x) { throw new IOException(e.getClass().getSimpleName() + " " + e.getMessage() + " / " + x.getMessage()); }
                modern.add(u.getHost());
                return good(r);
            }
        } catch (IOException e) {
            trouble = u.getHost() + ": " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage());
            throw e;
        } catch (LinkageError e) {          // la parte de TLS no se puede cargar en este aparato
            trouble = u.getHost() + ": " + e;
            throw new IOException(e.toString());
        }
    }

    private static volatile long okAt;

    private static Reply good(Reply r) { okAt = SystemClock.elapsedRealtime(); return r; }

    /** ¿Ha contestado algún servidor hace poco? Hay pantallas que tienen internet y Android dice que no. */
    public static boolean recent() { return okAt > 0 && SystemClock.elapsedRealtime() - okAt < 45000; }

    /** Android avisa de un cambio de red: lo que contestara antes ya no cuenta. */
    public static void forget() { okAt = 0; }

    /** ¿El fallo es de no llegar a internet, o de haber llegado y no entenderse? */
    public static boolean unreachable(IOException e) {
        return e instanceof UnknownHostException || e instanceof java.net.SocketException || e instanceof SocketTimeoutException;
    }

    // ---- reloj ----
    private static volatile long realAt, realTime;

    /** Hora de internet, o 0 si no se sabe. Los coches pierden la fecha al desconectar la batería y sin ella no vale ningún certificado. */
    public static long realTime() {
        if (realAt > 0 && SystemClock.elapsedRealtime() - realAt < 1800000) return realTime + SystemClock.elapsedRealtime() - realAt;
        for (String s : new String[]{"http://connectivitycheck.gstatic.com/generate_204", "http://www.msftconnecttest.com/connecttest.txt"}) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(s).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                c.setUseCaches(false);
                c.setInstanceFollowRedirects(false);
                c.getResponseCode();
                long t = c.getHeaderFieldDate("Date", 0);
                if (t > 1798000000000L) { realAt = SystemClock.elapsedRealtime(); realTime = t; return t; }        // nunca antes de esta versión
            } catch (IOException e) { /* el siguiente */ }
            catch (RuntimeException e) { /* el siguiente */ }
            finally { if (c != null) c.disconnect(); }
        }
        return 0;
    }

    /** Días que se equivoca el reloj de la pantalla. 0 si va bien o no se sabe. */
    public static long wrongDays() {
        long t = realAt == 0 ? 0 : realTime + SystemClock.elapsedRealtime() - realAt;
        return t == 0 ? 0 : Math.abs(t - System.currentTimeMillis()) / 86400000L;
    }

    /** Con la fecha de la pantalla mal puesta: la misma comprobación, pero con la hora de internet. */
    private static void dated(X509Certificate[] c, KeyStore mine, X509TrustManager sys, CertificateException why) throws CertificateException {
        boolean date = false;
        for (X509Certificate x : c) try { x.checkValidity(); } catch (CertificateException e) { date = true; }
        long t = date ? realTime() : 0;
        if (t == 0) throw why;
        try {
            Set<TrustAnchor> roots = new HashSet<TrustAnchor>();
            Set<javax.security.auth.x500.X500Principal> names = new HashSet<javax.security.auth.x500.X500Principal>();
            for (X509Certificate x : sys.getAcceptedIssuers()) { roots.add(new TrustAnchor(x, null)); names.add(x.getSubjectX500Principal()); }
            for (java.util.Enumeration<String> e = mine.aliases(); e.hasMoreElements(); ) { X509Certificate x = (X509Certificate) mine.getCertificate(e.nextElement()); roots.add(new TrustAnchor(x, null)); names.add(x.getSubjectX500Principal()); }
            java.util.List<X509Certificate> l = new java.util.ArrayList<X509Certificate>();
            for (X509Certificate x : c) { l.add(x); if (names.contains(x.getIssuerX500Principal())) break; }
            PKIXParameters p = new PKIXParameters(roots);
            p.setRevocationEnabled(false);
            p.setDate(new java.util.Date(t));
            CertPathValidator.getInstance("PKIX").validate(CertificateFactory.getInstance("X.509").generateCertPath(l), p);
        } catch (java.security.GeneralSecurityException e) { throw why; }
    }

    private static Reply plain(URL u, int timeout, Map<String, String> h) throws IOException {
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        if (c instanceof HttpsURLConnection && Build.VERSION.SDK_INT < 34) {
            SSLSocketFactory f = factory();
            if (f != null) ((HttpsURLConnection) c).setSSLSocketFactory(f);
        }
        c.setConnectTimeout(timeout);
        c.setReadTimeout(timeout);
        for (Map.Entry<String, String> e : h.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        Reply r = new Reply();
        r.con = c;
        boolean ok = false;
        try {
            r.code = c.getResponseCode();
            if (r.code == 200) r.in = c.getInputStream();
            String m = c.getHeaderField("Last-Modified");
            if (m != null) r.head.put("last-modified", m);
            ok = true;
            return r;
        } finally { if (!ok) c.disconnect(); }
    }

    public static byte[] get(String url, int timeout) throws IOException {
        Reply c = ask(url, timeout, "");
        try {
            if (c.code == 204) return new byte[0];
            if (c.code != 200) throw new IOException("HTTP " + c.code);
            ByteArrayOutputStream o = new ByteArrayOutputStream(16384);
            byte[] b = new byte[8192];
            int n;
            while ((n = c.in.read(b)) > 0) {
                o.write(b, 0, n);
                if (o.size() > 12 * 1024 * 1024) throw new IOException("respuesta demasiado grande");
            }
            return o.toByteArray();
        } finally { c.close(); }
    }

    public static String text(String url, int timeout) throws IOException {
        byte[] d = get(url, timeout);
        if (d.length > 2 && (d[0] & 255) == 0x1f && (d[1] & 255) == 0x8b) {
            java.util.zip.GZIPInputStream z = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(d));
            ByteArrayOutputStream o = new ByteArrayOutputStream(d.length * 4);
            byte[] b = new byte[8192];
            int n;
            while ((n = z.read(b)) > 0) o.write(b, 0, n);
            d = o.toByteArray();
        }
        return new String(d, StandardCharsets.UTF_8);
    }

    /** Envía un JSON y devuelve el texto de la respuesta (3 MB como mucho). No sigue redirecciones: serían a una página, no a datos. */
    public static String post(String url, String json, Map<String, String> extra, int timeout) throws IOException {
        URL u = new URL(url);
        if (off.contains(u.getHost())) throw new IOException("servicio apagado");
        HttpURLConnection c = null;
        try {
            int code;
            try {
                c = (HttpURLConnection) u.openConnection();
                SSLSocketFactory f = c instanceof HttpsURLConnection && Build.VERSION.SDK_INT < 34 ? factory() : null;
                if (f != null) ((HttpsURLConnection) c).setSSLSocketFactory(f);
                c.setConnectTimeout(timeout);
                c.setReadTimeout(timeout);
                c.setInstanceFollowRedirects(false);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("User-Agent", AGENT);
                c.setRequestProperty("Accept-Encoding", "gzip");
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                if (extra != null) for (Map.Entry<String, String> e : extra.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
                java.io.OutputStream o = c.getOutputStream();
                try { o.write(json.getBytes(StandardCharsets.UTF_8)); } finally { o.close(); }
                code = c.getResponseCode();
                okAt = SystemClock.elapsedRealtime();
            } catch (IOException e) {
                trouble = u.getHost() + ": " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage());
                throw e;
            }
            if (code != 200) throw new IOException("HTTP " + code);
            java.io.PushbackInputStream p = new java.io.PushbackInputStream(c.getInputStream(), 2);
            int a = p.read(), b = a < 0 ? -1 : p.read();
            if (b >= 0) p.unread(b);
            if (a >= 0) p.unread(a);
            InputStream in = a == 0x1f && b == 0x8b ? new java.util.zip.GZIPInputStream(p, 8192) : p;
            ByteArrayOutputStream d = new ByteArrayOutputStream(65536);
            byte[] t = new byte[8192];
            for (int n; (n = in.read(t)) > 0; ) {
                if (d.size() + n > 3 * 1024 * 1024) throw new IOException("respuesta demasiado grande");
                d.write(t, 0, n);
            }
            return d.toString("UTF-8");
        } finally { if (c != null) c.disconnect(); }
    }

    private static synchronized SSLSocketFactory factory() {
        if (tried) return factory;
        tried = true;
        try {
            final X509TrustManager sys = manager(null);
            final KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            AssetManager am = App.me.getAssets();
            for (String f : am.list("certs")) {
                InputStream in = am.open("certs/" + f);
                try { ks.setCertificateEntry(f, cf.generateCertificate(in)); } finally { in.close(); }
            }
            final X509TrustManager extra = manager(ks);
            X509TrustManager both = new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { sys.checkClientTrusted(c, a); }

                public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException {
                    try { sys.checkServerTrusted(c, a); } catch (CertificateException e) {
                        try { extra.checkServerTrusted(c, a); } catch (CertificateException x) { dated(c, ks, sys, x); }
                    }
                }

                public X509Certificate[] getAcceptedIssuers() { return sys.getAcceptedIssuers(); }
            };
            trust = both;
            SSLContext x = SSLContext.getInstance("TLS");
            x.init(null, new TrustManager[]{both}, null);
            factory = x.getSocketFactory();
        } catch (Exception e) { factory = null; }
        return factory;
    }

    private static synchronized X509TrustManager trust() throws IOException {
        factory();
        if (trust == null) throw new IOException("sin certificados");
        return trust;
    }

    private static X509TrustManager manager(KeyStore ks) throws Exception {
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init(ks);
        for (TrustManager t : f.getTrustManagers()) if (t instanceof X509TrustManager) return (X509TrustManager) t;
        throw new IllegalStateException();
    }
}
