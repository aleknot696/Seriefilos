package ar.miramas.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Seguimiento automático: queda atento a las teles (LG, Samsung, Google TV y Roku) y anota qué plataforma estuvo
 * en pantalla y cuánto tiempo. Guarda todo en SharedPreferences "tele".
 *
 * La app manda la lista de teles ("teles"): las de tu casa y las de paso (de viaje). Cada tele tiene su hilo.
 * Las de tu casa se escuchan en tu horario y, fuera de horario, con una revisión rápida cada 10 minutos.
 * Una de paso se escucha todo el día mientras dure, y mientras estás lejos no se buscan las de tu casa.
 * Cuando el celular vuelve a ver una tele de tu casa (por su identificador UPnP), se deja de usar la de paso.
 */
public class TeleServicio extends Service {
    static final String PREF = "tele";
    static final String PARAR = "ar.miramas.app.TELE_PARAR";
    private static final String CANAL = "tele_min";
    private volatile boolean vivo;
    private Thread hilo;
    private PowerManager.WakeLock wl;
    private WifiManager.WifiLock wfl;
    private final Object mon = new Object(), monS = new Object();
    static volatile TeleServicio inst;

    /* Fuera de tu horario no escucho todo el tiempo: cada 10 minutos hago una revisión rápida (unos segundos, sin dejar
       el Wi-Fi a full) por si prendiste una plataforma. Si encuentro una, sigo escuchando completo hasta que la cierres. */
    static final long SONDEO = 10 * 60000L, SONDEO_DUR = 30000L;
    /* Fuera de horario y sin nada abierto, el servicio se apaga entre revisiones (sin servicio no hay notificación) y lo vuelve
       a prender la alarma. Solo con Android 12 o más nuevo y la batería sin optimizar para la app: es la excepción que deja
       prenderlo desde segundo plano. Al prenderse para una revisión arranca "en silencio": su notificación no tiene botones,
       así Android la demora 10 segundos, y la revisión dura como mucho 8: si no encuentra nada, se apaga sin que se vea. */
    static final long SONDEO_SIL = 8000L;
    private volatile boolean silencio = false, durmiendo = false;
    private volatile int ultStart = 0;
    private volatile long arranque = 0;
    private volatile long sondeoHasta = 0, sondeoIni = 0, sondeoAnt = 0, proxSondeo = 0, ultEscucha = 0, proxLugar = 0;
    private PowerManager.WakeLock wlb;

    /** Los hilos de cada tele, por identificador. */
    private final java.util.Map<String, Tv> tvs = new java.util.LinkedHashMap<>();

    /* ===== La lista de teles ===== */

    /** Las teles que manda la app: [{id, tipo (lg|samsung|google|roku), ip, nom, reg, ids, uu, paso, act, hasta, rec}]. */
    static synchronized JSONArray lista(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.contains("teles")) migrar(p);
        try { return new JSONArray(p.getString("teles", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    static synchronized void guardarLista(Context c, JSONArray L) { prefs(c).edit().putString("teles", L.toString()).apply(); }

    /** Versiones anteriores guardaban una tele por marca ("ip", "sam_ip", "g_ip", "r_ip"): las paso a la lista, como teles de tu casa. */
    static void migrar(SharedPreferences p) {
        JSONArray L = new JSONArray();
        SharedPreferences.Editor e = p.edit();
        try {
            String[][] V = { { "lg0", "lg", "ip", "act" }, { "sam0", "samsung", "sam_ip", "s" }, { "gtv0", "google", "g_ip", "g" }, { "roku0", "roku", "r_ip", "r" } };
            for (String[] v : V) {
                String ip = p.getString(v[2], "");
                if (ip.isEmpty()) continue;
                JSONObject t = new JSONObject().put("id", v[0]).put("tipo", v[1]).put("ip", ip).put("act", 1).put("paso", 0);
                if ("lg".equals(v[1])) t.put("reg", p.getString("reg", ""));
                if ("samsung".equals(v[1])) t.put("ids", new JSONArray(p.getString("sam_ids", "[]")));
                try { t.put("uu", new JSONArray(p.getString(v[2] + "_uu", "[]"))); } catch (Exception x) { }
                L.put(t);
                /* lo que estaba abierto en ese momento sigue en la tele nueva */
                String k = "t." + v[0] + ".", pre = v[3] + "_";
                String app = p.getString(pre + "app", "");
                if (!app.isEmpty()) {
                    e.putString(k + "app", app).putLong(k + "desde", p.getLong(pre + "desde", 0)).putLong(k + "visto", p.getLong(pre + "visto", 0));
                    if ("lg".equals(v[1])) e.putLong(k + "rep", p.getLong("act_rep", 0)).putLong(k + "rep_desde", p.getLong("rep_desde", 0)).putString(k + "tramos", p.getString("act_tramos", "[]"));
                }
                if ("lg".equals(v[1]) && p.getBoolean("md_ok", false)) e.putBoolean(k + "md_ok", true);
                e.putLong(k + "ok", p.getLong(v[2] + "_ok", 0));
            }
        } catch (Exception x) { }
        for (String k : new String[] { "ip", "reg", "sam_ip", "sam_ids", "g_ip", "r_ip", "act_app", "act_desde", "act_visto", "act_rep", "rep_desde", "act_tramos",
                "s_app", "s_desde", "s_visto", "g_app", "g_desde", "g_visto", "r_app", "r_desde", "r_visto", "md_ok" }) e.remove(k);
        for (String r : new String[] { "ip", "sam_ip", "g_ip", "r_ip" }) e.remove(r + "_uu").remove(r + "_ok").remove(r + "_apr").remove(r + "_scan");
        e.putString("teles", L.toString()).apply();
    }

    /** ¿Hay alguna tele de esos tipos en uso ahora? (para la pregunta diaria). */
    static boolean hayTipo(Context c, String... tipos) {
        JSONArray L = lista(c);
        for (int i = 0; i < L.length(); i++) {
            JSONObject t = L.optJSONObject(i);
            if (t == null || t.optInt("act", 1) != 1) continue;
            for (String x : tipos) if (x.equals(t.optString("tipo"))) return true;
        }
        return false;
    }

    private boolean lejos() { return prefs(this).getBoolean("lejos", false); }

    /** Las apps abiertas ahora en todas las teles, separadas por "|". */
    static String abiertas(SharedPreferences p) {
        JSONArray L;
        try { L = new JSONArray(p.getString("teles", "[]")); } catch (Exception e) { L = new JSONArray(); }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < L.length(); i++) {
            JSONObject t = L.optJSONObject(i);
            if (t != null) b.append(p.getString("t." + t.optString("id") + ".app", "")).append('|');
        }
        return b.toString();
    }

    /** Si el seguimiento quedó activo pero el servicio no corre (Android lo cerró, se actualizó la app o se reinició el celular), lo vuelve a arrancar. */
    static void arrancar(Context c) {
        try {
            SharedPreferences p = prefs(c);
            if (inst != null || !p.getBoolean("activo", false)) return;
            if (lista(c).length() == 0) return;
            androidx.core.content.ContextCompat.startForegroundService(c, new Intent(c, TeleServicio.class));
        } catch (Exception e) {
            /* Android no deja arrancarlo ahora (por ejemplo, si la app volvió a tener la batería optimizada): se reintenta al abrir la app */
            noArranca(c);
        }
    }

    /** Android 12 o más nuevo solo deja volver a prender el servicio desde una alarma si la app tiene la batería sin optimizar. */
    static boolean dormirPermitido(Context c) {
        if (Build.VERSION.SDK_INT < 31) return false;  // antes de Android 12 la notificación se vería en cada revisión: sigue como siempre
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Exception e) { return false; }
    }

    /** El seguimiento estaba dormido y Android no dejó prenderlo: un aviso (como mucho uno por día) para abrir la app. */
    static void noArranca(Context c) {
        try {
            SharedPreferences p = prefs(c);
            if (!p.getBoolean("activo", false) || p.getLong("duerme", 0) == 0) return;
            p.edit().remove("duerme").apply();
            long now = System.currentTimeMillis();
            if (now - p.getLong("noarr_t", 0) < 20 * 3600000L) return;
            p.edit().putLong("noarr_t", now).apply();
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel("tele_estado", "Estado del seguimiento", NotificationManager.IMPORTANCE_LOW));
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            Intent i = new Intent(c, MainActivity.class).setAction(Intent.ACTION_VIEW).putExtra("ir", "tele").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            String txt = "Android no me dejó volver a revisar la tele. Abrí Mirá+ y sigue solo.";
            nm.notify(12, new NotificationCompat.Builder(c, "tele_estado")
                .setSmallIcon(R.drawable.ic_stat_miramas)
                .setContentTitle("El seguimiento automático se frenó")
                .setContentText(txt)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(txt))
                .setContentIntent(PendingIntent.getActivity(c, 12, i, fl))
                .setAutoCancel(true)
                .build());
        } catch (Exception e) { }
    }

    /** Alarma diaria a las 19:50 que revisa que el servicio esté corriendo antes de la noche. */
    static void guardia(Context c) {
        try {
            android.app.AlarmManager am = (android.app.AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            java.util.Calendar k = java.util.Calendar.getInstance();
            k.set(java.util.Calendar.HOUR_OF_DAY, 19); k.set(java.util.Calendar.MINUTE, 50); k.set(java.util.Calendar.SECOND, 0);
            if (k.getTimeInMillis() <= System.currentTimeMillis()) k.add(java.util.Calendar.DAY_OF_YEAR, 1);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(c, 3, new Intent(c, TeleDespertar.class).setAction("ar.miramas.app.TELE_GUARDIA"), fl);
            if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, k.getTimeInMillis(), pi);
            else am.set(android.app.AlarmManager.RTC_WAKEUP, k.getTimeInMillis(), pi);
        } catch (Exception e) { }
    }

    /* ===== Si la tele cambia de dirección en el Wi-Fi (el router le da otra), la busco por su identificador UPnP ===== */
    static String uuidDe(String usn) {
        if (usn == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("uuid:([^:]+(?::[^:]+)*?)(?:::|$)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(usn.trim());
        return m.find() ? m.group(1).toLowerCase() : "";
    }

    /** Busca equipos en la red (SSDP) unos segundos: lista de [ip, uuid]. */
    static java.util.List<String[]> ssdp(Context c, int ms) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        WifiManager.MulticastLock lock = null;
        java.net.MulticastSocket s = null;
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) { lock = wm.createMulticastLock("miramas:ssdp"); lock.acquire(); }
            s = new java.net.MulticastSocket();
            s.setSoTimeout(400);
            java.net.InetAddress grp = java.net.InetAddress.getByName("239.255.255.250");
            for (String st : new String[] { "ssdp:all", "upnp:rootdevice", "roku:ecp" }) {
                byte[] b = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + st + "\r\n\r\n").getBytes("UTF-8");
                s.send(new java.net.DatagramPacket(b, b.length, grp, 1900));
            }
            long fin = System.currentTimeMillis() + ms;
            byte[] buf = new byte[4096];
            java.util.Set<String> vistos = new java.util.HashSet<>();
            while (System.currentTimeMillis() < fin) {
                java.net.DatagramPacket p = new java.net.DatagramPacket(buf, buf.length);
                try { s.receive(p); } catch (java.net.SocketTimeoutException e) { continue; }
                String txt = new String(p.getData(), 0, p.getLength(), "UTF-8"), usn = "";
                for (String l : txt.split("\r?\n")) if (l.toUpperCase().startsWith("USN:")) usn = l.substring(4).trim();
                String ip = p.getAddress().getHostAddress(), u = uuidDe(usn);
                if (u.isEmpty() || !vistos.add(ip + "|" + u)) continue;
                out.add(new String[] { ip, u });
            }
        } catch (Exception e) { } finally {
            if (s != null) s.close();
            if (lock != null && lock.isHeld()) lock.release();
        }
        return out;
    }

    /** Lo llama la alarma al empezar una ventana horaria (o el plugin cuando cambian las ventanas o la lista de teles). */
    void despertar() { synchronized (mon) { mon.notifyAll(); } synchronized (monS) { monS.notifyAll(); } }

    /** Sonó la alarma: me aseguro unos segundos de CPU para que el hilo llegue a mirar la tele. */
    void alarmaSono() { breve(30000); despertar(); }

    private void esperar(long ms) throws InterruptedException {
        if (ms <= 0) return;
        synchronized (mon) { mon.wait(ms); }
    }

    /** La espera de los hilos de cada tele: la corta el comienzo de una revisión o un cambio en la lista. */
    private void dormir(long ms) throws InterruptedException {
        if (ms <= 0) return;
        synchronized (monS) { monS.wait(ms); }
    }

    private void avisarBucle() { synchronized (mon) { mon.notifyAll(); } }

    /** Ventanas [desde, hasta] en ms en las que conviene registrar. Sin ventanas: siempre. */
    private long[][] ventanas() {
        try {
            JSONArray a = new JSONArray(prefs(this).getString("ventanas", "[]"));
            long[][] v = new long[a.length()][2];
            for (int i = 0; i < a.length(); i++) { JSONArray x = a.getJSONArray(i); v[i][0] = x.getLong(0); v[i][1] = x.getLong(1); }
            return v;
        } catch (Exception e) { return new long[0][2]; }
    }

    /** Para la app: estoy escuchando (en horario, porque hay una plataforma abierta o porque hay una tele de paso). */
    boolean ventanaAhora() { long now = System.currentTimeMillis(); return (enVentana(now) && hayCasa()) || hayAbierta() || hayPaso(); }

    long proxRevision() { return proxSondeo; }

    private boolean enVentana(long now) {
        long[][] v = ventanas();
        if (v.length == 0) return true;
        long ult = 0;
        for (long[] x : v) { if (now >= x[0] && now <= x[1]) return true; if (x[1] > ult) ult = x[1]; }
        // si las ventanas ya vencieron (la app no se abrió en días), escucho siempre en vez de quedarme dormido
        return ult < now;
    }

    private long proxVentana(long now) {
        long m = 0;
        for (long[] x : ventanas()) if (x[0] > now && (m == 0 || x[0] < m)) m = x[0];
        return m;
    }

    /** Fuera de horario, durante la revisión rápida. */
    private boolean enSondeo(long now) { return now < sondeoHasta && !enVentana(now); }

    /** Cuándo empezó (más o menos) lo que encontró la revisión: a mitad de camino desde la última vez que miré. */
    private long estimado(long now) {
        long ref = Math.max(sondeoAnt, ultEscucha);
        if (ref <= 0 || now - ref > 2 * SONDEO) ref = now - SONDEO;
        return ref + (now - ref) / 2;
    }

    private synchronized java.util.List<Tv> hilos() { return new java.util.ArrayList<>(tvs.values()); }

    /** ¿Hay teles de tu casa que escuchar? (no si estás lejos). */
    private boolean hayCasa() {
        if (lejos()) return false;
        for (Tv t : hilos()) if (!t.paso() && t.puede()) return true;
        return false;
    }

    private boolean hayPaso() {
        for (Tv t : hilos()) if (t.paso() && t.puede()) return true;
        return false;
    }

    /** ¿Ya miraron todas las teles de tu casa en esta revisión? */
    private boolean todosMiraron(long ini) {
        for (Tv t : hilos()) if (!t.paso() && t.puede() && t.miro != ini) return false;
        return true;
    }

    /** ¿Hay una plataforma abierta en alguna tele? */
    boolean hayAbierta() {
        for (Tv t : hilos()) if (esPlat(t.app())) return true;
        return false;
    }

    private boolean wifi() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            return wm == null || wm.isWifiEnabled();
        } catch (Exception e) { return true; }
    }

    private synchronized void tomarLocks() {
        try {
            if (wl == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "miramas:tele");
                wl.setReferenceCounted(false);
            }
            if (!wl.isHeld()) wl.acquire();
            if (wfl == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                wfl = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "miramas:tele");
                wfl.setReferenceCounted(false);
            }
            if (!wfl.isHeld()) wfl.acquire();
        } catch (Exception e) { /* sigue sin locks */ }
    }

    private synchronized void soltarLocks() {
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception e) { }
        try { if (wfl != null && wfl.isHeld()) wfl.release(); } catch (Exception e) { }
    }

    /** CPU despierta por un rato corto (la revisión), sin el Wi-Fi a full. Se suelta sola. */
    private synchronized void breve(long ms) {
        try {
            if (wlb == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wlb = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "miramas:revision");
                wlb.setReferenceCounted(false);
            }
            wlb.acquire(ms);
        } catch (Exception e) { }
    }

    private synchronized void soltarBreve() {
        try { if (wlb != null && wlb.isHeld()) wlb.release(); } catch (Exception e) { }
    }

    private void alarma(long t) {
        try {
            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(Context.ALARM_SERVICE);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getBroadcast(this, 2, new Intent(this, TeleDespertar.class), fl);
            boolean exacta = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
            if (Build.VERSION.SDK_INT >= 23 && exacta) am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, t, pi);
            else if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, t, pi);
            else am.set(android.app.AlarmManager.RTC_WAKEUP, t, pi);
        } catch (Exception e) { }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREF, Context.MODE_PRIVATE); }

    /* ===== Qué plataforma es cada app de la tele (lo manda la app en "datos"; si todavía no llegó, una lista básica) ===== */
    private static final String[][] PLAT = { { "netflix", "netflix" }, { "hbo|^max$", "hbo" }, { "disney", "disney" }, { "prime|amazon", "prime" },
        { "apple", "appletv" }, { "crunchyroll", "crunchyroll" }, { "paramount|^com\\.cbs\\.", "paramount" }, { "^com\\.wbd\\.stream", "hbo" }, { "star\\+", "disney" } };
    private static final String[][] NOMBRES = { { "netflix", "Netflix" }, { "hbo", "HBO Max" }, { "disney", "Disney+" }, { "prime", "Prime Video" },
        { "appletv", "Apple TV" }, { "crunchyroll", "Crunchyroll" }, { "paramount", "Paramount+" } };
    private String datosRaw = null;
    private JSONObject datosJ = new JSONObject();
    private final java.util.List<java.util.regex.Pattern> pats = new java.util.ArrayList<>();
    private final java.util.List<String> svcs = new java.util.ArrayList<>();

    private synchronized JSONObject datos() {
        String s = prefs(this).getString("datos", "");
        if (s.equals(datosRaw)) return datosJ;
        datosRaw = s;
        pats.clear();
        svcs.clear();
        try { datosJ = new JSONObject(s.isEmpty() ? "{}" : s); } catch (Exception e) { datosJ = new JSONObject(); }
        JSONArray ap = datosJ.optJSONArray("apps");
        if (ap != null && ap.length() > 0) {
            for (int i = 0; i < ap.length(); i++) {
                try { JSONArray x = ap.getJSONArray(i); pats.add(java.util.regex.Pattern.compile(x.getString(0), java.util.regex.Pattern.CASE_INSENSITIVE)); svcs.add(x.getString(1)); }
                catch (Exception e) { }
            }
        } else for (String[] x : PLAT) { pats.add(java.util.regex.Pattern.compile(x[0], java.util.regex.Pattern.CASE_INSENSITIVE)); svcs.add(x[1]); }
        return datosJ;
    }

    /** La plataforma de esa app ("" si es el inicio de la tele, la TV en vivo u otra app). */
    private synchronized String svcDe(String app) {
        if (app == null || app.isEmpty()) return "";
        datos();
        for (int i = 0; i < pats.size(); i++) if (pats.get(i).matcher(app).find()) return svcs.get(i);
        return "";
    }

    private boolean esPlat(String app) { return !svcDe(app).isEmpty(); }

    private String nombre(String svc, String app) {
        JSONObject n = datos().optJSONObject("nombres");
        String s = n != null ? n.optString(svc, "") : "";
        if (!s.isEmpty()) return s;
        for (String[] x : NOMBRES) if (x[0].equals(svc)) return x[1];
        return app;
    }

    /* ===== La notificación fija: qué estás mirando (con play o pausa) o, si no hay nada abierto, cómo estoy escuchando ===== */
    private static final String CANAL_VER = "tele_ver", CANAL_AVISO = "tele_aviso", CANAL_PASO = "tele_paso";
    private static final int AVISO_ID = 9, PASO_ID = 10, AMARILLO = 0xFFFACC15, OSCURO = 0xFF18181B, GRIS = 0xFF3F3F46, AMBAR = 0xFFFBBF24;
    private boolean canalesOk = false, enPrimerPlano = false;
    private String ultClave = "", avisoApp = null;
    private long avisoVisto = 0, avisoGuardado = 0;
    private final java.util.Map<Integer, Bitmap> circulos = new java.util.HashMap<>();

    private void canales(NotificationManager nm) {
        if (canalesOk || nm == null || Build.VERSION.SDK_INT < 26) return;
        nm.deleteNotificationChannel("tele");
        NotificationChannel ch = new NotificationChannel(CANAL, "Seguimiento automático", NotificationManager.IMPORTANCE_MIN);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        NotificationChannel v = new NotificationChannel(CANAL_VER, "Viendo en la tele", NotificationManager.IMPORTANCE_LOW);
        v.setDescription("Mientras mirás algo: la plataforma, si está en pausa y cuánto llevás");
        v.setShowBadge(false);
        nm.createNotificationChannel(v);
        NotificationChannel a = new NotificationChannel(CANAL_AVISO, "Cuando empezás a mirar", NotificationManager.IMPORTANCE_HIGH);
        a.setDescription("Un aviso de unos segundos arriba de la pantalla, sin sonido");
        a.setSound(null, null);
        a.enableVibration(false);
        a.setShowBadge(false);
        nm.createNotificationChannel(a);
        NotificationChannel ps = new NotificationChannel(CANAL_PASO, "Teles de paso", NotificationManager.IMPORTANCE_LOW);
        ps.setDescription("Cuando volvés a casa o empiezo a usar una tele de paso");
        ps.setShowBadge(false);
        nm.createNotificationChannel(ps);
        canalesOk = true;
    }

    private static String hora(long t) { return new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(new java.util.Date(t)); }

    /** Lo que está abierto ahora en alguna tele. */
    private static final class Viendo { String tv, app, svc, nom, tit = ""; long desde, rep, base; boolean info, play, paso; }

    private Viendo viendo(long now) {
        SharedPreferences p = prefs(this);
        for (Tv t : hilos()) {
            String app = t.app(), svc = svcDe(app);
            if (svc.isEmpty()) continue;
            long visto = p.getLong(t.k("visto"), 0);
            if (visto > 0 && now - visto > ("google".equals(t.tipo) ? 6 : 3) * 60000L) continue;
            Viendo v = new Viendo();
            v.tv = t.id;
            v.app = app;
            v.svc = svc;
            v.nom = nombre(svc, app);
            v.paso = t.paso();
            v.desde = p.getLong(t.k("desde"), now);
            v.tit = p.getString(t.k("tit"), "");
            /* LG, Roku y Google TV (con las apps que informan) que avisan si el video está en play o en pausa */
            if ((t.lg && p.getBoolean(t.k("md_ok"), false)) || ((t.roku || t.google) && p.getBoolean(t.k("md_ses"), false))) {
                long rd = p.getLong(t.k("rep_desde"), 0), r0 = p.getLong(t.k("rep"), 0);
                v.info = true;
                v.play = rd > 0;
                v.rep = r0 + (rd > 0 ? Math.max(0, now - rd) : 0);
                v.base = rd > 0 ? rd - r0 : 0;
            }
            return v;
        }
        return null;
    }

    private PendingIntent abrir() {
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent i = new Intent(this, MainActivity.class).setAction(Intent.ACTION_VIEW).putExtra("ir", "tele").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, i, fl);
    }

    /** Un círculo de color con el ícono adentro, para que el play o la pausa se vean grandes en la notificación. */
    private Bitmap circulo(int res, int fondo, int tinta) {
        Bitmap b = circulos.get(res);
        if (b != null) return b;
        try {
            int s = getResources().getDimensionPixelSize(android.R.dimen.notification_large_icon_width);
            if (s <= 0) s = 128;
            b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
            pt.setColor(fondo);
            c.drawCircle(s / 2f, s / 2f, s / 2f, pt);
            android.graphics.drawable.Drawable d = androidx.core.content.ContextCompat.getDrawable(this, res).mutate();
            androidx.core.graphics.drawable.DrawableCompat.setTint(d, tinta);
            int m = s * 27 / 100;
            d.setBounds(m, m, s - m, s - m);
            d.draw(c);
            circulos.put(res, b);
            return b;
        } catch (Exception e) { return null; }
    }

    /** Lo que voy a anotar con lo que estás mirando, para mostrarlo debajo. */
    private static String queTxt(String q) {
        if (q.isEmpty()) return "Después te pregunto qué viste";
        if (Procesador.VARIAS.equals(q)) return "Después te pregunto cuál viste";
        return q;
    }

    private android.app.Notification armar(NotificationManager nm, Viendo v, long now, boolean forzar) {
        if (silencio && v == null) {
            /* revisión fuera de horario: sin botones, así Android la demora y no llega a verse si la revisión termina antes */
            if (!forzar && "silencio".equals(ultClave)) return null;
            ultClave = "silencio";
            return new NotificationCompat.Builder(this, CANAL)
                .setSmallIcon(R.drawable.ic_stat_miramas)
                .setContentTitle("Seguimiento automático activo")
                .setContentText("Fuera de tu horario")
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setContentIntent(abrir())
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
                .build();
        }
        String canal = CANAL, tit = "Seguimiento automático activo", txt;
        int ic = R.drawable.ic_stat_miramas, fondo = 0, tinta = 0;
        long cuando = 0;
        if (v != null) {
            String que = (v.tit.isEmpty() ? queTxt(Procesador.queAnoto(datos(), v.svc)) : v.tit) + (v.paso ? " · tele de paso" : "");
            /* "Viendo…" va por su propio canal ("Viendo en la tele"): si apagaste solo "Seguimiento automático", esto se sigue viendo */
            canal = CANAL_VER;
            if (v.info && v.play) {
                tit = "Viendo " + v.nom;
                txt = que + " · desde las " + hora(v.desde);
                ic = R.drawable.ic_stat_play; fondo = AMARILLO; tinta = OSCURO;
                cuando = v.base;
            } else if (v.info) {
                long m = Math.round(v.rep / 60000.0);
                tit = v.nom + " en pausa";
                txt = que + " · " + (m == 1 ? "1 min visto" : m + " min vistos");
                ic = R.drawable.ic_stat_pausa; fondo = GRIS; tinta = AMBAR;
            } else {
                double lim = datos().optDouble("samMin", 15);
                tit = v.nom + " abierta en la tele";
                txt = que + (now - v.desde >= lim * 60000 ? " · ya cuenta" : " · cuenta a partir de los " + Math.round(lim) + " min");
                ic = R.drawable.ic_stat_tele; fondo = AMARILLO; tinta = OSCURO;
                cuando = v.desde;
            }
        } else if (hayPaso()) txt = "Escuchando la tele de paso: anoto lo que veas";
        else if (lejos()) txt = "Estás fuera de casa: vuelvo a escuchar tus teles cuando vuelvas";
        else if (enVentana(now)) txt = "Escuchando la tele: anoto lo que veas";
        else txt = "Fuera de tu horario";  // revisa la tele cada 10 minutos (SONDEO)
        String clave = canal + "|" + tit + "|" + txt + "|" + ic + "|" + cuando;
        if (!forzar && clave.equals(ultClave)) return null;
        ultClave = clave;
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent parar = PendingIntent.getService(this, 1, new Intent(this, TeleServicio.class).setAction(PARAR), fl);
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, canal)
            .setSmallIcon(ic)
            .setContentTitle(tit)
            .setContentText(txt)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(v != null ? NotificationCompat.PRIORITY_LOW : NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(abrir())
            .addAction(0, "Pausar seguimiento", parar);
        if (v != null) b.setColor(fondo == GRIS ? AMBAR : AMARILLO);
        if (fondo != 0) { Bitmap bm = circulo(ic, fondo, tinta); if (bm != null) b.setLargeIcon(bm); }
        /* el reloj lo lleva Android solo: corre mientras se reproduce y se frena en pausa */
        if (cuando > 0) b.setWhen(cuando).setUsesChronometer(true).setShowWhen(true);
        else b.setShowWhen(false);
        return b.build();
    }

    /** Muestra la notificación fija la primera vez (el servicio queda en primer plano). */
    private synchronized void primerPlano() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        canales(nm);
        long now = System.currentTimeMillis();
        android.app.Notification n = armar(nm, viendo(now), now, true);
        ServiceCompat.startForeground(this, 7, n, Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : 0);
        enPrimerPlano = true;
    }

    /** Actualiza la notificación fija si cambió algo (lo llaman todos los hilos cuando pasa algo en una tele). */
    synchronized void refrescarNoti() {
        if (!enPrimerPlano) return;
        try {
            long now = System.currentTimeMillis();
            if (enVentana(now)) ultEscucha = now;
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            canales(nm);
            Viendo v = viendo(now);
            android.app.Notification n = armar(nm, v, now, false);
            if (n != null) nm.notify(7, n);
            if (v != null) avisoInicio(nm, v, now);
        } catch (Exception e) { }
    }

    /** Una vez por sesión, un aviso de unos segundos arriba de la pantalla: "Viendo Apple TV". */
    private void avisoInicio(NotificationManager nm, Viendo v, long now) {
        SharedPreferences p = prefs(this);
        String k = v.tv + "|" + v.app;
        if (avisoApp == null) { avisoApp = p.getString("aviso_k", ""); avisoVisto = p.getLong("aviso_t", 0); }
        /* la misma plataforma que se cortó un rato (Wi-Fi, cambio de capítulo) no vuelve a avisar */
        boolean nuevo = !k.equals(avisoApp) || now - avisoVisto > 20 * 60000L;
        avisoApp = k;
        avisoVisto = now;
        if (nuevo || now - avisoGuardado > 60000) { p.edit().putString("aviso_k", k).putLong("aviso_t", now).apply(); avisoGuardado = now; }
        if (!nuevo) return;  // tiene su propio canal ("Cuando empezás a mirar") y su interruptor en la app
        JSONObject no = datos().optJSONObject("noti");
        if (no != null && !no.optBoolean("ver", true)) return;  // apagado en Ajustes > Notificaciones
        String q = Procesador.queAnoto(datos(), v.svc);
        String tit = v.info ? (v.play ? "Viendo " + v.nom : v.nom + " en pausa") : v.nom + " abierta en la tele";
        String txt = (q.isEmpty() || Procesador.VARIAS.equals(q) ? queTxt(q) : "Lo anoto como " + q) + (v.paso ? " · tele de paso" : "");
        int ic = v.info && !v.play ? R.drawable.ic_stat_pausa : v.info ? R.drawable.ic_stat_play : R.drawable.ic_stat_tele;
        nm.notify(AVISO_ID, new NotificationCompat.Builder(this, CANAL_AVISO)
            .setSmallIcon(ic)
            .setColor(AMARILLO)
            .setContentTitle(tit)
            .setContentText(txt)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setTimeoutAfter(8000)
            .setContentIntent(abrir())
            .build());
    }

    /** Aviso de las teles de paso: volviste a casa, se terminó el plazo o estás en un lugar recordado. */
    private void avisoPaso(String tit, String txt) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            canales(nm);
            nm.notify(PASO_ID, new NotificationCompat.Builder(this, CANAL_PASO)
                .setSmallIcon(R.drawable.ic_stat_tele)
                .setColor(AMARILLO)
                .setContentTitle(tit)
                .setContentText(txt)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(txt))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAutoCancel(true)
                .setContentIntent(abrir())
                .build());
        } catch (Exception e) { }
    }

    /** Lo que cambió sin la app (para que lo lea la próxima vez que se abra). */
    private static void evento(SharedPreferences p, String tipo, JSONObject t, long now) {
        try {
            JSONArray ev = new JSONArray(p.getString("eventos", "[]"));
            ev.put(new JSONObject().put("tipo", tipo).put("id", t.optString("id")).put("ip", t.optString("ip")).put("t", now));
            p.edit().putString("eventos", ev.toString()).apply();
        } catch (Exception e) { }
    }

    private static String nomTele(JSONObject t) {
        String n = t.optString("nom", "");
        if (n.isEmpty()) return "la tele de paso";
        /* si no supo el nombre, la app manda solo la marca: "la tele LG" se lee mejor que "LG" */
        return n.matches("(?i)LG|Samsung|Roku|Google TV") ? "la tele " + n : n;
    }

    /* ===== Las teles de paso: vencimientos, el regreso a casa y los lugares recordados ===== */

    /** Las de paso que terminaron su plazo dejan de usarse; después arranco o paro los hilos según la lista. */
    private void sincronizar(long now) {
        JSONArray L = lista(this);
        SharedPreferences p = prefs(this);
        boolean cambio = false;
        for (int i = 0; i < L.length(); i++) {
            JSONObject t = L.optJSONObject(i);
            if (t == null || t.optInt("paso") != 1 || t.optInt("act") != 1) continue;
            long h = t.optLong("hasta", 0);
            if (h > 0 && now > h) {
                try { t.put("act", 0).put("fin", now); } catch (Exception e) { }
                evento(p, "vencio", t, now);
                avisoPaso("Terminó el plazo de la tele de paso", "Dejo de usar " + nomTele(t) + ". Si seguís ahí, la activás de nuevo desde Mirá+.");
                cambio = true;
            }
        }
        if (cambio) guardarLista(this, L);
        java.util.Map<String, JSONObject> quiero = new java.util.LinkedHashMap<>();
        for (int i = 0; i < L.length(); i++) {
            JSONObject t = L.optJSONObject(i);
            if (t != null && t.optInt("act", 1) == 1 && !t.optString("id").isEmpty() && !t.optString("ip").isEmpty()) quiero.put(t.optString("id"), t);
        }
        java.util.List<Tv> parar = new java.util.ArrayList<>();
        synchronized (this) {
            java.util.Iterator<java.util.Map.Entry<String, Tv>> it = tvs.entrySet().iterator();
            while (it.hasNext()) {
                java.util.Map.Entry<String, Tv> e = it.next();
                JSONObject t = quiero.get(e.getKey());
                if (t == null || !e.getValue().misma(t)) { parar.add(e.getValue()); it.remove(); }
                else e.getValue().cfg = t;
            }
            for (JSONObject t : quiero.values()) {
                String id = t.optString("id");
                if (tvs.containsKey(id)) continue;
                Tv n = nueva(t);
                if (n == null) continue;
                tvs.put(id, n);
                n.th = new Thread(n, "tele-" + id);
                n.th.start();
            }
        }
        for (Tv t : parar) t.parar();
        if (!parar.isEmpty()) refrescarNoti();
    }

    private Tv nueva(JSONObject t) {
        switch (t.optString("tipo")) {
            case "lg": return new TvLg(t);
            case "samsung": return new TvSam(t);
            case "google": return new TvGoogle(t);
            case "roku": return new TvRoku(t);
            default: return null;
        }
    }

    /** Cuándo vence la próxima tele de paso (0 si ninguna). */
    private long proxVence() {
        JSONArray L = lista(this);
        long m = 0;
        for (int i = 0; i < L.length(); i++) {
            JSONObject t = L.optJSONObject(i);
            if (t == null || t.optInt("paso") != 1 || t.optInt("act") != 1) continue;
            long h = t.optLong("hasta", 0);
            if (h > 0 && (m == 0 || h < m)) m = h;
        }
        return m;
    }

    /**
     * Cada 10 minutos, si hace falta, miro qué equipos hay en el Wi-Fi (SSDP, 3 segundos): si aparece una tele de tu casa
     * y estabas lejos, volviste; si aparece una tele de paso que pediste recordar, estás en ese lugar y la vuelvo a usar.
     */
    private void revisarLugar(long now) {
        if (now < proxLugar) return;
        proxLugar = now + SONDEO;
        JSONArray L = lista(this);
        SharedPreferences p = prefs(this);
        boolean lej = lejos();
        java.util.Set<String> casa = new java.util.HashSet<>();
        java.util.List<JSONObject> recordadas = new java.util.ArrayList<>();
        long ultCasa = 0;
        for (int i = 0; i < L.length(); i++) {
            JSONObject t = L.optJSONObject(i);
            if (t == null) continue;
            JSONArray uu = t.optJSONArray("uu");
            if (t.optInt("paso") != 1) {
                for (int k = 0; uu != null && k < uu.length(); k++) casa.add(uu.optString(k).toLowerCase());
                ultCasa = Math.max(ultCasa, p.getLong("t." + t.optString("id") + ".ok", 0));
            } else if (t.optInt("rec") == 1 && t.optInt("act") != 1 && uu != null && uu.length() > 0) recordadas.add(t);
        }
        boolean hace = (lej && !casa.isEmpty()) || (!recordadas.isEmpty() && now - ultCasa > 30 * 60000L);
        if (!hace || !wifi()) return;
        java.util.List<String[]> vis = ssdp(this, 3000);
        java.util.Map<String, String> ipDe = new java.util.HashMap<>();
        for (String[] x : vis) ipDe.put(x[1].toLowerCase(), x[0]);
        boolean enCasa = false;
        for (String u : casa) if (ipDe.containsKey(u)) enCasa = true;
        if (enCasa) {
            if (lej) volvi(L, now);
            return;
        }
        for (JSONObject t : recordadas) {
            JSONArray uu = t.optJSONArray("uu");
            String ip = null;
            for (int k = 0; uu != null && k < uu.length() && ip == null; k++) ip = ipDe.get(uu.optString(k).toLowerCase());
            if (ip == null) continue;
            try { t.put("act", 1).put("hasta", 0).put("desde", now).put("ip", ip); } catch (Exception e) { }
            guardarLista(this, L);
            if (!casa.isEmpty()) p.edit().putBoolean("lejos", true).apply();
            evento(p, "recordada", t, now);
            avisoPaso("Volviste a una tele de paso", "Uso " + nomTele(t) + " mientras estés ahí. Lo que mires cuenta para tus series, y no toca tu horario.");
            despertar();
            return;
        }
    }

    /** Volviste a casa: dejo de usar las teles de paso y vuelvo a escuchar las tuyas. */
    private void volvi(JSONArray L, long now) {
        SharedPreferences p = prefs(this);
        String nom = null;
        for (int i = 0; i < L.length(); i++) {
            JSONObject t = L.optJSONObject(i);
            if (t == null || t.optInt("paso") != 1 || t.optInt("act") != 1) continue;
            try { t.put("act", 0).put("fin", now); } catch (Exception e) { }
            evento(p, "volvi", t, now);
            nom = nomTele(t);
        }
        guardarLista(this, L);
        p.edit().putBoolean("lejos", false).apply();
        if (nom == null) evento(p, "volvi", new JSONObject(), now);
        avisoPaso("Volviste a casa", (nom != null ? "Dejo de usar " + nom + ". " : "") + "Vuelvo a escuchar las teles de tu casa.");
        despertar();
    }

    /* ===== El servicio ===== */

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && PARAR.equals(intent.getAction())) {
            prefs(this).edit().putBoolean("activo", false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        ultStart = startId;
        if (hilo == null) { arranque = System.currentTimeMillis(); silencio = quieto(); primerPlano(); } else refrescarNoti();
        prefs(this).edit().putBoolean("activo", true).remove("error").remove("duerme").apply();
        inst = this;
        guardia(this);
        try { HogarRed.get(this).servicio(true); } catch (Exception e) { }   // con el seguimiento prendido, el hogar también se sincroniza con la app cerrada
        if (hilo == null) {
            vivo = true;
            hilo = new Thread(this::bucle, "tele");
            hilo.start();
        } else despertar();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        vivo = false;
        synchronized (this) { enPrimerPlano = false; }  // los hilos que cierran sesiones no vuelven a poner la notificación
        if (inst == this) inst = null;
        try { HogarRed.get(this).servicio(false); } catch (Exception e) { }
        if (!durmiendo) prefs(this).edit().remove("duerme").apply();
        despertar();
        if (hilo != null) hilo.interrupt();
        java.util.List<Tv> L;
        synchronized (this) { L = new java.util.ArrayList<>(tvs.values()); tvs.clear(); }
        for (Tv t : L) t.parar();
        long now = System.currentTimeMillis();
        for (Tv t : L) t.cerrar(prefs(this).getLong(t.k("visto"), now));
        Procesador.procesar(this);
        soltarLocks();
        soltarBreve();
        super.onDestroy();
    }

    /** ¿Arranco callado? Fuera de tu horario (o lejos), sin tele de paso, sin una plataforma que haya quedado abierta, y si después puedo dormir. */
    private boolean quieto() {
        long now = System.currentTimeMillis();
        if ((enVentana(now) && !lejos()) || !dormirPermitido(this)) return false;
        SharedPreferences p = prefs(this);
        JSONArray L = lista(this);
        for (int i = 0; i < L.length(); i++) {
            JSONObject t = L.optJSONObject(i);
            if (t == null) continue;
            if (t.optInt("paso") == 1 && t.optInt("act", 1) == 1) return false;
            if (!p.getString("t." + t.optString("id") + ".app", "").isEmpty()) return false;
        }
        return true;
    }

    /** ¿Me apago hasta la alarma? No si la alarma está muy cerca, si hay algo abierto o una tele de paso, o si Android no me dejaría volver. */
    private boolean puedeDormir(long now, long t) {
        if (t - now < 60000L || hayPaso() || hayAbierta()) return false;
        return dormirPermitido(this);
    }

    /** Me apago: la notificación desaparece y la alarma me vuelve a prender. Si mientras tanto alguien me volvió a pedir, sigo. */
    private boolean dormirHasta(long t) {
        prefs(this).edit().putLong("duerme", t).putLong("rev_ult", sondeoIni).putLong("escucha_ult", ultEscucha).commit();
        durmiendo = true;
        synchronized (this) { enPrimerPlano = false; }  // ningún hilo vuelve a poner la notificación mientras se apaga
        if (stopSelfResult(ultStart)) return true;
        durmiendo = false;
        synchronized (this) { enPrimerPlano = true; }
        prefs(this).edit().remove("duerme").apply();
        return false;
    }

    /** El hilo principal: decide cuándo escuchar completo, cuándo hacer la revisión rápida y cuándo dormir. */
    private void bucle() {
        /* lo de antes de dormir: para estimar cuándo empezó lo que encuentre la primera revisión */
        SharedPreferences p0 = prefs(this);
        if (sondeoIni == 0) sondeoIni = p0.getLong("rev_ult", 0);
        if (ultEscucha == 0) ultEscucha = p0.getLong("escucha_ult", 0);
        while (vivo) {
            long now = System.currentTimeMillis();
            sincronizar(now);
            if (lista(this).length() == 0) { vivo = false; stopSelf(); return; }
            revisarLugar(now);
            now = System.currentTimeMillis();
            boolean abierta = hayAbierta();
            /* escucho completo con una tele de paso, en tu horario con las de casa, o mientras haya una plataforma abierta */
            boolean completo = hayPaso() || abierta || (hayCasa() && enVentana(now));
            if (completo && silencio) silencio = false;  // pasa a la notificación de siempre (con el botón de pausar)
            if (!completo && now >= sondeoHasta) {
                soltarLocks();
                if (now >= proxSondeo && wifi() && hayCasa()) {
                    /* revisión rápida: unos segundos para ver si prendiste una plataforma (cada tele mira con su hilo) */
                    sondeoAnt = sondeoIni;
                    sondeoIni = now;
                    /* en silencio, la revisión termina a los 8,5 segundos de haber arrancado (Android muestra la notificación a los 10) */
                    sondeoHasta = now + (silencio ? Math.max(2000, arranque + SONDEO_SIL + 500 - now) : SONDEO_DUR);
                    proxSondeo = now + SONDEO;
                    breve(SONDEO_DUR + 20000);
                    synchronized (monS) { monS.notifyAll(); }
                } else {
                    if (now >= proxSondeo) proxSondeo = now + SONDEO;
                    long t = Math.min(proxSondeo, Math.max(proxLugar, now + 1000)), nx = proxVentana(now), vc = proxVence();
                    if (nx > 0 && nx < t) t = nx;
                    if (vc > 0 && vc < t) t = vc;
                    alarma(t);
                    /* fuera de horario y sin nada abierto: me apago hasta la alarma (sin servicio no hay notificación) */
                    if (puedeDormir(now, t) && dormirHasta(t)) return;
                    if (silencio) silencio = false;  // no puedo dormir: queda la notificación de siempre
                    refrescarNoti();
                    soltarBreve();
                    try { esperar(Math.min(Math.max(1000, t - now), 30 * 60000L)); } catch (InterruptedException e) { return; }
                    continue;
                }
            }
            if (completo) {
                tomarLocks();
                if (enVentana(now)) ultEscucha = now;
                prefs(this).edit().putLong("despierto", now).apply();
            }
            refrescarNoti();
            try {
                if (enSondeo(System.currentTimeMillis()) && !hayAbierta() && !hayPaso()) {
                    /* espero a que las teles terminen de mirar; si nadie encontró nada, la revisión termina */
                    long ini = sondeoIni;
                    while (vivo && System.currentTimeMillis() < sondeoHasta && !todosMiraron(ini) && !hayAbierta()) esperar(1000);
                    if (!hayAbierta() && sondeoIni == ini) sondeoHasta = 0;
                    continue;
                }
                esperar(30000);
            } catch (InterruptedException e) { return; }
        }
    }

    /** Memoria de las huellas de los certificados de las teles (ver Huellas): la misma "tele" donde se guarda todo lo demás. */
    static Huellas.Almacen huellas(Context c) {
        final SharedPreferences p = prefs(c);
        return new Huellas.Almacen() {
            @Override public String leer(String k) { return p.getString(k, null); }
            @Override public void guardar(String k, String v) { p.edit().putString(k, v).apply(); }
            @Override public void borrar(String k) { p.edit().remove(k).apply(); }
        };
    }

    private static final OkHttpClient BASE = new OkHttpClient();
    private static final java.util.Map<String, OkHttpClient> POR_TELE = new java.util.HashMap<>();

    /**
     * Cliente de red para hablar con una tele de la casa. Para HTTPS solo acepta el certificado que esa tele ya mostró
     * antes (ver Huellas) y solo en direcciones de la casa; para cualquier otra dirección usa la validación normal de Android.
     * Todos comparten las mismas conexiones e hilos.
     */
    static synchronized OkHttpClient clienteTele(Context c, String host, int puerto, int conectarSeg, int pingSeg) throws Exception {
        if (!Huellas.local(host)) return BASE;
        String k = host + ":" + puerto + "/" + conectarSeg + "/" + pingSeg;
        OkHttpClient cli = POR_TELE.get(k);
        if (cli == null) {
            Huellas.Confianza tm = new Huellas.Confianza(huellas(c), host, puerto);
            OkHttpClient.Builder b = BASE.newBuilder()
                .sslSocketFactory(tm.contexto(null).getSocketFactory(), tm)
                .hostnameVerifier((h, s) -> Huellas.local(h))
                .connectTimeout(conectarSeg, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS);
            if (pingSeg > 0) b.pingInterval(pingSeg, TimeUnit.SECONDS);
            cli = b.build();
            POR_TELE.put(k, cli);
        }
        return cli;
    }

    /** Anota (o borra) que el certificado de esa tele no es el que se guardó: la app lo muestra para que la persona decida. */
    private void avisoCert(String host, boolean cambio) {
        SharedPreferences p = prefs(this);
        if (cambio) p.edit().putString("cert", host).apply();
        else if (host.equals(p.getString("cert", ""))) p.edit().remove("cert").apply();
    }

    private WebSocket abrir(String url, BlockingQueue<String> q) throws Exception {
        final Request req = new Request.Builder().url(url).build();
        final String host = req.url().host();
        return clienteTele(this, host, req.url().port(), 5, 0).newWebSocket(req, new WebSocketListener() {
            @Override public void onOpen(WebSocket w, Response r) { avisoCert(host, false); q.offer("@abierto"); }
            @Override public void onMessage(WebSocket w, String t) { q.offer(t); }
            @Override public void onClosed(WebSocket w, int c, String m) { q.offer("@cerrado"); }
            @Override public void onFailure(WebSocket w, Throwable t, Response r) { if (Huellas.esCambio(t)) avisoCert(host, true); q.offer("@cerrado"); }
        });
    }

    private static String tramo(String js, long a, long b) {
        try { JSONArray t = new JSONArray(js); t.put(new JSONArray().put(a).put(b)); return t.toString(); } catch (Exception x) { return js; }
    }

    static byte[] b64(String s) {
        if (s == null || s.isEmpty()) return null;
        try { return android.util.Base64.decode(s, android.util.Base64.NO_WRAP); } catch (Exception e) { return null; }
    }

    /* ===== Una tele: su hilo, lo que tiene abierto y sus sesiones ===== */

    abstract class Tv implements Runnable {
        final String id, tipo;
        final boolean lg, roku, google;
        volatile JSONObject cfg;
        volatile boolean seguir = true;
        volatile long miro = -1, abierta = 0;
        volatile boolean reproduce = false;
        Thread th;

        Tv(JSONObject t) {
            cfg = t;
            id = t.optString("id");
            tipo = t.optString("tipo");
            lg = "lg".equals(tipo);
            roku = "roku".equals(tipo);
            google = "google".equals(tipo);
        }

        String k(String n) { return "t." + id + "." + n; }
        String ip() { return cfg.optString("ip", ""); }
        boolean paso() { return cfg.optInt("paso") == 1; }
        String app() { return prefs(TeleServicio.this).getString(k("app"), ""); }
        long visto(long def) { return prefs(TeleServicio.this).getLong(k("visto"), def); }

        /** ¿Sigue siendo la misma tele? (si cambió la dirección, el permiso o si es de paso, se arranca de nuevo). */
        boolean misma(JSONObject t) {
            return t.optString("ip").equals(ip()) && t.optString("reg").equals(cfg.optString("reg")) && t.optInt("paso") == cfg.optInt("paso")
                && String.valueOf(t.optJSONArray("ids")).equals(String.valueOf(cfg.optJSONArray("ids")));
        }

        /** ¿Tiene lo que hace falta para conectarse? (una LG que perdió el permiso deja de intentar hasta que la conectes de nuevo) */
        boolean puede() { return seguir && !ip().isEmpty(); }

        /** ¿Tengo que estar mirando esta tele ahora? */
        boolean atento(long now) {
            if (!vivo || !seguir || !puede()) return false;
            if (paso()) return true;
            if (lejos()) return false;
            return enVentana(now) || esPlat(app()) || enRevision(now);
        }

        /** Le toca mirar en la revisión de ahora (y todavía no miró). */
        boolean enRevision(long now) { return !paso() && enSondeo(now) && miro != sondeoIni; }

        void miroYa(long ini) { if (miro != ini) { miro = ini; avisarBucle(); } }

        /** Fuera de horario (y si no es de paso) solo se anotan plataformas: el inicio de la tele o la TV en vivo no. */
        boolean soloPlat(long now) { return !paso() && !enVentana(now); }

        void parar() {
            seguir = false;
            if (th != null) th.interrupt();
        }

        public void run() {
            try { bucle(); } catch (InterruptedException e) { /* se dejó de usar */ } catch (Exception e) { }
            finally { cerrar(visto(System.currentTimeMillis())); }
        }

        abstract void bucle() throws InterruptedException;

        void registrar(String app) {
            synchronized (TeleServicio.this) {
                if (!seguir) return;
                SharedPreferences p = prefs(TeleServicio.this);
                long now = System.currentTimeMillis();
                p.edit().putLong("contacto", now).apply();
                String act = p.getString(k("app"), "");
                if (app.equals(act)) { p.edit().putLong(k("visto"), now).apply(); refrescarNoti(); return; }
                cerrar(now);
                if (soloPlat(now) && !esPlat(app)) { refrescarNoti(); return; }
                long d = act.isEmpty() && enSondeo(now) && !paso() ? estimado(now) : now;
                abierta = now;
                SharedPreferences.Editor e = p.edit().putString(k("app"), app).putLong(k("desde"), d).putLong(k("visto"), now);
                if (lg || roku || google) e.putLong(k("rep"), 0).putLong(k("rep_desde"), reproduce ? d : 0).putString(k("tramos"), "[]");
                if (roku || google) e.putBoolean(k("md_ses"), false).putString(k("vids"), "[]").remove(k("tit"));
                e.apply();
                if (esPlat(app)) { tomarLocks(); avisarBucle(); }
                refrescarNoti();
            }
        }

        void cerrar(long hasta) {
            synchronized (TeleServicio.this) {
                SharedPreferences p = prefs(TeleServicio.this);
                String act = p.getString(k("app"), "");
                if (act.isEmpty()) return;
                long desde = p.getLong(k("desde"), hasta), rd = p.getLong(k("rep_desde"), 0);
                SharedPreferences.Editor e = p.edit().remove(k("app")).remove(k("desde")).remove(k("visto")).remove(k("rep")).remove(k("rep_desde")).remove(k("tramos"))
                    .remove(k("md_ses")).remove(k("vids")).remove(k("tit"));
                if (roku || google) reproduce = false;
                if (hasta - desde >= 60000) {
                    try {
                        JSONObject ses = new JSONObject().put("app", act).put("desde", desde).put("hasta", hasta).put("tid", id);
                        if (!lg) ses.put("tv", tipo);
                        if (paso()) ses.put("paso", true);
                        /* LG que avisa play o pausa, y Roku o Google TV cuyo reproductor avisó en esta sesión (con algunas plataformas no avisa) */
                        if ((lg && p.getBoolean(k("md_ok"), false)) || ((roku || google) && p.getBoolean(k("md_ses"), false))) {
                            long repro = p.getLong(k("rep"), 0) + (rd > 0 && hasta > rd ? hasta - rd : 0);
                            String tr = p.getString(k("tramos"), "[]");
                            if (rd > 0 && hasta - rd >= 60000) tr = tramo(tr, rd, hasta);
                            ses.put("rep", repro).put("tramos", new JSONArray(tr));
                            if (roku || google) {
                                JSONArray v = new JSONArray(p.getString(k("vids"), "[]"));
                                if (v.length() > 0) ses.put("vids", v);
                            }
                        }
                        e.putString("sesiones", Procesador.agregarSesion(p, ses).toString());
                    } catch (Exception x) { }
                }
                e.apply();
                refrescarNoti();
            }
        }

        /** La tele respondió: anoto la hora y, si todavía no lo sé, aprendo sus identificadores. */
        void ok() {
            SharedPreferences p = prefs(TeleServicio.this);
            long now = System.currentTimeMillis();
            if (now - p.getLong(k("ok"), 0) < 60000) return;
            p.edit().putLong(k("ok"), now).apply();
            JSONArray uu = cfg.optJSONArray("uu");
            if ((uu != null && uu.length() > 0) || now - p.getLong(k("apr"), 0) < 6 * 3600000L) return;
            p.edit().putLong(k("apr"), now).apply();
            final String ip = ip();
            new Thread(() -> {
                JSONArray a = new JSONArray();
                for (String[] x : ssdp(TeleServicio.this, 3000)) if (x[0].equals(ip)) a.put(x[1]);
                if (a.length() > 0) cambiarLista(id, null, a);
            }, "aprender").start();
        }

        /** La tele no respondió: si hace rato que no la encuentro, la busco por la red por si cambió de dirección. */
        void revisarIp() {
            SharedPreferences p = prefs(TeleServicio.this);
            long now = System.currentTimeMillis();
            String ip = ip();
            JSONArray uu = cfg.optJSONArray("uu");
            if (ip.isEmpty() || uu == null || uu.length() == 0 || !(enVentana(now) || paso())) return;
            if (now - p.getLong(k("ok"), 0) < 10 * 60000L || now - p.getLong(k("scan"), 0) < 15 * 60000L) return;
            p.edit().putLong(k("scan"), now).apply();
            java.util.Set<String> set = new java.util.HashSet<>();
            for (int i = 0; i < uu.length(); i++) set.add(uu.optString(i).toLowerCase());
            for (String[] x : ssdp(TeleServicio.this, 3500)) {
                if (x[0].equals(ip) || !set.contains(x[1])) continue;
                try {
                    JSONArray cam = new JSONArray(p.getString("cambios", "[]"));
                    cam.put(new JSONObject().put("viejo", ip).put("nuevo", x[0]).put("id", id));
                    p.edit().putString("cambios", cam.toString()).putLong(k("ok"), 0).apply();
                } catch (Exception e) { }
                cambiarLista(id, x[0], null);
                despertar();
                return;
            }
        }
    }

    /** Cambia la dirección o los identificadores de una tele en la lista (la app se entera con "cambios"). */
    private void cambiarLista(String id, String ip, JSONArray uu) {
        synchronized (TeleServicio.class) {
            JSONArray L = lista(this);
            for (int i = 0; i < L.length(); i++) {
                JSONObject t = L.optJSONObject(i);
                if (t == null || !id.equals(t.optString("id"))) continue;
                try { if (ip != null) t.put("ip", ip); if (uu != null) t.put("uu", uu); } catch (Exception e) { }
            }
            guardarLista(this, L);
        }
    }

    /* ===== LG (webOS): queda conectada y la tele avisa qué app está en pantalla y, si puede, si el video está en play ===== */
    final class TvLg extends Tv {
        private volatile WebSocket ws;

        TvLg(JSONObject t) { super(t); }

        @Override boolean puede() { return super.puede() && !cfg.optString("reg").isEmpty(); }

        @Override void parar() {
            super.parar();
            WebSocket w = ws;
            if (w != null) w.cancel();
        }

        @Override void bucle() throws InterruptedException {
            while (vivo && seguir) {
                long now = System.currentTimeMillis();
                if (!atento(now)) { cerrar(visto(now)); dormir(60000); continue; }
                long ini = sondeoIni;
                boolean rev = enRevision(now), con = false;
                try { con = sesion(); } catch (InterruptedException e) { throw e; } catch (Exception e) { /* reintenta */ }
                if (con) ok(); else revisarIp();
                cerrar(visto(System.currentTimeMillis()));
                if (rev) miroYa(ini);
                dormir(con ? 5000 : 60000);
            }
        }

        /** Devuelve true si llegó a conectarse con la tele. */
        private boolean sesion() throws Exception {
            SharedPreferences p = prefs(TeleServicio.this);
            String ip = ip(), reg = cfg.optString("reg");
            BlockingQueue<String> q = new LinkedBlockingQueue<>();
            WebSocket w = abrir("wss://" + ip + ":3001", q);
            String m = q.poll(6, TimeUnit.SECONDS);
            if (!"@abierto".equals(m)) {
                w.cancel();
                /* si falló porque cambió el certificado de la tele, no se baja a la conexión sin cifrar: la persona decide en la app */
                if (ip.equals(p.getString("cert", ""))) return false;
                q = new LinkedBlockingQueue<>();
                w = abrir("ws://" + ip + ":3000", q);
                m = q.poll(6, TimeUnit.SECONDS);
                if (!"@abierto".equals(m)) { w.cancel(); return false; }
            }
            ws = w;
            try {
                w.send(new JSONObject().put("type", "register").put("id", "r").put("payload", new JSONObject(reg)).toString());
                long fin = System.currentTimeMillis() + 20000;
                boolean ok = false;
                while (System.currentTimeMillis() < fin && !ok) {
                    m = q.poll(2, TimeUnit.SECONDS);
                    if (m == null) continue;
                    if (m.startsWith("@")) return true;
                    JSONObject j = new JSONObject(m);
                    if ("r".equals(j.optString("id"))) {
                        if ("registered".equals(j.optString("type"))) ok = true;
                        else if ("error".equals(j.optString("type"))) {
                            /* la tele ya no reconoce el permiso: hay que conectarla de nuevo desde la app */
                            p.edit().putString("error", j.optString("error")).putString(k("error"), j.optString("error")).apply();
                            seguir = false;
                            return true;
                        }
                    }
                }
                if (!ok) return true;
                p.edit().remove(k("error")).apply();
                String uri = "ssap://com.webos.applicationManager/getForegroundAppInfo";
                w.send(new JSONObject().put("type", "subscribe").put("id", "fg").put("uri", uri).toString());
                w.send(new JSONObject().put("type", "subscribe").put("id", "md").put("uri", "ssap://com.webos.media/getForegroundAppInfo").toString());
                int sinResp = 0, n = 0;
                boolean fgVisto = false;
                while (vivo && seguir) {
                    long t = System.currentTimeMillis();
                    /* fuera de horario sigo conectado solo mientras haya una plataforma abierta; en la revisión, hasta ver qué app está */
                    boolean fuera = soloPlat(t) && !esPlat(app());
                    if (fuera && (fgVisto || t >= sondeoHasta)) return true;
                    if (!paso() && lejos()) return true;
                    m = q.poll(fuera ? Math.max(1, Math.min(60, (sondeoHasta - t) / 1000 + 1)) : 60, TimeUnit.SECONDS);
                    if (m == null) {
                        if (fuera) continue;
                        if (++sinResp >= 2) return true;
                        w.send(new JSONObject().put("type", "request").put("id", "hb" + (++n)).put("uri", uri).toString());
                        continue;
                    }
                    if (m.startsWith("@")) return true;
                    sinResp = 0;
                    JSONObject j = new JSONObject(m);
                    JSONObject pl = j.optJSONObject("payload");
                    if (pl == null) continue;
                    if ("md".equals(j.optString("id"))) medios(pl);
                    else if (pl.has("appId")) { registrar(pl.optString("appId")); fgVisto = true; }
                }
                return true;
            } finally {
                w.cancel();
                ws = null;
            }
        }

        /** Estado del reproductor de la tele: si algún video está "playing". */
        private void medios(JSONObject pl) {
            synchronized (TeleServicio.this) {
                SharedPreferences p = prefs(TeleServicio.this);
                long now = System.currentTimeMillis();
                JSONArray a = pl.optJSONArray("foregroundAppInfo");
                boolean play = false;
                if (a != null) for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null && "playing".equalsIgnoreCase(o.optString("playState"))) play = true;
                }
                String raw = pl.toString();
                SharedPreferences.Editor e = p.edit().putString(k("md"), raw.length() > 300 ? raw.substring(0, 300) : raw);
                if (a != null) e.putBoolean(k("md_ok"), true);
                reproduce = play;
                if (!p.getString(k("app"), "").isEmpty()) {
                    long rd = p.getLong(k("rep_desde"), 0);
                    e.putLong(k("visto"), now);
                    /* si lo encontró la revisión recién, ya se estaba reproduciendo desde antes (la hora estimada) */
                    if (play && rd == 0) e.putLong(k("rep_desde"), now - abierta < 20000 ? Math.min(now, p.getLong(k("desde"), now)) : now);
                    else if (!play && rd > 0) {
                        e.putLong(k("rep"), p.getLong(k("rep"), 0) + now - rd).putLong(k("rep_desde"), 0);
                        if (now - rd >= 60000) e.putString(k("tramos"), tramo(p.getString(k("tramos"), "[]"), rd, now));
                    }
                }
                e.apply();
                refrescarNoti();
            }
        }
    }

    /* ===== Samsung: no informa la reproducción; se consulta cada minuto qué app está en pantalla ===== */
    final class TvSam extends Tv {
        TvSam(JSONObject t) { super(t); }

        @Override void bucle() throws InterruptedException {
            while (vivo && seguir) {
                try {
                    long now = System.currentTimeMillis(), ini = sondeoIni;
                    boolean rev = enRevision(now);
                    if (atento(now)) {
                        String ip = ip(), vis = null;
                        boolean alguna = false;
                        JSONArray ids = cfg.optJSONArray("ids");
                        for (int i = 0; ids != null && i < ids.length() && vivo && seguir; i++) {
                            JSONArray x = ids.getJSONArray(i);
                            try (Response r = clienteTele(TeleServicio.this, ip, 8001, 5, 0).newCall(new Request.Builder().url("http://" + ip + ":8001/api/v2/applications/" + x.getString(1)).build()).execute()) {
                                alguna = true;
                                if (r.code() == 200 && r.body() != null && new JSONObject(r.body().string()).optBoolean("visible", false)) { vis = x.getString(0); break; }
                            } catch (Exception e) { /* tele apagada o sin red */ if (!alguna) break; }
                        }
                        if (alguna) ok(); else revisarIp();
                        if (!alguna) cerrar(visto(now));
                        else if (vis == null) cerrar(now);
                        else registrar(vis);
                        if (rev) miroYa(ini);
                    } else cerrar(visto(now));
                    Procesador.procesar(TeleServicio.this);
                    dormir(60000);
                } catch (InterruptedException e) { throw e; } catch (Exception e) { dormir(60000); }
            }
        }
    }

    /* ===== Google TV / Android TV: la tele avisa qué app está en pantalla (no si reproduce) ===== */
    final class TvGoogle extends Tv {
        TvGoogle(JSONObject t) { super(t); }

        @Override boolean puede() {
            SharedPreferences p = prefs(TeleServicio.this);
            return super.puede() && b64(p.getString("g_key", "")) != null && b64(p.getString("g_cert", "")) != null;
        }

        @Override void bucle() throws InterruptedException {
            while (vivo && seguir) {
                try {
                    final SharedPreferences p = prefs(TeleServicio.this);
                    long now = System.currentTimeMillis();
                    final long ini = sondeoIni;
                    boolean rev = enRevision(now);
                    if (!atento(now)) {
                        cerrar(visto(now));
                        Procesador.procesar(TeleServicio.this);
                        dormir(60000);
                        continue;
                    }
                    byte[] key = b64(p.getString("g_key", "")), cert = b64(p.getString("g_cert", ""));
                    long espera = 30000;
                    try {
                        GoogleTv.escuchar(ip(), key, cert, huellas(TeleServicio.this), new GoogleTv.Oyente() {
                            public void app(String pk) {
                                p.edit().putString(k("ult"), pk).remove(k("error")).apply();
                                if (!pk.equals(TvGoogle.this.app())) reproduce = false;
                                if (GoogleTv.esSistema(pk)) cerrar(System.currentTimeMillis()); else registrar(pk);
                                if (esPlat(TvGoogle.this.app())) cast();
                                if (enSondeo(System.currentTimeMillis())) miroYa(ini);
                            }
                            public void encendida(boolean si) {
                                if (!si) { cerrar(System.currentTimeMillis()); miroYa(ini); }
                            }
                            public void vivo() { tocar(); ok(); }
                            public boolean seguir() {
                                long t = System.currentTimeMillis();
                                return vivo && seguir && (paso() || !lejos()) && (paso() || enVentana(t) || esPlat(TvGoogle.this.app()) || (enSondeo(t) && miro != ini));
                            }
                            public void equipo(String marca, String modelo) { p.edit().putString(k("equipo"), (marca + " " + modelo).trim()).apply(); }
                        });
                    } catch (GoogleTv.NoEmparejada e) {
                        /* la tele se reseteó o borró el permiso: hay que volver a emparejar desde la app */
                        p.edit().putString(k("error"), "emparejar").apply();
                        espera = 10 * 60000L;
                    } catch (Exception e) { /* tele apagada o fuera del Wi-Fi */ revisarIp(); }
                    if (rev) miroYa(ini);
                    cerrar(visto(System.currentTimeMillis()));
                    Procesador.procesar(TeleServicio.this);
                    dormir(espera);
                } catch (InterruptedException e) { throw e; } catch (Exception e) { dormir(60000); }
            }
        }

        private void tocar() {
            synchronized (TeleServicio.this) {
                SharedPreferences p = prefs(TeleServicio.this);
                if (!p.getString(k("app"), "").isEmpty()) p.edit().putLong(k("visto"), System.currentTimeMillis()).apply();
            }
        }

        private volatile Thread cast;

        /** Con una plataforma abierta se escucha también Google Cast: con las apps que informan, play o pausa y qué capítulo es. */
        private void cast() {
            Thread c = cast;
            if (c != null && c.isAlive()) return;
            c = new Thread(() -> {
                for (int i = 0; i < 3 && vivo && seguir && esPlat(app()); i++) {
                    try {
                        GoogleCast.escuchar(ip(), new GoogleCast.Oyente() {
                            public void estado(GoogleCast.Estado e) { medios(e); }
                            public boolean seguir() { return vivo && TvGoogle.this.seguir && esPlat(TvGoogle.this.app()); }
                        });
                    } catch (Exception e) { /* la tele no tiene Cast o se cortó */ }
                    try { Thread.sleep(15000); } catch (InterruptedException e) { return; }
                }
            }, "cast");
            cast = c;
            c.start();
        }

        /** Lo que avisa Cast. Si la app no informa (estado vacío), queda como antes: solo el tiempo con la app abierta. */
        private void medios(GoogleCast.Estado m) {
            String st = m.estado;
            boolean play = "PLAYING".equals(st) || "BUFFERING".equals(st);
            if (!play && !"PAUSED".equals(st) && !"IDLE".equals(st)) return;
            synchronized (TeleServicio.this) {
                SharedPreferences p = prefs(TeleServicio.this);
                String a = p.getString(k("app"), "");
                /* tiene que ser la misma plataforma que está en pantalla */
                String sv = svcDe(a);
                if (a.isEmpty() || sv.isEmpty() || !sv.equals(svcDe(m.app))) return;
                long now = System.currentTimeMillis(), rd = p.getLong(k("rep_desde"), 0);
                SharedPreferences.Editor e = p.edit().putLong(k("visto"), now);
                if (play) e.putBoolean(k("md_ses"), true);
                if (play && rd == 0) e.putLong(k("rep_desde"), now - abierta < 30000 ? Math.min(now, p.getLong(k("desde"), now)) : now);
                else if (!play && rd > 0) {
                    e.putLong(k("rep"), p.getLong(k("rep"), 0) + now - rd).putLong(k("rep_desde"), 0);
                    if (now - rd >= 60000) e.putString(k("tramos"), tramo(p.getString(k("tramos"), "[]"), rd, now));
                }
                String serie = !m.serie.isEmpty() ? m.serie : "";
                if (m.dur > 0 && !m.vivo && (play || "PAUSED".equals(st))) {
                    try { e.putString(k("vids"), Marcado.anotarVid(new JSONArray(p.getString(k("vids"), "[]")), m.dur, m.pos, serie, m.temporada, m.episodio).toString()); }
                    catch (Exception x) { }
                }
                String tit = !serie.isEmpty() && m.temporada > 0 && m.episodio > 0 ? serie + " · T" + m.temporada + "·E" + m.episodio : m.titulo;
                if (!tit.isEmpty()) e.putString(k("tit"), tit);
                e.apply();
                reproduce = play;
            }
            refrescarNoti();
        }
    }

    /* ===== Roku (Noblex Roku TV, sticks Roku): se consulta cada minuto la app activa (ECP, puerto 8060) y, con una plataforma
       abierta, cada 20 segundos el reproductor: play o pausa, la duración del video y hasta dónde va ===== */
    final class TvRoku extends Tv {
        TvRoku(JSONObject t) { super(t); }

        @Override void bucle() throws InterruptedException {
            while (vivo && seguir) {
                long espera = 60000;
                try {
                    long now = System.currentTimeMillis(), ini = sondeoIni;
                    boolean rev = enRevision(now);
                    if (atento(now)) {
                        OkHttpClient cli = clienteTele(TeleServicio.this, ip(), 8060, 5, 0);
                        String[] st = rokuEstado(cli, ip());
                        if (st != null) ok(); else revisarIp();
                        if (st == null) cerrar(visto(now));
                        else if (st[0].isEmpty()) cerrar(now);
                        else {
                            if (!st[0].equals(app())) reproduce = false;
                            registrar(st[0]);
                            if (esPlat(st[0]) && st[0].equals(app())) { reproductor(cli); espera = 20000; }
                        }
                        if (rev) miroYa(ini);
                    } else cerrar(visto(now));
                    if (espera == 60000) Procesador.procesar(TeleServicio.this);
                } catch (InterruptedException e) { throw e; } catch (Exception e) { espera = 60000; }
                dormir(espera);
            }
        }

        /** El reproductor de la Roku. Si la plataforma no informa ("none"), queda como antes: solo el tiempo con la app abierta. */
        private void reproductor(OkHttpClient c) {
            String[] m = rokuMedia(c, ip());
            if (m == null) return;
            String st = m[0];
            boolean play = "play".equals(st) || "buffer".equals(st);
            if (!play && !"pause".equals(st) && !"stop".equals(st) && !"close".equals(st)) return;
            synchronized (TeleServicio.this) {
                SharedPreferences p = prefs(TeleServicio.this);
                if (p.getString(k("app"), "").isEmpty()) return;
                long now = System.currentTimeMillis(), rd = p.getLong(k("rep_desde"), 0);
                SharedPreferences.Editor e = p.edit().putLong(k("visto"), now);
                if (play) e.putBoolean(k("md_ses"), true);
                /* si recién se abrió la plataforma, se estaba reproduciendo desde que se abrió (o desde la hora estimada de la revisión) */
                if (play && rd == 0) e.putLong(k("rep_desde"), now - abierta < 30000 ? Math.min(now, p.getLong(k("desde"), now)) : now);
                else if (!play && rd > 0) {
                    e.putLong(k("rep"), p.getLong(k("rep"), 0) + now - rd).putLong(k("rep_desde"), 0);
                    if (now - rd >= 60000) e.putString(k("tramos"), tramo(p.getString(k("tramos"), "[]"), rd, now));
                }
                long pos = Long.parseLong(m[1]), dur = Long.parseLong(m[2]);
                if (dur > 0 && !"true".equals(m[3]) && (play || "pause".equals(st))) {
                    try { e.putString(k("vids"), Marcado.anotarVid(new JSONArray(p.getString(k("vids"), "[]")), dur, pos).toString()); } catch (Exception x) { }
                }
                e.apply();
                reproduce = play;
            }
            refrescarNoti();
        }
    }

    /** Estado del reproductor de la Roku: {estado, posición en ms, duración en ms, "true" si es en vivo}; null si no contesta. */
    static String[] rokuMedia(OkHttpClient c, String ip) {
        try (Response r = c.newCall(new Request.Builder().url("http://" + ip + ":8060/query/media-player").build()).execute()) {
            if (r.code() != 200 || r.body() == null) return null;
            return Marcado.rokuMedia(r.body().string());
        } catch (Exception e) { return null; }
    }

    /** {app activa ("" si está en el inicio), estado del reproductor}; null si no contesta. */
    static String[] rokuEstado(OkHttpClient c, String ip) {
        try (Response r = c.newCall(new Request.Builder().url("http://" + ip + ":8060/query/active-app").build()).execute()) {
            if (r.code() != 200 || r.body() == null) {
                if (r.code() == 403) return new String[] { "", "limitado" };
                return null;
            }
            String b = r.body().string();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("<app[^>]*>([^<]*)</app>").matcher(b);
            String app = m.find() ? m.group(1).trim() : "";
            if (app.equalsIgnoreCase("Roku") || b.contains("<screensaver")) app = "";
            return new String[] { app, "" };
        } catch (Exception e) { return null; }
    }
}
