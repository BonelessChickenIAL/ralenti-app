package es.ralenti;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import es.ralenti.car.Apps;

/** Compartir una lista desde Spotify o YouTube Music la deja puesta para el arranque. */
public final class ShareActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String t = getIntent() == null ? null : getIntent().getStringExtra(Intent.EXTRA_TEXT);
        String[] r = parse(t == null ? "" : t);
        String msg;
        if (r == null) msg = "No reconozco esa lista. Compártela desde Spotify o YouTube Music.";
        else {
            if (r[0].equals(Apps.YTM)) r[0] = Apps.ytm(this);
            Prefs p = new Prefs(this);
            p.set("link:" + r[0], r[1]);
            p.set("bootPlay", "app:" + r[0]);
            msg = "Hecho: esta música sonará al arrancar";
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        finish();
    }

    /** {paquete, enlace que empieza a sonar solo} o null. */
    static String[] parse(String t) {
        Matcher m = Pattern.compile("open\\.spotify\\.com/(?:intl-[a-z-]+/)?(playlist|album|artist|track|show|episode)/([A-Za-z0-9]+)").matcher(t);
        if (m.find()) return new String[]{Apps.SPOTIFY, "spotify:" + m.group(1) + ":" + m.group(2) + ":play"};
        m = Pattern.compile("https?://(?:spotify\\.link|spotify\\.app\\.link)/\\S+").matcher(t);
        if (m.find()) return new String[]{Apps.SPOTIFY, m.group()};
        if (!t.contains("youtube.com/") && !t.contains("youtu.be/")) return null;
        m = Pattern.compile("[?&]list=([A-Za-z0-9_-]+)").matcher(t);
        String list = m.find() ? m.group(1) : null;
        m = Pattern.compile("(?:[?&]v=|youtu\\.be/)([A-Za-z0-9_-]{11})").matcher(t);
        String v = m.find() ? m.group(1) : null;
        if (list == null && v == null) return null;
        return new String[]{Apps.YTM, "https://music.youtube.com/watch?" + (v != null ? "v=" + v : "") + (v != null && list != null ? "&" : "") + (list != null ? "list=" + list : "")};
    }
}
