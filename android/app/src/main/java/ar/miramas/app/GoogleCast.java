package ar.miramas.app;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Google Cast (puerto 8009): lo que usa Google Home para mostrar qué se está reproduciendo en una Google TV o un Chromecast.
 * Cualquier aparato de la red de casa puede preguntarlo, sin emparejar. Con las apps que lo informan (no todas: Netflix no)
 * la tele avisa si el video está en play o en pausa, en qué minuto va, cuánto dura y, si la app lo manda, la serie,
 * la temporada y el capítulo. Mirá+ solo pregunta: no manda nada a reproducir ni toca la tele.
 *
 * Cada mensaje va precedido por su largo (4 bytes) y es un CastMessage de protobuf con el contenido en JSON.
 *
 * Esta clase no usa nada de Android, para poder probarla en la compu contra una tele simulada.
 */
final class GoogleCast {
    static final int PUERTO = 8009;
    static final String NS_CON = "urn:x-cast-com.google.cast.tp.connection", NS_HB = "urn:x-cast-com.google.cast.tp.heartbeat",
        NS_REC = "urn:x-cast-com.google.cast.receiver", NS_MEDIA = "urn:x-cast-com.google.cast.media";
    private static final String YO = "sender-0", TELE = "receiver-0";
    /** Cada cuánto se pregunta de nuevo en qué minuto va (la tele solo avisa sola cuando cambia algo: play, pausa, otro video). */
    static long CADA = 20000;
    /** Cuánto se espera un mensaje antes de volver a revisar si hay que mandar el ping o preguntar el minuto. */
    static int ESPERA = 5000;

    /** Lo que está reproduciendo la tele. estado vacío: la app abierta no informa. */
    static final class Estado {
        String app = "", estado = "", serie = "", titulo = "";
        long pos, dur;
        int temporada, episodio;
        boolean vivo;
    }

    interface Oyente {
        void estado(Estado e);
        /** Si devuelve false, se corta la conexión. */
        boolean seguir();
    }

    /** Un mensaje de Cast: de quién, para quién, por qué canal y qué dice. */
    static final class Msg {
        final String origen, destino, ns, json;
        Msg(String origen, String destino, String ns, String json) { this.origen = origen; this.destino = destino; this.ns = ns; this.json = json; }
    }

    static void enviar(OutputStream o, String origen, String destino, String ns, String json) throws IOException {
        byte[] m = new GoogleTv.Pb().v(1, 0).s(2, origen).s(3, destino).s(4, ns).v(5, 0).s(6, json).bytes();
        byte[] b = new byte[4 + m.length];
        b[0] = (byte) (m.length >>> 24); b[1] = (byte) (m.length >>> 16); b[2] = (byte) (m.length >>> 8); b[3] = (byte) m.length;
        System.arraycopy(m, 0, b, 4, m.length);
        synchronized (o) { o.write(b); o.flush(); }
    }

    static Msg recibir(InputStream in) throws IOException {
        byte[] h = leer(in, 4);
        int n = ((h[0] & 0xff) << 24) | ((h[1] & 0xff) << 16) | ((h[2] & 0xff) << 8) | (h[3] & 0xff);
        if (n < 0 || n > 1 << 20) throw new IOException("mensaje muy grande");
        Map<Integer, List<Object>> m = GoogleTv.leerCampos(leer(in, n));
        return new Msg(GoogleTv.txt(m, 2), GoogleTv.txt(m, 3), GoogleTv.txt(m, 4), GoogleTv.txt(m, 6));
    }

    private static byte[] leer(InputStream in, int n) throws IOException {
        byte[] d = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(d, off, n - off);
            if (r < 0) throw new EOFException();
            off += r;
        }
        return d;
    }

    /**
     * La tele presenta un certificado propio que cambia seguido (así está hecho Cast), por eso no se puede guardar su huella
     * como con las otras teles. Solo se usa en direcciones de la casa y Mirá+ no manda nada privado: solo pregunta qué se reproduce.
     */
    static SSLSocket conectar(String ip, int puerto, int msTimeout) throws Exception {
        if (!Huellas.local(ip)) throw new IOException("La dirección no es de la red de casa");
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[] { new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) { }
            public void checkServerTrusted(X509Certificate[] c, String a) { }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        } }, new SecureRandom());
        java.net.Socket raw = new java.net.Socket();
        raw.connect(new InetSocketAddress(ip, puerto), msTimeout);
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, ip, puerto, true);
        s.setSoTimeout(msTimeout);
        s.startHandshake();
        return s;
    }

    /** Se queda escuchando hasta que la tele corta o seguir() da false. */
    static void escuchar(String ip, Oyente oy) throws Exception { escuchar(conectar(ip, PUERTO, 8000), oy); }

    static void escuchar(SSLSocket s, Oyente oy) throws Exception {
        try {
            s.setSoTimeout(ESPERA);
            OutputStream o = s.getOutputStream();
            InputStream in = s.getInputStream();
            int rid = 1;
            enviar(o, YO, TELE, NS_CON, "{\"type\":\"CONNECT\",\"origin\":{}}");
            enviar(o, YO, TELE, NS_REC, "{\"type\":\"GET_STATUS\",\"requestId\":" + (rid++) + "}");
            String trans = null, app = "";
            JSONObject media = null;  // lo último que mandó la app sobre el video (no siempre lo repite)
            long ping = System.currentTimeMillis(), pedido = ping, ultMsg = ping;
            while (oy.seguir()) {
                long now = System.currentTimeMillis();
                if (now - ping >= 5000) { enviar(o, YO, TELE, NS_HB, "{\"type\":\"PING\"}"); ping = now; }
                if (trans != null && now - pedido >= CADA) {
                    enviar(o, YO, trans, NS_MEDIA, "{\"type\":\"GET_STATUS\",\"requestId\":" + (rid++) + "}");
                    pedido = now;
                }
                Msg m;
                try { m = recibir(in); }
                catch (SocketTimeoutException e) {
                    if (System.currentTimeMillis() - ultMsg > 30000) return;  // la tele no contesta ni los ping: se cortó
                    continue;
                }
                catch (EOFException e) { return; }
                ultMsg = System.currentTimeMillis();
                JSONObject j;
                try { j = new JSONObject(m.json); } catch (Exception e) { continue; }
                String tipo = j.optString("type");
                if (NS_HB.equals(m.ns)) {
                    if ("PING".equals(tipo)) enviar(o, YO, m.origen, NS_HB, "{\"type\":\"PONG\"}");
                } else if (NS_REC.equals(m.ns) && "RECEIVER_STATUS".equals(tipo)) {
                    JSONObject st = j.optJSONObject("status");
                    JSONArray apps = st == null ? null : st.optJSONArray("applications");
                    String t = null;
                    app = "";
                    for (int i = 0; apps != null && i < apps.length(); i++) {
                        JSONObject a = apps.optJSONObject(i);
                        if (a == null || a.optBoolean("isIdleScreen", false)) continue;
                        app = a.optString("displayName", "");
                        if (tieneMedia(a)) t = a.optString("transportId", a.optString("sessionId", ""));
                        break;
                    }
                    if (t != null && !t.isEmpty()) {
                        if (!t.equals(trans)) {
                            trans = t;
                            media = null;
                            enviar(o, YO, trans, NS_CON, "{\"type\":\"CONNECT\",\"origin\":{}}");
                            enviar(o, YO, trans, NS_MEDIA, "{\"type\":\"GET_STATUS\",\"requestId\":" + (rid++) + "}");
                            pedido = System.currentTimeMillis();
                        }
                    } else {
                        trans = null;
                        media = null;
                        Estado e = new Estado();
                        e.app = app;
                        oy.estado(e);
                    }
                } else if (NS_MEDIA.equals(m.ns) && "MEDIA_STATUS".equals(tipo)) {
                    JSONArray st = j.optJSONArray("status");
                    Estado e = new Estado();
                    e.app = app;
                    if (st == null || st.length() == 0) { e.estado = "IDLE"; oy.estado(e); continue; }
                    JSONObject x = st.optJSONObject(0);
                    if (x == null) continue;
                    if (x.optJSONObject("media") != null) media = x.optJSONObject("media");
                    leerMedia(e, x, media);
                    oy.estado(e);
                } else if (NS_CON.equals(m.ns) && "CLOSE".equals(tipo) && m.origen.equals(trans)) {
                    trans = null;
                    media = null;
                }
            }
        } finally {
            try { s.close(); } catch (Exception e) { }
        }
    }

    private static boolean tieneMedia(JSONObject a) {
        JSONArray ns = a.optJSONArray("namespaces");
        for (int i = 0; ns != null && i < ns.length(); i++) {
            JSONObject n = ns.optJSONObject(i);
            if (n != null && NS_MEDIA.equals(n.optString("name"))) return true;
        }
        return false;
    }

    /** Arma el estado con lo que manda la app: play o pausa, minuto, duración y qué es. */
    static void leerMedia(Estado e, JSONObject x, JSONObject media) {
        e.estado = x.optString("playerState", "");
        e.pos = Math.round(x.optDouble("currentTime", 0) * 1000);
        if (media == null) return;
        double d = media.optDouble("duration", 0);
        e.dur = Double.isNaN(d) || d <= 0 ? 0 : Math.round(d * 1000);
        e.vivo = "LIVE".equals(media.optString("streamType", ""));
        JSONObject md = media.optJSONObject("metadata");
        if (md == null) return;
        e.serie = md.optString("seriesTitle", "").trim();
        e.titulo = md.optString("title", "").trim();
        e.temporada = md.optInt("season", md.optInt("seasonNumber", 0));
        e.episodio = md.optInt("episode", md.optInt("episodeNumber", 0));
    }
}
