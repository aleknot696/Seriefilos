package ar.seriefilos.app;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(AlarmaPlugin.class);
        registerPlugin(TelesPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
