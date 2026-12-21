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
 * Widgets de la pantalla de inicio: los próximos estrenos (series nuevas y temporadas nuevas)
 * de todas las plataformas, para descubrir qué ver más adelante.
 * Mediano: 4 carátulas. Grande: lista agrupada por cuándo sale, con filtro por plataforma.
 * Con el + se suma la serie a Vuelven sin abrir la app (la app la procesa cuando se abre).
 * Solo se muestra el número de temporada: nunca títulos de capítulos (sin spoilers).
 * Los datos los baja EstrenosJob dos veces por día; la app le pasa tu lista, tus plataformas y tus estrenos.
 */
public class Estrenos extends AppWidgetProvider {
    static final String AGREGAR = "ar.miramas.app.WID_AGREGAR", FILTRO = "ar.miramas.app.WID_FILTRO";
    static final int GRANDE = 0, MEDIANO = 1;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("widget", Context.MODE_PRIVATE); }

    int tipo() { return GRANDE; }

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) pintar(c, m, id, tipo());
        EstrenosJob.programar(c, false);
    }

    @Override
    public void onEnabled(Context c) { EstrenosJob.programar(c, true); }

    @Override
    public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
        if (i == null || i.getAction() == null) return;
        SharedPreferences p = prefs(c);
        if (AGREGAR.equals(i.getAction())) {
            agregar(c, i);
        } else if (FILTRO.equals(i.getAction())) {
            int id = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0);
            p.edit().putInt("flt" + id, p.getInt("flt" + id, 0) + 1).apply();
            pintar(c, AppWidgetManager.getInstance(c), id, GRANDE);
        }
    }

    /** Lo que dice la etiqueta amarilla: "Tu lista" (para ver) o "En Vuelven" (la seguís). */
    static String etiqueta(Context c, Item x) { return c.getString(x.lista ? R.string.wid_tu_lista : R.string.wid_en_vuelven); }

    /** El + : deja la serie anotada para que la app la sume a Vuelven y la marca como "Tu lista" ya mismo. */
    static void agregar(Context c, Intent i) {
        int sid = i.getIntExtra("sid", 0);
        if (sid == 0) return;
        SharedPreferences p = prefs(c);
        try {
            JSONArray q = new JSONArray(p.getString("agregar", "[]"));
            boolean ya = false;
            for (int k = 0; k < q.length(); k++) if (q.getJSONObject(k).optInt("sid") == sid) ya = true;
            if (!ya) q.put(new JSONObject().put("sid", sid).put("n", i.getStringExtra("n")).put("img", i.getStringExtra("img"))
                .put("svc", i.getStringExtra("svc")).put("s", i.getIntExtra("s", 1)).put("f", i.getStringExtra("f")));
            JSONArray a = new JSONArray(p.getString("agregados", "[]"));
            a.put(sid);
            p.edit().putString("agregar", q.toString()).putString("agregados", a.toString()).apply();
            android.widget.Toast.makeText(c, "Listo: " + i.getStringExtra("n") + " queda en Vuelven", android.widget.Toast.LENGTH_SHORT).show();
        } catch (Exception e) { }
        pintarTodos(c);
    }

    @Override
    public void onDeleted(Context c, int[] ids) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (int id : ids) e.remove("flt" + id);
        e.apply();
    }

    /** Redibuja todos los widgets puestos (después de bajar datos o cuando la app cambia algo). */
    static void pintarTodos(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (int id : m.getAppWidgetIds(new ComponentName(c, EstrenosGrande.class))) pintar(c, m, id, GRANDE);
        int[] med = m.getAppWidgetIds(new ComponentName(c, EstrenosMediano.class));
        for (int id : med) pintar(c, m, id, MEDIANO);
        if (med.length > 0) m.notifyAppWidgetViewDataChanged(med, R.id.mazo);
    }

    static boolean hayWidgets(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        return m.getAppWidgetIds(new ComponentName(c, EstrenosGrande.class)).length > 0
            || m.getAppWidgetIds(new ComponentName(c, EstrenosMediano.class)).length > 0;
    }

    // ---------- fechas ----------
    static final SimpleDateFormat F = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    static final String[] DIAS = {"dom", "lun", "mar", "mié", "jue", "vie", "sáb"};

    static String dia(int mas) {
        Calendar k = Calendar.getInstance();
        k.add(Calendar.DAY_OF_YEAR, mas);
        return F.format(k.getTime());
    }

    static int faltan(String f) {
        try {
            Calendar a = Calendar.getInstance(), b = Calendar.getInstance();
            b.setTime(F.parse(f));
            a.set(Calendar.HOUR_OF_DAY, 0); a.set(Calendar.MINUTE, 0); a.set(Calendar.SECOND, 0); a.set(Calendar.MILLISECOND, 0);
            return (int) Math.round((b.getTimeInMillis() - a.getTimeInMillis()) / 86400000.0);
        } catch (Exception e) { return 0; }
    }

    /** "Hoy", "Mañana", "vie 18/12" (esta semana) o "14/1". */
    static String fecha(String f) {
        int d = faltan(f);
        if (d <= 0) return "Hoy";
        if (d == 1) return "Mañana";
        try {
            Calendar k = Calendar.getInstance();
            k.setTime(F.parse(f));
            String dm = k.get(Calendar.DAY_OF_MONTH) + "/" + (k.get(Calendar.MONTH) + 1);
            return d <= 6 ? DIAS[k.get(Calendar.DAY_OF_WEEK) - 1] + " " + dm : dm;
        } catch (Exception e) { return f; }
    }

    static String enDias(String f) {
        int d = faltan(f);
        return d <= 0 ? "hoy" : d == 1 ? "mañana" : "en " + d + " días";
    }

    // ---------- datos ----------
    static class Item {
        int sid, temp; String n, img, svc, f; double w; boolean mio, paga, lista;
        double puntos() { return w + (mio ? 40 : 0) + (paga ? 12 : 0); }
    }

    /** Todos los estrenos que vienen (desde hoy), uno por serie: los que baja el widget más los de tu lista que tiene la app. */
    static List<Item> todos(Context c) {
        SharedPreferences p = prefs(c);
        List<Item> L = new ArrayList<>();
        try {
            JSONObject d = new JSONObject(p.getString("app", "{}"));
            Set<Integer> mios = new HashSet<>();
            JSONArray a = d.optJSONArray("mios");
            if (a != null) for (int i = 0; i < a.length(); i++) mios.add(a.optInt(i));
            a = new JSONArray(p.getString("agregados", "[]"));
            for (int i = 0; i < a.length(); i++) mios.add(a.optInt(i));
            /* "Tu lista" es lo que tenés para ver; lo que solo seguís en Vuelven se marca aparte */
            Set<Integer> lista = new HashSet<>();
            a = d.optJSONArray("lista");
            if (a != null) for (int i = 0; i < a.length(); i++) lista.add(a.optInt(i));
            Set<String> pagas = new HashSet<>();
            a = d.optJSONArray("pagas");
            if (a != null) for (int i = 0; i < a.length(); i++) pagas.add(a.optString(i));
            String hoy = dia(0), tope = dia(200);
            Map<Integer, Item> por = new HashMap<>();
            JSONArray[] fuentes = {new JSONArray(p.getString("items", "[]")), d.optJSONArray("prox")};
            for (int s = 0; s < fuentes.length; s++) {
                JSONArray it = fuentes[s];
                if (it == null) continue;
                for (int i = 0; i < it.length(); i++) {
                    JSONObject z = it.getJSONObject(i);
                    String f = z.optString("f");
                    if (f.length() < 10 || f.compareTo(hoy) < 0 || f.compareTo(tope) > 0) continue;
                    Item x = new Item();
                    x.sid = z.optInt("sid"); x.n = z.optString("n"); x.img = z.optString("img");
                    x.svc = z.optString("svc"); x.f = f; x.temp = z.optInt("s", 1); x.w = z.optDouble("w", 0);
                    x.mio = s == 1 || mios.contains(x.sid); x.lista = lista.contains(x.sid); x.paga = pagas.contains(x.svc);
                    if (x.sid == 0 || x.svc.isEmpty()) continue;
                    Item y = por.get(x.sid);
                    if (y == null || x.f.compareTo(y.f) < 0) { if (y != null) { x.mio |= y.mio; x.lista |= y.lista; x.w = Math.max(x.w, y.w); } por.put(x.sid, x); }
                    else { y.mio |= x.mio; y.lista |= x.lista; y.w = Math.max(x.w, y.w); if ((y.img == null || y.img.isEmpty()) && x.img != null) y.img = x.img; }
                }
            }
            L.addAll(por.values());
        } catch (Exception e) { }
        return L;
    }

    /** Los n más interesantes (tu lista, tus plataformas, lo más popular) entre los próximos "dias", ordenados por fecha. */
    static List<Item> elegir(List<Item> L, int n, int dias) {
        String tope = dia(dias);
        List<Item> c = new ArrayList<>();
        for (Item x : L) if (x.f.compareTo(tope) <= 0) c.add(x);
        Collections.sort(c, (x, y) -> Double.compare(y.puntos(), x.puntos()));
        List<Item> r = new ArrayList<>(c.subList(0, Math.min(n, c.size())));
        Collections.sort(r, (x, y) -> x.f.compareTo(y.f));
        return r;
    }

    /** Las plataformas que tienen estrenos, para el filtro del widget grande. */
    static List<String> plataformas(List<Item> L) {
        List<String> r = new ArrayList<>();
        for (String k : new String[]{"netflix", "disney", "hbo", "prime", "appletv", "paramount", "crunchyroll"})
            for (Item x : L) if (k.equals(x.svc)) { r.add(k); break; }
        return r;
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
    static int fl() { return PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0); }

    static PendingIntent abrir(Context c, String ir, int req) {
        Intent i = new Intent(c, MainActivity.class).putExtra("ir", ir)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, req, i, fl());
    }

    static PendingIntent sumar(Context c, Item x, Class<?> k) {
        Intent i = new Intent(c, k).setAction(AGREGAR).putExtra("sid", x.sid).putExtra("n", x.n).putExtra("img", x.img)
            .putExtra("svc", x.svc).putExtra("s", x.temp).putExtra("f", x.f).setData(android.net.Uri.parse("miramas://sumar/" + x.sid));
        return PendingIntent.getBroadcast(c, x.sid, i, fl());
    }

    /** Las cartas del mazo: las más interesantes de los próximos 4 meses, por fecha. */
    static List<Item> mazo(Context c) { return elegir(todos(c), 16, 120); }

    static String sub(Context c, Item x, boolean corto) {
        String t = x.temp > 1 ? (corto ? "T" + x.temp : "Temporada " + x.temp) : (corto ? "Nueva" : "Serie nueva");
        return t + " · " + nombre(c, x.svc);
    }

    // ---------- dibujo ----------
    static void pintar(Context c, AppWidgetManager m, int id, int tipo) {
        try {
            RemoteViews v = new RemoteViews(c.getPackageName(), tipo == GRANDE ? R.layout.widget_grande : R.layout.widget_mediano);
            SharedPreferences p = prefs(c);
            boolean trans = "trans".equals(optApp(c, "fondo"));
            v.setInt(R.id.raiz, "setBackgroundResource", trans ? R.drawable.wid_fondo_trans : R.drawable.wid_fondo_oscuro);
            float dp = c.getResources().getDisplayMetrics().density;
            int base = id * 40;
            boolean cargado = p.contains("items");
            Class<?> k = tipo == GRANDE ? EstrenosGrande.class : EstrenosMediano.class;
            v.setOnClickPendingIntent(R.id.cab, abrir(c, "descubrir", base + 1));
            List<Item> T = todos(c);

            if (tipo == MEDIANO) {
                /* mazo de carátulas: se desliza de a una (StackView con EstrenosMazo) */
                v.setOnClickPendingIntent(R.id.mas, abrir(c, "descubrir", base + 2));
                Intent sv = new Intent(c, EstrenosMazo.class).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
                sv.setData(android.net.Uri.parse(sv.toUri(Intent.URI_INTENT_SCHEME)));
                v.setRemoteAdapter(R.id.mazo, sv);
                v.setEmptyView(R.id.mazo, R.id.vacio);
                v.setTextViewText(R.id.vacio, cargado ? "No encontré estrenos próximos." : c.getString(R.string.wid_cargando));
                int flm = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                v.setPendingIntentTemplate(R.id.mazo, PendingIntent.getActivity(c, base + 5, new Intent(c, WidToque.class), flm));
                m.updateAppWidget(id, v);
                return;
            }

            // grande: filtro por plataforma (se toca y pasa a la siguiente)
            List<String> P = plataformas(T);
            int fi = p.getInt("flt" + id, 0) % (P.size() + 1);
            String flt = fi == 0 ? null : P.get(fi - 1);
            v.setTextViewText(R.id.flt, (flt == null ? "Todas" : nombre(c, flt)) + " ▾");
            Intent t = new Intent(c, EstrenosGrande.class).setAction(FILTRO).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .setData(android.net.Uri.parse("miramas://flt/" + id));
            v.setOnClickPendingIntent(R.id.flt, PendingIntent.getBroadcast(c, base + 3, t, fl()));
            List<Item> F2 = new ArrayList<>();
            for (Item x : T) if (flt == null || flt.equals(x.svc)) F2.add(x);
            List<Item> L = elegir(F2, 7, 200);
            v.removeAllViews(R.id.lista);
            v.setViewVisibility(R.id.vacio, L.isEmpty() ? View.VISIBLE : View.GONE);
            v.setViewVisibility(R.id.lista, L.isEmpty() ? View.GONE : View.VISIBLE);
            if (L.isEmpty()) v.setTextViewText(R.id.vacio, !cargado ? c.getString(R.string.wid_cargando) : flt == null ? "No encontré estrenos próximos." : "No hay estrenos próximos de " + nombre(c, flt) + ".");
            Calendar fm = Calendar.getInstance();
            fm.add(Calendar.MONTH, 2); fm.set(Calendar.DAY_OF_MONTH, 1); fm.add(Calendar.DAY_OF_YEAR, -1);
            String finMesQueViene = F.format(fm.getTime()), semana = dia(6);
            String grupo = "";
            for (int i = 0; i < L.size(); i++) {
                Item x = L.get(i);
                String g = x.f.compareTo(semana) <= 0 ? "ESTA SEMANA" : x.f.compareTo(finMesQueViene) <= 0 ? "ESTE MES Y EL QUE VIENE" : "MÁS ADELANTE";
                if (!g.equals(grupo)) {
                    grupo = g;
                    RemoteViews s = new RemoteViews(c.getPackageName(), R.layout.wid_sec);
                    s.setTextViewText(R.id.sec, g);
                    v.addView(R.id.lista, s);
                }
                RemoteViews q = new RemoteViews(c.getPackageName(), R.layout.wid_fila);
                Bitmap b = poster(c, x.sid, (int) (32 * dp), 6 * dp);
                if (b != null) q.setImageViewBitmap(R.id.f_img, b);
                q.setTextViewText(R.id.f_n, x.n);
                q.setTextViewText(R.id.f_s, sub(c, x, false));
                q.setTextColor(R.id.f_s, x.paga ? 0xFF4ADE80 : 0xFFA1A1AA);
                q.setTextViewText(R.id.f_f, fecha(x.f));
                q.setTextViewText(R.id.f_d, enDias(x.f));
                q.setViewVisibility(R.id.f_tu, x.mio ? View.VISIBLE : View.GONE);
                q.setTextViewText(R.id.f_tu, etiqueta(c, x));
                q.setViewVisibility(R.id.f_mas, x.mio ? View.GONE : View.VISIBLE);
                q.setOnClickPendingIntent(R.id.fila, abrir(c, "info/t" + x.sid, base + 10 + i));
                if (!x.mio) q.setOnClickPendingIntent(R.id.f_mas, sumar(c, x, k));
                v.addView(R.id.lista, q);
            }
            m.updateAppWidget(id, v);
        } catch (Throwable e) { }
    }

    static String optApp(Context c, String k) {
        try { return new JSONObject(prefs(c).getString("app", "{}")).optString(k, ""); } catch (Exception e) { return ""; }
    }
}
