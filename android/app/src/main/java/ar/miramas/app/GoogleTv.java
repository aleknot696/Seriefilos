package ar.miramas.app;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Google TV / Android TV: el mismo protocolo que usa la app "Google TV" del celular como control remoto
 * (Android TV Remote v2). Se empareja una sola vez con un código de 6 caracteres que muestra la tele
 * (puerto 6467) y después se queda conectado (puerto 6466): la tele avisa qué app está en pantalla.
 * No informa títulos ni si está reproduciendo.
 *
 * Esta clase no usa nada de Android, para poder probarla en la compu contra una tele simulada.
 */
final class GoogleTv {
    static final int PUERTO_PAREO = 6467, PUERTO_REMOTO = 6466;
    /* funciones que pedimos: ping, teclas, IME (es lo que hace que avise la app en pantalla), encendido, volumen, abrir links */
    static final int FUNCIONES = 1 | 2 | 4 | 32 | 64 | 512;

    /* ===================== certificado propio (la tele lo pide para conectarse) ===================== */

    /** Clave privada (PKCS#8) y certificado (DER) nuevos, autofirmados. */
    static byte[][] crearIdentidad(String nombre) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048, new SecureRandom());
        KeyPair kp = g.generateKeyPair();
        byte[] algo = seq(cat(oid(new byte[] { 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x0b }), new byte[] { 0x05, 0x00 }));
        byte[] cn = seq(set(seq(cat(oid(new byte[] { 0x55, 0x04, 0x03 }), tlv(0x0c, nombre.getBytes(StandardCharsets.UTF_8))))));
        long now = System.currentTimeMillis();
        byte[] validez = seq(cat(tiempo(now - 86400000L), tiempo(now + 20L * 365 * 86400000L)));
        byte[] serie = tlv(0x02, new BigInteger(63, new SecureRandom()).add(BigInteger.ONE).toByteArray());
        byte[] tbs = seq(cat(tlv(0xa0, tlv(0x02, new byte[] { 2 })), serie, algo, cn, validez, cn, kp.getPublic().getEncoded()));
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(kp.getPrivate());
        s.update(tbs);
        byte[] firma = s.sign();
        byte[] cert = seq(cat(tbs, algo, tlv(0x03, cat(new byte[] { 0 }, firma))));
        return new byte[][] { kp.getPrivate().getEncoded(), cert };
    }

    private static byte[] tiempo(long t) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmss'Z'");
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x18, f.format(new Date(t)).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] oid(byte[] v) { return tlv(0x06, v); }
    private static byte[] seq(byte[] v) { return tlv(0x30, v); }
    private static byte[] set(byte[] v) { return tlv(0x31, v); }

    private static byte[] tlv(int tag, byte[] v) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int n = v.length;
        if (n < 128) o.write(n);
        else if (n < 256) { o.write(0x81); o.write(n); }
        else if (n < 65536) { o.write(0x82); o.write(n >> 8); o.write(n & 255); }
        else { o.write(0x83); o.write(n >> 16); o.write((n >> 8) & 255); o.write(n & 255); }
        o.write(v, 0, n);
        return o.toByteArray();
    }

    private static byte[] cat(byte[]... xs) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] x : xs) o.write(x, 0, x.length);
        return o.toByteArray();
    }

    static X509Certificate cert(byte[] der) throws Exception {
        return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new java.io.ByteArrayInputStream(der));
    }

    /* ===================== conexión TLS ===================== */

    static SSLSocket conectar(String ip, int puerto, byte[] clave, byte[] certDer, int msTimeout) throws Exception {
        PrivateKey pk = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(clave));
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        char[] pw = "miramas".toCharArray();
        ks.setKeyEntry("yo", pk, pw, new Certificate[] { cert(certDer) });
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pw);
        /* la tele usa un certificado propio: se acepta, pero solo nos conectamos a direcciones de la casa */
        X509TrustManager tm = new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) {}
            public void checkServerTrusted(X509Certificate[] c, String a) {}
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), new TrustManager[] { tm }, new SecureRandom());
        java.net.Socket raw = new java.net.Socket();
        raw.connect(new InetSocketAddress(ip, puerto), msTimeout);
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, ip, puerto, true);
        s.setSoTimeout(msTimeout);
        s.startHandshake();
        return s;
    }

    /* ===================== protobuf mínimo ===================== */

    static final class Pb {
        private final ByteArrayOutputStream b = new ByteArrayOutputStream();
        Pb v(int campo, long x) { tag(campo, 0); varint(b, x); return this; }
        Pb s(int campo, String x) { return by(campo, x.getBytes(StandardCharsets.UTF_8)); }
        Pb m(int campo, Pb sub) { return by(campo, sub.bytes()); }
        Pb by(int campo, byte[] x) { tag(campo, 2); varint(b, x.length); b.write(x, 0, x.length); return this; }
        private void tag(int campo, int tipo) { varint(b, ((long) campo << 3) | tipo); }
        byte[] bytes() { return b.toByteArray(); }
    }

    static void varint(ByteArrayOutputStream o, long x) {
        while ((x & ~0x7fL) != 0) { o.write((int) ((x & 0x7f) | 0x80)); x >>>= 7; }
        o.write((int) x);
    }

    /** Campos de un mensaje: número → valores (Long para enteros, byte[] para textos y submensajes). */
    static Map<Integer, List<Object>> leerCampos(byte[] d) {
        Map<Integer, List<Object>> r = new HashMap<>();
        int[] p = { 0 };
        while (p[0] < d.length) {
            long tag = leerVarint(d, p);
            int campo = (int) (tag >>> 3), tipo = (int) (tag & 7);
            Object v;
            if (tipo == 0) v = leerVarint(d, p);
            else if (tipo == 2) { int n = (int) leerVarint(d, p); byte[] x = new byte[n]; System.arraycopy(d, p[0], x, 0, n); p[0] += n; v = x; }
            else if (tipo == 5) { p[0] += 4; continue; }
            else if (tipo == 1) { p[0] += 8; continue; }
            else break;
            List<Object> l = r.get(campo);
            if (l == null) { l = new ArrayList<>(); r.put(campo, l); }
            l.add(v);
        }
        return r;
    }

    private static long leerVarint(byte[] d, int[] p) {
        long x = 0;
        int sh = 0;
        while (p[0] < d.length) {
            int b = d[p[0]++] & 0xff;
            x |= (long) (b & 0x7f) << sh;
            if ((b & 0x80) == 0) break;
            sh += 7;
        }
        return x;
    }

    static byte[] sub(Map<Integer, List<Object>> m, int campo) {
        List<Object> l = m.get(campo);
        return l != null && !l.isEmpty() && l.get(0) instanceof byte[] ? (byte[]) l.get(0) : null;
    }

    static long num(Map<Integer, List<Object>> m, int campo, long def) {
        List<Object> l = m.get(campo);
        return l != null && !l.isEmpty() && l.get(0) instanceof Long ? (Long) l.get(0) : def;
    }

    static String txt(Map<Integer, List<Object>> m, int campo) {
        byte[] b = sub(m, campo);
        return b == null ? "" : new String(b, StandardCharsets.UTF_8);
    }

    /** Cada mensaje va precedido por su largo (varint). */
    static void enviar(OutputStream o, byte[] msg) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        varint(b, msg.length);
        b.write(msg, 0, msg.length);
        o.write(b.toByteArray());
        o.flush();
    }

    static byte[] recibir(InputStream in) throws IOException {
        long n = 0;
        int sh = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new EOFException();
            n |= (long) (b & 0x7f) << sh;
            if ((b & 0x80) == 0) break;
            sh += 7;
            if (sh > 35) throw new IOException("largo inválido");
        }
        if (n > 1 << 20) throw new IOException("mensaje muy grande");
        byte[] d = new byte[(int) n];
        int off = 0;
        while (off < n) {
            int r = in.read(d, off, (int) n - off);
            if (r < 0) throw new EOFException();
            off += r;
        }
        return d;
    }

    /* ===================== emparejamiento (6467) ===================== */

    /** Un emparejamiento en curso: la tele ya muestra el código y espera que lo escribas. */
    static final class Pareo {
        final SSLSocket s;
        final RSAPublicKey tele, yo;
        final String nombreTele;

        private Pareo(SSLSocket s, RSAPublicKey tele, RSAPublicKey yo, String nombreTele) { this.s = s; this.tele = tele; this.yo = yo; this.nombreTele = nombreTele; }

        /** true si la tele aceptó el código. */
        boolean terminar(String codigo) throws Exception {
            try {
                byte[] sec = secreto(codigo, yo, tele);
                if (sec == null) return false;
                enviar(s.getOutputStream(), base().m(40, new Pb().by(1, sec)).bytes());
                Map<Integer, List<Object>> r = leerCampos(recibir(s.getInputStream()));
                return num(r, 2, 0) == 200 && r.containsKey(41);
            } finally { cerrar(); }
        }

        void cerrar() { try { s.close(); } catch (Exception e) { } }
    }

    private static Pb base() { return new Pb().v(1, 2).v(2, 200); }

    /** Abre el emparejamiento: después de esto la tele muestra un código de 6 caracteres. */
    static Pareo empezarPareo(String ip, byte[] clave, byte[] certDer, String nombre) throws Exception {
        SSLSocket s = conectar(ip, PUERTO_PAREO, clave, certDer, 8000);
        try {
            s.setSoTimeout(15000);
            OutputStream o = s.getOutputStream();
            InputStream in = s.getInputStream();
            enviar(o, base().m(10, new Pb().s(1, "atvremote").s(2, nombre)).bytes());
            String nombreTele = "";
            while (true) {
                Map<Integer, List<Object>> r = leerCampos(recibir(in));
                if (num(r, 2, 0) != 200) throw new IOException("la tele rechazó el emparejamiento (" + num(r, 2, 0) + ")");
                if (r.containsKey(11)) {
                    nombreTele = txt(leerCampos(sub(r, 11)), 1);
                    Pb enc = new Pb().v(1, 3).v(2, 6);
                    enviar(o, base().m(20, new Pb().m(1, enc).v(3, 1)).bytes());
                } else if (r.containsKey(20)) {
                    enviar(o, base().m(30, new Pb().m(1, new Pb().v(1, 3).v(2, 6)).v(2, 1)).bytes());
                } else if (r.containsKey(31)) {
                    break;
                } else throw new IOException("respuesta inesperada de la tele");
            }
            s.setSoTimeout(0);
            RSAPublicKey tele = (RSAPublicKey) s.getSession().getPeerCertificates()[0].getPublicKey();
            RSAPublicKey yo = (RSAPublicKey) cert(certDer).getPublicKey();
            return new Pareo(s, tele, yo, nombreTele);
        } catch (Exception e) {
            try { s.close(); } catch (Exception x) { }
            throw e;
        }
    }

    /** El secreto que se manda a la tele; null si el código no corresponde (por ejemplo, mal tipeado). */
    static byte[] secreto(String codigo, RSAPublicKey yo, RSAPublicKey tele) throws Exception {
        codigo = codigo == null ? "" : codigo.trim().toUpperCase();
        if (!codigo.matches("[0-9A-F]{6}")) return null;
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        h.update(sinCeros(yo.getModulus()));
        h.update(sinCeros(yo.getPublicExponent()));
        h.update(sinCeros(tele.getModulus()));
        h.update(sinCeros(tele.getPublicExponent()));
        h.update(hex(codigo.substring(2)));
        byte[] r = h.digest();
        return (r[0] & 0xff) == Integer.parseInt(codigo.substring(0, 2), 16) ? r : null;
    }

    private static byte[] sinCeros(BigInteger x) {
        byte[] b = x.toByteArray();
        int i = 0;
        while (i < b.length - 1 && b[i] == 0) i++;
        byte[] r = new byte[b.length - i];
        System.arraycopy(b, i, r, 0, r.length);
        return r;
    }

    private static byte[] hex(String s) {
        byte[] r = new byte[s.length() / 2];
        for (int i = 0; i < r.length; i++) r[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return r;
    }

    /* ===================== control remoto (6466): qué app está en pantalla ===================== */

    interface Oyente {
        /** Paquete de la app en pantalla (por ejemplo com.netflix.ninja). */
        void app(String paquete);
        /** La tele se prendió o se apagó (pantalla). */
        void encendida(boolean si);
        /** Llegó cualquier mensaje: la conexión sigue viva. */
        void vivo();
        /** Si devuelve false, se corta la conexión. */
        boolean seguir();
        /** Datos de la tele al conectarse. */
        void equipo(String marca, String modelo);
    }

    /** Se queda conectado hasta que la tele se desconecta o seguir() da false. Lanza IOException si la tele rechaza el certificado (hay que emparejar de nuevo). */
    static void escuchar(String ip, byte[] clave, byte[] certDer, Oyente oy) throws Exception {
        SSLSocket s;
        try { s = conectar(ip, PUERTO_REMOTO, clave, certDer, 8000); }
        catch (javax.net.ssl.SSLException e) { throw new NoEmparejada(e); }
        try {
            s.setSoTimeout(20000);
            OutputStream o = s.getOutputStream();
            InputStream in = s.getInputStream();
            int sinMsg = 0;
            boolean algo = false;
            while (oy.seguir()) {
                byte[] d;
                try { d = recibir(in); sinMsg = 0; algo = true; }
                catch (EOFException | javax.net.ssl.SSLException e) {
                    /* si corta antes de decir nada, no nos reconoce */
                    if (!algo) throw new NoEmparejada(e);
                    return;
                }
                catch (java.net.SocketTimeoutException e) {
                    /* la tele manda un ping cada pocos segundos; si no llega nada en 40 s, se cortó */
                    if (++sinMsg >= 2) return;
                    continue;
                }
                oy.vivo();
                Map<Integer, List<Object>> m = leerCampos(d);
                if (m.containsKey(1)) {
                    Map<Integer, List<Object>> cfg = leerCampos(sub(m, 1));
                    long sop = num(cfg, 1, FUNCIONES);
                    byte[] di = sub(cfg, 2);
                    if (di != null) { Map<Integer, List<Object>> x = leerCampos(di); oy.equipo(txt(x, 2), txt(x, 1)); }
                    Pb info = new Pb().v(3, 1).s(4, "1").s(5, "atvremote").s(6, "1.0.0");
                    enviar(o, new Pb().m(1, new Pb().v(1, sop & FUNCIONES).m(2, info)).bytes());
                } else if (m.containsKey(2)) {
                    enviar(o, new Pb().m(2, new Pb().v(1, FUNCIONES)).bytes());
                } else if (m.containsKey(8)) {
                    long v = num(leerCampos(sub(m, 8)), 1, 0);
                    enviar(o, new Pb().m(9, new Pb().v(1, v)).bytes());
                } else if (m.containsKey(20)) {
                    byte[] ai = sub(leerCampos(sub(m, 20)), 1);
                    if (ai != null) { String pk = txt(leerCampos(ai), 12); if (!pk.isEmpty()) oy.app(pk); }
                } else if (m.containsKey(40)) {
                    byte[] st = sub(m, 40);
                    oy.encendida(st != null && num(leerCampos(st), 1, 0) != 0);
                }
            }
        } finally {
            try { s.close(); } catch (Exception e) { }
        }
    }

    /** La tele no reconoce nuestro certificado: hay que volver a emparejar. */
    static final class NoEmparejada extends IOException {
        NoEmparejada(Throwable c) { super("hay que emparejar de nuevo", c); }
    }

    /** Pantallas de inicio y del sistema: no son una plataforma. */
    static boolean esSistema(String pk) {
        return pk.startsWith("com.google.android.tvlauncher") || pk.startsWith("com.google.android.apps.tv.launcherx")
            || pk.startsWith("com.google.android.leanbacklauncher") || pk.equals("com.android.tv.settings")
            || pk.startsWith("com.google.android.katniss") || pk.startsWith("com.android.systemui")
            || pk.startsWith("com.google.android.tungsten") || pk.contains("launcher");
    }
}
