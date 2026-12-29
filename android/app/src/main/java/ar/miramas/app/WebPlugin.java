package ar.miramas.app;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.util.List;

/**
 * Abre la página de una plataforma en el navegador del celular y no en la app de la plataforma.
 * Si la app está instalada, Android le pasa el link a ella, y ahí muchas veces no se puede ver la
 * fecha de cobro ni darse de baja (o, como la de Apple TV, te manda a Google Play). Además, si te
 * suscribís desde la app, el cobro lo puede hacer Google Play y después la baja no está en la web.
 */
@CapacitorPlugin(name = "Web")
public class WebPlugin extends Plugin {
    @PluginMethod
    public void abrir(PluginCall call) {
        String url = call.getString("url");
        if (url == null || !url.startsWith("https://")) { call.reject("url"); return; }
        try {
            String nav = navegador(getContext().getPackageManager());
            if (nav == null) { call.reject("sin navegador"); return; }
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setPackage(nav);
            getContext().startActivity(i);
            JSObject r = new JSObject();
            r.put("nav", nav);
            call.resolve(r);
        } catch (Exception e) {
            call.reject("no se pudo abrir");
        }
    }

    /** El navegador predeterminado; si no hay uno elegido, Chrome o el primero que haya. */
    static String navegador(PackageManager pm) {
        Intent prueba = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            ResolveInfo def = pm.resolveActivity(prueba, PackageManager.MATCH_DEFAULT_ONLY);
            if (def != null && def.activityInfo != null) {
                String p = def.activityInfo.packageName, n = def.activityInfo.name;
                // sin navegador elegido, Android devuelve el selector ("android" o un ResolverActivity del fabricante)
                if (p != null && !"android".equals(p) && (n == null || !n.contains("Resolver"))) return p;
            }
        } catch (Exception e) { }
        String primero = null;
        try {
            List<ResolveInfo> todos = pm.queryIntentActivities(prueba, PackageManager.MATCH_ALL);
            for (ResolveInfo ri : todos) {
                if (ri.activityInfo == null) continue;
                String p = ri.activityInfo.packageName;
                if ("com.android.chrome".equals(p)) return p;
                if (primero == null) primero = p;
            }
        } catch (Exception e) { }
        return primero;
    }
}
