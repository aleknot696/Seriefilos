package ar.miramas.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Convierte lo que registró la tele en episodios vistos sin abrir la app.
 * La app le pasa una foto de los datos ("datos": series en curso con sus próximos episodios,
 * reglas, eventos deportivos). Lo que resuelve queda en "resultados" para que la app lo
 * aplique la próxima vez que se abra, y se avisa con una notificación.
 * Es la misma lógica que tenía la app (regProcesar / regAsignar / samMin).
 */
public class Procesador {
    private static final String CANAL = "marcado";

    /** Une una sesión nueva con la anterior si es la misma app y el corte fue corto (Wi-Fi que se cayó). */
    static JSONArray agregarSesion(SharedPreferences p, JSONObject ses) throws Exception {
        JSONArray a = new JSONArray(p.getString("sesiones", "[]"));
        long corte = corteMs(p);
        JSONObject u = ultimaDe(a, clave(ses));
        if (u != null && u.optString("app").equals(ses.optString("app"))
                && ses.getLong("desde") - u.getLong("hasta") <= corte
                && ses.getLong("desde") >= u.getLong("hasta") - 1000
                && u.getLong("hasta") > p.getLong("p_hasta", 0)) {
            u.put("hasta", ses.getLong("hasta"));
            if (ses.has("rep")) u.put("rep", u.optLong("rep", 0) + ses.getLong("rep"));
            JSONArray t1 = u.optJSONArray("tramos"), t2 = ses.optJSONArray("tramos");
            if (t1 != null || t2 != null) {
                JSONArray t = t1 != null ? t1 : new JSONArray();
                for (int i = 0; t2 != null && i < t2.length(); i++) {
                    JSONArray x = t2.getJSONArray(i);
                    JSONArray ult = t.length() > 0 ? t.getJSONArray(t.length() - 1) : null;
                    // si se estaba reproduciendo antes y después del corte, la tele siguió: se cuenta todo junto
                    if (ult != null && x.getLong(0) - ult.getLong(1) <= corte) ult.put(1, x.getLong(1));
                    else t.put(x);
                }
                u.put("tramos", t);
            }
            JSONArray v2 = ses.optJSONArray("vids");
            if (v2 != null) u.put("vids", Marcado.unirVids(u.optJSONArray("vids"), v2));
            u.put("unida", u.optInt("unida", 0) + 1);
            return a;
        }
        a.put(ses);
        JSONArray b = new JSONArray();
        for (int i = Math.max(0, a.length() - 400); i < a.length(); i++) b.put(a.get(i));
        return b;
    }

    /** La tele la comparten varios del hogar: lo que se ve ahí se pregunta. */
    static boolean compartida(JSONObject D, String k) {
        JSONArray c = D.optJSONArray("comp");
        for (int i = 0; c != null && i < c.length(); i++) if (k.equals(c.optString(i))) return true;
        return false;
    }

    /** De qué tele es la sesión: su identificador (o, en las guardadas antes de que hubiera varias teles, la marca). */
    static String clave(JSONObject s) {
        String t = s.optString("tid", "");
        if (!t.isEmpty()) return t;
        String tv = s.optString("tv", "");
        return "google".equals(tv) ? "gtv0" : "roku".equals(tv) ? "roku0" : "samsung".equals(tv) ? "sam0" : "lg0";
    }

    private static JSONObject ultimaDe(JSONArray a, String k) throws Exception {
        for (int i = a.length() - 1; i >= 0; i--) {
            JSONObject s = a.getJSONObject(i);
            if (clave(s).equals(k)) return s;
        }
        return null;
    }

    static long corteMs(SharedPreferences p) {
        try { return (long) (new JSONObject(p.getString("datos", "{}")).optDouble("corte", 10) * 60000); }
        catch (Exception e) { return 600000; }
    }

    /** Procesa las sesiones ya cerradas (y que no pueden unirse con otra). Devuelve cuántos resultados nuevos hubo. */
    static synchronized int procesar(Context c) {
        SharedPreferences p = TeleServicio.prefs(c);
        String ds = p.getString("datos", "");
        if (ds.isEmpty()) return 0;
        try {
            JSONObject D = new JSONObject(ds);
            long now = System.currentTimeMillis(), corte = corteMs(p);
            long hasta = Math.max(p.getLong("p_hasta", 0), D.optLong("desde", 0));
            if (hasta == 0) { p.edit().putLong("p_hasta", now).apply(); return 0; }
            JSONArray ses = new JSONArray(p.getString("sesiones", "[]"));
            List<Pattern[]> pats = new ArrayList<>();
            List<String> svcs = new ArrayList<>();
            JSONArray ap = D.optJSONArray("apps");
            for (int i = 0; ap != null && i < ap.length(); i++) {
                try { pats.add(new Pattern[] { Pattern.compile(ap.getJSONArray(i).getString(0), Pattern.CASE_INSENSITIVE) }); svcs.add(ap.getJSONArray(i).getString(1)); }
                catch (Exception e) { }
            }
            JSONArray res = new JSONArray(p.getString("resultados", "[]"));
            int nuevos = 0;
            long maxH = hasta;
            for (int i = 0; i < ses.length(); i++) {
                JSONObject s = ses.getJSONObject(i);
                long sh = s.getLong("hasta");
                if (sh <= hasta) continue;
                String tv = s.optString("tv", "");
                /* Samsung, Google TV, las LG que no avisan si el video está en play y las Roku con plataformas que no informan:
                   solo se sabe el tiempo con la app abierta */
                boolean sam = !s.has("rep");
                // todavía se puede unir con lo que sigue: esperar
                if (now - sh <= corte) break;
                /* lo que esa tele tiene abierto ahora puede unirse con esta sesión: esperar */
                String kt = "t." + clave(s) + ".", vivo = p.getString(kt + "app", "");
                long vDesde = p.getLong(kt + "desde", 0);
                if (!vivo.isEmpty() && vivo.equals(s.optString("app")) && vDesde - sh <= corte && i == ultimoIndice(ses, clave(s))) break;
                maxH = Math.max(maxH, sh);
                String svc = "";
                for (int k = 0; k < pats.size(); k++) if (pats.get(k)[0].matcher(s.optString("app")).find()) { svc = svcs.get(k); break; }
                if (svc.isEmpty()) continue;
                List<long[]> T = new ArrayList<>();
                if (sam) { if (sh - s.getLong("desde") >= D.optDouble("samMin", 15) * 60000) T.add(new long[] { s.getLong("desde"), sh }); }
                else {
                    JSONArray tr = s.optJSONArray("tramos");
                    for (int k = 0; tr != null && k < tr.length(); k++) {
                        long a = tr.getJSONArray(k).getLong(0), b = tr.getJSONArray(k).getLong(1);
                        if (b - a >= D.optDouble("tramoMin", 5) * 60000) T.add(new long[] { a, b });
                    }
                }
                if (T.isEmpty()) {
                    /* Roku: capítulos que llegaron al final aunque con tantas pausas que ningún rato seguido pasó el mínimo */
                    double[] cv0 = sam ? null : Marcado.completos(s.optJSONArray("vids"));
                    if (cv0 == null || cv0[0] < 1) continue;
                    T.add(new long[] { s.getLong("desde"), sh });
                }
                long serie = 0, i0 = 0;
                JSONArray TS = new JSONArray();
                for (long[] t : T) {
                    String ev = evento(D, svc, t[0], t[1]);
                    if (ev != null) {
                        res.put(new JSONObject().put("tipo", "preg").put("svc", svc).put("min", Math.round((t[1] - t[0]) / 60000.0)).put("t", t[0])
                            .put("T", new JSONArray().put(new JSONArray().put(t[0]).put(t[1]))).put("ev", ev).put("sam", sam).put("tv", tv).put("tid", clave(s)).put("paso", s.optBoolean("paso", false)));
                        nuevos++;
                    } else { if (serie == 0) i0 = t[0]; serie += t[1] - t[0]; TS.put(new JSONArray().put(t[0]).put(t[1])); }
                }
                if (serie == 0) continue;
                long min = Math.round(serie / 60000.0);
                /* una tele compartida en el hogar: no se anota sola, se pregunta de quién era */
                boolean comp = compartida(D, clave(s));
                /* películas pendientes en esa plataforma: un rato largo y seguido es la película */
                JSONObject peli = comp ? null : peliDe(D, svc);
                if (peli != null) {
                    long largo = 0;
                    for (int k = 0; k < TS.length(); k++) largo = Math.max(largo, TS.getJSONArray(k).getLong(1) - TS.getJSONArray(k).getLong(0));
                    double dur = peli.optDouble("dur", 110);
                    boolean hayS = tieneSerie(D, svc);
                    if (!hayS && min >= dur * (sam ? 0.7 : 0.6)) {
                        res.put(new JSONObject().put("tipo", "peli").put("pid", peli.optLong("id")).put("t_", peli.optString("t")).put("svc", svc).put("min", min).put("t", i0).put("T", TS).put("sam", sam).put("tv", tv).put("tid", clave(s)).put("paso", s.optBoolean("paso", false)));
                        quitarPeli(D, peli.optLong("id"));
                        nuevos++;
                        continue;
                    }
                    if (!hayS || largo >= Math.max(70, dur * 0.6) * 60000L) {
                        res.put(new JSONObject().put("tipo", "preg").put("svc", svc).put("min", min).put("t", i0).put("T", TS).put("sam", sam).put("tv", tv).put("tid", clave(s)).put("paso", s.optBoolean("paso", false)).put("peli", peli.optLong("id")).put("peliT", peli.optString("t")));
                        nuevos++;
                        continue;
                    }
                }
                JSONObject w = comp ? null : unica(D, svc);
                JSONArray eps = w != null ? w.optJSONArray("eps") : null;
                boolean hayEps = w != null && eps != null && eps.length() > 0;
                String tid = clave(s);
                /* Google TV con una app que dice qué serie, temporada y capítulo es: se marca hasta ese capítulo, en la serie que sea */
                JSONObject ps = !sam && !comp ? Marcado.porSerie(D, svc, s.optJSONArray("vids")) : null;
                JSONArray ex = ps != null ? ps.optJSONArray("ex") : null;
                if (ex != null && (ex.length() > 0 || ps.optInt("ajenos") > 0)) {
                    for (int k = 0; k < ex.length(); k++) {
                        JSONObject x = ex.getJSONObject(k), wx = serie(D, x.optString("wid"));
                        if (wx == null) continue;
                        res.put(asignarN(D, wx, x.optInt("k") + 1, x.optDouble("parcial", 0), i0, min).put("T", TS).put("tv", tv).put("tid", tid).put("paso", s.optBoolean("paso", false)));
                        nuevos++;
                    }
                    /* lo que no dijo qué era se cuenta como antes; lo que era otra cosa (una serie que no seguís) no se marca */
                    double[] cs = hayEps ? Marcado.completos(ps.optJSONArray("sin")) : null;
                    if (cs != null) {
                        res.put(asignarN(D, w, (int) cs[0], cs[1], i0, min).put("T", TS).put("tv", tv).put("tid", tid).put("paso", s.optBoolean("paso", false)));
                        nuevos++;
                    }
                    continue;
                }
                /* Roku (o Google TV) que avisó qué video se reproducía: se marcan los capítulos que llegaron al final */
                double[] cv = hayEps && !sam ? Marcado.completos(s.optJSONArray("vids")) : null;
                if (cv != null) {
                    res.put(asignarN(D, w, (int) cv[0], cv[1], i0, min).put("T", TS).put("tv", tv).put("tid", tid).put("paso", s.optBoolean("paso", false)));
                    nuevos++;
                    continue;
                }
                double f = Marcado.factor(D, tid), r0 = w != null ? w.optDouble("resto", 0) : 0;
                long mm = !hayEps ? 0 : sam ? Marcado.samMin(D, eps, min, f, r0) : min;
                if (mm > 0) res.put(asignar(D, w, mm, i0, sam, min).put("T", TS).put("tv", tv).put("tid", tid).put("paso", s.optBoolean("paso", false)));
                else {
                    JSONObject q = new JSONObject().put("tipo", "preg").put("qid", tid + "." + i0).put("svc", svc).put("min", min).put("t", i0).put("T", TS).put("sam", sam)
                        .put("tv", tv).put("tid", tid).put("paso", s.optBoolean("paso", false));
                    /* si se sabe qué serie era, se pregunta cuántos capítulos, con los que mejor cierran como opciones */
                    if (hayEps && sam) q.put("wid", w.optString("id")).put("wt", w.optString("t")).put("sug", Marcado.sugerir(eps, min, f, r0));
                    res.put(q);
                }
                nuevos++;
            }
            SharedPreferences.Editor e = p.edit().putLong("p_hasta", maxH).putString("datos", D.toString());
            if (nuevos > 0) e.putString("resultados", res.toString());
            e.apply();
            if (nuevos > 0) avisar(c, D, res);
            return nuevos;
        } catch (Exception e) { return 0; }
    }

    private static int ultimoIndice(JSONArray a, String k) throws Exception {
        for (int i = a.length() - 1; i >= 0; i--) if (clave(a.getJSONObject(i)).equals(k)) return i;
        return -1;
    }

    /** La primera película pendiente de esa plataforma (la app manda solo las que se pueden ver ahí). */
    private static JSONObject peliDe(JSONObject D, String svc) throws Exception {
        JSONArray P = D.optJSONArray("pelis");
        for (int i = 0; P != null && i < P.length(); i++) if (svc.equals(P.getJSONObject(i).optString("svc"))) return P.getJSONObject(i);
        return null;
    }

    private static boolean tieneSerie(JSONObject D, String svc) throws Exception {
        JSONArray S = D.optJSONArray("series");
        for (int i = 0; S != null && i < S.length(); i++) {
            JSONObject w = S.getJSONObject(i);
            JSONArray e = w.optJSONArray("eps");
            if (svc.equals(w.optString("svc")) && e != null && e.length() > 0) return true;
        }
        return false;
    }

    static void quitarPeli(JSONObject D, long id) throws Exception {
        JSONArray P = D.optJSONArray("pelis"), q = new JSONArray();
        for (int i = 0; P != null && i < P.length(); i++) if (P.getJSONObject(i).optLong("id") != id) q.put(P.get(i));
        D.put("pelis", q);
    }

    /** Para la notificación del seguimiento cuando hay varias series posibles. */
    static final String VARIAS = "\u0001varias";

    /** A qué se va a sumar lo que estás mirando en esa plataforma: la serie (o la película), VARIAS si hay que preguntar, "" si no hay nada. */
    static String queAnoto(JSONObject D, String svc) {
        try {
            JSONObject w = unica(D, svc);
            if (w != null) return w.optString("t");
            int n = 0;
            JSONArray S = D.optJSONArray("series");
            for (int i = 0; S != null && i < S.length(); i++) {
                JSONObject x = S.getJSONObject(i);
                JSONArray e = x.optJSONArray("eps");
                if (svc.equals(x.optString("svc")) && ((e != null && e.length() > 0) || x.optBoolean("err", false))) n++;
            }
            if (n > 1) return VARIAS;
            JSONObject p = peliDe(D, svc);
            if (p != null) return p.optString("t");
        } catch (Exception e) { }
        return "";
    }

    private static JSONObject serie(JSONObject D, String id) throws Exception {
        JSONArray S = D.optJSONArray("series");
        for (int i = 0; S != null && i < S.length(); i++) if (id.equals(S.getJSONObject(i).optString("id"))) return S.getJSONObject(i);
        return null;
    }

    /** La única serie de esa plataforma con algo por ver; si hay varias (o ninguna) hay que preguntar. */
    private static JSONObject unica(JSONObject D, String svc) throws Exception {
        JSONArray S = D.optJSONArray("series");
        JSONObject r = null;
        for (int i = 0; S != null && i < S.length(); i++) {
            JSONObject w = S.getJSONObject(i);
            if (!svc.equals(w.optString("svc"))) continue;
            /* a una serie sin nada por ver (al día, o terminada y esperando que la persona lo confirme) no se le puede atribuir lo que se miró,
               salvo que no se hayan podido cargar sus capítulos: ahí no se sabe */
            JSONArray pend = w.optJSONArray("eps");
            if ((pend == null || pend.length() == 0) && !w.optBoolean("err", false)) continue;
            if (r != null) return null;
            r = w;
        }
        return r;
    }

    /** Evento de un deporte que sigue el usuario, por esa plataforma, que se superpone con el tramo. */
    private static String evento(JSONObject D, String svc, long a, long b) throws Exception {
        JSONArray E = D.optJSONArray("ev");
        String best = null;
        long bo = 0;
        for (int i = 0; E != null && i < E.length(); i++) {
            JSONArray x = E.getJSONArray(i);
            JSONArray sv = x.getJSONArray(3);
            boolean ok = false;
            for (int k = 0; k < sv.length(); k++) if (svc.equals(sv.getString(k))) ok = true;
            if (!ok) continue;
            long o = Math.min(b, x.getLong(1)) - Math.max(a, x.getLong(0));
            if (o > bo) { bo = o; best = x.getString(2); }
        }
        return bo >= Math.min(15 * 60000L, (b - a) / 2) ? best : null;
    }

    /** Roku con el reproductor: marca los capítulos que llegaron al final; lo que quedó a medias es lo visto del siguiente. */
    private static JSONObject asignarN(JSONObject D, JSONObject w, int n, double parcial, long t, long minReal) throws Exception {
        JSONArray eps = w.getJSONArray("eps"), hechos = new JSONArray(), resto = new JSONArray();
        String ult = "";
        double rts = 0;
        for (int k = 0; k < eps.length(); k++) {
            JSONArray e = eps.getJSONArray(k);
            if (k < n) { hechos.put(e.get(0)); ult = e.optString(2, ""); rts += Marcado.rt(eps, k); }
            else resto.put(e);
        }
        boolean mas = w.optBoolean("mas", false);
        double c = parcial > 0 ? parcial : hechos.length() > 0 ? 0 : w.optDouble("resto", 0);
        if (resto.length() == 0 && !mas) c = 0;
        else if (resto.length() > 0) c = Math.min(c, Marcado.rt(resto, 0) * 0.9);
        w.put("eps", resto).put("resto", c);
        boolean fin = resto.length() == 0 && !mas && !w.optBoolean("sigue", false) && hechos.length() > 0;
        return new JSONObject().put("tipo", "hecho").put("wid", w.optString("id")).put("t_", w.optString("t")).put("eps", hechos)
            .put("min", minReal).put("t", t).put("sam", false).put("ult", ult).put("resto", c).put("fin", fin).put("rts", Math.round(rts)).put("exacto", true);
    }

    private static JSONObject asignar(JSONObject D, JSONObject w, long min, long t, boolean sam, long minReal) throws Exception {
        JSONArray eps = w.getJSONArray("eps"), hechos = new JSONArray();
        double c = w.optDouble("resto", 0) + min, frac = D.optDouble("epFrac", 0.2);
        int k = 0;
        String ult = "";
        double rts = 0;
        for (; k < eps.length(); k++) {
            JSONArray e = eps.getJSONArray(k);
            double rt = e.optDouble(1, 45);
            if (rt <= 0) rt = 45;
            if (c + rt * frac < rt) break;
            hechos.put(e.get(0));
            ult = e.optString(2, "");
            rts += rt;
            c = Math.max(0, c - rt);
        }
        JSONArray resto = new JSONArray();
        for (int i = k; i < eps.length(); i++) resto.put(eps.get(i));
        /* Lo que sobra puede ser el comienzo del capítulo que sigue o un capítulo más largo de lo que figura, y los minutos no dicen cuál.
           Sin capítulo siguiente no hay a qué sumarlo; y después de marcar nunca se guarda más que el tope, así no se acumula de una noche
           a la otra hasta marcar un capítulo que no viste. ("mas": la app mandó solo los primeros capítulos y todavía quedan más por ver.) */
        boolean mas = w.optBoolean("mas", false);
        if (resto.length() == 0 && !mas) c = 0;
        else if (hechos.length() > 0) c = Math.min(c, D.optDouble("restoMax", 15));
        w.put("eps", resto).put("resto", c);
        boolean fin = resto.length() == 0 && !mas && !w.optBoolean("sigue", false) && hechos.length() > 0;
        return new JSONObject().put("tipo", "hecho").put("wid", w.optString("id")).put("t_", w.optString("t")).put("eps", hechos)
            .put("min", minReal).put("t", t).put("sam", sam).put("ult", ult).put("resto", c).put("fin", fin).put("rts", Math.round(rts));
    }

    private static void avisar(Context c, JSONObject D, JSONArray res) {
        try {
            JSONObject no = D.optJSONObject("noti");
            if (no != null && !no.optBoolean("marc", true)) return;  // apagado en Ajustes > Notificaciones
            List<String> L = new ArrayList<>();
            int preg = 0;
            JSONObject cuantos = null;
            JSONObject nom = D.optJSONObject("nombres");
            for (int i = 0; i < res.length(); i++) {
                JSONObject r = res.getJSONObject(i);
                if ("peli".equals(r.optString("tipo"))) L.add("Marqué " + r.optString("t_") + " como vista (" + r.optLong("min") + " min)");
                else if ("hecho".equals(r.optString("tipo"))) {
                    int n = r.getJSONArray("eps").length();
                    if (n > 0 && r.optBoolean("fin")) L.add("¿Terminaste " + r.optString("t_") + "? Abrí Mirá+ para confirmarlo");
                    else if (n > 0) L.add("Marqué " + n + (n == 1 ? " episodio de " : " episodios de ") + r.optString("t_") + (r.optString("ult").isEmpty() ? "" : " (vas por " + r.optString("ult").replace("·", " ") + ")"));
                } else {
                    preg++;
                    String sv = nom != null ? nom.optString(r.optString("svc"), r.optString("svc")) : r.optString("svc");
                    if (!r.has("ev") && !r.has("peliT") && r.has("sug")) {
                        L.add("¿Cuántos capítulos de " + r.optString("wt") + " viste? (" + sv + ", " + r.optLong("min") + " min)");
                        cuantos = r;
                    } else
                    L.add(r.has("ev") ? "¿Viste " + r.optString("ev") + "?" : r.has("peliT") ? "¿Viste " + r.optString("peliT") + "? (" + sv + ", " + r.optLong("min") + " min)" : "¿Qué viste en " + sv + "? (" + r.optLong("min") + " min)");
                }
            }
            if (L.isEmpty()) return;
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel(CANAL, "Episodios marcados por la tele", NotificationManager.IMPORTANCE_LOW));
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            /* tocarla abre Inicio, donde están las tarjetas de lo que marcó la tele */
            PendingIntent abrir = PendingIntent.getActivity(c, 3, new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).putExtra("ir", "inicio")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP), fl);
            String tit = preg > 0 && preg == L.size() ? "Tengo una pregunta sobre lo que viste" : "¿Está bien lo que anoté?";
            NotificationCompat.InboxStyle st = new NotificationCompat.InboxStyle();
            for (String s : L) st.addLine(s);
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, CANAL)
                .setSmallIcon(R.drawable.ic_stat_miramas)
                .setContentTitle(tit)
                .setContentText(L.size() == 1 ? L.get(0) : L.get(0) + " y " + (L.size() - 1) + " más")
                .setStyle(st)
                .setContentIntent(abrir)
                .setAutoCancel(true);
            /* una sola pregunta de cuántos capítulos: se contesta desde la notificación */
            if (L.size() == 1 && cuantos != null) {
                JSONArray sug = cuantos.optJSONArray("sug");
                for (int i = 0; sug != null && i < sug.length() && i < 2; i++) {
                    int n = sug.optInt(i);
                    if (n < 1) continue;
                    b.addAction(0, n == 1 ? "1 capítulo" : n + " capítulos", PendingIntent.getBroadcast(c, 80 + i, Pregunta.cuantosIntent(c, cuantos, n), fl));
                }
                b.addAction(0, "Otra cosa", PendingIntent.getBroadcast(c, 83, Pregunta.cuantosIntent(c, cuantos, 0), fl));
            }
            nm.notify(8, b.build());
        } catch (Exception e) { }
    }
}
