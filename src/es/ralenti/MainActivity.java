package es.ralenti;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;

import java.util.ArrayList;

import es.ralenti.ui.A;
import es.ralenti.ui.Grip;
import es.ralenti.ui.Layout;
import es.ralenti.ui.MapView;
import es.ralenti.ui.Model;
import es.ralenti.ui.MusicView;
import es.ralenti.ui.RailView;
import es.ralenti.ui.StageView;

public final class MainActivity extends Activity {
    public static final int VOICE = 7, PERMS = 8;

    public RailView rail;
    public MusicView music;
    public MapView map;
    public StageView stage;
    public Grip grip;
    private Root root;
    private int size = Layout.NORMAL;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(null);
        if (App.unsafe()) {
            startActivity(new Intent(this, SafeActivity.class));
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Controller k = App.ctl();
        rail = new RailView(this, k);
        music = new MusicView(this, k);
        map = new MapView(this, k, k.tiles());
        stage = new StageView(this, k);
        size = k.split();
        root = new Root(this);
        setContentView(root);
        k.attach(this);
        CoreService.start(this);
        // Si aguanta un minuto, los fallos anteriores dejan de contar.
        App.ui.postDelayed(new Runnable() { public void run() { App.crash().edit().putInt("n", 0).apply(); } }, 60000);
    }

    /** Foto de lo que se ve, para dejarla puesta mientras otra app pasa por delante. */
    public Bitmap snapshot() {
        if (root == null || root.getWidth() == 0) return null;
        try {
            Bitmap b = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.RGB_565);
            root.draw(new Canvas(b));
            return b;
        } catch (RuntimeException e) { return null; }
        catch (OutOfMemoryError e) { return null; }
    }

    public void arrange() { if (root != null) root.requestLayout(); }

    /** Animaciones al abrir y cambiar de sitio. Sin ellas todo sale al momento. */
    public boolean moves = true;

    /** Entrada corta de un panel, desde un poco más abajo si dy > 0. */
    public void enter(View v, float from, float dy) {
        v.animate().cancel();
        if (!moves || root == null || root.getWidth() == 0) { v.setAlpha(1); v.setTranslationY(0); return; }
        v.setAlpha(from);
        v.setTranslationY(dy * Layout.unit(root.getWidth(), root.getHeight()));
        v.animate().alpha(1).translationY(0).setDuration(190).setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).withLayer().start();
    }

    /** Cambia el reparto entre música y mapa con una transición corta. */
    public void split(int s) {
        size = s;
        if (root != null) root.glide();
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) immersive(); }

    @Override protected void onResume() { super.onResume(); if (map != null) { immersive(); App.ctl().visible(true); } }

    @Override protected void onPause() { super.onPause(); if (map != null) App.ctl().visible(false); }

    @Override protected void onDestroy() { if (map != null) App.ctl().detach(this); super.onDestroy(); }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); if (map != null && !App.ctl().returning) App.ctl().home(); }

    @Override public void onBackPressed() { if (map != null) App.ctl().back(); }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (map != null && level >= TRIM_MEMORY_RUNNING_LOW) App.ctl().tiles().trim();
    }

    @Override public void onRequestPermissionsResult(int q, String[] p, int[] r) { if (map != null) App.ctl().permissions(); }

    @Override protected void onActivityResult(int q, int r, Intent d) {
        if (q == VOICE && r == RESULT_OK && d != null) {
            ArrayList<String> l = d.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (l != null && !l.isEmpty()) App.ctl().spoken(l.get(0));
        }
    }

    /** Coloca las cuatro zonas; se adapta a cualquier resolución. */
    private final class Root extends ViewGroup implements Grip.Mover, Runnable {
        /** Ancho de la música mientras se arrastra o se anima; -1 cuando toca el predefinido. */
        private float mus = -1;
        private float start, from;
        private long t0;

        Root(Context c) {
            super(c);
            grip = new Grip(c, App.ctl(), this);
            addView(rail);
            addView(music);
            addView(map);
            addView(grip);
            addView(stage);
        }

        private int music(int w, int h, float u) {
            int n = mus >= 0 ? Math.round(mus) : Layout.music(w, h, u, size);
            // Ajustes, apps y teclado necesitan sitio: mientras están abiertos, la música no pasa del tamaño normal.
            return App.ctl().model().stage == Model.MAP ? n : Math.min(n, Layout.music(w, h, u, Layout.NORMAL));
        }

        private int music() { return music(getWidth(), getHeight(), Layout.unit(getWidth(), getHeight())); }

        @Override public void drag(float d) {
            int w = getWidth(), h = getHeight();
            float u = Layout.unit(w, h);
            if (mus < 0 || t0 != 0) { start = music(); t0 = 0; removeCallbacks(this); }
            mus = Math.max(Layout.music(w, h, u, 0), Math.min(Layout.music(w, h, u, Layout.SIZES - 1), start + d));
            requestLayout();
        }

        @Override public void drop(boolean moved) {
            int w = getWidth(), h = getHeight();
            App.ctl().act(A.SPLIT, moved ? Layout.nearest(w, h, Layout.unit(w, h), music()) : (size + 1) % Layout.SIZES);
        }

        void glide() {
            if (getWidth() == 0) return;
            if (!moves) { removeCallbacks(this); mus = -1; t0 = 0; requestLayout(); map.resized(); return; }
            from = mus >= 0 ? mus : getHeight() > getWidth() ? music.getHeight() : music.getWidth();
            mus = from;
            t0 = SystemClock.uptimeMillis();
            removeCallbacks(this);
            run();
        }

        @Override public void run() {
            float t = Math.min(1f, (SystemClock.uptimeMillis() - t0) / 200f), k = 1 - (1 - t) * (1 - t) * (1 - t);
            int w = getWidth(), h = getHeight();
            mus = from + (Layout.music(w, h, Layout.unit(w, h), size) - from) * k;
            if (t >= 1) { mus = -1; t0 = 0; map.resized(); } else postDelayed(this, 16);
            requestLayout();
        }

        @Override protected void onMeasure(int a, int b) {
            int w = MeasureSpec.getSize(a), h = MeasureSpec.getSize(b);
            float u = Layout.unit(w, h);
            rail.u = music.u = map.u = stage.u = grip.u = u;
            int[] l = Layout.of(w, h, u, music(w, h, u), App.ctl().model().swap);
            size(rail, l[2], l[3]);
            size(music, l[6], l[7]);
            size(map, l[10], l[11]);
            size(stage, l[10], l[11]);
            size(grip, Math.round((h > w ? 150 : 44) * u), Math.round((h > w ? 44 : 150) * u));
            setMeasuredDimension(w, h);
        }

        private void size(View v, int w, int h) {
            v.measure(MeasureSpec.makeMeasureSpec(Math.max(0, w), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.max(0, h), MeasureSpec.EXACTLY));
        }

        @Override protected void onLayout(boolean ch, int a, int b, int c, int d) {
            int w = c - a, h = d - b;
            float u = Layout.unit(w, h);
            int[] l = Layout.of(w, h, u, music(w, h, u), App.ctl().model().swap);
            rail.layout(l[0], l[1], l[0] + l[2], l[1] + l[3]);
            music.layout(l[4], l[5], l[4] + l[6], l[5] + l[7]);
            map.layout(l[8], l[9], l[8] + l[10], l[9] + l[11]);
            stage.layout(l[8], l[9], l[8] + l[10], l[9] + l[11]);
            int gw = grip.getMeasuredWidth(), gh = grip.getMeasuredHeight();
            int gx = h > w ? (w - gw) / 2 : Math.max(l[4], l[8]) - gw / 2, gy = h > w ? l[5] - gh / 2 : (h - gh) / 2;
            grip.layout(gx, gy, gx + gw, gy + gh);
        }
    }
}
