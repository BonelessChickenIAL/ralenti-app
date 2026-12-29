package es.ralenti.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.view.MotionEvent;

/** Tirador entre la música y el mapa: se arrastra, o se toca para pasar al tamaño siguiente. */
public final class Grip extends Pane {
    public interface Mover {
        /** Dedo en marcha: cuánto se ha movido, en píxeles, desde que se apoyó. */
        void drag(float d);
        void drop(boolean moved);
    }

    private final Mover mover;
    private float x0, y0;
    private boolean moved;

    public Grip(Context c, Host h, Mover m) { super(c, h); mover = m; }

    @Override protected void paint(Canvas c) {
        boolean tallScreen = w > h, on = pressed != 0;
        float a = on ? 7 : 5, b = on ? 72 : 56;
        // La raya queda del lado de la música, que siempre es oscuro.
        if (tallScreen) box(c, w / 2 - b / 2, h / 2 + 7 - a / 2, b, a, a / 2, on ? 0xFFFFFFFF : 0x8CFFFFFF);
        else box(c, w / 2 + (host.model().swap ? 7 : -7) - a / 2, h / 2 - b / 2, a, b, a / 2, on ? 0xFFFFFFFF : 0x8CFFFFFF);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        // El tirador se mueve con el dedo: hay que medir respecto a la pantalla, no respecto a él.
        boolean tallScreen = getWidth() > getHeight();
        float x = e.getX() + getLeft(), y = e.getY() + getTop(), d = tallScreen ? y0 - y : host.model().swap ? x0 - x : x - x0;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                x0 = x;
                y0 = y;
                moved = false;
                pressed = 1;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!moved && Math.abs(d) < 10 * u) return true;
                moved = true;
                mover.drag(d);
                break;
            case MotionEvent.ACTION_UP:
                pressed = 0;
                mover.drop(moved);
                break;
            case MotionEvent.ACTION_CANCEL:
                pressed = 0;
                if (moved) mover.drop(true);
                break;
            default:
                return true;
        }
        invalidate();
        return true;
    }
}
