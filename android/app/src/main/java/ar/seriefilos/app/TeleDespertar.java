package ar.seriefilos.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** La alarma de comienzo de ventana despierta al registro de la tele. */
public class TeleDespertar extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        TeleServicio s = TeleServicio.inst;
        if (s != null) s.despertar();
    }
}
