package ar.miramas.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * El buzón del hogar por internet (el servidor está en buzon/ del repositorio): cada celular deja ahí todo lo que
 * conoce (comprimido y cifrado con la clave del hogar, ver HogarNucleo.paraBuzon) y se lleva lo de los demás, así
 * se sincronizan aunque no estén en el mismo Wi-Fi.
 *
 * Una vuelta: si cambió lo mío (mi versión o alguna baja) lo dejo; si no, cada 6 horas aviso "sigo acá" para que los
 * demás sepan que ando; después bajo lo que cambió desde la última vez.
 *
 * Esta clase no usa nada de Android: se prueba en una computadora (ver HogarBuzonJob para la parte de Android).
 */
final class HogarBuzon {
    static final long HOLA = 6 * 3600_000L;
    private static final int TIEMPO = 15000, MAX_RESP = 20 << 20;

    /** Dónde guardar por dónde voy (en Android, SharedPreferences). */
    interface Estado {
        String get(String k);
        void put(String k, String v);
    }

    static final class Res {
        boolean ok;          // hablé con el buzón
        int nuevos;          // de cuántos llegó algo nuevo
        boolean subi;        // dejé lo mío
        String error = "";
    }

    /** Una vuelta con el buzón. forzar: dejar lo mío aunque no haya cambiado (Sincronizar ahora, salir). */
    static Res ciclo(HogarNucleo n, String base, Estado st, boolean forzar) {
        Res r = new Res();
        if (base == null || base.isEmpty() || !n.listo()) { r.error = "sin hogar"; return r; }
        base = base.replaceAll("/+$", "");
        String id = n.buzonId(), yo = n.yo();
        if (!id.equals(st.get("id"))) {   // otro hogar (o el primero): empiezo de cero
            st.put("id", id); st.put("desde", "0"); st.put("mio", ""); st.put("subido", "0");
        }
        long now = System.currentTimeMillis();
        try {
            /* 1) lo mío */
            String dig = n.digestMio();
            if (n.tengoAlgo() && (forzar || !dig.equals(st.get("mio")))) {
                String d = n.paraBuzon();
                if (d != null) {
                    pedir("PUT", base + "/v1/" + id + "/" + yo, d);
                    st.put("mio", dig); st.put("subido", String.valueOf(now));
                    r.subi = true;
                }
            } else if (n.tengoAlgo() && now - num(st.get("subido")) > HOLA) {
                int c = estado("POST", base + "/v1/" + id + "/" + yo + "/hola");
                if (c == 404) {   // el buzón no tiene lo mío (se venció o es la primera vez): lo dejo entero
                    String d = n.paraBuzon();
                    if (d != null) { pedir("PUT", base + "/v1/" + id + "/" + yo, d); st.put("mio", dig); r.subi = true; }
                } else if (c != 200) throw new Exception("hola " + c);
                st.put("subido", String.valueOf(now));
            }
            /* 2) lo de los demás */
            String txt = pedir("GET", base + "/v1/" + id + "?desde=" + num(st.get("desde")), null);
            String[] L = txt.split("\n");
            String[] h = L.length > 0 ? L[0].trim().split(" ") : new String[0];
            if (h.length < 2 || !"MB1".equals(h[0])) throw new Exception("respuesta");
            long ahora = Long.parseLong(h[1]);
            for (int i = 1; i < L.length; i++) {
                String[] c = L[i].trim().split(" ");
                if (c.length != 3 || c[0].equals(yo)) continue;
                long t;
                try { t = Long.parseLong(c[1]); } catch (NumberFormatException e) { continue; }
                if (n.deBuzon(c[0], c[2], t)) r.nuevos++;
            }
            st.put("desde", String.valueOf(ahora));
            r.ok = true;
        } catch (Exception e) {
            r.error = String.valueOf(e.getMessage());
        }
        return r;
    }

    private static long num(String s) {
        try { return s == null ? 0 : Long.parseLong(s); } catch (NumberFormatException e) { return 0; }
    }

    /** Pide y devuelve el texto de la respuesta; si no es 200, lanza. */
    private static String pedir(String metodo, String url, String cuerpo) throws Exception {
        HttpURLConnection c = abrir(metodo, url, cuerpo);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new Exception(metodo + " " + code);
            return leer(c.getInputStream());
        } finally { c.disconnect(); }
    }

    private static int estado(String metodo, String url) throws Exception {
        HttpURLConnection c = abrir(metodo, url, "");
        try { return c.getResponseCode(); } finally { c.disconnect(); }
    }

    private static HttpURLConnection abrir(String metodo, String url, String cuerpo) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIEMPO);
        c.setReadTimeout(TIEMPO);
        c.setRequestMethod(metodo);
        c.setUseCaches(false);
        if (cuerpo != null) {
            byte[] b = cuerpo.getBytes(StandardCharsets.UTF_8);
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(b.length);
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            try (OutputStream o = c.getOutputStream()) { o.write(b); }
        }
        return c;
    }

    private static String leer(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        try (InputStream i = in) {
            while ((n = i.read(buf)) > 0) {
                o.write(buf, 0, n);
                if (o.size() > MAX_RESP) throw new Exception("largo");
            }
        }
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }
}
