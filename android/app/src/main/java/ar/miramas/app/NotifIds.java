package ar.miramas.app;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/**
 * Identificadores de las notificaciones "¿Viste…?". Android reemplaza una notificación cuando otra usa el mismo
 * identificador, así que cada serie o película tiene el suyo: no se repite entre las de un mismo día y se
 * mantiene de un día al otro. Se guardan en un mapa clave → identificador.
 *
 * Esta clase no usa nada de Android, para poder probarla en la compu.
 */
final class NotifIds {
    static final int SERIES = 7000, N_SERIES = 900, PELIS = 7900, N_PELIS = 90;

    /**
     * El identificador de esa clave dentro de [base, base + n). Si todavía no tenía, toma el primer lugar libre
     * a partir del que le toca por su nombre, y queda anotado en el mapa.
     */
    static int de(JSONObject mapa, String clave, int base, int n) throws Exception {
        int ya = mapa.optInt(clave, -1);
        if (ya >= base && ya < base + n) return ya;
        boolean[] ocupado = new boolean[n];
        Iterator<String> it = mapa.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k.equals(clave)) continue;
            int v = mapa.optInt(k, -1) - base;
            if (v >= 0 && v < n) ocupado[v] = true;
        }
        int i0 = Math.floorMod(clave.hashCode(), n);
        for (int k = 0; k < n; k++) {
            int i = (i0 + k) % n;
            if (!ocupado[i]) { mapa.put(clave, base + i); return base + i; }
        }
        mapa.put(clave, base + i0);  // todos los lugares ocupados (no debería pasar): se comparte uno
        return base + i0;
    }

    /** Saca del mapa lo que ya no existe (así se liberan sus lugares). */
    static void limpiar(JSONObject mapa, Set<String> vigentes) {
        List<String> sacar = new ArrayList<>();
        Iterator<String> it = mapa.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (!vigentes.contains(k)) sacar.add(k);
        }
        for (String k : sacar) mapa.remove(k);
    }
}
