package ar.miramas.app;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * El hogar visto desde la app: configurarlo, publicar lo mío, leer lo de los demás, sincronizar ahora,
 * salir, y escanear el QR para sumarse (con el lector de Google, que no pide permiso de cámara).
 */
@CapacitorPlugin(name = "Hogar")
public class HogarPlugin extends Plugin {

    private HogarRed red() { return HogarRed.get(getContext()); }

    @Override
    public void load() {
        red().oyente = () -> notifyListeners("cambio", new JSObject());
        red().primerPlano(true);
    }

    @Override
    protected void handleOnResume() { red().primerPlano(true); }

    @Override
    protected void handleOnPause() { red().primerPlano(false); }

    @PluginMethod
    public void config(PluginCall call) {
        try {
            red().n.config(call.getString("hogar"), call.getString("clave"), call.getString("yo"), call.getString("nombre", ""));
            red().revisar();
            call.resolve();
        } catch (Exception e) { call.reject("No pude configurar el hogar"); }
    }

    @PluginMethod
    public void publicar(PluginCall call) {
        Double v = call.getDouble("v");
        long q = red().n.publicar(v == null ? System.currentTimeMillis() : v.longValue(), call.getString("nombre", ""), call.getString("datos", ""));
        JSObject r = new JSObject();
        r.put("ok", q > 0);
        r.put("v", (double) q);
        call.resolve(r);
    }

    @PluginMethod
    public void leer(PluginCall call) {
        HogarNucleo n = red().n;
        JSArray L = new JSArray();
        for (HogarNucleo.Miembro x : n.miembros()) {
            JSObject o = new JSObject();
            o.put("mid", x.mid);
            o.put("v", (double) x.v);
            o.put("nombre", x.nombre);
            o.put("baja", x.baja);
            o.put("visto", (double) x.visto);
            o.put("datos", x.datos);
            L.put(o);
        }
        JSObject r = new JSObject();
        r.put("miembros", L);
        r.put("fuera", n.fuera());
        r.put("yo", n.yo());
        call.resolve(r);
    }

    /** La app avisa si está a la vista (además de onResume/onPause, por las dudas). */
    @PluginMethod
    public void activo(PluginCall call) {
        red().primerPlano(call.getBoolean("on", true));
        call.resolve();
    }

    /** "Sincronizar ahora": unos segundos avisando seguido; devuelve con quiénes hablé. */
    @PluginMethod
    public void sincronizar(final PluginCall call) {
        final int ms = Math.max(2000, Math.min(20000, call.getInt("ms", 8000)));
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            HogarRed r = red();
            r.forzar(ms);
            try { Thread.sleep(ms); } catch (InterruptedException e) { }
            JSArray L = new JSArray();
            for (HogarNucleo.Miembro x : r.n.miembros()) if (!x.mid.equals(r.n.yo()) && x.visto >= t0) L.put(x.mid);
            JSObject o = new JSObject();
            o.put("vistos", L);
            call.resolve(o);
        }, "hogar-ahora").start();
    }

    /** Sacar a alguien del hogar: su baja pasa de celular en celular. */
    @PluginMethod
    public void baja(PluginCall call) {
        String mid = call.getString("mid", "");
        if (!mid.isEmpty() && !mid.equals(red().n.yo())) { red().n.baja(mid, System.currentTimeMillis()); red().forzar(6000); }
        call.resolve();
    }

    /** Me voy: aviso mi baja unos segundos (si hay alguien en el Wi-Fi se entera) y borro todo. */
    @PluginMethod
    public void salir(final PluginCall call) {
        final boolean avisar = call.getBoolean("avisar", true);
        new Thread(() -> {
            HogarRed r = red();
            String yo = r.n.yo();
            if (avisar && r.n.listo() && !yo.isEmpty()) {
                r.n.baja(yo, System.currentTimeMillis());
                r.forzar(4000);
                try { Thread.sleep(4000); } catch (InterruptedException e) { }
            }
            r.n.salir();
            r.revisar();
            call.resolve();
        }, "hogar-salir").start();
    }

    /** Lector de QR de Google Play: no pide permiso de cámara. */
    @PluginMethod
    public void escanear(final PluginCall call) {
        if (getActivity() == null) { call.reject("sin pantalla"); return; }
        getActivity().runOnUiThread(() -> {
            try {
                com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions op = new com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                    .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
                    .enableAutoZoom()
                    .build();
                com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(getActivity(), op)
                    .startScan()
                    .addOnSuccessListener(b -> {
                        JSObject r = new JSObject();
                        r.put("texto", b.getRawValue() == null ? "" : b.getRawValue());
                        call.resolve(r);
                    })
                    .addOnCanceledListener(() -> {
                        JSObject r = new JSObject();
                        r.put("cancelado", true);
                        call.resolve(r);
                    })
                    .addOnFailureListener(e -> call.reject(String.valueOf(e.getMessage())));
            } catch (Throwable e) { call.reject(String.valueOf(e)); }
        });
    }
}
