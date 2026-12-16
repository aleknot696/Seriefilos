package ar.miramas.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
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
    private final Object mon = new Object();
    static volatile TeleServicio inst;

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
    void despertar() { synchronized (mon) { mon.notifyAll(); } }

    private void esperar(long ms) throws InterruptedException {
        if (ms <= 0) return;
        synchronized (mon) { mon.wait(ms); }
    }

    /** Ventanas [desde, hasta] en ms en las que conviene registrar. Sin ventanas: siempre. */
    private long[][] ventanas() {
        try {
            JSONArray a = new JSONArray(prefs(this).getString("ventanas", "[]"));
            long[][] v = new long[a.length()][2];
            for (int i = 0; i < a.length(); i++) { JSONArray x = a.getJSONArray(i); v[i][0] = x.getLong(0); v[i][1] = x.getLong(1); }
            return v;
        } catch (Exception e) { return new long[0][2]; }
    }

    boolean ventanaAhora() { return enVentana(System.currentTimeMillis()); }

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

    private void tomarLocks() {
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

    private void soltarLocks() {
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception e) { }
        try { if (wfl != null && wfl.isHeld()) wfl.release(); } catch (Exception e) { }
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
        notificar("Anoto qué plataforma está abierta y cuánto tiempo");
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

    private String ultTexto = "";

    private void notificar(String texto) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.deleteNotificationChannel("tele");
            NotificationChannel ch = new NotificationChannel(CANAL, "Seguimiento automático", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent abrir = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), fl);
        PendingIntent parar = PendingIntent.getService(this, 1, new Intent(this, TeleServicio.class).setAction(PARAR), fl);
        android.app.Notification n = new NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_stat_miramas)
            .setContentTitle("Seguimiento automático activo")
            .setContentText("Tocá para abrir Mirá+")
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(abrir)
            .addAction(0, "Pausar", parar)
            .build();
        if (hilo != null && !ultTexto.isEmpty()) return;
        ultTexto = texto;
        if (hilo == null) ServiceCompat.startForeground(this, 7, n, Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : 0);
        else if (nm != null) nm.notify(7, n);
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
        super.onDestroy();
    }

    private void bucle() {
        while (vivo) {
            long now = System.currentTimeMillis();
            if (!enVentana(now)) {
                soltarLocks();
                long nx = proxVentana(now);
                if (nx > 0) alarma(nx);
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("EEE HH:mm", new java.util.Locale("es", "AR"));
                notificar(nx > 0 ? "En pausa hasta " + f.format(new java.util.Date(nx)) + ": fuera de tu horario de tele" : "En pausa: fuera de tu horario de tele");
                try { esperar(nx > 0 ? Math.min(nx - now, 30 * 60000L) : 30 * 60000L); } catch (InterruptedException e) { return; }
                continue;
            }
            tomarLocks();
            prefs(this).edit().putLong("despierto", now).apply();
            notificar("Anoto qué plataforma está abierta y cuánto tiempo");
            boolean conecto = false;
            try { conecto = sesionTv(); } catch (InterruptedException e) { return; } catch (Exception e) { /* reintenta */ }
            if (conecto) okRol("ip"); else revisarIp("ip");
            SharedPreferences p = prefs(this);
            cerrarSesion(p.getLong("act_visto", System.currentTimeMillis()));
            try { esperar(conecto ? 5000 : 60000); } catch (InterruptedException e) { return; }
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
            while (vivo) {
                if (!enVentana(System.currentTimeMillis()) && prefs(this).getString("act_app", "").isEmpty()) return true;
                m = q.poll(60, TimeUnit.SECONDS);
                if (m == null) {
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
                else if (pl.has("appId")) registrar(pl.optString("appId"));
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
            if (play && rd == 0) e.putLong("rep_desde", now);
            else if (!play && rd > 0) {
                e.putLong("act_rep", p.getLong("act_rep", 0) + now - rd).putLong("rep_desde", 0);
                if (now - rd >= 60000) e.putString("act_tramos", tramo(p.getString("act_tramos", "[]"), rd, now));
            }
        }
        e.apply();
    }

    private static String tramo(String js, long a, long b) {
        try { JSONArray t = new JSONArray(js); t.put(new JSONArray().put(a).put(b)); return t.toString(); } catch (Exception x) { return js; }
    }

    private synchronized void registrar(String app) {
        SharedPreferences p = prefs(this);
        long now = System.currentTimeMillis();
        p.edit().putLong("contacto", now).apply();
        String act = p.getString("act_app", "");
        if (app.equals(act)) { p.edit().putLong("act_visto", now).apply(); return; }
        cerrarSesion(now);
        p.edit().putString("act_app", app).putLong("act_desde", now).putLong("act_visto", now).putLong("act_rep", 0).putLong("rep_desde", reproduce ? now : 0).putString("act_tramos", "[]").apply();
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
    }

    /* ===== Samsung: no informa la reproducción; se consulta cada minuto qué app está en pantalla ===== */
    private void bucleSamsung() {
        while (vivo) {
            try {
                SharedPreferences p = prefs(this);
                String ip = p.getString("sam_ip", "");
                long now = System.currentTimeMillis();
                if (!ip.isEmpty() && enVentana(now)) {
                    String vis = null;
                    boolean alguna = false;
                    JSONArray ids = new JSONArray(p.getString("sam_ids", "[]"));
                    for (int i = 0; i < ids.length() && vivo; i++) {
                        JSONArray x = ids.getJSONArray(i);
                        try (Response r = clienteTele(this, ip, 8001, 5, 0).newCall(new Request.Builder().url("http://" + ip + ":8001/api/v2/applications/" + x.getString(1)).build()).execute()) {
                            alguna = true;
                            if (r.code() == 200 && r.body() != null && new JSONObject(r.body().string()).optBoolean("visible", false)) { vis = x.getString(0); break; }
                        } catch (Exception e) { /* tele apagada o sin red */ }
                    }
                    if (alguna) okRol("sam_ip"); else revisarIp("sam_ip");
                    if (!alguna) cerrarS(p.getLong("s_visto", now));
                    else if (vis == null) cerrarS(now);
                    else registrarS(vis);
                } else cerrarS(p.getLong("s_visto", now));
                Procesador.procesar(this);
                Thread.sleep(60000);
            } catch (InterruptedException e) { return; } catch (Exception e) {
                try { Thread.sleep(60000); } catch (InterruptedException x) { return; }
            }
        }
    }

    private synchronized void registrarS(String app) {
        SharedPreferences p = prefs(this);
        long now = System.currentTimeMillis();
        p.edit().putLong("contacto", now).apply();
        if (app.equals(p.getString("s_app", ""))) { p.edit().putLong("s_visto", now).apply(); return; }
        cerrarS(now);
        p.edit().putString("s_app", app).putLong("s_desde", now).putLong("s_visto", now).apply();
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
    }

    /* ===== Google TV / Android TV: la tele avisa qué app está en pantalla (no si reproduce) ===== */
    private void bucleGoogle() {
        while (vivo) {
            try {
                final SharedPreferences p = prefs(this);
                String ip = p.getString("g_ip", "");
                long now = System.currentTimeMillis();
                byte[] k = b64(p.getString("g_key", "")), c = b64(p.getString("g_cert", ""));
                if (ip.isEmpty() || k == null || c == null || !enVentana(now)) {
                    cerrarG(p.getLong("g_visto", now));
                    Procesador.procesar(this);
                    Thread.sleep(60000);
                    continue;
                }
                long espera = 30000;
                try {
                    GoogleTv.escuchar(ip, k, c, huellas(this), new GoogleTv.Oyente() {
                        public void app(String pk) {
                            p.edit().putString("g_ult", pk).remove("g_error").apply();
                            if (GoogleTv.esSistema(pk)) cerrarG(System.currentTimeMillis()); else registrarG(pk);
                        }
                        public void encendida(boolean si) { if (!si) cerrarG(System.currentTimeMillis()); }
                        public void vivo() { tocarG(); okRol("g_ip"); }
                        public boolean seguir() { return vivo && (enVentana(System.currentTimeMillis()) || !prefs(TeleServicio.this).getString("g_app", "").isEmpty()); }
                        public void equipo(String marca, String modelo) { p.edit().putString("g_equipo", (marca + " " + modelo).trim()).apply(); }
                    });
                } catch (GoogleTv.NoEmparejada e) {
                    /* la tele se reseteó o borró el permiso: hay que volver a emparejar desde la app */
                    p.edit().putString("g_error", "emparejar").apply();
                    espera = 10 * 60000L;
                } catch (Exception e) { /* tele apagada o fuera del Wi-Fi */ revisarIp("g_ip"); }
                cerrarG(prefs(this).getLong("g_visto", System.currentTimeMillis()));
                Procesador.procesar(this);
                Thread.sleep(espera);
            } catch (InterruptedException e) { return; } catch (Exception e) {
                try { Thread.sleep(60000); } catch (InterruptedException x) { return; }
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
        if (app.equals(p.getString("g_app", ""))) { p.edit().putLong("g_visto", now).apply(); return; }
        cerrarG(now);
        p.edit().putString("g_app", app).putLong("g_desde", now).putLong("g_visto", now).apply();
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
    }

    /* ===== Roku (Noblex Roku TV, sticks Roku): se consulta cada minuto la app activa y el reproductor (ECP, puerto 8060) ===== */
    private void bucleRoku() {
        while (vivo) {
            try {
                SharedPreferences p = prefs(this);
                String ip = p.getString("r_ip", "");
                long now = System.currentTimeMillis();
                if (!ip.isEmpty() && enVentana(now)) {
                    String[] st = rokuEstado(clienteTele(this, ip, 8060, 5, 0), ip);
                    if (st != null) okRol("r_ip"); else revisarIp("r_ip");
                    if (st == null) cerrarR(p.getLong("r_visto", now));
                    else if (st[0].isEmpty()) cerrarR(now);
                    else registrarR(st[0]);
                } else cerrarR(p.getLong("r_visto", now));
                Procesador.procesar(this);
                Thread.sleep(60000);
            } catch (InterruptedException e) { return; } catch (Exception e) {
                try { Thread.sleep(60000); } catch (InterruptedException x) { return; }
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
        if (app.equals(p.getString("r_app", ""))) { p.edit().putLong("r_visto", now).apply(); return; }
        cerrarR(now);
        p.edit().putString("r_app", app).putLong("r_desde", now).putLong("r_visto", now).apply();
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
    }
}
