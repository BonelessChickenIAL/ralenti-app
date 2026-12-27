package es.ralenti;

import org.bouncycastle.tls.AlertDescription;
import org.bouncycastle.tls.CertificateRequest;
import org.bouncycastle.tls.DefaultTlsClient;
import org.bouncycastle.tls.NameType;
import org.bouncycastle.tls.ProtocolVersion;
import org.bouncycastle.tls.ServerName;
import org.bouncycastle.tls.TlsAuthentication;
import org.bouncycastle.tls.TlsClientProtocol;
import org.bouncycastle.tls.TlsCredentials;
import org.bouncycastle.tls.TlsFatalAlert;
import org.bouncycastle.tls.TlsServerCertificate;
import org.bouncycastle.tls.crypto.TlsCertificate;
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Vector;

import javax.net.ssl.X509TrustManager;

/**
 * Peticiones con TLS 1.3 para Android 9 y anteriores, que no lo traen. Algunos servidores (el de rutas,
 * por ejemplo) ya no aceptan nada más antiguo. El cifrado lo hace Bouncy Castle; los certificados se
 * comprueban con los de Android, igual que en cualquier otra conexión.
 */
final class Tls {
    private Tls() {}

    static Http.Reply ask(URL u, int timeout, Map<String, String> head, X509TrustManager trust) throws IOException {
        int port = u.getPort() < 0 ? 443 : u.getPort();
        IOException last = null;
        int n = 0;
        for (InetAddress a : InetAddress.getAllByName(u.getHost())) {
            if (n++ == 3) break;
            Socket s = new Socket();
            try { s.connect(new InetSocketAddress(a, port), n == 1 ? Math.min(timeout, 8000) : timeout); }
            catch (IOException e) { last = e; shut(s); continue; }
            return talk(s, u, timeout, head, trust);
        }
        throw last != null ? last : new IOException("sin dirección");
    }

    static Http.Reply talk(final Socket s, final URL u, int timeout, Map<String, String> head, final X509TrustManager trust) throws IOException {
        boolean ok = false;
        try {
            s.setSoTimeout(timeout);
            s.setTcpNoDelay(true);
            final TlsClientProtocol tls = new TlsClientProtocol(s.getInputStream(), s.getOutputStream());
            tls.connect(new Client(u.getHost(), trust));
            StringBuilder q = new StringBuilder("GET ").append(u.getFile().length() == 0 ? "/" : u.getFile()).append(" HTTP/1.1\r\nHost: ").append(u.getHost());
            if (u.getPort() >= 0) q.append(':').append(u.getPort());
            q.append("\r\nConnection: close\r\nAccept: */*\r\n");
            for (Map.Entry<String, String> e : head.entrySet()) q.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            tls.getOutputStream().write(q.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));
            tls.getOutputStream().flush();
            InputStream in = new java.io.BufferedInputStream(tls.getInputStream(), 8192);
            Http.Reply r = new Http.Reply();
            String l = line(in);
            while (l.startsWith("HTTP/1.1 1")) { while (line(in).length() > 0) { /* respuesta provisional */ } l = line(in); }
            String[] p = l.split(" ");
            if (p.length < 2 || !p[0].startsWith("HTTP/")) throw new IOException("respuesta rara");
            try { r.code = Integer.parseInt(p[1]); } catch (NumberFormatException e) { throw new IOException("respuesta rara"); }
            for (int i = 0; (l = line(in)).length() > 0; i++) {
                if (i > 200) throw new IOException("respuesta rara");
                int k = l.indexOf(':');
                if (k > 0) r.head.put(l.substring(0, k).trim().toLowerCase(Locale.ROOT), l.substring(k + 1).trim());
            }
            String te = r.head.get("transfer-encoding"), cl = r.head.get("content-length");
            long len = -1;
            if (cl != null) try { len = Long.parseLong(cl); } catch (NumberFormatException e) { throw new IOException("respuesta rara"); }
            if (r.code == 204 || r.code == 304) len = 0;
            boolean chunked = te != null && te.toLowerCase(Locale.ROOT).contains("chunked");
            r.in = new Body(in, chunked, chunked ? 0 : len < 0 ? Long.MAX_VALUE : len, s);
            ok = true;
            return r;
        } catch (RuntimeException e) { throw new IOException("TLS: " + e); }
        finally { if (!ok) shut(s); }
    }

    private static void shut(Socket s) { try { s.close(); } catch (IOException e) { /* ya estaba cerrado */ } }

    private static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.read()) != '\n') {
            if (c < 0) throw new EOFException();
            if (c != '\r') b.append((char) c);
            if (b.length() > 16384) throw new IOException("respuesta rara");
        }
        return b.toString();
    }

    /** Cuerpo de la respuesta: con longitud, por trozos o hasta que se cierre. */
    private static final class Body extends FilterInputStream {
        private final boolean chunked;
        private final Socket s;
        private long left;
        private boolean first = true, end;

        Body(InputStream in, boolean chunked, long left, Socket s) { super(in); this.chunked = chunked; this.left = left; this.s = s; }

        @Override public int read() throws IOException { byte[] b = new byte[1]; return read(b, 0, 1) < 0 ? -1 : b[0] & 255; }

        @Override public int read(byte[] b, int o, int n) throws IOException {
            if (n == 0) return 0;
            if (end) return -1;
            if (left == 0) {
                if (!chunked) { end = true; return -1; }
                if (!first) line(in);
                first = false;
                String l = line(in);
                int k = l.indexOf(';');
                try { left = Long.parseLong((k < 0 ? l : l.substring(0, k)).trim(), 16); } catch (NumberFormatException e) { throw new IOException("trozo raro"); }
                if (left < 0) throw new IOException("trozo raro");
                if (left == 0) { end = true; return -1; }
            }
            int r = in.read(b, o, (int) Math.min(n, left));
            if (r < 0) {
                if (left != Long.MAX_VALUE) throw new EOFException("respuesta cortada");
                end = true;
                return -1;
            }
            if (left != Long.MAX_VALUE) left -= r;
            return r;
        }

        @Override public int available() { return 0; }
        @Override public boolean markSupported() { return false; }
        @Override public void close() { shut(s); }
    }

    private static final class Client extends DefaultTlsClient {
        private final String host;
        private final X509TrustManager trust;

        Client(String host, X509TrustManager trust) {
            super(new BcTlsCrypto(new SecureRandom()));
            this.host = host;
            this.trust = trust;
        }

        @Override protected ProtocolVersion[] getSupportedVersions() { return ProtocolVersion.TLSv13.downTo(ProtocolVersion.TLSv12); }

        @Override protected Vector getSNIServerNames() {
            Vector v = new Vector();
            v.add(new ServerName(NameType.host_name, host.getBytes(StandardCharsets.US_ASCII)));
            return v;
        }

        @Override public TlsAuthentication getAuthentication() {
            return new TlsAuthentication() {
                public void notifyServerCertificate(TlsServerCertificate c) throws IOException {
                    try {
                        TlsCertificate[] l = c.getCertificate().getCertificateList();
                        if (l.length == 0) throw new TlsFatalAlert(AlertDescription.bad_certificate);
                        CertificateFactory f = CertificateFactory.getInstance("X.509");
                        X509Certificate[] x = new X509Certificate[l.length];
                        for (int i = 0; i < l.length; i++) x[i] = (X509Certificate) f.generateCertificate(new ByteArrayInputStream(l[i].getEncoded()));
                        trust.checkServerTrusted(x, x[0].getPublicKey().getAlgorithm().startsWith("EC") ? "ECDHE_ECDSA" : "ECDHE_RSA");
                        if (!named(x[0], host)) throw new TlsFatalAlert(AlertDescription.bad_certificate, "el certificado es de otro");
                    } catch (java.security.GeneralSecurityException e) { throw new TlsFatalAlert(AlertDescription.certificate_unknown, e); }
                }

                public TlsCredentials getClientCredentials(CertificateRequest r) { return null; }
            };
        }
    }

    /** ¿El certificado es de ese servidor? Admite un comodín en la primera parte del nombre. */
    static boolean named(X509Certificate c, String host) throws java.security.cert.CertificateParsingException {
        Collection<List<?>> l = c.getSubjectAlternativeNames();
        if (l == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        for (List<?> q : l) {
            if (!Integer.valueOf(2).equals(q.get(0))) continue;
            String n = String.valueOf(q.get(1)).toLowerCase(Locale.ROOT);
            if (n.equals(h)) return true;
            int dot = h.indexOf('.');
            if (n.startsWith("*.") && n.indexOf('.', 2) > 0 && dot > 0 && h.substring(dot).equals(n.substring(1))) return true;
        }
        return false;
    }
}
