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
 * Con el seguimiento de la tele activo, a la hora del aviso diario pregunta por cada serie
 * que la tele NO registró ese día (por si la viste en otro lado). Los botones Vi 1 / Vi 2 / Vi 3
 * marcan los episodios sin abrir la app; la app lo aplica cuando se abre (como el resto del seguimiento).
 */
public class Pregunta extends BroadcastReceiver {
    static final String HORA = "ar.miramas.app.PREGUNTA", VI = "ar.miramas.app.VI", PELI = "ar.miramas.app.PELI";
    private static final String CANAL = "pregunta";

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
        String vivo = p.getString("act_app", "") + "|" + p.getString("s_app", "");
        for (int k = 0; ap != null && k < ap.length(); k++) {
            JSONArray x = ap.getJSONArray(k);
            if (svc.equals(x.optString(1))) try { if (Pattern.compile(x.getString(0), Pattern.CASE_INSENSITIVE).matcher(vivo).find()) return true; } catch (Exception e) { }
        }
        return false;
    }

    static void preguntar(Context c) throws Exception {
        SharedPreferences p = TeleServicio.prefs(c);
        /* sin seguimiento de LG o Samsung activo pregunta la app (su propio aviso diario): si no, llegarían dos preguntas por serie */
        if (!p.getBoolean("activo", false) || (p.getString("ip", "").isEmpty() && p.getString("sam_ip", "").isEmpty())) return;
        JSONObject D = new JSONObject(p.getString("datos", "{}"));
        JSONArray S = D.optJSONArray("series");
        if (S == null) return;
        JSONObject nt = D.optJSONObject("noti");
        if (nt != null && !nt.optBoolean("preg", true)) return;  // apagado en Ajustes > Notificaciones
        Calendar k = Calendar.getInstance();
        k.set(Calendar.HOUR_OF_DAY, 0); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0);
        long desde = k.getTimeInMillis() - 3 * 3600000L;  // incluye lo de la madrugada
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel(CANAL, "¿Qué viste hoy?", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent abrir = PendingIntent.getActivity(c, 52, new Intent(c, MainActivity.class), fl());
        /* ¿la tele estuvo conectada anoche? (si no, lo decimos en vez de preguntar como si no hubieras visto nada) */
        boolean sinTv = p.getLong("contacto", 0) < desde;
        String pre = ""; /* que la tele no se conectó lo avisa Inicio (con Revisar / No la usé), no acá */
        JSONArray P = D.optJSONArray("pelis");
        /* cada serie y cada película tiene su propio identificador de notificación (si dos compartieran, una tapa a la otra) */
        JSONObject nids = new JSONObject(p.getString("nids", "{}"));
        java.util.Set<String> vigentes = new java.util.HashSet<>();
        for (int i = 0; P != null && i < P.length(); i++) vigentes.add("p:" + P.getJSONObject(i).optLong("id"));
        for (int i = 0; i < S.length(); i++) vigentes.add("s:" + S.getJSONObject(i).optString("id"));
        NotifIds.limpiar(nids, vigentes);
        for (int i = 0; P != null && i < P.length(); i++) {
            JSONObject m = P.getJSONObject(i);
            if (!m.optBoolean("ahora", false) || registrada(p, D, m.optString("svc"), desde)) continue;
            long pid = m.optLong("id");
            int nid = NotifIds.de(nids, "p:" + pid, NotifIds.PELIS, NotifIds.N_PELIS);
            String txt = pre + "Si la viste, la marco como vista.";
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, CANAL)
                .setSmallIcon(R.drawable.ic_stat_miramas)
                .setContentTitle("¿Viste " + m.optString("t") + "?")
                .setContentText(txt)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(txt))
                .setContentIntent(abrir).setAutoCancel(true).setGroup("diario");
            b.addAction(0, "Sí, la vi", PendingIntent.getBroadcast(c, nid * 10 + 1, new Intent(c, Pregunta.class).setAction(PELI).putExtra("pid", pid).putExtra("t", m.optString("t")).putExtra("nid", nid), fl()));
            b.addAction(0, "No", PendingIntent.getBroadcast(c, nid * 10, new Intent(c, Pregunta.class).setAction(PELI).putExtra("pid", 0L).putExtra("nid", nid), fl()));
            nm.notify(nid, b.build());
        }
        for (int i = 0; i < S.length(); i++) {
            JSONObject s = S.getJSONObject(i);
            if (!s.optBoolean("ahora", true)) continue;
            JSONArray eps = s.optJSONArray("eps");
            if (eps == null || eps.length() == 0) continue;
            if (registrada(p, D, s.optString("svc"), desde)) continue;
            String wid = s.optString("id");
            int nid = NotifIds.de(nids, "s:" + wid, NotifIds.SERIES, NotifIds.N_SERIES);
            int q = eps.length();
            String txt = pre + (q == 1 ? (sinTv ? "" : "La tele no lo registró hoy. ") + "Si lo viste en otro lado, la doy por terminada." : (sinTv ? "" : "La tele no la registró hoy. ") + "Si la viste en otro lado, marcá los capítulos.");
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, CANAL)
                .setSmallIcon(R.drawable.ic_stat_miramas)
                .setContentTitle(q == 1 ? "¿Viste el último capítulo de " + s.optString("t") + "?" : "¿Viste " + s.optString("t") + "?")
                .setContentText(txt)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(txt))
                .setContentIntent(abrir)
                .setAutoCancel(true)
                .setGroup("diario");
            /* dos opciones: abrir la app para marcar los capítulos, o "No vi nada" */
            Intent marcar = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).putExtra("ir", "hoy").putExtra("nid", nid)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            b.addAction(0, q == 1 ? "Sí, lo vi" : "Marcar capítulos", q == 1
                ? PendingIntent.getBroadcast(c, nid * 10 + 1, new Intent(c, Pregunta.class).setAction(VI).putExtra("wid", wid).putExtra("n", 1).putExtra("nid", nid), fl())
                : PendingIntent.getActivity(c, nid * 10 + 5, marcar, fl()));
            Intent no = new Intent(c, Pregunta.class).setAction(VI).putExtra("wid", wid).putExtra("n", 0).putExtra("nid", nid);
            b.addAction(0, "No vi nada", PendingIntent.getBroadcast(c, nid * 10, no, fl()));
            nm.notify(nid, b.build());
        }
        p.edit().putString("nids", nids.toString()).apply();
    }

    /** "Sí, la vi" desde la notificación: la app la marca como vista cuando se abre. */
    static void marcarPeli(Context c, long pid, String t, int nid) throws Exception {
        if (pid != 0) synchronized (Procesador.class) {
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

    /** Marca los próximos n episodios de esa serie, igual que lo haría el seguimiento. */
    static void marcar(Context c, String wid, int n, int nid) throws Exception {
        if (n > 0) synchronized (Procesador.class) {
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
