package ar.miramas.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Baja de TVmaze los estrenos de los próximos 45 días (episodio 1 de cada temporada)
 * y las carátulas, para los widgets. Corre dos veces por día con internet, aunque la app esté cerrada.
 */
public class EstrenosJob extends JobService {
    static final int PERIODICO = 71, YA = 72, DIAS = 45;
    private static final Pattern NODESC = Pattern.compile("talk show|news|sports|award show", Pattern.CASE_INSENSITIVE);
    private static final String[][] MAPA = {
        {"^netflix$", "netflix"}, {"^(hbo|hbo max|max)$", "hbo"}, {"^disney\\+$", "disney"}, {"prime video", "prime"},
        {"^apple tv", "appletv"}, {"^crunchyroll$", "crunchyroll"}, {"^paramount\\+$", "paramount"}};

    static void programar(Context c, boolean ya) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            ComponentName cn = new ComponentName(c, EstrenosJob.class);
            if (js.getPendingJob(PERIODICO) == null)
                js.schedule(new JobInfo.Builder(PERIODICO, cn).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(TimeUnit.HOURS.toMillis(12)).setPersisted(true).build());
            if (ya)
                js.schedule(new JobInfo.Builder(YA, cn).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setMinimumLatency(0).setOverrideDeadline(TimeUnit.MINUTES.toMillis(10)).build());
        } catch (Throwable e) { }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        final Context c = getApplicationContext();
        final boolean forzar = params.getJobId() == YA;
        new Thread(() -> {
            correr(c, forzar);
            jobFinished(params, false);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return true; }

    private static final java.util.concurrent.atomic.AtomicBoolean CORRE = new java.util.concurrent.atomic.AtomicBoolean(false);

    /** Una sola actualización a la vez, venga del job o de la app abierta. */
    static void correr(Context c, boolean forzar) {
        if (!CORRE.compareAndSet(false, true)) return;
        try { actualizar(c, forzar); } catch (Throwable e) { }
        finally {
            CORRE.set(false);
            try { Estrenos.pintarTodos(c); } catch (Throwable e) { }
        }
    }

    private static OkHttpClient cli() {
        return new OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build();
    }

    private static String svc(String red) {
        if (red == null) return "";
        for (String[] m : MAPA) if (Pattern.compile(m[0], Pattern.CASE_INSENSITIVE).matcher(red).find()) return m[1];
        return "";
    }

    private static JSONArray get(OkHttpClient h, String u) throws Exception {
        for (int k = 0; k < 2; k++) {
            try (Response r = h.newCall(new Request.Builder().url(u).build()).execute()) {
                if (r.code() == 429) { Thread.sleep(3000); continue; }
                if (!r.isSuccessful() || r.body() == null) throw new Exception("http " + r.code());
                return new JSONArray(r.body().string());
            }
        }
        throw new Exception("429");
    }

    static void actualizar(Context c, boolean forzar) throws Exception {
        if (!forzar && !Estrenos.hayWidgets(c)) return;
        SharedPreferences p = Estrenos.prefs(c);
        String hoy = Estrenos.dia(0);
        OkHttpClient h = cli();
        /* primero las carátulas de lo que ya se muestra, así el widget no queda con cuadros vacíos mientras baja el resto */
        bajarCaratulas(c, h);
        try { Estrenos.pintarTodos(c); } catch (Throwable e) { }
        boolean fresco = hoy.equals(p.getString("dia", "")) && p.getInt("n", 0) >= DIAS;
        if (!fresco) {
            JSONArray out = new JSONArray();
            Set<String> visto = new HashSet<>();
            int err = 0, n = 0;
            for (int i = 0; i < DIAS; i++) {
                String f = Estrenos.dia(i);
                String[] us = {
                    "https://api.tvmaze.com/schedule/web?date=" + f,
                    "https://api.tvmaze.com/schedule?country=US&date=" + f};
                for (String u : us) {
                    try {
                        JSONArray a = get(h, u);
                        for (int j = 0; j < a.length(); j++) {
                            JSONObject ep = a.getJSONObject(j);
                            if (ep.optInt("number", 0) != 1 || ep.isNull("season")) continue;
                            JSONObject sh = ep.optJSONObject("show");
                            if (sh == null && ep.optJSONObject("_embedded") != null) sh = ep.optJSONObject("_embedded").optJSONObject("show");
                            if (sh == null || NODESC.matcher(sh.optString("type", "")).find()) continue;
                            JSONObject red = sh.optJSONObject("webChannel");
                            if (red == null) red = sh.optJSONObject("network");
                            String s = svc(red != null ? red.optString("name") : null);
                            if (s.isEmpty()) continue;
                            String k = sh.optInt("id") + "-" + ep.optInt("season");
                            if (!visto.add(k)) continue;
                            JSONObject img = sh.optJSONObject("image");
                            out.put(new JSONObject().put("sid", sh.optInt("id")).put("n", sh.optString("name"))
                                .put("img", img != null ? img.optString("medium", "") : "").put("svc", s)
                                .put("f", ep.optString("airdate", f)).put("s", ep.optInt("season", 1)).put("w", sh.optDouble("weight", 0)));
                        }
                    } catch (Exception e) { err++; }
                    Thread.sleep(350);
                }
                if (err >= 3 && out.length() == 0) break;
                n = i + 1;
            }
            if (out.length() > 0 || n >= DIAS)
                p.edit().putString("items", out.toString()).putString("dia", hoy).putInt("n", n).apply();
        }
        bajarCaratulas(c, h);
    }

    /** Baja las carátulas que se van a mostrar y borra las viejas. */
    static void bajarCaratulas(Context c, OkHttpClient h) {
        File dir = Estrenos.carpeta(c);
        Set<String> usar = new HashSet<>();
        {
            List<Estrenos.Item> T = Estrenos.todos(c), L = new java.util.ArrayList<>(Estrenos.elegir(T, 16, 120));
            for (Estrenos.Item x : Estrenos.elegir(T, 7, 200)) if (!L.contains(x)) L.add(x);
            for (String sv : Estrenos.plataformas(T)) {
                List<Estrenos.Item> F2 = new java.util.ArrayList<>();
                for (Estrenos.Item x : T) if (sv.equals(x.svc)) F2.add(x);
                for (Estrenos.Item x : Estrenos.elegir(F2, 7, 200)) if (!L.contains(x)) L.add(x);
            }
            for (int i = 0; i < Math.min(L.size(), 60); i++) {
                Estrenos.Item x = L.get(i);
                usar.add(x.sid + ".jpg");
                File f = new File(dir, x.sid + ".jpg");
                if (f.exists() || x.img == null || x.img.isEmpty()) continue;
                try (Response r = h.newCall(new Request.Builder().url(x.img.replace("http://", "https://")).build()).execute()) {
                    if (!r.isSuccessful() || r.body() == null) continue;
                    File t = new File(dir, x.sid + ".tmp");
                    try (InputStream in = r.body().byteStream(); FileOutputStream o = new FileOutputStream(t)) {
                        byte[] b = new byte[8192];
                        int k;
                        while ((k = in.read(b)) > 0) o.write(b, 0, k);
                    }
                    t.renameTo(f);
                } catch (Exception e) { }
            }
        }
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) if (!usar.contains(f.getName()) && f.lastModified() < System.currentTimeMillis() - TimeUnit.DAYS.toMillis(3)) f.delete();
    }

    /** La app manda tu lista, tus plataformas y (si ya los cargó) los estrenos que vio en Descubrir. */
    static void datos(Context c, String json) {
        try {
            JSONObject d = new JSONObject(json);
            SharedPreferences.Editor e = Estrenos.prefs(c).edit();
            JSONArray it = d.optJSONArray("it");
            d.remove("it");
            e.putString("app", d.toString());
            /* los que se sumaron con el + ya los tiene la app (vienen en "mios"): solo quedan marcados los que todavía no leyó */
            try {
                JSONArray q = new JSONArray(Estrenos.prefs(c).getString("agregar", "[]")), ag = new JSONArray();
                for (int k = 0; k < q.length(); k++) ag.put(q.getJSONObject(k).optInt("sid"));
                e.putString("agregados", ag.toString());
            } catch (Exception y) { }
            /* los estrenos de Descubrir (14 días) sirven solo mientras el widget no bajó los suyos (45 días) */
            if (it != null && it.length() > 0 && !Estrenos.prefs(c).contains("items")) e.putString("items", it.toString()).putString("dia", Estrenos.dia(0)).putInt("n", 14);
            e.apply();
        } catch (Exception x) { }
        if (Estrenos.hayWidgets(c)) {
            Estrenos.pintarTodos(c);
            /* con la app abierta hay internet: lo bajo ya en un hilo (reprogramar el job a cada rato lo cortaba a la mitad) */
            programar(c, false);
            new Thread(() -> correr(c, false)).start();
        }
    }
}
