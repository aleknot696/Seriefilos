package ar.miramas.app;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Las teles (LG, Samsung, Google TV) usan certificados propios, que Android no reconoce.
 * En vez de aceptar cualquier certificado, la primera vez que Mirá+ se conecta a cada tele guarda la
 * huella (SHA-256) de su certificado, y desde ahí solo acepta ese mismo. Si la huella cambia (la tele se
 * reseteó o se actualizó, o alguien de la red se hace pasar por ella) la conexión se rechaza hasta que la
 * persona vuelva a tocar Probar en esa tele y confirme que confía en el nuevo certificado.
 *
 * Esta clase no usa nada de Android, para poder probarla en la compu.
 */
final class Huellas {
    /** Dónde se guardan las huellas: en la app, la memoria "tele"; en las pruebas, un mapa. */
    interface Almacen {
        String leer(String clave);
        void guardar(String clave, String valor);
        void borrar(String clave);
    }

    /** Texto del error cuando el certificado no es el que se guardó (la app lo reconoce para avisarle a la persona). */
    static final String CAMBIO = "El certificado de la tele cambió";

    /** Puertos con certificado propio a los que se conecta la app (LG, Samsung, Google TV: emparejar y control). */
    static final int[] PUERTOS = { 3001, 8002, 6466, 6467 };

    private static final String PREFIJO = "fp:";
    private static final Object CANDADO = new Object();

    static String clave(String host, int puerto) { return PREFIJO + host + ":" + puerto; }

    /** Huella SHA-256 del certificado, en hexadecimal. */
    static String huella(X509Certificate c) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
        char[] hex = "0123456789abcdef".toCharArray();
        StringBuilder s = new StringBuilder(d.length * 2);
        for (byte b : d) s.append(hex[(b >> 4) & 15]).append(hex[b & 15]);
        return s.toString();
    }

    /** ¿Es una dirección de la casa? (10.x.x.x, 192.168.x.x o de 172.16.x.x a 172.31.x.x, escrita como cuatro números). */
    static boolean local(String h) {
        if (h == null) return false;
        String[] p = h.split("\\.", -1);
        if (p.length != 4) return false;
        int[] o = new int[4];
        for (int i = 0; i < 4; i++) {
            if (p[i].isEmpty() || p[i].length() > 3) return false;
            for (int k = 0; k < p[i].length(); k++) {
                char ch = p[i].charAt(k);
                if (ch < '0' || ch > '9') return false;
            }
            o[i] = Integer.parseInt(p[i]);
            if (o[i] > 255) return false;
        }
        return o[0] == 10 || (o[0] == 192 && o[1] == 168) || (o[0] == 172 && o[1] >= 16 && o[1] <= 31);
    }

    /** Olvida lo que se guardó de esa tele (al volver a emparejarla, al borrarla o al borrar todo). */
    static void olvidar(Almacen alm, String host) {
        if (alm == null || host == null || host.isEmpty()) return;
        for (int p : PUERTOS) alm.borrar(clave(host, p));
    }

    /** ¿Este error (o algo de lo que lo causó) es que cambió el certificado de la tele? */
    static boolean esCambio(Throwable t) {
        for (int i = 0; t != null && i < 12; i++, t = t.getCause()) {
            String m = t.getMessage();
            if (m != null && m.contains(CAMBIO)) return true;
        }
        return false;
    }

    /**
     * Acepta únicamente el certificado que esa tele (dirección y puerto) ya mostró antes; el primero que aparece se guarda.
     * Mirá+ nunca actúa como servidor, así que no acepta certificados de clientes.
     */
    static final class Confianza implements X509TrustManager {
        private final Almacen alm;
        private final String clave;

        Confianza(Almacen alm, String host, int puerto) {
            this.alm = alm;
            this.clave = clave(host, puerto);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException {
            throw new CertificateException("Mirá+ no recibe conexiones");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException {
            if (c == null || c.length == 0 || c[0] == null) throw new CertificateException("La tele no mandó certificado");
            String h;
            try { h = huella(c[0]); } catch (Exception e) { throw new CertificateException("No pude leer el certificado de la tele"); }
            synchronized (CANDADO) {
                String guardada = alm.leer(clave);
                if (guardada == null || guardada.isEmpty()) { alm.guardar(clave, h); return; }
                if (!guardada.equals(h)) throw new CertificateException(CAMBIO);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }

        /** Contexto TLS que usa esta confianza (con las llaves propias si la tele pide certificado del cliente). */
        SSLContext contexto(KeyManager[] llaves) throws Exception {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(llaves, new TrustManager[] { this }, new SecureRandom());
            return ctx;
        }
    }
}
