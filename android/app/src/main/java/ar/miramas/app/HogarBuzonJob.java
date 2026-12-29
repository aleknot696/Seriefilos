package ar.miramas.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.concurrent.TimeUnit;

/**
 * El buzón del hogar en Android (ver HogarBuzon): cada media hora, con internet y aunque la app esté cerrada,
 * deja lo mío si cambió y se trae lo de los demás. También corre al abrir la app y un ratito después de publicar.
 * La dirección del buzón la manda la app (sale del catálogo); sin dirección no hace nada.
 */
public class HogarBuzonJob extends JobService {
    static final int PERIODICO = 81, YA = 82;
    private static final Object LOCK = new Object();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("hogar_buzon", Context.MODE_PRIVATE); }

    static String url(Context c) { return prefs(c).getString("url", ""); }

    /** La app manda la dirección del buzón ("" lo apaga). */
    static void config(Context c, String url) {
        url = url == null ? "" : url.trim();
        if (!url.isEmpty() && !url.startsWith("https://") && !url.startsWith("http://127.0.0.1") && !url.startsWith("http://10.0.2.2")) url = "";
        prefs(c).edit().putString("url", url).apply();
        if (url.isEmpty()) cancelar(c); else programar(c, 0);
    }

    /** El periódico (si falta) y, si ya >= 0, una vuelta dentro de esos milisegundos (reemplaza a la que estaba esperando). */
    static void programar(Context c, long ya) {
        try {
            if (url(c).isEmpty() || !HogarRed.get(c).n.listo()) return;
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            ComponentName cn = new ComponentName(c, HogarBuzonJob.class);
            if (js.getPendingJob(PERIODICO) == null)
                js.schedule(new JobInfo.Builder(PERIODICO, cn).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(TimeUnit.MINUTES.toMillis(30)).setPersisted(true).build());
            if (ya >= 0)
                js.schedule(new JobInfo.Builder(YA, cn).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setMinimumLatency(ya).setOverrideDeadline(ya + TimeUnit.MINUTES.toMillis(10)).build());
        } catch (Throwable e) { }
    }

    static void cancelar(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js != null) { js.cancel(PERIODICO); js.cancel(YA); }
        } catch (Throwable e) { }
    }

    /** Me fui del hogar: se olvida por dónde iba (la dirección del buzón queda para el próximo). */
    static void olvidar(Context c) {
        cancelar(c);
        prefs(c).edit().remove("id").remove("desde").remove("mio").remove("subido").apply();
    }

    /** Una vuelta con el buzón (de a una por vez). */
    static HogarBuzon.Res correr(Context c, boolean forzar) {
        synchronized (LOCK) {
            final SharedPreferences p = prefs(c);
            HogarBuzon.Estado st = new HogarBuzon.Estado() {
                public String get(String k) { return p.getString(k, null); }
                public void put(String k, String v) { p.edit().putString(k, v).apply(); }
            };
            return HogarBuzon.ciclo(HogarRed.get(c).n, url(c), st, forzar);
        }
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        final Context c = getApplicationContext();
        new Thread(() -> {
            try { correr(c, false); } catch (Throwable e) { }
            jobFinished(params, false);
        }, "hogar-buzon").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return true; }
}
