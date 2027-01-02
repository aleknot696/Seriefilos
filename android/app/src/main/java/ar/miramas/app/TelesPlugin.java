package ar.miramas.app;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.net.wifi.WifiManager;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.android.play.core.appupdate.AppUpdateInfo;
import com.google.android.play.core.appupdate.AppUpdateManager;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.appupdate.AppUpdateOptions;
import com.google.android.play.core.install.model.AppUpdateType;
import com.google.android.play.core.install.model.UpdateAvailability;
import com.google.android.play.core.review.ReviewInfo;
import com.google.android.play.core.review.ReviewManager;
import com.google.android.play.core.review.ReviewManagerFactory;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.SocketTimeoutException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Habla con los televisores de la red de casa (Samsung, LG, Google TV y Roku): los busca, abre conexiones
 * y hace consultas. Los televisores usan certificados propios: para direcciones de la red local solo se acepta
 * el certificado que cada tele mostró la primera vez (ver Huellas); para cualquier otra dirección rige la
 * validación normal de Android.
 */
@CapacitorPlugin(name = "Teles")
public class TelesPlugin extends Plugin {
    /** ¿Hay una versión nueva en la Play Store? (solo responde si la app se instaló desde la Play Store) */
    @PluginMethod
    public void actualizacion(PluginCall call) {
        try {
            AppUpdateManager m = AppUpdateManagerFactory.create(getContext());
            m.getAppUpdateInfo().addOnSuccessListener(info -> {
                JSObject r = new JSObject();
                int a = info.updateAvailability();
                boolean hay = (a == UpdateAvailability.UPDATE_AVAILABLE && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE))
                        || a == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS;
                r.put("hay", hay);
                r.put("version", info.availableVersionCode());
                call.resolve(r);
            }).addOnFailureListener(e -> {
                JSObject r = new JSObject();
                r.put("hay", false);
                call.resolve(r);
            });
        } catch (Exception e) {
            JSObject r = new JSObject();
            r.put("hay", false);
            call.resolve(r);
        }
    }

    /** Abre la actualización de Google Play encima de la app: baja la versión nueva y la reinicia. */
    @PluginMethod
    public void actualizar(PluginCall call) {
        try {
            AppUpdateManager m = AppUpdateManagerFactory.create(getContext());
            m.getAppUpdateInfo().addOnSuccessListener(info -> {
                int a = info.updateAvailability();
                if (a != UpdateAvailability.UPDATE_AVAILABLE && a != UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                    call.reject("sin versión nueva");
                    return;
                }
                try {
                    m.startUpdateFlow(info, getActivity(), AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE));
                    call.resolve();
                } catch (Exception e) {
                    call.reject("no se pudo abrir la actualización");
                }
            }).addOnFailureListener(e -> call.reject("no se pudo consultar la Play Store"));
        } catch (Exception e) {
            call.reject("no se pudo consultar la Play Store");
        }
    }

    /** La ventana de Google Play para calificar la app. La dibuja Google y decide si la muestra (limita cuántas veces);
     *  solo aparece si la app se instaló desde la Play Store. Responde igual, se haya mostrado o no. */
    @PluginMethod
    public void resena(PluginCall call) {
        try {
            ReviewManager m = ReviewManagerFactory.create(getContext());
            m.requestReviewFlow().addOnCompleteListener(t -> {
                if (!t.isSuccessful() || getActivity() == null) {
                    call.reject("sin ventana");
                    return;
                }
                ReviewInfo info = t.getResult();
                m.launchReviewFlow(getActivity(), info).addOnCompleteListener(x -> call.resolve());
            });
        } catch (Exception e) {
            call.reject("sin ventana");
        }
    }

    private final Map<String, WebSocket> socks = new HashMap<>();
    private int nId = 0;

    private static boolean local(String host) { return Huellas.local(host); }

    /** Cliente de red para la dirección de ese pedido (ver TeleServicio.clienteTele: para HTTPS de una tele solo acepta su certificado ya guardado). */
    private OkHttpClient cliente(Request req) throws Exception {
        return TeleServicio.clienteTele(getContext(), req.url().host(), req.url().port(), 4, 20);
    }

    /** ¿Android deja trabajar a Mirá+ de noche? (batería "Sin restricciones") */
    @PluginMethod
    public void bateria(PluginCall call) {
        JSObject r = new JSObject();
        boolean ok = true;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                android.os.PowerManager pm = (android.os.PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
                ok = pm == null || pm.isIgnoringBatteryOptimizations(getContext().getPackageName());
            }
        } catch (Exception e) { }
        r.put("libre", ok);
        call.resolve(r);
    }

    /** Abre los ajustes de Android donde se deja la batería de Mirá+ "Sin restricciones": desde Android 12 es la
     *  ficha de la app (Batería); antes, la lista de optimización de batería. No usa el cartel directo
     *  (REQUEST_IGNORE_BATTERY_OPTIMIZATIONS): Google Play lo permite solo para chats, apps de seguridad o accesorios. */
    @PluginMethod
    public void bateriaPedir(PluginCall call) {
        try {
            Intent i = android.os.Build.VERSION.SDK_INT >= 31
                ? new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getContext().getPackageName()))
                : new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getContext().getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            } catch (Exception x) { }
        }
        call.resolve();
    }

    /** Tamaño de letra elegido en el celular (1 = normal). */
    @PluginMethod
    public void fuente(PluginCall call) {
        JSObject r = new JSObject();
        r.put("escala", getContext().getResources().getConfiguration().fontScale);
        call.resolve(r);
    }

    /** Vibración corta al tocar: la del sistema (la misma de los botones de Android), así respeta si el usuario
     *  apagó la vibración al tocar en el teléfono. La del WebView (navigator.vibrate) en muchos celulares no se siente. */
    @PluginMethod
    public void vibrar(PluginCall call) {
        final int ms = call.getInt("ms", 12);
        try {
            getActivity().runOnUiThread(() -> {
                try {
                    View v = getBridge().getWebView();
                    int c = ms <= 10 ? HapticFeedbackConstants.CLOCK_TICK
                        : ms <= 15 ? (Build.VERSION.SDK_INT >= 23 ? HapticFeedbackConstants.CONTEXT_CLICK : HapticFeedbackConstants.VIRTUAL_KEY)
                        : (Build.VERSION.SDK_INT >= 30 ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.LONG_PRESS);
                    if (v != null) v.performHapticFeedback(c);
                } catch (Exception e) { }
            });
        } catch (Exception e) { }
        call.resolve();
    }

    @PluginMethod
    public void wifi(PluginCall call) {
        /* ¿el celular está conectado a un Wi-Fi (o a una red por cable)? Para buscar la tele hace falta estar en la misma red */
        JSObject r = new JSObject();
        boolean on = true, conectado = true;
        try {
            WifiManager wm = (WifiManager) getContext().getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) on = wm.isWifiEnabled();
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                boolean hay = false;
                for (android.net.Network n : cm.getAllNetworks()) {
                    android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                    if (nc != null && (nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))) { hay = true; break; }
                }
                conectado = hay;
            }
        } catch (Exception e) { conectado = true; }  // si no se puede saber, se busca igual
        r.put("on", on);
        r.put("conectado", conectado);
        call.resolve(r);
    }

    /** Abre el panel de Wi-Fi de Android (o los ajustes de Wi-Fi en versiones viejas). */
    @PluginMethod
    public void abrirWifi(PluginCall call) {
        try {
            Intent i = new Intent(Build.VERSION.SDK_INT >= 29 ? android.provider.Settings.Panel.ACTION_WIFI : android.provider.Settings.ACTION_WIFI_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) { call.reject(String.valueOf(e)); }
    }

    @PluginMethod
    public void buscar(PluginCall call) {
        final int ms = call.getInt("ms", 3500);
        new Thread(() -> {
            JSArray out = new JSArray();
            WifiManager.MulticastLock lock = null;
            try {
                WifiManager wm = (WifiManager) getContext().getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) { lock = wm.createMulticastLock("miramas"); lock.acquire(); }
                MulticastSocket s = new MulticastSocket();
                s.setSoTimeout(400);
                InetAddress grp = InetAddress.getByName("239.255.255.250");
                String[] sts = { "ssdp:all", "urn:dial-multiscreen-org:service:dial:1", "urn:lge-com:service:webos-second-screen:1", "urn:samsung.com:device:RemoteControlReceiver:1", "roku:ecp" };
                for (String st : sts) {
                    String m = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + st + "\r\n\r\n";
                    byte[] b = m.getBytes("UTF-8");
                    s.send(new DatagramPacket(b, b.length, grp, 1900));
                }
                Set<String> vistos = new HashSet<>();
                long fin = System.currentTimeMillis() + ms;
                byte[] buf = new byte[4096];
                while (System.currentTimeMillis() < fin) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try { s.receive(p); } catch (SocketTimeoutException e) { continue; }
                    String txt = new String(p.getData(), 0, p.getLength(), "UTF-8");
                    String ip = p.getAddress().getHostAddress();
                    String server = cab(txt, "SERVER"), st = cab(txt, "ST");
                    String clave = ip + "|" + server + "|" + st;
                    if (vistos.contains(clave)) continue;
                    vistos.add(clave);
                    JSObject o = new JSObject();
                    o.put("ip", ip);
                    o.put("server", server);
                    o.put("st", st);
                    o.put("location", cab(txt, "LOCATION"));
                    o.put("uu", TeleServicio.uuidDe(cab(txt, "USN")));
                    out.put(o);
                }
                s.close();
            } catch (Exception e) {
                JSObject r = new JSObject();
                r.put("tvs", out);
                r.put("error", String.valueOf(e));
                call.resolve(r);
                return;
            } finally {
                if (lock != null && lock.isHeld()) lock.release();
            }
            JSObject r = new JSObject();
            r.put("tvs", out);
            call.resolve(r);
        }).start();
    }

    private static String cab(String txt, String k) {
        for (String l : txt.split("\r?\n")) {
            int i = l.indexOf(':');
            if (i > 0 && l.substring(0, i).trim().equalsIgnoreCase(k)) return l.substring(i + 1).trim();
        }
        return "";
    }

    @PluginMethod
    public void http(PluginCall call) {
        final String url = call.getString("url", "");
        new Thread(() -> {
            JSObject r = new JSObject();
            try {
                Request.Builder rb = new Request.Builder().url(url);
                String m = call.getString("metodo", "GET");
                String cuerpo = call.getString("cuerpo", null);
                if (!"GET".equals(m)) rb.method(m, okhttp3.RequestBody.create(cuerpo != null ? cuerpo.getBytes("UTF-8") : new byte[0], cuerpo != null ? okhttp3.MediaType.parse("application/json") : null));
                int to = call.getInt("timeout", 0);
                Request pedido = rb.build();
                OkHttpClient base = cliente(pedido);
                OkHttpClient c = to > 0 ? base.newBuilder().callTimeout(to, TimeUnit.MILLISECONDS).readTimeout(to, TimeUnit.MILLISECONDS).build() : base;
                long t0 = System.currentTimeMillis();
                try (Response res = c.newCall(pedido).execute()) {
                    r.put("status", res.code());
                    r.put("body", res.body() != null ? res.body().string() : "");
                    JSObject h = new JSObject();
                    for (String n : res.headers().names()) h.put(n, res.header(n));
                    r.put("headers", h);
                }
                r.put("ms", System.currentTimeMillis() - t0);
            } catch (Exception e) {
                r.put("status", 0);
                r.put("error", String.valueOf(e));
            }
            call.resolve(r);
        }).start();
    }

    /** Modo técnico: ¿hay algo escuchando en ese puerto? */
    @PluginMethod
    public void puerto(PluginCall call) {
        final String ip = call.getString("ip", "");
        final int port = call.getInt("puerto", 0), to = call.getInt("timeout", 1500);
        new Thread(() -> {
            JSObject r = new JSObject();
            long t0 = System.currentTimeMillis();
            try (java.net.Socket so = new java.net.Socket()) {
                so.connect(new java.net.InetSocketAddress(ip, port), to);
                r.put("abierto", true);
            } catch (Exception e) {
                r.put("abierto", false);
                r.put("error", String.valueOf(e));
            }
            r.put("ms", System.currentTimeMillis() - t0);
            call.resolve(r);
        }).start();
    }

    @PluginMethod
    public void abrir(PluginCall call) {
        try {
            final String id = "w" + (++nId);
            Request req = new Request.Builder().url(call.getString("url", "")).build();
            final String host = req.url().host();
            WebSocket ws = cliente(req).newWebSocket(req, new WebSocketListener() {
                @Override public void onOpen(WebSocket w, Response r) {
                    android.content.SharedPreferences pr = TeleServicio.prefs(getContext());
                    if (host.equals(pr.getString("cert", ""))) pr.edit().remove("cert").apply();
                    ev(id, "abierto", "");
                }
                @Override public void onMessage(WebSocket w, String t) { ev(id, "msg", t); }
                @Override public void onClosed(WebSocket w, int c, String m) { socks.remove(id); ev(id, "cerrado", m); }
                @Override public void onFailure(WebSocket w, Throwable t, Response r) {
                    socks.remove(id);
                    if (Huellas.esCambio(t)) TeleServicio.prefs(getContext()).edit().putString("cert", host).apply();
                    ev(id, "error", String.valueOf(t));
                }
            });
            socks.put(id, ws);
            JSObject r = new JSObject();
            r.put("id", id);
            call.resolve(r);
        } catch (Exception e) {
            call.reject(String.valueOf(e));
        }
    }

    private void ev(String id, String tipo, String data) {
        JSObject o = new JSObject();
        o.put("id", id);
        o.put("tipo", tipo);
        o.put("data", data);
        notifyListeners("ws", o);
    }

    @PluginMethod
    public void enviar(PluginCall call) {
        WebSocket ws = socks.get(call.getString("id", ""));
        if (ws == null) { call.reject("cerrado"); return; }
        ws.send(call.getString("data", ""));
        call.resolve();
    }

    @PluginMethod
    public void cerrar(PluginCall call) {
        WebSocket ws = socks.remove(call.getString("id", ""));
        if (ws != null) ws.close(1000, "fin");
        call.resolve();
    }

    @PluginMethod
    public void regParar(PluginCall call) {
        TeleServicio.prefs(getContext()).edit().putBoolean("activo", false).remove("duerme").apply();
        getContext().stopService(new android.content.Intent(getContext(), TeleServicio.class));
        call.resolve();
    }

    /**
     * La lista de teles para el seguimiento (las de tu casa en uso y las de paso). Lo que pasó sin la app (volviste a casa,
     * venció una de paso, se activó una recordada) y la app todavía no leyó manda sobre lo que dice la lista nueva.
     * "lejos" solo viene cuando la persona lo decide (empieza una de paso estando afuera, o toca "Ya volví").
     */
    @PluginMethod
    public void regTeles(PluginCall call) {
        Context c = getContext();
        android.content.SharedPreferences p = TeleServicio.prefs(c);
        try {
            JSONArray L = new JSONArray(call.getString("lista", "[]")), viejo = TeleServicio.lista(c);
            JSONArray ev = new JSONArray(p.getString("eventos", "[]"));
            boolean volvio = false, recordo = false;
            for (int i = 0; i < L.length(); i++) {
                JSONObject t = L.getJSONObject(i);
                String id = t.optString("id");
                /* los identificadores que aprendió el servicio no se pierden si la app no los tiene */
                JSONArray uu = t.optJSONArray("uu");
                for (int k = 0; (uu == null || uu.length() == 0) && k < viejo.length(); k++) {
                    JSONObject v = viejo.optJSONObject(k);
                    if (v != null && id.equals(v.optString("id")) && v.optJSONArray("uu") != null) t.put("uu", v.optJSONArray("uu"));
                }
                for (int k = 0; k < ev.length(); k++) {
                    JSONObject e = ev.optJSONObject(k);
                    if (e == null || !id.equals(e.optString("id"))) continue;
                    String tp = e.optString("tipo");
                    if ("volvi".equals(tp) || "vencio".equals(tp)) t.put("act", 0);
                    else if ("recordada".equals(tp)) { t.put("act", 1).put("hasta", 0); if (!e.optString("ip").isEmpty()) t.put("ip", e.optString("ip")); }
                }
            }
            for (int k = 0; k < ev.length(); k++) {
                JSONObject e = ev.optJSONObject(k);
                if (e == null) continue;
                if ("volvi".equals(e.optString("tipo"))) volvio = true;
                if ("recordada".equals(e.optString("tipo"))) recordo = true;
            }
            android.content.SharedPreferences.Editor ed = p.edit();
            synchronized (TeleServicio.class) { ed.putString("teles", L.toString()); }
            if (call.getData().has("lejos") && !volvio && !recordo) ed.putBoolean("lejos", Boolean.TRUE.equals(call.getBoolean("lejos", false)));
            boolean hay = L.length() > 0;
            if (hay) ed.putBoolean("activo", true);
            ed.apply();
            TeleServicio s = TeleServicio.inst;
            if (s != null) { if (hay) s.despertar(); else c.stopService(new android.content.Intent(c, TeleServicio.class)); }
            else if (hay) androidx.core.content.ContextCompat.startForegroundService(c, new android.content.Intent(c, TeleServicio.class));
            call.resolve();
        } catch (Exception e) { call.reject(String.valueOf(e)); }
    }

    @PluginMethod
    public void regLeer(PluginCall call) {
        android.content.SharedPreferences p = TeleServicio.prefs(getContext());
        JSObject r = new JSObject();
        JSONArray L = TeleServicio.lista(getContext()), vivos = new JSONArray();
        for (int i = 0; i < L.length(); i++) {
            JSONObject t = L.optJSONObject(i);
            if (t == null) continue;
            String k = "t." + t.optString("id") + ".";
            try {
                vivos.put(new JSONObject().put("id", t.optString("id")).put("tipo", t.optString("tipo")).put("ip", t.optString("ip"))
                    .put("act", t.optInt("act", 1)).put("paso", t.optInt("paso")).put("uu", t.optJSONArray("uu") != null ? t.optJSONArray("uu") : new JSONArray())
                    .put("app", p.getString(k + "app", "")).put("desde", p.getLong(k + "desde", 0)).put("visto", p.getLong(k + "visto", 0))
                    .put("rep", p.getLong(k + "rep", 0)).put("repDesde", p.getLong(k + "rep_desde", 0)).put("mdOk", p.getBoolean(k + "md_ok", false) || p.getBoolean(k + "md_ses", false)).put("tit", p.getString(k + "tit", ""))
                    .put("ok", p.getLong(k + "ok", 0)).put("error", p.getString(k + "error", "")).put("ult", p.getString(k + "ult", "")).put("equipo", p.getString(k + "equipo", "")));
            } catch (Exception e) { }
        }
        r.put("activo", p.getBoolean("activo", false));
        r.put("contacto", p.getLong("contacto", 0));
        r.put("sesiones", p.getString("sesiones", "[]"));
        r.put("vivos", vivos.toString());
        r.put("lejos", p.getBoolean("lejos", false));
        r.put("error", p.getString("error", ""));
        r.put("cert", p.getString("cert", ""));
        /* teles que cambiaron de dirección y lo que pasó con las de paso sin la app (se leen una vez) */
        r.put("cambios", p.getString("cambios", "[]"));
        r.put("eventos", p.getString("eventos", "[]"));
        p.edit().remove("cambios").remove("eventos").apply();
        /* fuera de horario el servicio duerme entre revisiones: cuenta como funcionando si la próxima revisión no se atrasó mucho */
        long du = p.getLong("duerme", 0);
        boolean duerme = TeleServicio.inst == null && du > 0 && System.currentTimeMillis() < du + 30 * 60000L;
        r.put("corre", TeleServicio.inst != null || duerme);
        r.put("duerme", duerme);
        TeleServicio si = TeleServicio.inst;
        r.put("vent", si != null && si.ventanaAhora());
        r.put("revision", si != null ? si.proxRevision() : du);
        /* si está dormido hasta la próxima revisión, lo despierta su alarma (esto se lee cada 5 segundos con la pantalla de la tele abierta) */
        if (!duerme) TeleServicio.arrancar(getContext());
        call.resolve(r);
    }

    @PluginMethod
    public void regVentanas(PluginCall call) {
        TeleServicio.prefs(getContext()).edit().putString("ventanas", call.getString("v", "[]")).apply();
        TeleServicio s = TeleServicio.inst;
        if (s != null) s.despertar();
        else TeleServicio.arrancar(getContext());  // estaba dormido hasta la próxima revisión ("Escuchar ahora", horario nuevo)
        call.resolve();
    }

    /* ===== Google TV / Android TV ===== */
    private static volatile GoogleTv.Pareo pareoG;

    /** Identidad propia (clave + certificado) que la tele recuerda al emparejar; se crea una sola vez. */
    private byte[][] identidadG() throws Exception {
        android.content.SharedPreferences p = TeleServicio.prefs(getContext());
        byte[] k = TeleServicio.b64(p.getString("g_key", "")), c = TeleServicio.b64(p.getString("g_cert", ""));
        if (k != null && c != null) return new byte[][] { k, c };
        byte[][] id = GoogleTv.crearIdentidad("Mirá+");
        p.edit().putString("g_key", android.util.Base64.encodeToString(id[0], android.util.Base64.NO_WRAP))
            .putString("g_cert", android.util.Base64.encodeToString(id[1], android.util.Base64.NO_WRAP)).apply();
        return id;
    }

    /** ¿Ya estamos emparejados con esa tele? Se conecta unos segundos y cuenta qué app tiene abierta. */
    @PluginMethod
    public void gtvProbar(PluginCall call) {
        final String ip = call.getString("ip", "");
        final int ms = call.getInt("ms", 7000);
        new Thread(() -> {
            JSObject r = new JSObject();
            if (!local(ip)) { r.put("error", "ip"); call.resolve(r); return; }
            try {
                byte[][] id = identidadG();
                final long fin = System.currentTimeMillis() + ms;
                final String[] app = { "" }, eq = { "" };
                final boolean[] on = { true };
                GoogleTv.escuchar(ip, id[0], id[1], TeleServicio.huellas(getContext()), new GoogleTv.Oyente() {
                    public void app(String pk) { app[0] = pk; }
                    public void encendida(boolean si) { on[0] = si; }
                    public void vivo() { }
                    public boolean seguir() { return app[0].isEmpty() && System.currentTimeMillis() < fin; }
                    public void equipo(String marca, String modelo) { eq[0] = (marca + " " + modelo).trim(); }
                });
                r.put("ok", true);
                r.put("app", app[0]);
                r.put("sistema", !app[0].isEmpty() && GoogleTv.esSistema(app[0]));
                r.put("equipo", eq[0]);
                r.put("encendida", on[0]);
            } catch (GoogleTv.NoEmparejada e) {
                r.put("error", "emparejar");
            } catch (Exception e) {
                r.put("error", String.valueOf(e));
            }
            call.resolve(r);
        }).start();
    }

    /** Empieza a emparejar: la tele muestra un código de 6 caracteres. */
    @PluginMethod
    public void gtvPareo(PluginCall call) {
        final String ip = call.getString("ip", "");
        new Thread(() -> {
            JSObject r = new JSObject();
            if (!local(ip)) { r.put("error", "ip"); call.resolve(r); return; }
            try {
                GoogleTv.Pareo viejo = pareoG;
                if (viejo != null) viejo.cerrar();
                byte[][] id = identidadG();
                /* emparejar de nuevo lo confirma el código que muestra la tele: se olvida el certificado anterior y se guarda el que muestre ahora */
                Huellas.olvidar(TeleServicio.huellas(getContext()), ip);
                pareoG = GoogleTv.empezarPareo(ip, id[0], id[1], "Mirá+", TeleServicio.huellas(getContext()));
                r.put("ok", true);
                r.put("tele", pareoG.nombreTele);
            } catch (Exception e) {
                r.put("error", String.valueOf(e));
            }
            call.resolve(r);
        }).start();
    }

    /** Termina el emparejamiento con el código que muestra la tele. */
    @PluginMethod
    public void gtvCodigo(PluginCall call) {
        final String cod = call.getString("codigo", "");
        new Thread(() -> {
            JSObject r = new JSObject();
            GoogleTv.Pareo p = pareoG;
            if (p == null) { r.put("error", "sin-pareo"); call.resolve(r); return; }
            try {
                if (GoogleTv.secreto(cod, p.yo, p.tele) == null) { r.put("error", "codigo"); call.resolve(r); return; }
                pareoG = null;
                r.put("ok", p.terminar(cod));
            } catch (Exception e) {
                r.put("error", String.valueOf(e));
            }
            call.resolve(r);
        }).start();
    }

    @PluginMethod
    public void gtvCancelar(PluginCall call) {
        GoogleTv.Pareo p = pareoG;
        pareoG = null;
        if (p != null) p.cerrar();
        call.resolve();
    }

    /* Android 17 en adelante: para buscar y hablar con las teles hace falta el permiso de "dispositivos en la red local" */
    private static final String PERM_RED = "android.permission.ACCESS_LOCAL_NETWORK";

    private boolean redOk() {
        if (android.os.Build.VERSION.SDK_INT < 37) return true;
        if (getContext().getApplicationInfo().targetSdkVersion < 37) return true;
        return androidx.core.content.ContextCompat.checkSelfPermission(getContext(), PERM_RED) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** {ok} si ya se puede usar la red local; si no, pide el permiso y devuelve {pedido}. */
    @PluginMethod
    public void redLocal(PluginCall call) {
        JSObject r = new JSObject();
        if (redOk()) { r.put("ok", true); call.resolve(r); return; }
        if (call.getBoolean("pedir", true) && getActivity() != null) {
            androidx.core.app.ActivityCompat.requestPermissions(getActivity(), new String[] { PERM_RED }, 4711);
            r.put("pedido", true);
        }
        r.put("ok", false);
        call.resolve(r);
    }

    /** Lista de series de "Vuelven" para revisar novedades a diario sin abrir la app. */
    @PluginMethod
    public void novDatos(PluginCall call) {
        Novedades.prefs(getContext()).edit().putBoolean("on", call.getBoolean("on", true)).apply();
        Novedades.datos(getContext(), call.getString("series", "[]"));
        call.resolve();
    }

    /** Datos para los widgets de estrenos: tu lista, tus plataformas, nombres, fondo y los estrenos ya cargados. */
    @PluginMethod
    public void widDatos(PluginCall call) {
        EstrenosJob.datos(getContext(), call.getString("datos", "{}"));
        call.resolve();
    }

    /** Series que se sumaron a Vuelven con el + del widget (se leen una vez). */
    @PluginMethod
    public void widPendientes(PluginCall call) {
        android.content.SharedPreferences p = Estrenos.prefs(getContext());
        JSObject r = new JSObject();
        r.put("L", p.getString("agregar", "[]"));
        p.edit().remove("agregar").apply();
        call.resolve(r);
    }

    /** Abre los ajustes de Android de la notificación fija del seguimiento, para poder ocultarla. */
    @PluginMethod
    public void notifAjustes(PluginCall call) {
        Context c = getContext();
        android.content.Intent i;
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            i = new android.content.Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, c.getPackageName())
                .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, "tele_min");
        } else {
            i = new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + c.getPackageName()));
        }
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        try { c.startActivity(i); call.resolve(); }
        catch (Exception e) {
            try { c.startActivity(new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + c.getPackageName())).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); call.resolve(); }
            catch (Exception e2) { call.reject("no se pudo abrir"); }
        }
    }

    /** Sección que pidió abrir una notificación nativa (se lee una sola vez). */
    @PluginMethod
    public void ir(PluginCall call) {
        android.content.SharedPreferences p = getContext().getSharedPreferences("copia", Context.MODE_PRIVATE);
        JSObject r = new JSObject();
        r.put("ir", p.getString("ir", ""));
        p.edit().remove("ir").apply();
        call.resolve(r);
    }

    /** Copia de los datos de la app en SharedPreferences (Android la incluye siempre en su copia de seguridad). */
    @PluginMethod
    public void copiaGuardar(PluginCall call) {
        getContext().getSharedPreferences("copia", Context.MODE_PRIVATE).edit().putString("datos", call.getString("datos", "")).putLong("t", System.currentTimeMillis()).apply();
        call.resolve();
    }

    @PluginMethod
    public void copiaLeer(PluginCall call) {
        android.content.SharedPreferences p = getContext().getSharedPreferences("copia", Context.MODE_PRIVATE);
        JSObject r = new JSObject();
        r.put("datos", p.getString("datos", ""));
        r.put("t", p.getLong("t", 0));
        call.resolve(r);
    }

    /** La app manda la foto de sus datos para poder marcar episodios sin abrirse. */
    @PluginMethod
    public void regDatos(PluginCall call) {
        android.content.SharedPreferences p = TeleServicio.prefs(getContext());
        String d = call.getString("datos", "");
        try {
            // conserva lo que el procesador ya descontó y la app todavía no aplicó
            org.json.JSONObject n = new org.json.JSONObject(d);
            if (!p.getString("resultados", "[]").equals("[]")) { call.reject("hay resultados sin aplicar"); return; }
            p.edit().putString("datos", n.toString()).apply();
            Pregunta.programar(getContext());
        } catch (Exception e) { call.reject(String.valueOf(e)); return; }
        call.resolve();
    }

    /** Devuelve lo que se resolvió sin la app y lo borra. */
    @PluginMethod
    public void regTomar(PluginCall call) {
        android.content.SharedPreferences p = TeleServicio.prefs(getContext());
        Procesador.procesar(getContext());
        JSObject r = new JSObject();
        synchronized (Procesador.class) {
            r.put("res", p.getString("resultados", "[]"));
            p.edit().remove("resultados").apply();
        }
        try { ((android.app.NotificationManager) getContext().getSystemService(Context.NOTIFICATION_SERVICE)).cancel(8); } catch (Exception e) { }
        call.resolve(r);
    }

    @PluginMethod
    public void regBorrar(PluginCall call) {
        TeleServicio.prefs(getContext()).edit().remove("sesiones").apply();
        call.resolve();
    }

    /** La persona confirmó que confía en esa tele (o la sacó de la lista): se olvida el certificado guardado y se vuelve a guardar el próximo. */
    @PluginMethod
    public void huellaBorrar(PluginCall call) {
        String ip = call.getString("ip", "");
        Huellas.olvidar(TeleServicio.huellas(getContext()), ip);
        android.content.SharedPreferences p = TeleServicio.prefs(getContext());
        if (ip.equals(p.getString("cert", ""))) p.edit().remove("cert").apply();
        call.resolve();
    }

    /** "Borrar todo": frena el seguimiento y borra lo que guardó la parte nativa (teles emparejadas y sus certificados, sesiones, copia de seguridad y widgets). */
    @PluginMethod
    public void borrarTodo(PluginCall call) {
        final Context c = getContext();
        try {
            TeleServicio.prefs(c).edit().putBoolean("activo", false).commit();
            c.stopService(new android.content.Intent(c, TeleServicio.class));
        } catch (Exception e) { }
        borrarPrefs(c);
        try { Pregunta.programar(c); } catch (Exception e) { }
        try { ((android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE)).cancelAll(); } catch (Exception e) { }
        /* el servicio puede escribir algo más mientras termina de cerrarse: se vuelve a limpiar lo suyo un momento después */
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try { TeleServicio.prefs(c).edit().clear().commit(); } catch (Exception e) { }
        }, 2000);
        call.resolve();
    }

    private static void borrarPrefs(Context c) {
        for (String n : new String[] { TeleServicio.PREF, "copia", "widget", "novedades" }) {
            try { c.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear().commit(); } catch (Exception e) { }
        }
    }
}
