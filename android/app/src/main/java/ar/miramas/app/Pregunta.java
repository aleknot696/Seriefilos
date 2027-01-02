package ar.miramas.app;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import java.util.Calendar;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * La pregunta de la noche, a la hora del aviso diario: una sola notificación con lo que estás viendo
 * (sin lo que ya marcaste ese día ni lo que hace más de una semana que no ves). Con el seguimiento de la tele
 * andando, solo pregunta por lo que la tele no registró. Los botones "Sí, lo vi" y "No vi nada" no abren la app:
 * la app lo aplica cuando se abre (como el resto del seguimiento).
 */
public class Pregunta extends BroadcastReceiver {
    static final String HORA = "ar.miramas.app.PREGUNTA", VI = "ar.miramas.app.VI", PELI = "ar.miramas.app.PELI", CUANTOS = "ar.miramas.app.CUANTOS";
    private static final String CANAL = "pregunta";
    /** la pregunta de la noche es una sola notificación */
    static final int NID = 11;

    private static int fl() { return PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0); }

    static void programar(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = PendingIntent.getBroadcast(c, 51, new Intent(c, Pregunta.class).setAction(HORA), fl());
        String h = "";
        try { h = new JSONObject(TeleServicio.prefs(c).getString("datos", "{}")).optString("aviso", ""); } catch (Exception e) { }
        if (!h.matches("\\d{1,2}:\\d{2}")) { am.cancel(pi); return; }
        Calendar k = Calendar.getInstance();
        k.set(Calendar.HOUR_OF_DAY, Integer.parseInt(h.split(":")[0]));
        k.set(Calendar.MINUTE, Integer.parseInt(h.split(":")[1]));
        k.set(Calendar.SECOND, 0);
        if (k.getTimeInMillis() <= System.currentTimeMillis() + 30000) k.add(Calendar.DAY_OF_YEAR, 1);
        if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, k.getTimeInMillis(), pi);
        else am.set(AlarmManager.RTC_WAKEUP, k.getTimeInMillis(), pi);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i != null ? i.getAction() : null;
        try {
            if (HORA.equals(a)) { programar(c); preguntar(c); }
            else if (VI.equals(a)) marcar(c, i.getStringExtra("wid"), i.getIntExtra("n", 1), i.getIntExtra("nid", 0));
            else if (PELI.equals(a)) marcarPeli(c, i.getLongExtra("pid", 0), i.getStringExtra("t"), i.getIntExtra("nid", 0));
            else if (CUANTOS.equals(a)) cuantos(c, i.getStringExtra("qid"), i.getStringExtra("wid"), i.getIntExtra("n", 0), i.getLongExtra("min", 0), i.getStringExtra("tid"));
            else programar(c);
        } catch (Exception e) { }
    }

    /** ¿La tele registró hoy esa plataforma? */
    private static boolean registrada(SharedPreferences p, JSONObject D, String svc, long desde) throws Exception {
        JSONArray ses = new JSONArray(p.getString("sesiones", "[]")), ap = D.optJSONArray("apps");
        for (int i = ses.length() - 1; i >= 0; i--) {
            JSONObject s = ses.getJSONObject(i);
            if (s.optLong("hasta") < desde) break;
            for (int k = 0; ap != null && k < ap.length(); k++) {
                JSONArray x = ap.getJSONArray(k);
                if (!svc.equals(x.optString(1))) continue;
                try { if (Pattern.compile(x.getString(0), Pattern.CASE_INSENSITIVE).matcher(s.optString("app")).find()) return true; } catch (Exception e) { }
            }
        }
        // también lo que ya resolvió el seguimiento y la app todavía no aplicó
        String vivo = TeleServicio.abiertas(p);
        for (int k = 0; ap != null && k < ap.length(); k++) {
            JSONArray x = ap.getJSONArray(k);
            if (svc.equals(x.optString(1))) try { if (Pattern.compile(x.getString(0), Pattern.CASE_INSENSITIVE).matcher(vivo).find()) return true; } catch (Exception e) { }
        }
        return false;
    }

    static void preguntar(Context c) throws Exception {
        SharedPreferences p = TeleServicio.prefs(c);
        JSONObject D = new JSONObject(p.getString("datos", "{}"));
        JSONArray S = D.optJSONArray("series"), P = D.optJSONArray("pelis");
        /* con el seguimiento de la tele andando pregunta solo por lo que la tele no registró; sin tele o en pausa, por todo */
        boolean tv = p.getBoolean("activo", false) && TeleServicio.hayTipo(c, "lg", "samsung", "google", "roku");
        JSONObject nt = D.optJSONObject("noti");
        if (tv && nt != null && !nt.optBoolean("preg", true)) return;  // apagado en Ajustes > Notificaciones
        Calendar k = Calendar.getInstance();
        String hoy = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(k.getTime());
        k.set(Calendar.HOUR_OF_DAY, 0); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0);
        long desde = k.getTimeInMillis() - 3 * 3600000L;  // incluye lo de la madrugada
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        /* de versiones anteriores: una notificación por serie o película */
        JSONObject nids = new JSONObject(p.getString("nids", "{}"));
        if (nids.length() > 0) {
            java.util.Iterator<String> it = nids.keys();
            while (it.hasNext()) { try { nm.cancel(nids.getInt(it.next())); } catch (Exception e) { } }
            p.edit().remove("nids").apply();
        }
        java.util.List<JSONObject> ser = new java.util.ArrayList<>(), pel = new java.util.ArrayList<>();
        /* las películas, como antes, solo con la tele (sin tele no hay cómo saber si la viste) */
        for (int i = 0; tv && P != null && i < P.length(); i++) {
            JSONObject m = P.getJSONObject(i);
            if (m.optBoolean("ahora", false) && !registrada(p, D, m.optString("svc"), desde)) pel.add(m);
        }
        for (int i = 0; S != null && i < S.length(); i++) {
            JSONObject s = S.getJSONObject(i);
            JSONArray eps = s.optJSONArray("eps");
            boolean reg = tv && registrada(p, D, s.optString("svc"), desde);
            if (PreguntaElegir.serie(s.optBoolean("ahora", true), eps == null ? 0 : eps.length(), s.optString("ul", ""), s.optString("uv", ""), hoy, reg)) ser.add(s);
        }
        if (ser.isEmpty() && pel.isEmpty()) { nm.cancel(NID); return; }
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel(CANAL, "¿Qué viste hoy?", NotificationManager.IMPORTANCE_DEFAULT));
        /* tocarla abre "¿Qué viste hoy?" en la app */
        Intent hoyI = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).putExtra("ir", "hoy").putExtra("nid", NID)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent abrir = PendingIntent.getActivity(c, NID * 10 + 5, hoyI, fl());
        PendingIntent no = PendingIntent.getBroadcast(c, NID * 10, new Intent(c, Pregunta.class).setAction(VI).putExtra("wid", "").putExtra("n", 0).putExtra("nid", NID), fl());
        String tit, txt;
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, CANAL)
            .setSmallIcon(R.drawable.ic_stat_miramas)
            .setContentIntent(abrir)
            .setAutoCancel(true);
        if (pel.isEmpty() && ser.size() == 1) {
            JSONObject s = ser.get(0);
            int q = s.getJSONArray("eps").length();
            String n = s.optString("t"), wid = s.optString("id");
            if (q == 1 && !s.optBoolean("mas", false)) {
                boolean sigue = s.optBoolean("sigue", false);
                tit = sigue ? "¿Viste el capítulo nuevo de " + n + "?" : "¿Viste el último capítulo de " + n + "?";
                txt = (tv ? "La tele no lo registró hoy. " : "") + (sigue ? "Si lo viste, lo marco." : "Si lo viste, la doy por terminada.");
                b.addAction(0, "Sí, lo vi", PendingIntent.getBroadcast(c, NID * 10 + 1, new Intent(c, Pregunta.class).setAction(VI).putExtra("wid", wid).putExtra("n", 1).putExtra("nid", NID), fl()));
                b.addAction(0, "No", no);
            } else {
                tit = "¿Viste " + n + "?";
                txt = tv ? "La tele no la registró hoy. Si la viste en otro lado, marcá los capítulos." : "Tocá para marcar los capítulos que viste.";
                b.addAction(0, "Marcar capítulos", abrir);
                b.addAction(0, "No vi nada", no);
            }
        } else if (ser.isEmpty() && pel.size() == 1) {
            JSONObject m = pel.get(0);
            tit = "¿Viste " + m.optString("t") + "?";
            txt = (tv ? "La tele no la registró hoy. " : "") + "Si la viste, la marco como vista.";
            b.addAction(0, "Sí, la vi", PendingIntent.getBroadcast(c, NID * 10 + 2, new Intent(c, Pregunta.class).setAction(PELI).putExtra("pid", m.optLong("id")).putExtra("t", m.optString("t")).putExtra("nid", NID), fl()));
            b.addAction(0, "No", no);
        } else {
            java.util.List<String> L = new java.util.ArrayList<>();
            for (JSONObject s : ser) L.add(s.optString("t"));
            for (JSONObject m : pel) L.add(m.optString("t"));
            tit = "¿Qué viste hoy?";
            txt = (tv ? "La tele no registró " + PreguntaElegir.lista(L, " ni ") + "." : PreguntaElegir.lista(L) + ".") + " Tocá para marcar lo que viste.";
            b.addAction(0, "Marcar", abrir);
            b.addAction(0, "No vi nada", no);
        }
        b.setContentTitle(tit).setContentText(txt).setStyle(new NotificationCompat.BigTextStyle().bigText(txt));
        nm.notify(NID, b.build());
    }

    /** "No vi nada" / "No": cuenta como respuesta (así la app no te vuelve a preguntar por esa noche). */
    static void respondio(Context c) throws Exception {
        synchronized (Procesador.class) {
            SharedPreferences p = TeleServicio.prefs(c);
            JSONArray res = new JSONArray(p.getString("resultados", "[]"));
            res.put(new JSONObject().put("tipo", "resp").put("t", System.currentTimeMillis()));
            p.edit().putString("resultados", res.toString()).apply();
        }
    }

    /** "Sí, la vi" desde la notificación: la app la marca como vista cuando se abre. */
    static void marcarPeli(Context c, long pid, String t, int nid) throws Exception {
        if (pid == 0) respondio(c);
        else synchronized (Procesador.class) {
            SharedPreferences p = TeleServicio.prefs(c);
            JSONObject D = new JSONObject(p.getString("datos", "{}"));
            Procesador.quitarPeli(D, pid);
            JSONArray res = new JSONArray(p.getString("resultados", "[]"));
            res.put(new JSONObject().put("tipo", "peli").put("manual", true).put("pid", pid).put("t_", t == null ? "" : t).put("min", 0).put("t", System.currentTimeMillis()));
            p.edit().putString("datos", D.toString()).putString("resultados", res.toString()).apply();
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nid != 0) nm.cancel(nid);
    }

    /** Botón de la notificación del seguimiento: "n capítulos" de esa serie (0: era otra cosa). */
    static Intent cuantosIntent(Context c, JSONObject q, int n) {
        return new Intent(c, Pregunta.class).setAction(CUANTOS).putExtra("qid", q.optString("qid")).putExtra("wid", q.optString("wid"))
            .putExtra("n", n).putExtra("min", q.optLong("min")).putExtra("tid", q.optString("tid"));
    }

    /**
     * La respuesta a "¿Cuántos capítulos de X viste?": saca la pregunta (o le avisa a la app que ya se contestó) y marca los
     * capítulos. Con cuánto tiempo estuvo abierta la plataforma y cuánto duran esos capítulos, la app aprende de esa tele.
     */
    static void cuantos(Context c, String qid, String wid, int n, long min, String tid) throws Exception {
        synchronized (Procesador.class) {
            SharedPreferences p = TeleServicio.prefs(c);
            JSONArray res = new JSONArray(p.getString("resultados", "[]")), q = new JSONArray();
            for (int i = 0; i < res.length(); i++) {
                JSONObject r = res.getJSONObject(i);
                if (!("preg".equals(r.optString("tipo")) && qid != null && qid.equals(r.optString("qid")))) q.put(r);
            }
            JSONObject D = new JSONObject(p.getString("datos", "{}"));
            JSONObject out = new JSONObject().put("tipo", "qno").put("qid", qid).put("t", System.currentTimeMillis());
            JSONArray S = D.optJSONArray("series");
            for (int i = 0; n > 0 && S != null && i < S.length(); i++) {
                JSONObject s = S.getJSONObject(i);
                if (!s.optString("id").equals(wid)) continue;
                JSONArray eps = s.optJSONArray("eps"), hechos = new JSONArray(), resto = new JSONArray();
                String ult = "";
                double rts = 0, r0 = s.optDouble("resto", 0);
                for (int k = 0; eps != null && k < eps.length(); k++) {
                    if (k < n) { hechos.put(eps.getJSONArray(k).get(0)); ult = eps.getJSONArray(k).optString(2, ""); rts += Marcado.rt(eps, k); }
                    else resto.put(eps.get(k));
                }
                if (hechos.length() == 0) break;
                s.put("eps", resto).put("resto", 0);
                out = new JSONObject().put("tipo", "hecho").put("manual", true).put("tq", true).put("qid", qid).put("wid", wid).put("t_", s.optString("t"))
                    .put("eps", hechos).put("min", 0).put("t", System.currentTimeMillis()).put("sam", false).put("ult", ult).put("resto", 0)
                    .put("tid", tid == null ? "" : tid).put("rat", rts - r0 > 1 ? min / (rts - r0) : 0);
                break;
            }
            q.put(out);
            p.edit().putString("datos", D.toString()).putString("resultados", q.toString()).apply();
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(8);
    }

    /** Marca los próximos n episodios de esa serie, igual que lo haría el seguimiento. */
    static void marcar(Context c, String wid, int n, int nid) throws Exception {
        if (n <= 0) respondio(c);
        else synchronized (Procesador.class) {
            SharedPreferences p = TeleServicio.prefs(c);
            JSONObject D = new JSONObject(p.getString("datos", "{}"));
            JSONArray S = D.optJSONArray("series");
            for (int i = 0; S != null && i < S.length(); i++) {
                JSONObject s = S.getJSONObject(i);
                if (!s.optString("id").equals(wid)) continue;
                JSONArray eps = s.optJSONArray("eps"), hechos = new JSONArray(), resto = new JSONArray();
                String ult = "";
                for (int k = 0; eps != null && k < eps.length(); k++) {
                    if (k < n) { hechos.put(eps.getJSONArray(k).get(0)); ult = eps.getJSONArray(k).optString(2, ""); }
                    else resto.put(eps.get(k));
                }
                s.put("eps", resto);
                JSONArray res = new JSONArray(p.getString("resultados", "[]"));
                res.put(new JSONObject().put("tipo", "hecho").put("manual", true).put("wid", wid).put("t_", s.optString("t")).put("eps", hechos)
                    .put("min", 0).put("t", System.currentTimeMillis()).put("sam", false).put("ult", ult).put("resto", s.optDouble("resto", 0)));
                p.edit().putString("datos", D.toString()).putString("resultados", res.toString()).apply();
                break;
            }
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nid != 0) nm.cancel(nid);
    }
}
