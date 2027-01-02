package ar.miramas.app;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Las cuentas del marcado automático que no dependen de Android (así se pueden probar en la compu).
 *
 * Los capítulos que manda la app vienen como [id, duración en minutos, "T1·E3"], en el orden en que se ven.
 * Los videos que anota la Roku vienen como [duración, hasta dónde llegó, dónde arrancó], en milisegundos.
 */
final class Marcado {
    private Marcado() { }

    /** Duración del capítulo i (45 minutos si no se sabe). */
    static double rt(JSONArray eps, int i) {
        JSONArray e = eps == null ? null : eps.optJSONArray(i);
        double r = e == null ? 45 : e.optDouble(1, 45);
        return r > 0 ? r : 45;
    }

    /** Con cuántos capítulos seguidos (con la duración real de cada uno) cierra mejor un rato de m minutos: {n, suma de duraciones, diferencia}. */
    static double[] mejorN(JSONArray eps, double m) {
        double suma = 0, bd = -1, bs = 0;
        int bn = 0;
        for (int n = 1; eps != null && n <= eps.length() && n <= 12; n++) {
            suma += rt(eps, n - 1);
            double d = Math.abs(m - suma);
            if (bd < 0 || d < bd) { bd = d; bn = n; bs = suma; }
            if (suma > m + 120) break;
        }
        return new double[] { bn, bs, bd };
    }

    /**
     * Lo que la app aprendió de tus respuestas para esa tele: cuánto más que los capítulos suele quedar abierta la plataforma
     * (menús, pausas, el cartel de "¿Seguís viendo?"). 1 es lo mismo.
     */
    static double factor(JSONObject D, String tid) {
        JSONObject a = D == null ? null : D.optJSONObject("aprende");
        double f = a == null || tid == null ? 1 : a.optDouble(tid, 1);
        return f >= 0.8 && f <= 2 ? f : 1;
    }

    /**
     * Teles que no avisan si algo se reproduce: el rato se marca solo si cierra con capítulos enteros (contando lo que ya
     * habías visto del primero) y no son más de samTope seguidos. Devuelve los minutos para asignar, o 0 si hay que preguntar.
     */
    static long samMin(JSONObject D, JSONArray eps, long min, double f, double resto) {
        double[] b = mejorN(eps, min / f + resto);
        int n = (int) b[0];
        if (n < 1) return 0;
        double prom = b[1] / n;
        if (b[2] > Math.max(10, D.optDouble("samTol", 0.25) * prom)) return 0;
        if (n > D.optInt("samTope", 3)) return 0;
        return Math.max(1, Math.round(b[1] - resto));
    }

    /** Cuántos capítulos ofrecer cuando hay que preguntar: el que mejor cierra y el vecino que le sigue, de menor a mayor. */
    static JSONArray sugerir(JSONArray eps, long min, double f, double resto) {
        double m = min / f + resto;
        int n = (int) mejorN(eps, m)[0];
        JSONArray r = new JSONArray();
        if (n < 1) return r.put(1).put(2);
        double antes = n > 1 ? Math.abs(m - suma(eps, n - 1)) : -1;
        double despues = n < eps.length() ? Math.abs(m - suma(eps, n + 1)) : -1;
        int otro = antes < 0 ? (despues < 0 ? 0 : n + 1) : despues < 0 ? n - 1 : antes <= despues ? n - 1 : n + 1;
        if (otro > 0 && otro < n) r.put(otro);
        r.put(n);
        if (otro > n) r.put(otro);
        return r;
    }

    private static double suma(JSONArray eps, int n) {
        double s = 0;
        for (int i = 0; i < n; i++) s += rt(eps, i);
        return s;
    }

    /* ===== Roku: el reproductor avisa play o pausa, la duración del video y hasta dónde va ===== */

    private static final Pattern P_EST = Pattern.compile("<player[^>]*\\bstate=\"([^\"]*)\""),
        P_POS = Pattern.compile("<position>([^<]*)</position>"),
        P_DUR = Pattern.compile("<duration>([^<]*)</duration>"),
        P_VIVO = Pattern.compile("<is_live[^>]*>([^<]*)</is_live>");

    /** Lee la respuesta de query/media-player: {estado, posición en ms, duración en ms, "true" si es en vivo}. */
    static String[] rokuMedia(String xml) {
        if (xml == null) return null;
        Matcher e = P_EST.matcher(xml);
        if (!e.find()) return null;
        return new String[] { e.group(1).trim().toLowerCase(), String.valueOf(ms(P_POS, xml)), String.valueOf(ms(P_DUR, xml)), txt(P_VIVO, xml) };
    }

    private static long ms(Pattern p, String xml) {
        Matcher m = p.matcher(xml);
        if (!m.find()) return 0;
        String d = m.group(1).replaceAll("[^0-9]", "");
        try { return d.isEmpty() ? 0 : Long.parseLong(d); } catch (Exception x) { return 0; }
    }

    private static String txt(Pattern p, String xml) {
        Matcher m = p.matcher(xml);
        return m.find() ? m.group(1).trim().toLowerCase() : "";
    }

    /** Distinto video: otra duración, o volvió al principio después de haber llegado al final del anterior. */
    private static boolean sigue(JSONArray u, long dur, long ini) {
        return u != null && Math.abs(u.optLong(0) - dur) <= 5000 && (ini + 300000 >= u.optLong(1) || u.optLong(1) < 0.85 * u.optLong(0));
    }

    /** Anota lo que muestra el reproductor ahora en la lista de videos de la sesión. */
    static JSONArray anotarVid(JSONArray v, long dur, long pos) {
        if (v == null) v = new JSONArray();
        JSONArray u = v.length() > 0 ? v.optJSONArray(v.length() - 1) : null;
        try {
            if (sigue(u, dur, pos)) u.put(1, Math.max(u.optLong(1), pos));
            else v.put(new JSONArray().put(dur).put(pos).put(pos));
        } catch (Exception x) { }
        if (v.length() <= 40) return v;
        JSONArray w = new JSONArray();
        for (int i = v.length() - 40; i < v.length(); i++) w.put(v.opt(i));
        return w;
    }

    /** Une los videos de dos pedazos de la misma sesión (el Wi-Fi se cortó un rato). */
    static JSONArray unirVids(JSONArray a, JSONArray b) {
        JSONArray r = new JSONArray();
        for (int i = 0; a != null && i < a.length(); i++) r.put(a.opt(i));
        for (int i = 0; b != null && i < b.length(); i++) {
            JSONArray x = b.optJSONArray(i);
            if (x == null) continue;
            JSONArray u = r.length() > 0 ? r.optJSONArray(r.length() - 1) : null;
            try {
                if (i == 0 && sigue(u, x.optLong(0), x.optLong(2, x.optLong(1)))) u.put(1, Math.max(u.optLong(1), x.optLong(1)));
                else r.put(x);
            } catch (Exception e) { r.put(x); }
        }
        return r;
    }

    /**
     * Capítulos que llegaron al final: {cuántos, minutos vistos del último que quedó a medias}. Solo cuentan los videos de
     * 10 a 100 minutos (los avances y tráileres no). null si no hubo ninguno.
     */
    static double[] completos(JSONArray vids) {
        if (vids == null) return null;
        List<long[]> L = new ArrayList<>();
        for (int i = 0; i < vids.length(); i++) {
            JSONArray x = vids.optJSONArray(i);
            if (x == null) continue;
            long dur = x.optLong(0), max = x.optLong(1), ini = x.optLong(2, max);
            if (dur < 10 * 60000L || dur > 100 * 60000L) continue;
            long[] u = L.isEmpty() ? null : L.get(L.size() - 1);
            /* el mismo capítulo con un avance en el medio */
            if (u != null && Math.abs(u[0] - dur) <= 5000 && (ini + 300000 >= u[1] || u[1] < 0.85 * u[0])) u[1] = Math.max(u[1], max);
            else L.add(new long[] { dur, max, ini });
        }
        if (L.isEmpty()) return null;
        int n = 0;
        double parcial = 0;
        for (long[] v : L) {
            boolean fin = v[1] >= 0.85 * v[0] || v[0] - v[1] <= 240000;
            if (fin) { n++; parcial = 0; } else parcial = v[1] / 60000.0;
        }
        return new double[] { n, parcial };
    }
}
