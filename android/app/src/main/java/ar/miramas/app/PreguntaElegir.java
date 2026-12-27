package ar.miramas.app;

import java.util.List;

/**
 * Qué entra en la pregunta de la noche. Esta clase no usa nada de Android, para poder probarla en la compu.
 */
final class PreguntaElegir {
    private PreguntaElegir() { }

    /** Días desde el 1/1/1970 de una fecha "aaaa-mm-dd" (calendario común). */
    static long diaN(String f) {
        int y = Integer.parseInt(f.substring(0, 4)), m = Integer.parseInt(f.substring(5, 7)), d = Integer.parseInt(f.substring(8, 10));
        if (m <= 2) y -= 1;
        long era = (y >= 0 ? y : y - 399) / 400;
        long yoe = y - era * 400;
        long doy = (153L * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    /** Días entre dos fechas "aaaa-mm-dd" (hasta − desde). Sin fecha o mal escrita: muchos días. */
    static int dias(String desde, String hasta) {
        try { return (int) (diaN(hasta) - diaN(desde)); } catch (Exception e) { return 9999; }
    }

    /**
     * ¿Entra esa serie en la pregunta de hoy? No, si ya marcaste algo de ella hoy, si hace más de una semana
     * que no la ves (Inicio te pregunta si la seguís) o si la tele ya registró esa plataforma hoy.
     */
    static boolean serie(boolean ahora, int eps, String ultMarca, String ultVisto, String hoy, boolean laRegistroLaTele) {
        if (!ahora || eps <= 0) return false;
        if (hoy.equals(ultMarca)) return false;
        String uv = ultVisto == null || ultVisto.isEmpty() ? hoy : ultVisto;
        if (dias(uv, hoy) > 7) return false;
        return !laRegistroLaTele;
    }

    /** "A", "A y B", "A, B y C". */
    static String lista(List<String> L) { return lista(L, " y "); }

    /** Igual, con otra conjunción: en una frase negativa va " ni " ("no registró A, B ni C"). */
    static String lista(List<String> L, String conj) {
        if (L.isEmpty()) return "";
        if (L.size() == 1) return L.get(0);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < L.size() - 1; i++) {
            if (i > 0) b.append(", ");
            b.append(L.get(i));
        }
        return b.append(conj).append(L.get(L.size() - 1)).toString();
    }
}
