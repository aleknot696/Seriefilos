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
        if (!ACCION.equals(a)) { programar(c); Pregunta.programar(c); TeleServicio.arrancar(c); TeleServicio.guardia(c); return; }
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
                String k = clave(s);
                String fa = F.optString(k, null), fj = firma(s);
                // si la app ya sabe algo más nuevo, se toma eso
                N.put(k, fa == null || rango(fj) > rango(fa) || (rango(fj) == rango(fa) && !fj.equals(fa)) ? fj : fa);
            }
            p.edit().putString("series", L.toString()).putString("firmas", N.toString()).apply();
        } catch (Exception e) { }
        programar(c);
    }

    private static String clave(JSONObject s) {
        JSONObject a = s.optJSONObject("ani");
        return s.optString("id") + ":" + s.optInt("ult", 0) + (a != null ? ":a" + a.optInt("n", 0) + "-" + a.optInt("p", 0) : "");
    }

    private static final okhttp3.MediaType JSON_T = okhttp3.MediaType.parse("application/json");

    private static JSONObject anilist(OkHttpClient cli, String q, JSONObject vars) {
        try {
            String body = new JSONObject().put("query", q).put("variables", vars).toString();
            Request r = new Request.Builder().url("https://graphql.anilist.co").post(okhttp3.RequestBody.create(body, JSON_T)).header("Accept", "application/json").build();
            try (Response res = cli.newCall(r).execute()) {
                if (!res.isSuccessful() || res.body() == null) return null;
                return new JSONObject(res.body().string()).optJSONObject("data");
            }
        } catch (Exception e) { return null; }
    }

    private static String fechaAni(JSONObject m) {
        JSONObject d = m.optJSONObject("startDate");
        if (d == null || d.isNull("year") || d.isNull("month") || d.isNull("day")) return "";
        return String.format(java.util.Locale.US, "%04d-%02d-%02d", d.optInt("year"), d.optInt("month"), d.optInt("day"));
    }

    private static String tituloAni(JSONObject m) {
        JSONObject t = m.optJSONObject("title");
        if (t == null) return "";
        return !t.isNull("english") && !t.optString("english").isEmpty() ? t.optString("english") : t.optString("romaji");
    }

    /** Anime: revisa en AniList lo que sigue (otra temporada o una película). Devuelve {est, f, peli, t} o null. */
    private static JSONObject animeSigue(OkHttpClient cli, JSONObject a) throws Exception {
        String F = "id type format status title{romaji english} startDate{year month day}";
        int n = a.optInt("n", 0), p = a.optInt("p", 0);
        JSONObject m = null;
        if (n > 0) {
            JSONObject d = anilist(cli, "query($id:Int){Media(id:$id){" + F + "}}", new JSONObject().put("id", n));
            m = d != null ? d.optJSONObject("Media") : null;
        } else if (p > 0) {
            JSONObject d = anilist(cli, "query($id:Int){Media(id:$id){relations{edges{relationType node{" + F + "}}}}}", new JSONObject().put("id", p));
            JSONObject md = d != null ? d.optJSONObject("Media") : null;
            JSONArray E = md != null && md.optJSONObject("relations") != null ? md.getJSONObject("relations").optJSONArray("edges") : null;
            for (int i = 0; E != null && i < E.length(); i++) {
                JSONObject e = E.getJSONObject(i), nd = e.optJSONObject("node");
                String fm = nd != null ? nd.optString("format") : "";
                if ("SEQUEL".equals(e.optString("relationType")) && nd != null && "ANIME".equals(nd.optString("type"))
                    && ("TV".equals(fm) || "TV_SHORT".equals(fm) || "ONA".equals(fm) || "MOVIE".equals(fm))) { m = nd; break; }
            }
        }
        if (m == null) return null;
        String f = fechaAni(m);
        return new JSONObject().put("est", f.isEmpty() ? "confirmada" : "fecha").put("f", f).put("peli", "MOVIE".equals(m.optString("format"))).put("t", tituloAni(m));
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
            String k = clave(s);
            JSONObject ani = s.optJSONObject("ani");
            if (ani != null) {
                JSONObject A;
                try { A = animeSigue(cli, ani); } catch (Exception e) { A = null; }
                Thread.sleep(800);
                if (A == null) continue;
                String est = A.optString("est"), f = A.optString("f"), nueva = est + "|" + ("fecha".equals(est) ? f : ""), vieja = F.optString(k, "|");
                if (nueva.equals(vieja) || rango(nueva) < rango(vieja)) continue;
                F.put(k, nueva);
                String nom = s.optString("t"), tt = A.optString("t"), tit, cuerpo;
                boolean peli = A.optBoolean("peli");
                String que = peli ? "La película de " + nom + (tt.isEmpty() ? "" : " (" + tt + ")") : "La temporada " + n + " de " + nom;
                if ("fecha".equals(est)) {
                    String dm = f.substring(8, 10).replaceFirst("^0", "") + "/" + f.substring(5, 7).replaceFirst("^0", "");
                    boolean salio = f.compareTo(hoy) <= 0;
                    tit = que + (salio ? " ya salió" : " se estrena el " + dm);
                    cuerpo = peli ? "Suele estrenarse primero en cines y llegar a las plataformas unos meses después." : "Abrí Mirá+ para ver en qué mes conviene activar la plataforma.";
                } else {
                    tit = peli ? "¡La historia de " + nom + " sigue en una película!" : "¡Confirmaron la temporada " + n + " de " + nom + "!";
                    cuerpo = (tt.isEmpty() ? "" : tt + ". ") + "Todavía sin fecha. Te aviso apenas la tenga.";
                }
                avisar(c, (int) (Math.abs((long) k.hashCode()) % 100000) + 5000, tit, cuerpo);
                continue;
            }
            if (tvm <= 0) continue;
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
        if (!prefs(c).getBoolean("on", true)) return;  // apagado en Ajustes > Notificaciones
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
