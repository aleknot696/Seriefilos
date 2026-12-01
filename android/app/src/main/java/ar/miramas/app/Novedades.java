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
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Una vez por día revisa en TVmaze las series de "Vuelven" aunque la app esté cerrada
 * y avisa las novedades: temporada confirmada, fecha de estreno, o que la serie terminó.
 * La app le pasa la lista (novDatos); acá se guarda qué ya se avisó para no repetir.
 */
public class Novedades extends BroadcastReceiver {
    static final String ACCION = "ar.miramas.app.NOVEDADES";
    private static final String CANAL = "novedades";

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("novedades", Context.MODE_PRIVATE); }

    /** Programa la revisión diaria (a la mañana, cuando el celular esté despierto). */
    static void programar(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Calendar k = Calendar.getInstance();
        k.set(Calendar.HOUR_OF_DAY, 11);
        k.set(Calendar.MINUTE, 0);
        k.set(Calendar.SECOND, 0);
        if (k.getTimeInMillis() < System.currentTimeMillis()) k.add(Calendar.DAY_OF_YEAR, 1);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getBroadcast(c, 41, new Intent(c, Novedades.class).setAction(ACCION), fl);
        am.setInexactRepeating(AlarmManager.RTC, k.getTimeInMillis(), AlarmManager.INTERVAL_DAY, pi);
    }

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i != null ? i.getAction() : null;
        if (!ACCION.equals(a)) { programar(c); return; }
        final PendingResult pr = goAsync();
        final Context ctx = c.getApplicationContext();
        new Thread(() -> {
            try { revisar(ctx); } catch (Exception e) { }
            finally { pr.finish(); }
        }).start();
    }

    private static String firma(JSONObject s) {
        String e = s.optString("estado", "");
        return e + "|" + ("fecha".equals(e) ? s.optString("f", "") : "");
    }

    /** La app manda su lista; las series nuevas toman como "ya avisado" lo que la app ya sabe. */
    static void datos(Context c, String json) {
        try {
            SharedPreferences p = prefs(c);
            JSONArray L = new JSONArray(json);
            JSONObject F = new JSONObject(p.getString("firmas", "{}")), N = new JSONObject();
            for (int i = 0; i < L.length(); i++) {
                JSONObject s = L.getJSONObject(i);
                String k = s.optString("id") + ":" + s.optInt("ult", 0);
                String fa = F.optString(k, null), fj = firma(s);
                // si la app ya sabe algo más nuevo, se toma eso
                N.put(k, fa == null || rango(fj) > rango(fa) || (rango(fj) == rango(fa) && !fj.equals(fa)) ? fj : fa);
            }
            p.edit().putString("series", L.toString()).putString("firmas", N.toString()).apply();
        } catch (Exception e) { }
        programar(c);
    }

    private static int rango(String f) {
        if (f.startsWith("terminada")) return 3;
        if (f.startsWith("fecha")) return 2;
        if (f.startsWith("confirmada")) return 1;
        return 0;
    }

    static void revisar(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        JSONArray L = new JSONArray(p.getString("series", "[]"));
        if (L.length() == 0) return;
        JSONObject F = new JSONObject(p.getString("firmas", "{}"));
        OkHttpClient cli = new OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build();
        String hoy = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(new java.util.Date());
        for (int i = 0; i < L.length(); i++) {
            JSONObject s = L.getJSONObject(i);
            int tvm = s.optInt("tvm", 0), ult = s.optInt("ult", 0), n = ult + 1;
            if (tvm <= 0) continue;
            String k = s.optString("id") + ":" + ult;
            JSONObject sh;
            try (Response r = cli.newCall(new Request.Builder().url("https://api.tvmaze.com/shows/" + tvm + "?embed=seasons").build()).execute()) {
                if (!r.isSuccessful() || r.body() == null) continue;
                sh = new JSONObject(r.body().string());
            } catch (Exception e) { continue; }
            JSONArray se = sh.optJSONObject("_embedded") != null ? sh.getJSONObject("_embedded").optJSONArray("seasons") : null;
            JSONObject t = null;
            for (int j = 0; se != null && j < se.length(); j++) if (se.getJSONObject(j).optInt("number") == n) t = se.getJSONObject(j);
            String est = "", f = "";
            if (t != null && !t.isNull("premiereDate") && !t.optString("premiereDate").isEmpty()) { est = "fecha"; f = t.optString("premiereDate"); }
            else if (t != null) est = "confirmada";
            else if ("Ended".equals(sh.optString("status"))) est = "terminada";
            String nueva = est + "|" + ("fecha".equals(est) ? f : ""), vieja = F.optString(k, "|");
            if (nueva.equals(vieja) || rango(nueva) < rango(vieja)) continue;
            if (est.isEmpty()) continue;
            F.put(k, nueva);
            String nom = s.optString("t"), tit, cuerpo;
            boolean estreno = ult == 0;
            if ("fecha".equals(est)) {
                String dm = f.substring(8, 10).replaceFirst("^0", "") + "/" + f.substring(5, 7).replaceFirst("^0", "");
                boolean salio = f.compareTo(hoy) <= 0;
                tit = estreno ? nom + (salio ? " ya se estrenó" : " se estrena el " + dm) : "Temporada " + n + " de " + nom + (salio ? ": ya salió" : ": sale el " + dm);
                cuerpo = salio ? "Abrí Mirá+ para pasarla a tu lista." : "Abrí Mirá+ para ver en qué mes conviene activar la plataforma.";
            } else if ("confirmada".equals(est)) {
                tit = estreno ? "Confirmaron el estreno de " + nom : "¡Confirmaron la temporada " + n + " de " + nom + "!";
                cuerpo = "Todavía sin fecha. Te aviso apenas la tenga.";
            } else {
                tit = nom + " terminó";
                cuerpo = "No va a haber temporada " + n + ": ya no hace falta esperarla.";
            }
            avisar(c, (int) (Math.abs((long) k.hashCode()) % 100000) + 5000, tit, cuerpo);
            Thread.sleep(400);
        }
        p.edit().putString("firmas", F.toString()).putLong("ultima", System.currentTimeMillis()).apply();
    }

    private static void avisar(Context c, int id, String tit, String cuerpo) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel(CANAL, "Novedades de tus series", NotificationManager.IMPORTANCE_DEFAULT));
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent ab = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).putExtra("ir", "vuelven").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        nm.notify(id, new NotificationCompat.Builder(c, CANAL)
            .setSmallIcon(R.drawable.ic_stat_miramas)
            .setContentTitle(tit)
            .setContentText(cuerpo)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(cuerpo))
            .setContentIntent(PendingIntent.getActivity(c, id, ab, fl))
            .setAutoCancel(true)
            .build());
    }
}
