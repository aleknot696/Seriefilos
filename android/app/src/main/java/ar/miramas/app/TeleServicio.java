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
 * Prueba: mientras está activo, queda conectado a la tele LG y anota qué app está
 * en pantalla y durante cuánto tiempo. Guarda las sesiones en SharedPreferences "tele".
 */
public class TeleServicio extends Service {
    static final String PREF = "tele";
    static final String PARAR = "ar.miramas.app.TELE_PARAR";
    private static final String CANAL = "tele_min";
    private volatile boolean vivo;
    private Thread hilo, hiloS, hiloG, hiloR;
    private volatile WebSocket ws;
    private PowerManager.WakeLock wl;
    private WifiManager.WifiLock wfl;
    private final Object mon = new Object(), monS = new Object();
    static volatile TeleServicio inst;

    /* Fuera de tu horario no escucho todo el tiempo: cada 10 minutos hago una revisión rápida (unos segundos, sin dejar
       el Wi-Fi a full) por si prendiste una plataforma. Si encuentro una, sigo escuchando completo hasta que la cierres. */
    static final long SONDEO = 10 * 60000L, SONDEO_DUR = 30000L;
    private volatile long sondeoHasta = 0, sondeoIni = 0, sondeoAnt = 0, proxSondeo = 0, ultEscucha = 0;
    private volatile long sSondeo = -1, gSondeo = -1, rSondeo = -1, actAbierta = 0;
    private PowerManager.WakeLock wlb;

    private static final String[] ROLES = { "ip", "sam_ip", "g_ip", "r_ip" };

    /** Si el seguimiento quedó activo pero el servicio no corre (Android lo cerró, se actualizó la app o se reinició el celular), lo vuelve a arrancar. */
    static void arrancar(Context c) {
        try {
            SharedPreferences p = prefs(c);
            if (inst != null || !p.getBoolean("activo", false)) return;
            boolean alguna = false;
            for (String r : ROLES) if (!p.getString(r, "").isEmpty()) alguna = true;
            if (!alguna) return;
            androidx.core.content.ContextCompat.startForegroundService(c, new Intent(c, TeleServicio.class));
        } catch (Exception e) { /* Android no deja arrancarlo ahora: se reintenta con la próxima alarma o al abrir la app */ }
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

    /** La tele respondió: anoto la hora y, si todavía no lo sé, aprendo sus identificadores. */
    private void okRol(String r) {
        SharedPreferences p = prefs(this);
        long now = System.currentTimeMillis();
        if (now - p.getLong(r + "_ok", 0) < 60000) return;
        p.edit().putLong(r + "_ok", now).apply();
        if (!p.getString(r + "_uu", "").isEmpty() || now - p.getLong(r + "_apr", 0) < 6 * 3600000L) return;
        p.edit().putLong(r + "_apr", now).apply();
        final String ip = p.getString(r, "");
        new Thread(() -> {
            JSONArray a = new JSONArray();
            for (String[] x : ssdp(this, 3000)) if (x[0].equals(ip)) a.put(x[1]);
            if (a.length() > 0 && ip.equals(prefs(this).getString(r, ""))) prefs(this).edit().putString(r + "_uu", a.toString()).apply();
        }, "aprender").start();
    }

    /** La tele no respondió: si hace rato que no la encuentro, la busco por la red por si cambió de dirección. */
    private void revisarIp(String r) {
        SharedPreferences p = prefs(this);
        long now = System.currentTimeMillis();
        String ip = p.getString(r, ""), uu = p.getString(r + "_uu", "");
        if (ip.isEmpty() || uu.isEmpty() || !enVentana(now)) return;
        if (now - p.getLong(r + "_ok", 0) < 10 * 60000L || now - p.getLong(r + "_scan", 0) < 15 * 60000L) return;
        p.edit().putLong(r + "_scan", now).apply();
        try {
            JSONArray mios = new JSONArray(uu);
            java.util.Set<String> set = new java.util.HashSet<>();
            for (int i = 0; i < mios.length(); i++) set.add(mios.getString(i));
            for (String[] x : ssdp(this, 3500)) {
                if (x[0].equals(ip) || !set.contains(x[1])) continue;
                JSONArray cam = new JSONArray(p.getString("cambios", "[]"));
                cam.put(new JSONObject().put("viejo", ip).put("nuevo", x[0]));
                p.edit().putString(r, x[0]).putString("cambios", cam.toString()).putLong(r + "_ok", 0).apply();
                return;
            }
        } catch (Exception e) { }
    }

    /** Lo llama la alarma al empezar una ventana horaria (o el plugin cuando cambian las ventanas). */
    void despertar() { synchronized (mon) { mon.notifyAll(); } synchronized (monS) { monS.notifyAll(); } }

    /** Sonó la alarma: me aseguro unos segundos de CPU para que el hilo llegue a mirar la tele. */
    void alarmaSono() { breve(30000); despertar(); }

    private void esperar(long ms) throws InterruptedException {
        if (ms <= 0) return;
        synchronized (mon) { mon.wait(ms); }
    }

    /** La espera de los hilos de Samsung, Google TV y Roku: la corta el comienzo de una revisión. */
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

    /** Para la app: estoy escuchando (en horario, o porque hay una plataforma abierta). */
    boolean ventanaAhora() { return enVentana(System.currentTimeMillis()) || hayAbierta(); }

    long proxRevision() { return proxSondeo; }

    /** Fuera de horario, durante la revisión rápida. */
    private boolean enSondeo(long now) { return now < sondeoHasta && !enVentana(now); }

    /** Cuándo empezó (más o menos) lo que encontró la revisión: a mitad de camino desde la última vez que miré. */
    private long estimado(long now) {
        long ref = Math.max(sondeoAnt, ultEscucha);
        if (ref <= 0 || now - ref > 2 * SONDEO) ref = now - SONDEO;
        return ref + (now - ref) / 2;
    }

    /** ¿Ya miraron las otras teles en esta revisión? */
    private boolean todosMiraron(long ini) {
        SharedPreferences p = prefs(this);
        if (!p.getString("sam_ip", "").isEmpty() && sSondeo != ini) return false;
        if (!p.getString("r_ip", "").isEmpty() && rSondeo != ini) return false;
        if (!p.getString("g_ip", "").isEmpty() && b64(p.getString("g_key", "")) != null && b64(p.getString("g_cert", "")) != null && gSondeo != ini) return false;
        return true;
    }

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

    /** ¿Hay una plataforma abierta en alguna tele? */
    boolean hayAbierta() {
        SharedPreferences p = prefs(this);
        for (String k : new String[] { "act_app", "s_app", "g_app", "r_app" }) if (esPlat(p.getString(k, ""))) return true;
        return false;
    }

    private String nombre(String svc, String app) {
        JSONObject n = datos().optJSONObject("nombres");
        String s = n != null ? n.optString(svc, "") : "";
        if (!s.isEmpty()) return s;
        for (String[] x : NOMBRES) if (x[0].equals(svc)) return x[1];
        return app;
    }

    /* ===== La notificación fija: qué estás mirando (con play o pausa) o, si no hay nada abierto, cómo estoy escuchando ===== */
    private static final String CANAL_VER = "tele_ver", CANAL_AVISO = "tele_aviso";
    private static final int AVISO_ID = 9, AMARILLO = 0xFFFACC15, OSCURO = 0xFF18181B, GRIS = 0xFF3F3F46, AMBAR = 0xFFFBBF24;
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
        canalesOk = true;
    }

    /** Si ocultaste la notificación del seguimiento, la de "viendo" también queda oculta. */
    private boolean oculta(NotificationManager nm) {
        if (!nm.areNotificationsEnabled()) return true;
        if (Build.VERSION.SDK_INT < 26) return false;
        NotificationChannel ch = nm.getNotificationChannel(CANAL);
        return ch != null && ch.getImportance() == NotificationManager.IMPORTANCE_NONE;
    }

    private static String hora(long t) { return new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(new java.util.Date(t)); }

    /** Lo que está abierto ahora en alguna tele. */
    private static final class Viendo { String tv, app, svc, nom; long desde, rep, base; boolean info, play; }

    private Viendo viendo(long now) {
        SharedPreferences p = prefs(this);
        String[][] T = { { "", "act_app", "act_desde", "act_visto", "3" }, { "samsung", "s_app", "s_desde", "s_visto", "3" },
            { "google", "g_app", "g_desde", "g_visto", "6" }, { "roku", "r_app", "r_desde", "r_visto", "3" } };
        for (String[] t : T) {
            String app = p.getString(t[1], ""), svc = svcDe(app);
            if (svc.isEmpty()) continue;
            long visto = p.getLong(t[3], 0);
            if (visto > 0 && now - visto > Long.parseLong(t[4]) * 60000L) continue;
            Viendo v = new Viendo();
            v.tv = t[0];
            v.app = app;
            v.svc = svc;
            v.nom = nombre(svc, app);
            v.desde = p.getLong(t[2], now);
            /* LG que avisa si el video está en play o en pausa */
            if (t[0].isEmpty() && p.getBoolean("md_ok", false)) {
                long rd = p.getLong("rep_desde", 0), r0 = p.getLong("act_rep", 0);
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
        boolean ven = enVentana(now), oc = oculta(nm);
        String canal = CANAL, tit = "Seguimiento automático activo", txt;
        int ic = R.drawable.ic_stat_miramas, fondo = 0, tinta = 0;
        long cuando = 0;
        if (v != null) {
            String que = queTxt(Procesador.queAnoto(datos(), v.svc));
            canal = oc ? CANAL : CANAL_VER;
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
        } else if (ven) txt = "Escuchando la tele: abrí una plataforma y lo anoto";
        else txt = "Fuera de tu horario: reviso la tele cada 10 minutos";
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
        if (!nuevo || oculta(nm)) return;
        JSONObject no = datos().optJSONObject("noti");
        if (no != null && !no.optBoolean("ver", true)) return;  // apagado en Ajustes > Notificaciones
        String q = Procesador.queAnoto(datos(), v.svc);
        String tit = v.info ? (v.play ? "Viendo " + v.nom : v.nom + " en pausa") : v.nom + " abierta en la tele";
        String txt = q.isEmpty() || Procesador.VARIAS.equals(q) ? queTxt(q) : "Lo anoto como " + q;
        int ic = v.info && !v.play ? R.drawable.ic_stat_pausa : v.info ? R.drawable.ic_stat_play : R.drawable.ic_stat_tele;
        nm.notify(AVISO_ID, new NotificationCompat.Builder(this, CANAL_AVISO)
            .setSmallIcon(ic)
            .setColor(AMARILLO)
            .setContentTitle(tit)
            .setContentText(txt)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setSilent(false)
            .setAutoCancel(true)
            .setTimeoutAfter(8000)
            .setContentIntent(abrir())
            .build());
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

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && PARAR.equals(intent.getAction())) {
            prefs(this).edit().putBoolean("activo", false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (hilo == null) primerPlano(); else refrescarNoti();
        prefs(this).edit().putBoolean("activo", true).remove("error").apply();
        inst = this;
        guardia(this);
        if (hilo == null) {
            vivo = true;
            hilo = new Thread(this::bucle, "tele");
            hilo.start();
            hiloS = new Thread(this::bucleSamsung, "samsung");
            hiloS.start();
            hiloG = new Thread(this::bucleGoogle, "google");
            hiloG.start();
            hiloR = new Thread(this::bucleRoku, "roku");
            hiloR.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        vivo = false;
        inst = null;
        despertar();
        WebSocket w = ws;
        if (w != null) w.cancel();
        if (hilo != null) hilo.interrupt();
        if (hiloS != null) hiloS.interrupt();
        if (hiloG != null) hiloG.interrupt();
        if (hiloR != null) hiloR.interrupt();
        cerrarR(prefs(this).getLong("r_visto", System.currentTimeMillis()));
        cerrarS(prefs(this).getLong("s_visto", System.currentTimeMillis()));
        cerrarG(prefs(this).getLong("g_visto", System.currentTimeMillis()));
        cerrarSesion(System.currentTimeMillis());
        Procesador.procesar(this);
        soltarLocks();
        soltarBreve();
        super.onDestroy();
    }

    private void bucle() {
        while (vivo) {
            long now = System.currentTimeMillis();
            boolean abierta = hayAbierta();
            if (!enVentana(now) && !abierta && now >= sondeoHasta) {
                soltarLocks();
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                boolean wifi = wm == null || wm.isWifiEnabled();
                if (now >= proxSondeo && wifi) {
                    /* revisión rápida: unos segundos para ver si prendiste una plataforma (los otros hilos miran sus teles) */
                    sondeoAnt = sondeoIni;
                    sondeoIni = now;
                    sondeoHasta = now + SONDEO_DUR;
                    proxSondeo = now + SONDEO;
                    breve(SONDEO_DUR + 20000);
                    synchronized (monS) { monS.notifyAll(); }
                } else {
                    if (now >= proxSondeo) proxSondeo = now + SONDEO;  // sin Wi-Fi no hay tele que mirar
                    long nx = proxVentana(now), t = proxSondeo;
                    if (nx > 0 && nx < t) t = nx;
                    alarma(t);
                    refrescarNoti();
                    soltarBreve();
                    try { esperar(Math.min(Math.max(1000, t - now), 30 * 60000L)); } catch (InterruptedException e) { return; }
                    continue;
                }
            }
            boolean sondeo = enSondeo(now) && !abierta;
            if (!sondeo) {
                tomarLocks();
                if (enVentana(now)) ultEscucha = now;
                prefs(this).edit().putLong("despierto", now).apply();
            }
            refrescarNoti();
            boolean conecto = false;
            try { conecto = sesionTv(); } catch (InterruptedException e) { return; } catch (Exception e) { /* reintenta */ }
            if (conecto) okRol("ip"); else revisarIp("ip");
            SharedPreferences p = prefs(this);
            cerrarSesion(p.getLong("act_visto", System.currentTimeMillis()));
            try {
                if (enSondeo(System.currentTimeMillis()) && !hayAbierta()) {
                    /* espero a que las otras teles terminen de mirar; si nadie encontró nada, la revisión termina */
                    long ini = sondeoIni;
                    while (vivo && System.currentTimeMillis() < sondeoHasta && !todosMiraron(ini) && !hayAbierta()) esperar(1000);
                    if (!hayAbierta() && sondeoIni == ini) sondeoHasta = 0;
                    continue;
                }
                esperar(conecto ? 5000 : 60000);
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

    /** Devuelve true si llegó a conectarse con la tele. */
    private boolean sesionTv() throws Exception {
        SharedPreferences p = prefs(this);
        String ip = p.getString("ip", ""), reg = p.getString("reg", "");
        if (ip.isEmpty() || reg.isEmpty()) {
            if (p.getString("sam_ip", "").isEmpty() && p.getString("g_ip", "").isEmpty() && p.getString("r_ip", "").isEmpty()) { vivo = false; stopSelf(); }
            return false;
        }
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
                        p.edit().putString("error", j.optString("error")).apply();
                        vivo = false;
                        stopSelf();
                        return true;
                    }
                }
            }
            if (!ok) return true;
            String uri = "ssap://com.webos.applicationManager/getForegroundAppInfo";
            w.send(new JSONObject().put("type", "subscribe").put("id", "fg").put("uri", uri).toString());
            w.send(new JSONObject().put("type", "subscribe").put("id", "md").put("uri", "ssap://com.webos.media/getForegroundAppInfo").toString());
            int sinResp = 0, n = 0;
            boolean fgVisto = false;
            while (vivo) {
                long t = System.currentTimeMillis();
                /* fuera de horario sigo conectado solo mientras haya una plataforma abierta; en la revisión, hasta ver qué app está */
                boolean fuera = !enVentana(t) && !esPlat(prefs(this).getString("act_app", ""));
                if (fuera && (fgVisto || t >= sondeoHasta)) return true;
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

    private volatile boolean reproduce = false;

    /** Estado del reproductor de la tele: si algún video está "playing". */
    private synchronized void medios(JSONObject pl) {
        SharedPreferences p = prefs(this);
        long now = System.currentTimeMillis();
        JSONArray a = pl.optJSONArray("foregroundAppInfo");
        boolean play = false;
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && "playing".equalsIgnoreCase(o.optString("playState"))) play = true;
        }
        String raw = pl.toString();
        SharedPreferences.Editor e = p.edit().putString("md", raw.length() > 300 ? raw.substring(0, 300) : raw);
        if (a != null) e.putBoolean("md_ok", true);
        reproduce = play;
        if (!p.getString("act_app", "").isEmpty()) {
            long rd = p.getLong("rep_desde", 0);
            e.putLong("act_visto", now);
            /* si lo encontró la revisión recién, ya se estaba reproduciendo desde antes (la hora estimada) */
            if (play && rd == 0) e.putLong("rep_desde", now - actAbierta < 20000 ? Math.min(now, p.getLong("act_desde", now)) : now);
            else if (!play && rd > 0) {
                e.putLong("act_rep", p.getLong("act_rep", 0) + now - rd).putLong("rep_desde", 0);
                if (now - rd >= 60000) e.putString("act_tramos", tramo(p.getString("act_tramos", "[]"), rd, now));
            }
        }
        e.apply();
        refrescarNoti();
    }

    private static String tramo(String js, long a, long b) {
        try { JSONArray t = new JSONArray(js); t.put(new JSONArray().put(a).put(b)); return t.toString(); } catch (Exception x) { return js; }
    }

    private synchronized void registrar(String app) {
        SharedPreferences p = prefs(this);
        long now = System.currentTimeMillis();
        p.edit().putLong("contacto", now).apply();
        String act = p.getString("act_app", "");
        if (app.equals(act)) { p.edit().putLong("act_visto", now).apply(); refrescarNoti(); return; }
        cerrarSesion(now);
        /* fuera de horario solo anoto plataformas (el inicio de la tele o la TV en vivo no) */
        if (!enVentana(now) && !esPlat(app)) { refrescarNoti(); return; }
        long d = act.isEmpty() && enSondeo(now) ? estimado(now) : now;
        actAbierta = now;
        p.edit().putString("act_app", app).putLong("act_desde", d).putLong("act_visto", now).putLong("act_rep", 0).putLong("rep_desde", reproduce ? d : 0).putString("act_tramos", "[]").apply();
        if (esPlat(app)) tomarLocks();
        refrescarNoti();
    }

    private synchronized void cerrarSesion(long hasta) {
        SharedPreferences p = prefs(this);
        String act = p.getString("act_app", "");
        if (act.isEmpty()) return;
        long desde = p.getLong("act_desde", hasta), rd = p.getLong("rep_desde", 0);
        long repro = p.getLong("act_rep", 0) + (rd > 0 && hasta > rd ? hasta - rd : 0);
        String tr = p.getString("act_tramos", "[]");
        if (rd > 0 && hasta - rd >= 60000) tr = tramo(tr, rd, hasta);
        SharedPreferences.Editor e = p.edit().remove("act_app").remove("act_desde").remove("act_visto").remove("act_rep").remove("rep_desde").remove("act_tramos");
        if (hasta - desde >= 60000) {
            try {
                JSONObject ses = new JSONObject().put("app", act).put("desde", desde).put("hasta", hasta);
                if (p.getBoolean("md_ok", false)) { ses.put("rep", repro); ses.put("tramos", new JSONArray(tr)); }
                e.putString("sesiones", Procesador.agregarSesion(p, ses).toString());
            } catch (Exception x) { }
        }
        e.apply();
        refrescarNoti();
    }

    /* ===== Samsung: no informa la reproducción; se consulta cada minuto qué app está en pantalla ===== */
    private void bucleSamsung() {
        while (vivo) {
            try {
                SharedPreferences p = prefs(this);
                String ip = p.getString("sam_ip", "");
                long now = System.currentTimeMillis(), ini = sondeoIni;
                boolean revision = enSondeo(now) && sSondeo != ini;
                if (!ip.isEmpty() && (enVentana(now) || revision || esPlat(p.getString("s_app", "")))) {
                    String vis = null;
                    boolean alguna = false;
                    JSONArray ids = new JSONArray(p.getString("sam_ids", "[]"));
                    for (int i = 0; i < ids.length() && vivo; i++) {
                        JSONArray x = ids.getJSONArray(i);
                        try (Response r = clienteTele(this, ip, 8001, 5, 0).newCall(new Request.Builder().url("http://" + ip + ":8001/api/v2/applications/" + x.getString(1)).build()).execute()) {
                            alguna = true;
                            if (r.code() == 200 && r.body() != null && new JSONObject(r.body().string()).optBoolean("visible", false)) { vis = x.getString(0); break; }
                        } catch (Exception e) { /* tele apagada o sin red */ if (!alguna) break; }
                    }
                    if (alguna) okRol("sam_ip"); else revisarIp("sam_ip");
                    if (!alguna) cerrarS(p.getLong("s_visto", now));
                    else if (vis == null) cerrarS(now);
                    else registrarS(vis);
                    if (revision) { sSondeo = ini; avisarBucle(); }
                } else cerrarS(p.getLong("s_visto", now));
                Procesador.procesar(this);
                dormir(60000);
            } catch (InterruptedException e) { return; } catch (Exception e) {
                try { dormir(60000); } catch (InterruptedException x) { return; }
            }
        }
    }

    private synchronized void registrarS(String app) {
        SharedPreferences p = prefs(this);
        long now = System.currentTimeMillis();
        p.edit().putLong("contacto", now).apply();
        String act = p.getString("s_app", "");
        if (app.equals(act)) { p.edit().putLong("s_visto", now).apply(); refrescarNoti(); return; }
        cerrarS(now);
        if (!enVentana(now) && !esPlat(app)) { refrescarNoti(); return; }
        p.edit().putString("s_app", app).putLong("s_desde", act.isEmpty() && enSondeo(now) ? estimado(now) : now).putLong("s_visto", now).apply();
        if (esPlat(app)) { tomarLocks(); avisarBucle(); }
        refrescarNoti();
    }

    private synchronized void cerrarS(long hasta) {
        SharedPreferences p = prefs(this);
        String act = p.getString("s_app", "");
        if (act.isEmpty()) return;
        long desde = p.getLong("s_desde", hasta);
        SharedPreferences.Editor e = p.edit().remove("s_app").remove("s_desde").remove("s_visto");
        if (hasta - desde >= 60000) {
            try {
                e.putString("sesiones", Procesador.agregarSesion(p, new JSONObject().put("app", act).put("desde", desde).put("hasta", hasta).put("tv", "samsung")).toString());
            } catch (Exception x) { }
        }
        e.apply();
        refrescarNoti();
    }

    /* ===== Google TV / Android TV: la tele avisa qué app está en pantalla (no si reproduce) ===== */
    private void bucleGoogle() {
        while (vivo) {
            try {
                final SharedPreferences p = prefs(this);
                String ip = p.getString("g_ip", "");
                long now = System.currentTimeMillis();
                byte[] k = b64(p.getString("g_key", "")), c = b64(p.getString("g_cert", ""));
                final long ini = sondeoIni;
                boolean revision = enSondeo(now) && gSondeo != ini;
                if (ip.isEmpty() || k == null || c == null || !(enVentana(now) || revision || esPlat(p.getString("g_app", "")))) {
                    cerrarG(p.getLong("g_visto", now));
                    Procesador.procesar(this);
                    dormir(60000);
                    continue;
                }
                long espera = 30000;
                try {
                    GoogleTv.escuchar(ip, k, c, huellas(this), new GoogleTv.Oyente() {
                        public void app(String pk) {
                            p.edit().putString("g_ult", pk).remove("g_error").apply();
                            if (GoogleTv.esSistema(pk)) cerrarG(System.currentTimeMillis()); else registrarG(pk);
                            if (gSondeo != ini && enSondeo(System.currentTimeMillis())) { gSondeo = ini; avisarBucle(); }
                        }
                        public void encendida(boolean si) {
                            if (!si) cerrarG(System.currentTimeMillis());
                            if (!si && gSondeo != ini) { gSondeo = ini; avisarBucle(); }
                        }
                        public void vivo() { tocarG(); okRol("g_ip"); }
                        public boolean seguir() {
                            long t = System.currentTimeMillis();
                            return vivo && (enVentana(t) || esPlat(prefs(TeleServicio.this).getString("g_app", "")) || (enSondeo(t) && gSondeo != ini));
                        }
                        public void equipo(String marca, String modelo) { p.edit().putString("g_equipo", (marca + " " + modelo).trim()).apply(); }
                    });
                } catch (GoogleTv.NoEmparejada e) {
                    /* la tele se reseteó o borró el permiso: hay que volver a emparejar desde la app */
                    p.edit().putString("g_error", "emparejar").apply();
                    espera = 10 * 60000L;
                } catch (Exception e) { /* tele apagada o fuera del Wi-Fi */ revisarIp("g_ip"); }
                if (revision) { gSondeo = ini; avisarBucle(); }
                cerrarG(prefs(this).getLong("g_visto", System.currentTimeMillis()));
                Procesador.procesar(this);
                dormir(espera);
            } catch (InterruptedException e) { return; } catch (Exception e) {
                try { dormir(60000); } catch (InterruptedException x) { return; }
            }
        }
    }

    static byte[] b64(String s) {
        if (s == null || s.isEmpty()) return null;
        try { return android.util.Base64.decode(s, android.util.Base64.NO_WRAP); } catch (Exception e) { return null; }
    }

    private synchronized void tocarG() {
        SharedPreferences p = prefs(this);
        if (!p.getString("g_app", "").isEmpty()) p.edit().putLong("g_visto", System.currentTimeMillis()).apply();
    }

    private synchronized void registrarG(String app) {
        SharedPreferences p = prefs(this);
        long now = System.currentTimeMillis();
        p.edit().putLong("contacto", now).apply();
        String act = p.getString("g_app", "");
        if (app.equals(act)) { p.edit().putLong("g_visto", now).apply(); refrescarNoti(); return; }
        cerrarG(now);
        if (!enVentana(now) && !esPlat(app)) { refrescarNoti(); return; }
        p.edit().putString("g_app", app).putLong("g_desde", act.isEmpty() && enSondeo(now) ? estimado(now) : now).putLong("g_visto", now).apply();
        if (esPlat(app)) { tomarLocks(); avisarBucle(); }
        refrescarNoti();
    }

    private synchronized void cerrarG(long hasta) {
        SharedPreferences p = prefs(this);
        String act = p.getString("g_app", "");
        if (act.isEmpty()) return;
        long desde = p.getLong("g_desde", hasta);
        SharedPreferences.Editor e = p.edit().remove("g_app").remove("g_desde").remove("g_visto");
        if (hasta - desde >= 60000) {
            try {
                e.putString("sesiones", Procesador.agregarSesion(p, new JSONObject().put("app", act).put("desde", desde).put("hasta", hasta).put("tv", "google")).toString());
            } catch (Exception x) { }
        }
        e.apply();
        refrescarNoti();
    }

    /* ===== Roku (Noblex Roku TV, sticks Roku): se consulta cada minuto la app activa y el reproductor (ECP, puerto 8060) ===== */
    private void bucleRoku() {
        while (vivo) {
            try {
                SharedPreferences p = prefs(this);
                String ip = p.getString("r_ip", "");
                long now = System.currentTimeMillis(), ini = sondeoIni;
                boolean revision = enSondeo(now) && rSondeo != ini;
                if (!ip.isEmpty() && (enVentana(now) || revision || esPlat(p.getString("r_app", "")))) {
                    String[] st = rokuEstado(clienteTele(this, ip, 8060, 5, 0), ip);
                    if (st != null) okRol("r_ip"); else revisarIp("r_ip");
                    if (st == null) cerrarR(p.getLong("r_visto", now));
                    else if (st[0].isEmpty()) cerrarR(now);
                    else registrarR(st[0]);
                    if (revision) { rSondeo = ini; avisarBucle(); }
                } else cerrarR(p.getLong("r_visto", now));
                Procesador.procesar(this);
                dormir(60000);
            } catch (InterruptedException e) { return; } catch (Exception e) {
                try { dormir(60000); } catch (InterruptedException x) { return; }
            }
        }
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

    private synchronized void registrarR(String app) {
        SharedPreferences p = prefs(this);
        long now = System.currentTimeMillis();
        p.edit().putLong("contacto", now).apply();
        String act = p.getString("r_app", "");
        if (app.equals(act)) { p.edit().putLong("r_visto", now).apply(); refrescarNoti(); return; }
        cerrarR(now);
        if (!enVentana(now) && !esPlat(app)) { refrescarNoti(); return; }
        p.edit().putString("r_app", app).putLong("r_desde", act.isEmpty() && enSondeo(now) ? estimado(now) : now).putLong("r_visto", now).apply();
        if (esPlat(app)) { tomarLocks(); avisarBucle(); }
        refrescarNoti();
    }

    private synchronized void cerrarR(long hasta) {
        SharedPreferences p = prefs(this);
        String act = p.getString("r_app", "");
        if (act.isEmpty()) return;
        long desde = p.getLong("r_desde", hasta);
        SharedPreferences.Editor e = p.edit().remove("r_app").remove("r_desde").remove("r_visto");
        if (hasta - desde >= 60000) {
            try {
                e.putString("sesiones", Procesador.agregarSesion(p, new JSONObject().put("app", act).put("desde", desde).put("hasta", hasta).put("tv", "roku")).toString());
            } catch (Exception x) { }
        }
        e.apply();
        refrescarNoti();
    }
}
