package ar.miramas.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * El hogar: los celulares de una misma casa se pasan lo de cada uno por el Wi-Fi.
 *
 * Cada celular es dueño de su "paquete" (sus series, películas, plataformas y ritmo) con un número de versión.
 * Cuando dos se encuentran, se mandan todos los paquetes que conocen y cada uno se queda con la versión más nueva
 * de cada persona (así lo de un tercero también pasa de mano en mano). Para sacar a alguien se publica su "baja":
 * una versión más nueva y vacía.
 *
 * Todo lo que viaja va cifrado con la clave del hogar (la del QR): sin la clave no se puede leer ni mandar nada.
 * Las balizas (para encontrarse en el Wi-Fi) no llevan datos: solo una seña del hogar, el puerto y un resumen
 * de las versiones, para no conectarse si ya están al día.
 *
 * Lo mismo viaja también por internet, por el buzón (ver HogarBuzon): ahí cada uno deja todo lo que conoce,
 * comprimido y cifrado, y se lleva lo de los demás.
 *
 * Esta clase no usa nada de Android: se prueba en una computadora (ver HogarRed para la parte de Android).
 */
final class HogarNucleo {
    static final int PUERTO = 47474;           // balizas (UDP)
    private static final String VER = "MH1";   // versión del mensaje
    private static final String VER_B = "MB1"; // lo que se deja en el buzón
    private static final int MAX = 8 << 20;    // un mensaje no puede pasar de 8 MB

    interface Aviso { void cambio(boolean fuera); }

    static final class Miembro {
        String mid = "", nombre = "", datos = "";
        long v, visto;
        boolean baja;
        Miembro copia() { Miembro c = new Miembro(); c.mid = mid; c.nombre = nombre; c.datos = datos; c.v = v; c.visto = visto; c.baja = baja; return c; }
    }

    private final File arch;
    private final SecureRandom rnd = new SecureRandom();
    private final Map<String, Miembro> m = new HashMap<>();
    private final Map<String, Long> intento = new HashMap<>();   // última vez que intenté sincronizar con cada uno
    private String hogar = "", yo = "";
    private byte[] clave;
    private boolean fuera;
    private ServerSocket ss;
    volatile Aviso aviso;

    HogarNucleo(File arch) { this.arch = arch; cargar(); }

    /* ===== configuración ===== */

    synchronized boolean listo() { return !hogar.isEmpty() && clave != null && !yo.isEmpty() && !fuera; }
    synchronized String yo() { return yo; }
    synchronized String hogar() { return hogar; }
    synchronized boolean fuera() { return fuera; }

    /** Hogar, clave (base64 url, 32 bytes) y quién soy. Si cambia el hogar, se olvida lo del anterior. */
    synchronized void config(String h, String claveB64, String mid, String nombre) {
        byte[] k = B64.dec(claveB64);
        if (h == null || h.isEmpty() || mid == null || mid.isEmpty() || k == null || k.length != 32) throw new IllegalArgumentException("hogar");
        if (!h.equals(hogar) || !mid.equals(yo)) { m.clear(); intento.clear(); fuera = false; }
        hogar = h; clave = k; yo = mid;
        Miembro me = m.get(yo);
        if (me == null) { me = new Miembro(); me.mid = yo; m.put(yo, me); }
        if (nombre != null && !nombre.isEmpty()) me.nombre = nombre;
        guardar();
    }

    /** Mi paquete nuevo. La versión siempre sube (aunque el reloj del celular se haya atrasado): devuelve la que quedó. */
    synchronized long publicar(long v, String nombre, String datos) {
        if (!listo()) return 0;
        Miembro me = m.get(yo);
        if (me == null) { me = new Miembro(); me.mid = yo; m.put(yo, me); }
        me.v = Math.max(v, me.v + 1); me.baja = false;
        me.nombre = nombre == null ? "" : nombre;
        me.datos = datos == null ? "" : datos;
        guardar();
        return me.v;
    }

    /** La baja de alguien (o la mía al salir): una versión más nueva y vacía que pasa de celular en celular. */
    synchronized void baja(String mid, long v) {
        Miembro x = m.get(mid);
        if (x == null) { x = new Miembro(); x.mid = mid; m.put(mid, x); }
        x.v = Math.max(v, x.v + 1); x.baja = true; x.datos = "";
        guardar();
    }

    /** Me voy del hogar (o me sacaron): se borra todo. */
    synchronized void salir() {
        m.clear(); intento.clear(); hogar = ""; yo = ""; clave = null; fuera = false;
        cerrar();
        try { arch.delete(); } catch (Exception e) { }
    }

    synchronized List<Miembro> miembros() {
        List<Miembro> L = new ArrayList<>();
        for (Miembro x : m.values()) L.add(x.copia());
        return L;
    }

    /** Resumen de las versiones: si dos celulares tienen el mismo, ya están al día. */
    synchronized String digest() {
        List<String> L = new ArrayList<>();
        for (Miembro x : m.values()) L.add(x.mid + ":" + x.v + ":" + (x.baja ? 1 : 0));
        Collections.sort(L);
        return hex(sha(String.join(",", L))).substring(0, 12);
    }

    /** Seña del hogar para las balizas (no deja deducir el hogar ni la clave). */
    synchronized String tag() { return hogar.isEmpty() ? "" : hex(sha("miramas:" + hogar)).substring(0, 12); }

    /* ===== mensajes ===== */

    /** Todo lo que conozco, en texto: una línea por persona. */
    synchronized String mensaje() {
        StringBuilder b = new StringBuilder();
        b.append(VER).append(' ').append(hogar).append(' ').append(yo).append('\n');
        for (Miembro x : m.values()) {
            if (x.v == 0 && !x.baja) continue;   // todavía no publicó nada
            b.append("M ").append(x.mid).append(' ').append(x.v).append(' ').append(x.baja ? 1 : 0).append(' ')
             .append(B64.enc(x.nombre.getBytes(StandardCharsets.UTF_8))).append(' ')
             .append(B64.enc(x.datos.getBytes(StandardCharsets.UTF_8))).append('\n');
        }
        return b.toString();
    }

    /** Me quedo con la versión más nueva de cada uno. Devuelve si cambió algo. Lo mío solo lo cambio yo (salvo una baja más nueva: me sacaron). */
    synchronized boolean fusionar(String txt) { return fusionar(txt, System.currentTimeMillis(), null); }

    /** Lo mismo, con la hora en que lo mandó (en el buzón, cuando lo dejó) y, si se sabe, de quién tiene que ser. */
    synchronized boolean fusionar(String txt, long cuando, String quien) {
        String[] L = txt.split("\n");
        if (L.length == 0) return false;
        String[] h = L[0].split(" ");
        if (h.length < 3 || !VER.equals(h[0]) || !hogar.equals(h[1])) return false;
        String de = h[2];
        if (quien != null && !quien.equals(de)) return false;
        boolean cambio = false;
        final boolean red = quien == null;
        for (int i = 1; i < L.length; i++) {
            String[] c = L[i].split(" ", -1);
            if (c.length < 6 || !"M".equals(c[0]) || c[1].isEmpty()) continue;
            long v;
            try { v = Long.parseLong(c[2]); } catch (NumberFormatException e) { continue; }
            boolean bj = "1".equals(c[3]);
            byte[] nb = B64.dec(c[4]), db = B64.dec(c[5]);
            if (nb == null || db == null) continue;
            if (c[1].equals(yo)) {
                Miembro me = m.get(yo);
                if (bj && (me == null || v > me.v)) { fuera = true; cambio = true; }
                continue;
            }
            Miembro x = m.get(c[1]);
            if (x != null && v <= x.v) continue;
            Miembro n = new Miembro();
            n.mid = c[1]; n.v = v; n.baja = bj;
            n.nombre = new String(nb, StandardCharsets.UTF_8);
            n.datos = bj ? "" : new String(db, StandardCharsets.UTF_8);
            n.visto = x != null ? x.visto : 0;
            m.put(n.mid, n);
            cambio = true;
        }
        Miembro d = m.get(de);
        if (d != null && !d.baja && !de.equals(yo) && (red || cuando > d.visto)) { d.visto = red ? cuando : Math.max(d.visto, cuando); cambio = true; }
        if (cambio) guardar();
        return cambio;
    }

    /* ===== el buzón (por internet) ===== */

    /** La dirección del hogar en el buzón: sale de la clave, así solo la conoce quien está en el hogar (las balizas no la dejan deducir). */
    synchronized String buzonId() { return listo() ? hex(sha("miramas-buzon " + hogar + " " + B64.enc(clave))) : ""; }

    /** Si esto cambia, tengo que volver a dejar lo mío: mi versión y las bajas que conozco. */
    synchronized String digestMio() {
        List<String> L = new ArrayList<>();
        for (Miembro x : m.values()) if (x.mid.equals(yo) || x.baja) L.add(x.mid + ":" + x.v + ":" + (x.baja ? 1 : 0));
        Collections.sort(L);
        return hex(sha(String.join(",", L))).substring(0, 12);
    }

    /** ¿Ya publiqué algo (o hay alguna baja)? Si no, no hay nada que dejar. */
    synchronized boolean tengoAlgo() {
        for (Miembro x : m.values()) if ((x.mid.equals(yo) && x.v > 0) || x.baja) return true;
        return false;
    }

    /** Lo que dejo en el buzón: todo lo que conozco, comprimido y cifrado (base64url). null si no estoy en un hogar. */
    String paraBuzon() throws Exception {
        String txt, aad;
        synchronized (this) {
            if (!listo()) return null;
            txt = mensaje();
            aad = VER_B + " " + hogar + " " + yo;
        }
        return B64.enc(cifrarB(gzip(txt.getBytes(StandardCharsets.UTF_8)), aad));
    }

    /** Lo que dejó otro en el buzón, a la hora del buzón. Devuelve si cambió algo (y avisa a la app). */
    boolean deBuzon(String quien, String d, long cuando) {
        String aad;
        synchronized (this) {
            if (!listo() || quien == null || quien.equals(yo)) return false;
            aad = VER_B + " " + hogar + " " + quien;
        }
        String txt;
        try { txt = new String(gunzip(descifrarB(B64.dec(d), aad)), StandardCharsets.UTF_8); } catch (Exception e) { return false; }
        boolean c = fusionar(txt, cuando, quien);
        if (c) avisar();
        return c;
    }

    private static byte[] gzip(byte[] b) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(o)) { z.write(b); }
        return o.toByteArray();
    }

    private static byte[] gunzip(byte[] b) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPInputStream z = new GZIPInputStream(new ByteArrayInputStream(b))) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = z.read(buf)) > 0) {
                o.write(buf, 0, n);
                if (o.size() > MAX) throw new Exception("largo");
            }
        }
        return o.toByteArray();
    }

    /* ===== cifrado: AES-256-GCM con la clave del hogar ===== */

    byte[] cifrar(String txt) throws Exception {
        String h;
        synchronized (this) { h = hogar; }
        return cifrarB(txt.getBytes(StandardCharsets.UTF_8), VER + " " + h);
    }

    String descifrar(byte[] b) throws Exception {
        String h;
        synchronized (this) { h = hogar; }
        return new String(descifrarB(b, VER + " " + h), StandardCharsets.UTF_8);
    }

    private byte[] cifrarB(byte[] pt, String aad) throws Exception {
        byte[] k, iv = new byte[12];
        synchronized (this) { k = clave; }
        rnd.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k, "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        byte[] ct = c.doFinal(pt);
        byte[] out = new byte[12 + ct.length];
        System.arraycopy(iv, 0, out, 0, 12);
        System.arraycopy(ct, 0, out, 12, ct.length);
        return out;
    }

    private byte[] descifrarB(byte[] b, String aad) throws Exception {
        if (b == null || b.length < 12 + 16) throw new Exception("corto");
        byte[] k;
        synchronized (this) { k = clave; }
        if (k == null) throw new Exception("sin clave");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k, "AES"), new GCMParameterSpec(128, b, 0, 12));
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return c.doFinal(b, 12, b.length - 12);
    }

    private static void escribir(DataOutputStream o, byte[] b) throws Exception { o.writeInt(b.length); o.write(b); o.flush(); }

    private static byte[] leer(DataInputStream i) throws Exception {
        int n = i.readInt();
        if (n <= 0 || n > MAX) throw new Exception("largo");
        byte[] b = new byte[n];
        i.readFully(b);
        return b;
    }

    /* ===== servidor: el otro celular se conecta, me manda lo suyo y le contesto con lo mío ===== */

    /** Abre el servidor (en un puerto libre). Devuelve el puerto. */
    synchronized int abrir() {
        if (ss != null && !ss.isClosed()) return ss.getLocalPort();
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(0));
        } catch (Exception e) { ss = null; return 0; }
        final ServerSocket s = ss;
        Thread t = new Thread(() -> {
            while (!s.isClosed()) {
                try {
                    final Socket c = s.accept();
                    new Thread(() -> atender(c), "hogar-cli").start();
                } catch (Exception e) { if (s.isClosed()) return; }
            }
        }, "hogar-srv");
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    synchronized int puerto() { return ss != null && !ss.isClosed() ? ss.getLocalPort() : 0; }

    synchronized void cerrar() {
        if (ss != null) { try { ss.close(); } catch (Exception e) { } ss = null; }
    }

    private void atender(Socket c) {
        boolean cambio = false;
        try {
            c.setSoTimeout(6000);
            DataInputStream in = new DataInputStream(c.getInputStream());
            DataOutputStream out = new DataOutputStream(c.getOutputStream());
            String txt = descifrar(leer(in));   // si no es de mi hogar, falla acá y se corta
            cambio = fusionar(txt);
            escribir(out, cifrar(mensaje()));
        } catch (Exception e) {
        } finally { try { c.close(); } catch (Exception e) { } }
        if (cambio) avisar();
    }

    /** Me conecto a otro celular del hogar: le mando lo mío y me quedo con lo suyo. */
    boolean sincronizar(String ip, int port) {
        if (!listo() || port <= 0) return false;
        boolean ok = false, cambio = false;
        try (Socket c = new Socket()) {
            c.connect(new InetSocketAddress(ip, port), 3000);
            c.setSoTimeout(6000);
            DataOutputStream out = new DataOutputStream(c.getOutputStream());
            DataInputStream in = new DataInputStream(c.getInputStream());
            escribir(out, cifrar(mensaje()));
            cambio = fusionar(descifrar(leer(in)));
            ok = true;
        } catch (Exception e) { }
        if (cambio) avisar();
        return ok;
    }

    private void avisar() {
        Aviso a = aviso;
        if (a != null) { try { a.cambio(fuera()); } catch (Exception e) { } }
    }

    /* ===== balizas: "acá estoy" por el Wi-Fi ===== */

    synchronized String baliza() {
        if (!listo() || puerto() == 0) return null;
        return "MIRA1 " + tag() + " " + yo + " " + puerto() + " " + digest();
    }

    /**
     * Llega una baliza: si es de mi hogar y no estamos al día (o hace rato que no hablamos), me conecto.
     * Para no conectarse los dos a la vez, arranca el de nombre interno menor; el otro espera un poco y se
     * conecta solo si siguen distintos. Devuelve el hilo que sincroniza (o null).
     */
    Thread oirBaliza(String txt, final String ip) {
        if (txt == null) return null;
        String[] c = txt.trim().split(" ");
        if (c.length != 5 || !"MIRA1".equals(c[0])) return null;
        final String mid = c[2], dg = c[4];
        final int port;
        try { port = Integer.parseInt(c[3]); } catch (NumberFormatException e) { return null; }
        final long now = System.currentTimeMillis();
        final boolean yoPrimero;
        synchronized (this) {
            if (!listo() || !tag().equals(c[1]) || mid.equals(yo)) return null;
            Miembro x = m.get(mid);
            boolean viejo = x == null || now - x.visto > 5 * 60000L;
            if (dg.equals(digest()) && !viejo) return null;
            Long t = intento.get(mid);
            if (t != null && now - t < 4000) return null;   // ya estoy en eso
            intento.put(mid, now);
            yoPrimero = yo.compareTo(mid) < 0;
        }
        Thread t = new Thread(() -> {
            if (!yoPrimero) {
                try { Thread.sleep(2500); } catch (InterruptedException e) { return; }
                synchronized (HogarNucleo.this) {
                    Miembro x = m.get(mid);
                    if (x != null && x.visto >= now) return;   // el otro ya se conectó
                }
            }
            sincronizar(ip, port);
        }, "hogar-sync");
        t.setDaemon(true);
        t.start();
        return t;
    }

    /* ===== con la app cerrada: una ventana de 5 segundos al empezar cada minuto, por el reloj ===== */
    /* Todos los celulares abren la ventana a la misma hora (la del reloj, que el celular pone en hora solo), así dos con
       la app cerrada se encuentran siempre en el minuto. La primera vez (al arrancar) se abre enseguida, por si hay alguien
       con la app abierta: en las revisiones cortas de la tele el servicio dura unos segundos y quizás no llega al minuto. */
    static final long VENTANA = 5000, CADA = 60000;

    /** Hasta cuándo escucho si arranco una ventana ahora; 0 si ahora no toca (y espero hasta proximaVentana). */
    static long ventana(long now, boolean primera) {
        if (primera) return now + VENTANA;
        long r = Math.floorMod(now, CADA);
        return r < VENTANA ? now - r + VENTANA : 0;
    }

    /** Cuándo empieza la próxima ventana (el comienzo del minuto que sigue). */
    static long proximaVentana(long now) { return now - Math.floorMod(now, CADA) + CADA; }

    /* ===== guardado: un archivo de texto chico ===== */

    private synchronized void cargar() {
        if (!arch.exists()) return;
        try (FileInputStream f = new FileInputStream(arch)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = f.read(buf)) > 0) bo.write(buf, 0, n);
            for (String l : new String(bo.toByteArray(), StandardCharsets.UTF_8).split("\n")) {
                String[] c = l.split(" ", -1);
                if (c.length < 2) continue;
                switch (c[0]) {
                    case "H": hogar = c[1]; break;
                    case "K": clave = B64.dec(c[1]); break;
                    case "Y": yo = c[1]; break;
                    case "F": fuera = "1".equals(c[1]); break;
                    case "M":
                        if (c.length < 7) break;
                        Miembro x = new Miembro();
                        x.mid = c[1];
                        try { x.v = Long.parseLong(c[2]); x.visto = Long.parseLong(c[4]); } catch (NumberFormatException e) { break; }
                        x.baja = "1".equals(c[3]);
                        byte[] nb = B64.dec(c[5]), db = B64.dec(c[6]);
                        x.nombre = nb == null ? "" : new String(nb, StandardCharsets.UTF_8);
                        x.datos = db == null ? "" : new String(db, StandardCharsets.UTF_8);
                        m.put(x.mid, x);
                        break;
                    default: break;
                }
            }
        } catch (Exception e) { }
    }

    private synchronized void guardar() {
        StringBuilder b = new StringBuilder();
        b.append("H ").append(hogar).append('\n');
        if (clave != null) b.append("K ").append(B64.enc(clave)).append('\n');
        b.append("Y ").append(yo).append('\n');
        b.append("F ").append(fuera ? 1 : 0).append('\n');
        for (Miembro x : m.values())
            b.append("M ").append(x.mid).append(' ').append(x.v).append(' ').append(x.baja ? 1 : 0).append(' ').append(x.visto).append(' ')
             .append(B64.enc(x.nombre.getBytes(StandardCharsets.UTF_8))).append(' ').append(B64.enc(x.datos.getBytes(StandardCharsets.UTF_8))).append('\n');
        File tmp = new File(arch.getPath() + ".tmp");
        try (FileOutputStream f = new FileOutputStream(tmp)) {
            f.write(b.toString().getBytes(StandardCharsets.UTF_8));
            f.getFD().sync();
        } catch (Exception e) { return; }
        if (!tmp.renameTo(arch)) { arch.delete(); tmp.renameTo(arch); }
    }

    /* ===== auxiliares ===== */

    private static byte[] sha(String s) {
        try { return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); } catch (Exception e) { return new byte[32]; }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }

    /** Base64 "url" sin relleno (java.util.Base64 recién está desde Android 8). */
    static final class B64 {
        private static final char[] A = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();
        private static final int[] I = new int[128];
        static {
            java.util.Arrays.fill(I, -1);
            for (int i = 0; i < A.length; i++) I[A[i]] = i;
            I['+'] = 62; I['/'] = 63;   // también acepta el base64 común
        }

        static String enc(byte[] b) {
            StringBuilder s = new StringBuilder((b.length * 4 + 2) / 3);
            int i = 0;
            for (; i + 2 < b.length; i += 3) {
                int v = (b[i] & 0xff) << 16 | (b[i + 1] & 0xff) << 8 | (b[i + 2] & 0xff);
                s.append(A[v >> 18 & 63]).append(A[v >> 12 & 63]).append(A[v >> 6 & 63]).append(A[v & 63]);
            }
            int r = b.length - i;
            if (r == 1) { int v = (b[i] & 0xff) << 16; s.append(A[v >> 18 & 63]).append(A[v >> 12 & 63]); }
            else if (r == 2) { int v = (b[i] & 0xff) << 16 | (b[i + 1] & 0xff) << 8; s.append(A[v >> 18 & 63]).append(A[v >> 12 & 63]).append(A[v >> 6 & 63]); }
            return s.toString();
        }

        static byte[] dec(String s) {
            if (s == null) return null;
            int n = s.length();
            while (n > 0 && s.charAt(n - 1) == '=') n--;
            if (n % 4 == 1) return null;
            ByteArrayOutputStream o = new ByteArrayOutputStream(n * 3 / 4);
            int acc = 0, bits = 0;
            for (int i = 0; i < n; i++) {
                char ch = s.charAt(i);
                int v = ch < 128 ? I[ch] : -1;
                if (v < 0) return null;
                acc = acc << 6 | v; bits += 6;
                if (bits >= 8) { bits -= 8; o.write(acc >> bits & 0xff); }
            }
            return o.toByteArray();
        }
    }
}
