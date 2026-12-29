package ar.miramas.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import java.io.File;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * El hogar en Android: cuándo y cómo buscar a los otros celulares en el Wi-Fi (ver HogarNucleo para lo demás).
 *
 * Con la app abierta escucha todo el tiempo y avisa "acá estoy" cada 4 segundos. Con la app cerrada solo si está
 * prendido el seguimiento de la tele (TeleServicio): una ventana de 5 segundos al empezar cada minuto (por el reloj,
 * igual en todos los celulares), para no gastar batería. Así dos celulares con la app cerrada se encuentran en su
 * próxima ventana, y uno con la app abierta encuentra a los demás en menos de un minuto.
 */
final class HogarRed implements HogarNucleo.Aviso {
    private static HogarRed inst;

    static synchronized HogarRed get(Context c) {
        if (inst == null) inst = new HogarRed(c.getApplicationContext());
        return inst;
    }

    final HogarNucleo n;
    private final Context ctx;
    private boolean primerPlano, servicio;
    private volatile long forzarHasta;
    private Thread hilo;
    private WifiManager.MulticastLock lock;
    volatile Runnable oyente;   // el plugin: avisa a la app que llegó algo

    private HogarRed(Context c) {
        ctx = c;
        n = new HogarNucleo(new File(c.getFilesDir(), "hogar.txt"));
        n.aviso = this;
    }

    @Override public void cambio(boolean fuera) {
        Runnable r = oyente;
        if (r != null) { try { r.run(); } catch (Exception e) { } }
    }

    synchronized void primerPlano(boolean on) { primerPlano = on; revisar(); }
    synchronized void servicio(boolean on) { servicio = on; revisar(); }

    /** "Sincronizar ahora": unos segundos avisando seguido. */
    synchronized void forzar(long ms) { forzarHasta = System.currentTimeMillis() + ms; revisar(); }

    /** Arranca o para el hilo según haga falta (hogar configurado y la app abierta, el seguimiento o un "sincronizar ahora"). */
    synchronized void revisar() {
        boolean debe = n.listo() && (primerPlano || servicio || forzarHasta > System.currentTimeMillis());
        if (debe && hilo == null) {
            hilo = new Thread(this::bucle, "hogar");
            hilo.setDaemon(true);
            hilo.start();
        } else if (!debe && hilo != null) {
            hilo.interrupt();
            hilo = null;
        }
    }

    private synchronized boolean sigo() {
        boolean debe = n.listo() && (primerPlano || servicio || forzarHasta > System.currentTimeMillis());
        if (!debe) hilo = null;
        return debe && hilo == Thread.currentThread();
    }

    private synchronized boolean continuo() { return primerPlano || forzarHasta > System.currentTimeMillis(); }

    private void bucle() {
        DatagramSocket ds = null;
        try {
            n.abrir();
            ds = new DatagramSocket(null);
            ds.setReuseAddress(true);
            ds.setBroadcast(true);
            ds.bind(new InetSocketAddress(HogarNucleo.PUERTO));
            ds.setSoTimeout(1000);
            long proxBaliza = 0, ventanaHasta = 0;
            boolean primera = true;
            byte[] buf = new byte[512];
            while (sigo()) {
                n.abrir();   // si otro hilo lo cerró justo al irse, lo vuelvo a abrir
                long now = System.currentTimeMillis();
                boolean cont = continuo();
                if (!cont && now >= ventanaHasta) {
                    soltarLock();
                    long vh = HogarNucleo.ventana(now, primera);
                    primera = false;
                    if (vh > now) { ventanaHasta = vh; proxBaliza = 0; continue; }
                    Thread.sleep(Math.min(1000, Math.max(50, HogarNucleo.proximaVentana(now) - now)));
                    continue;
                }
                if (!enWifi()) { soltarLock(); Thread.sleep(1000); continue; }
                tomarLock();
                if (now >= proxBaliza) {
                    String b = n.baliza();
                    if (b != null) enviar(ds, b.getBytes(StandardCharsets.UTF_8));
                    proxBaliza = now + (forzarHasta > now ? 1500 : cont ? 4000 : 2500);
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    ds.receive(p);
                    n.oirBaliza(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8), p.getAddress().getHostAddress());
                } catch (SocketTimeoutException e) { }
            }
        } catch (InterruptedException e) {
        } catch (Exception e) {
            try { Thread.sleep(5000); } catch (InterruptedException x) { }
        } finally {
            if (ds != null) ds.close();
            soltarLock();
            synchronized (this) {
                if (hilo == Thread.currentThread()) hilo = null;
                if (hilo == null) {
                    if (!primerPlano && !servicio && forzarHasta <= System.currentTimeMillis()) n.cerrar();
                    else if (n.listo()) revisar();   // se cortó por un error: vuelve a arrancar
                }
            }
        }
    }

    /** "Acá estoy" a toda la red de casa (a la dirección de difusión del Wi-Fi y a la general). */
    private void enviar(DatagramSocket ds, byte[] b) {
        List<InetAddress> L = new ArrayList<>();
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) for (Network nw : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(nw);
                if (nc == null || !(nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue;
                LinkProperties lp = cm.getLinkProperties(nw);
                if (lp == null) continue;
                for (LinkAddress la : lp.getLinkAddresses()) {
                    InetAddress a = la.getAddress();
                    if (!(a instanceof Inet4Address)) continue;
                    byte[] ip = a.getAddress();
                    int pre = la.getPrefixLength(), v = (ip[0] & 0xff) << 24 | (ip[1] & 0xff) << 16 | (ip[2] & 0xff) << 8 | (ip[3] & 0xff);
                    int mask = pre <= 0 ? 0 : -1 << (32 - pre), bc = v | ~mask;
                    L.add(InetAddress.getByAddress(new byte[] { (byte) (bc >> 24), (byte) (bc >> 16), (byte) (bc >> 8), (byte) bc }));
                }
            }
        } catch (Exception e) { }
        try { L.add(InetAddress.getByName("255.255.255.255")); } catch (Exception e) { }
        for (InetAddress a : L) {
            try { ds.send(new DatagramPacket(b, b.length, a, HogarNucleo.PUERTO)); } catch (Exception e) { }
        }
    }

    private boolean enWifi() {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            for (Network nw : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(nw);
                if (nc != null && (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return true;
            }
            return false;
        } catch (Exception e) { return true; }
    }

    /* algunos celulares descartan los avisos a toda la red si nadie los pidió: el "permiso" se toma solo mientras se escucha */
    private synchronized void tomarLock() {
        try {
            if (lock == null) {
                WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
                if (wm == null) return;
                lock = wm.createMulticastLock("miramas:hogar");
                lock.setReferenceCounted(false);
            }
            if (!lock.isHeld()) lock.acquire();
        } catch (Exception e) { }
    }

    private synchronized void soltarLock() {
        try { if (lock != null && lock.isHeld()) lock.release(); } catch (Exception e) { }
    }
}
