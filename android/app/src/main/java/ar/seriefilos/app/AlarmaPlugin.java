package ar.seriefilos.app;

import android.app.AlarmManager;
import android.content.Context;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Devuelve la hora de la próxima alarma del despertador (no necesita permisos). */
@CapacitorPlugin(name = "Alarma")
public class AlarmaPlugin extends Plugin {
    @PluginMethod
    public void proxima(PluginCall call) {
        JSObject r = new JSObject();
        try {
            AlarmManager am = (AlarmManager) getContext().getSystemService(Context.ALARM_SERVICE);
            AlarmManager.AlarmClockInfo info = am != null ? am.getNextAlarmClock() : null;
            if (info != null) r.put("t", info.getTriggerTime());
        } catch (Exception e) {
            // sin alarma o sin acceso: se usa la hora de respaldo
        }
        call.resolve(r);
    }
}
