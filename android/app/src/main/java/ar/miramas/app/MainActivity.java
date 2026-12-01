package ar.miramas.app;

import android.content.Intent;
import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(AlarmaPlugin.class);
        registerPlugin(TelesPlugin.class);
        super.onCreate(savedInstanceState);
        anotarIr(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        anotarIr(intent);
    }

    /** Una notificación nativa puede pedir abrir una sección (por ejemplo "vuelven"); la app lo lee con TelesPlugin.ir(). */
    private void anotarIr(Intent i) {
        String ir = i != null ? i.getStringExtra("ir") : null;
        if (ir != null) getSharedPreferences("copia", MODE_PRIVATE).edit().putString("ir", ir).apply();
    }
}
