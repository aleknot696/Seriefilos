package ar.miramas.app;

import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import com.getcapacitor.BridgeActivity;
import java.util.ArrayList;

public class MainActivity extends BridgeActivity {
    private static final int VOZ = 77;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(AlarmaPlugin.class);
        registerPlugin(TelesPlugin.class);
        registerPlugin(HogarPlugin.class);
        registerPlugin(WebPlugin.class);
        super.onCreate(savedInstanceState);
        // la app agranda todo parejo según el tamaño de letra del celular (ver zoomAplicar en index.html)
        try { getBridge().getWebView().getSettings().setTextZoom(100); } catch (Exception e) { }
        anotarIr(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        anotarIr(intent);
    }

    /** Una notificación o un widget puede pedir abrir una sección (por ejemplo "vuelven"); la app lo lee con TelesPlugin.ir(). */
    private void anotarIr(Intent i) {
        String ir = i != null ? i.getStringExtra("ir") : null;
        if (ir == null) return;
        i.removeExtra("ir");
        int nid = i.getIntExtra("nid", 0);
        if (nid != 0) { try { ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(nid); } catch (Exception e) { } }
        if ("voz".equals(ir)) {
            // el micrófono del widget: dictado de Android y después se busca lo que dijo
            try {
                Intent r = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-AR")
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "¿Qué serie buscás?");
                startActivityForResult(r, VOZ);
                return;
            } catch (Exception e) {
                ir = "buscar";
            }
        }
        guardarIr(ir);
    }

    private void guardarIr(String ir) {
        getSharedPreferences("copia", MODE_PRIVATE).edit().putString("ir", ir).apply();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != VOZ) return;
        String t = "";
        if (resultCode == RESULT_OK && data != null) {
            ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (r != null && !r.isEmpty() && r.get(0) != null) t = r.get(0).trim();
        }
        guardarIr(t.isEmpty() ? "buscar" : "buscar:" + t);
    }
}
