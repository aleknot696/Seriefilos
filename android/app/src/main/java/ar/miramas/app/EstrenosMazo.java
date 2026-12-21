package ar.miramas.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;
import java.util.ArrayList;
import java.util.List;

/** Las cartas del widget mediano de estrenos (mazo que se desliza de a una). */
public class EstrenosMazo extends RemoteViewsService {
    @Override
    public RemoteViewsFactory onGetViewFactory(Intent intent) { return new Fabrica(getApplicationContext()); }

    static class Fabrica implements RemoteViewsFactory {
        final Context c;
        List<Estrenos.Item> L = new ArrayList<>();
        Fabrica(Context c) { this.c = c; }

        @Override public void onCreate() { }
        @Override public void onDataSetChanged() { try { L = Estrenos.mazo(c); } catch (Throwable e) { L = new ArrayList<>(); } }
        @Override public void onDestroy() { L.clear(); }
        @Override public int getCount() { return L.size(); }
        @Override public RemoteViews getLoadingView() { return null; }
        @Override public int getViewTypeCount() { return 1; }
        @Override public long getItemId(int i) { return i < L.size() ? L.get(i).sid : i; }
        @Override public boolean hasStableIds() { return true; }

        @Override
        public RemoteViews getViewAt(int i) {
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.wid_carta);
            if (i >= L.size()) return v;
            Estrenos.Item x = L.get(i);
            float dp = c.getResources().getDisplayMetrics().density;
            Bitmap b = Estrenos.poster(c, x.sid, (int) (100 * dp), 9 * dp);
            if (b != null) v.setImageViewBitmap(R.id.k_img, b);
            v.setViewVisibility(R.id.k_tu, x.mio ? View.VISIBLE : View.GONE);
            v.setTextViewText(R.id.k_tu, Estrenos.etiqueta(c, x));
            v.setTextViewText(R.id.k_dia, Estrenos.fecha(x.f));
            v.setTextViewText(R.id.k_n, x.n);
            v.setTextViewText(R.id.k_s, Estrenos.sub(c, x, false));
            v.setTextColor(R.id.k_s, x.paga ? 0xFF4ADE80 : 0xFFA1A1AA);
            v.setTextViewText(R.id.k_f, Estrenos.fecha(x.f) + " · " + Estrenos.enDias(x.f));
            v.setTextViewText(R.id.k_pos, (i + 1) + " de " + L.size());
            v.setViewVisibility(R.id.k_mas, x.mio ? View.GONE : View.VISIBLE);
            v.setOnClickFillInIntent(R.id.carta, new Intent().putExtra("que", "abrir").putExtra("sid", x.sid));
            if (!x.mio) v.setOnClickFillInIntent(R.id.k_mas, new Intent().putExtra("que", "sumar").putExtra("sid", x.sid)
                .putExtra("n", x.n).putExtra("img", x.img).putExtra("svc", x.svc).putExtra("s", x.temp).putExtra("f", x.f));
            return v;
        }
    }
}
