package rs.m11.iptv.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Slike emisija iz EPG-a (polje image, npr. http://10.0.2.2:8080/images/ch1.jpg). Učitavaju se u pozadini i čuvaju
 * u memoriji, pa se redovi vodiča (koji se prave iznova pri svakom osvežavanju) odmah popune.
 */
final class ShowImages {
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Adrese koje se trenutno učitavaju (sa pogledima koji čekaju) i one koje nisu uspele. Samo glavna nit. */
    private static final Map<String, List<Runnable>> PENDING = new HashMap<>();
    private static final Map<String, Long> FAILED = new HashMap<>();
    /** Posle neuspeha (npr. REST privremeno nedostupan) slika se ponovo traži tek posle ovoliko ms. */
    private static final long RETRY_MS = 30_000;

    private ShowImages() {}

    /** ImageView za sliku emisije: odnos 16:9 zadaje pozivalac, uglovi su zaobljeni, podloga dok slika ne stigne. */
    static ImageView view(Context c, float radiusDp) {
        ImageView v = new ImageView(c);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        rounded(v, radiusDp);
        return v;
    }

    /** Zaobljeni uglovi i blaga podloga dok slika ne stigne (i za ImageView iz XML-a). */
    static void rounded(ImageView v, float radiusDp) {
        Context c = v.getContext();
        v.setBackground(Ui.rounded(0x33FFFFFF, Ui.dp(c, radiusDp)));
        final int r = Ui.dp(c, radiusDp);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        v.setClipToOutline(true);
    }

    /** Postavlja sliku sa adrese url; null ili neuspeh sakrivaju pogled (hideIfMissing) ili ostavljaju podlogu. */
    static void load(ImageView v, String url, boolean hideIfMissing) {
        v.setTag(url);
        if (url == null || url.isEmpty()) {
            v.setImageDrawable(null);
            if (hideIfMissing) v.setVisibility(View.GONE);
            return;
        }
        Bitmap cached = CACHE.get(url);
        if (cached != null) {
            v.setImageBitmap(cached);
            v.setVisibility(View.VISIBLE);
            return;
        }
        v.setImageDrawable(null);
        Long failedAt = FAILED.get(url);
        if (failedAt != null && android.os.SystemClock.elapsedRealtime() - failedAt < RETRY_MS) {
            if (hideIfMissing) v.setVisibility(View.GONE);
            return;
        }
        v.setVisibility(View.VISIBLE);
        fetch(url, () -> {
            if (!url.equals(v.getTag())) return; // pogled je u međuvremenu dobio drugu emisiju
            Bitmap b = CACHE.get(url);
            if (b != null) v.setImageBitmap(b);
            else if (hideIfMissing) v.setVisibility(View.GONE);
        });
    }

    private static void fetch(String url, Runnable done) {
        List<Runnable> waiting = PENDING.get(url);
        if (waiting != null) { // već se učitava
            waiting.add(done);
            return;
        }
        waiting = new ArrayList<>();
        waiting.add(done);
        PENDING.put(url, waiting);
        IO.execute(() -> {
            Bitmap b = null;
            try {
                HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
                con.setConnectTimeout(3_000);
                con.setReadTimeout(5_000);
                try (InputStream in = con.getInputStream()) {
                    b = BitmapFactory.decodeStream(in);
                } finally {
                    con.disconnect();
                }
            } catch (Exception ignored) {
                // Slika je ukras: bez nje vodič i dalje radi.
            }
            final Bitmap result = b;
            MAIN.post(() -> {
                if (result != null) {
                    CACHE.put(url, result);
                    FAILED.remove(url);
                } else {
                    FAILED.put(url, android.os.SystemClock.elapsedRealtime());
                }
                List<Runnable> all = PENDING.remove(url);
                if (all != null) for (Runnable r : all) r.run();
            });
        });
    }
}
