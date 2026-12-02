package ar.miramas.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Widgets de la pantalla de inicio: barra para buscar series + estrenos de la semana
 * (series nuevas y temporadas nuevas de todas las plataformas). Primero lo que está en
 * tu lista, después lo de las plataformas que pagás y después lo más popular.
 * Solo se muestra el número de temporada: nunca títulos de capítulos (sin spoilers).
 * Los datos los baja EstrenosJob una vez por día; la app le pasa tu lista y tus plataformas.
 */
public class Estrenos extends AppWidgetProvider {
    static final String SEMANA = "ar.miramas.app.WID_SEMANA";
    static final int GRANDE = 0, MEDIANO = 1, CHICO = 2;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("widget", Context.MODE_PRIVATE); }

    int tipo() { return GRANDE; }

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) pintar(c, m, id, tipo(), true);
        EstrenosJob.programar(c, false);
    }

    @Override
    public void onEnabled(Context c) { EstrenosJob.programar(c, true); }

    @Override
    public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
        if (i != null && SEMANA.equals(i.getAction())) {
            int id = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0);
            SharedPreferences p = prefs(c);
            int off = p.getInt("off" + id, 0) == 0 ? 1 : 0;
            p.edit().putInt("off" + id, off).apply();
            pintar(c, AppWidgetManager.getInstance(c), id, GRANDE, false);
        }
    }

    @Override
    public void onDeleted(Context c, int[] ids) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (int id : ids) e.remove("off" + id);
        e.apply();
    }

    /** Redibuja todos los widgets puestos (después de bajar datos o cuando la app cambia algo). */
    static void pintarTodos(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        Class<?>[] k = {EstrenosGrande.class, EstrenosMediano.class, EstrenosChico.class};
        for (int t = 0; t < k.length; t++)
            for (int id : m.getAppWidgetIds(new ComponentName(c, k[t]))) pintar(c, m, id, t, false);
    }

    static boolean hayWidgets(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        Class<?>[] k = {EstrenosGrande.class, EstrenosMediano.class, EstrenosChico.class};
        for (Class<?> x : k) if (m.getAppWidgetIds(new ComponentName(c, x)).length > 0) return true;
        return false;
    }

    // ---------- fechas ----------
    static final SimpleDateFormat F = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    static final String[] DIAS = {"Dom", "Lun", "Mar", "Mié", "Jue", "Vie", "Sáb"};

    static String dia(int mas) {
        Calendar k = Calendar.getInstance();
        k.add(Calendar.DAY_OF_YEAR, mas);
        return F.format(k.getTime());
    }

    static String etiqueta(String f, boolean mayus) {
        String s;
        if (f.equals(dia(0))) s = "Hoy";
        else if (f.equals(dia(1))) s = "Mañana";
        else {
            try {
                Calendar k = Calendar.getInstance();
                k.setTime(F.parse(f));
                s = DIAS[k.get(Calendar.DAY_OF_WEEK) - 1] + " " + k.get(Calendar.DAY_OF_MONTH);
            } catch (Exception e) { s = f; }
        }
        return mayus ? s.toUpperCase(new Locale("es")) : s;
    }

    // ---------- datos ----------
    static class Item {
        int sid, temp; String n, img, svc, f; double w; boolean mio, paga;
    }

    /** Estrenos (episodio 1) de la semana pedida, uno por serie, ordenados por prioridad. */
    static List<Item> semana(Context c, int off) {
        SharedPreferences p = prefs(c);
        List<Item> L = new ArrayList<>();
        try {
            JSONObject d = new JSONObject(p.getString("app", "{}"));
            Set<Integer> mios = new HashSet<>();
            JSONArray a = d.optJSONArray("mios");
            if (a != null) for (int i = 0; i < a.length(); i++) mios.add(a.optInt(i));
            Set<String> pagas = new HashSet<>();
            a = d.optJSONArray("pagas");
            if (a != null) for (int i = 0; i < a.length(); i++) pagas.add(a.optString(i));
            String desde = dia(7 * off), hasta = dia(7 * off + 6);
            JSONArray it = new JSONArray(p.getString("items", "[]"));
            Map<Integer, Item> por = new HashMap<>();
            for (int i = 0; i < it.length(); i++) {
                JSONObject z = it.getJSONObject(i);
                String f = z.optString("f");
                if (f.compareTo(desde) < 0 || f.compareTo(hasta) > 0) continue;
                Item x = new Item();
                x.sid = z.optInt("sid"); x.n = z.optString("n"); x.img = z.optString("img");
                x.svc = z.optString("svc"); x.f = f; x.temp = z.optInt("s", 1); x.w = z.optDouble("w", 0);
                x.mio = mios.contains(x.sid); x.paga = pagas.contains(x.svc);
                Item y = por.get(x.sid);
                if (y == null || x.f.compareTo(y.f) < 0) por.put(x.sid, x);
            }
            L.addAll(por.values());
        } catch (Exception e) { }
        Collections.sort(L, (x, y) -> {
            int px = x.mio ? 0 : x.paga ? 1 : 2, py = y.mio ? 0 : y.paga ? 1 : 2;
            if (px != py) return px - py;
            if (x.w != y.w) return Double.compare(y.w, x.w);
            return x.f.compareTo(y.f);
        });
        return L;
    }

    static String nombre(Context c, String svc) {
        try {
            JSONObject n = new JSONObject(prefs(c).getString("app", "{}")).optJSONObject("nombres");
            if (n != null && n.has(svc)) return n.optString(svc);
        } catch (Exception e) { }
        switch (svc) {
            case "netflix": return "Netflix";
            case "disney": return "Disney+";
            case "prime": return "Prime Video";
            case "appletv": return "Apple TV";
            case "hbo": return "HBO Max";
            case "paramount": return "Paramount+";
            case "crunchyroll": return "Crunchyroll";
            default: return svc;
        }
    }

    static File carpeta(Context c) { File d = new File(c.getFilesDir(), "wid"); d.mkdirs(); return d; }

    static Bitmap poster(Context c, int sid, int anchoPx, float radioPx) {
        File f = new File(carpeta(c), sid + ".jpg");
        if (!f.exists()) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            int s = 1;
            while (o.outWidth / (s * 2) >= anchoPx) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
            if (b == null) return null;
            int w = b.getWidth(), h = b.getHeight();
            Bitmap r = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(r);
            Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
            pt.setShader(new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            float rr = radioPx * w / Math.max(1f, anchoPx);
            cv.drawRoundRect(new RectF(0, 0, w, h), rr, rr, pt);
            return r;
        } catch (Throwable e) { return null; }
    }

    // ---------- toques ----------
    static PendingIntent abrir(Context c, String ir, int req) {
        Intent i = new Intent(c, MainActivity.class).putExtra("ir", ir)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return PendingIntent.getActivity(c, req, i, fl);
    }

    // ---------- dibujo ----------
    static final int[] C = {R.id.c1, R.id.c2, R.id.c3, R.id.c4};
    static final int[] C_IMG = {R.id.c1_img, R.id.c2_img, R.id.c3_img, R.id.c4_img};
    static final int[] C_TU = {R.id.c1_tu, R.id.c2_tu, R.id.c3_tu, R.id.c4_tu};
    static final int[] C_DIA = {R.id.c1_dia, R.id.c2_dia, R.id.c3_dia, R.id.c4_dia};
    static final int[] C_PLAT = {R.id.c1_plat, R.id.c2_plat, R.id.c3_plat, R.id.c4_plat};

    static void pintar(Context c, AppWidgetManager m, int id, int tipo, boolean rotar) {
        try {
            int lay = tipo == GRANDE ? R.layout.widget_grande : tipo == MEDIANO ? R.layout.widget_mediano : R.layout.widget_chico;
            RemoteViews v = new RemoteViews(c.getPackageName(), lay);
            SharedPreferences p = prefs(c);
            boolean trans = "trans".equals(optApp(c, "fondo"));
            if (tipo != CHICO) v.setInt(R.id.raiz, "setBackgroundResource", trans ? R.drawable.wid_fondo_trans : R.drawable.wid_fondo_oscuro);
            float dp = c.getResources().getDisplayMetrics().density;
            int base = id * 20;
            boolean cargado = p.contains("items");

            if (tipo == CHICO) {
                List<Item> L = semana(c, 0);
                v.setOnClickPendingIntent(R.id.ch_lupa, abrir(c, "buscar", base + 1));
                if (L.isEmpty()) {
                    v.setTextViewText(R.id.ch_dia, cargado ? "ESTRENOS" : "MIRÁ+");
                    v.setTextViewText(R.id.ch_tit, cargado ? "Sin estrenos esta semana" : "Cargando estrenos…");
                    v.setOnClickPendingIntent(R.id.raiz, abrir(c, "descubrir", base + 2));
                } else {
                    // el día más cercano con estrenos; rota entre ellos, empezando por los tuyos
                    String f0 = null;
                    for (Item x : L) if (f0 == null || x.f.compareTo(f0) < 0) f0 = x.f;
                    List<Item> D = new ArrayList<>();
                    for (Item x : L) if (x.f.equals(f0)) D.add(x);
                    int k = p.getInt("rot" + id, 0);
                    if (rotar) p.edit().putInt("rot" + id, k + 1).apply();
                    Item x = D.get(k % D.size());
                    Bitmap b = poster(c, x.sid, (int) (170 * dp), 0);
                    if (b != null) v.setImageViewBitmap(R.id.ch_img, b);
                    v.setTextViewText(R.id.ch_dia, etiqueta(x.f, true) + " · " + nombre(c, x.svc).toUpperCase(new Locale("es")));
                    v.setTextViewText(R.id.ch_tit, x.n + (x.temp > 1 ? " · T" + x.temp : ""));
                    v.setOnClickPendingIntent(R.id.raiz, abrir(c, "info/t" + x.sid, base + 3));
                }
                m.updateAppWidget(id, v);
                return;
            }

            v.setOnClickPendingIntent(R.id.barra, abrir(c, "buscar", base + 1));
            v.setOnClickPendingIntent(R.id.mic, abrir(c, "voz", base + 2));
            int off = tipo == GRANDE ? p.getInt("off" + id, 0) : 0;
            List<Item> L = semana(c, off);
            boolean vacio = L.isEmpty();
            v.setViewVisibility(R.id.vacio, vacio ? View.VISIBLE : View.GONE);
            v.setViewVisibility(R.id.cols, vacio ? View.GONE : View.VISIBLE);
            if (vacio) v.setTextViewText(R.id.vacio, cargado ? (off == 0 ? "No hay estrenos de series esta semana." : "Todavía no hay estrenos anunciados para la semana que viene.") : c.getString(R.string.wid_cargando));
            v.setOnClickPendingIntent(R.id.vacio, abrir(c, "descubrir", base + 4));

            List<Item> cols = new ArrayList<>(L);
            if (tipo == GRANDE) {
                v.setViewVisibility(R.id.h_box, vacio ? View.GONE : View.VISIBLE);
                Item h = null;
                for (Item x : L) if (h == null || x.f.compareTo(h.f) < 0) h = x; // el día más cercano...
                if (h != null) {
                    for (Item x : L) if (x.f.equals(h.f)) { h = x; break; } // ...y de ese día, el más importante
                    cols.remove(h);
                    Bitmap b = poster(c, h.sid, (int) (58 * dp), 8 * dp);
                    if (b != null) v.setImageViewBitmap(R.id.h_img, b); else v.setImageViewResource(R.id.h_img, android.R.color.transparent);
                    v.setTextViewText(R.id.h_dia, etiqueta(h.f, true) + (h.mio ? " · TU LISTA" : ""));
                    v.setTextViewText(R.id.h_tit, h.n);
                    v.setTextViewText(R.id.h_sub, (h.temp > 1 ? "Temporada " + h.temp : "Serie nueva") + " · " + nombre(c, h.svc));
                    v.setViewVisibility(R.id.h_pag, h.paga ? View.VISIBLE : View.GONE);
                    v.setOnClickPendingIntent(R.id.h_box, abrir(c, "info/t" + h.sid, base + 5));
                }
                int resto = Math.max(0, cols.size() - 4);
                v.setTextViewText(R.id.sem_tit, (off == 0 ? "Esta semana" : "Semana que viene") + (resto > 0 ? " · +" + resto : ""));
                v.setOnClickPendingIntent(R.id.sem_tit, abrir(c, "descubrir", base + 6));
                v.setTextViewText(R.id.sem_btn, off == 0 ? "Semana que viene ›" : "‹ Esta semana");
                Intent t = new Intent(c, EstrenosGrande.class).setAction(SEMANA).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .setData(android.net.Uri.parse("miramas://sem/" + id));
                int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
                v.setOnClickPendingIntent(R.id.sem_btn, PendingIntent.getBroadcast(c, base + 7, t, fl));
            }
            // columnas: las más importantes, mostradas por fecha
            List<Item> top = new ArrayList<>(cols.subList(0, Math.min(4, cols.size())));
            Collections.sort(top, (x, y) -> x.f.compareTo(y.f));
            for (int i = 0; i < 4; i++) {
                if (i >= top.size()) { v.setViewVisibility(C[i], View.INVISIBLE); continue; }
                Item x = top.get(i);
                v.setViewVisibility(C[i], View.VISIBLE);
                Bitmap b = poster(c, x.sid, (int) (80 * dp), 8 * dp);
                if (b != null) v.setImageViewBitmap(C_IMG[i], b); else v.setImageViewResource(C_IMG[i], android.R.color.transparent);
                v.setViewVisibility(C_TU[i], x.mio ? View.VISIBLE : View.GONE);
                v.setTextViewText(C_DIA[i], etiqueta(x.f, false) + (x.temp > 1 ? " · T" + x.temp : ""));
                v.setTextViewText(C_PLAT[i], (x.paga ? "● " : "") + nombre(c, x.svc));
                v.setTextColor(C_PLAT[i], x.paga ? 0xFF4ADE80 : 0xFFA1A1AA);
                v.setOnClickPendingIntent(C[i], abrir(c, "info/t" + x.sid, base + 10 + i));
            }
            m.updateAppWidget(id, v);
        } catch (Throwable e) { }
    }

    static String optApp(Context c, String k) {
        try { return new JSONObject(prefs(c).getString("app", "{}")).optString(k, ""); } catch (Exception e) { return ""; }
    }
}
