package ar.miramas.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** La alarma (comienzo de una ventana o la revisión de cada 10 minutos fuera de horario) despierta al registro de la tele. */
public class TeleDespertar extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        TeleServicio s = TeleServicio.inst;
        if (s != null) s.alarmaSono(); else TeleServicio.arrancar(c);
        if (i != null && "ar.miramas.app.TELE_GUARDIA".equals(i.getAction())) TeleServicio.guardia(c);
    }
}
