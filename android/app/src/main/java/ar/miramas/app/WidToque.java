package ar.miramas.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Recibe los toques de las cartas del mazo (el widget permite una sola acción por lista):
 * "abrir" abre la ficha en la app; "sumar" anota la serie para Vuelven sin abrir la app.
 * Es transparente y se cierra enseguida.
 */
public class WidToque extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent i = getIntent();
        try {
            if (i != null && "sumar".equals(i.getStringExtra("que"))) Estrenos.agregar(getApplicationContext(), i);
            else if (i != null && i.getIntExtra("sid", 0) != 0)
                startActivity(new Intent(this, MainActivity.class).putExtra("ir", "info/t" + i.getIntExtra("sid", 0))
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (Throwable e) { }
        finish();
        overridePendingTransition(0, 0);
    }
}
