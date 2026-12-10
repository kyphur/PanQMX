package org.ham.qmxpan;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Downloads spots once a minute from DXSummit (DX cluster), POTA and WWFF.
 * Read-only: nothing is ever posted.
 */
final class SpotFetcher {
    private static final String TAG = "QMXPAN";
    private static final String DXSUMMIT = "https://www.dxsummit.fi/api/v1/spots?limit=300";
    private static final String POTA = "https://api.pota.app/spot/activator";
    private static final String WWFF = "https://spots.wwff.co/static/spots.json";
    private static final long MAX_AGE_MS = 30 * 60_000L;

    static final String SRC_DX = "DX", SRC_POTA = "POTA", SRC_WWFF = "WWFF";

    static final class Spot {
        final String call, source, mode, ref, info;
        final long hz, timeMs;

        Spot(String call, String source, long hz, String mode, String ref, String info, long timeMs) {
            this.call = call;
            this.source = source;
            this.hz = hz;
            this.mode = mode;
            this.ref = ref;
            this.info = info;
            this.timeMs = timeMs;
        }
    }

    private final Settings set;
    private volatile List<Spot> spots = Collections.emptyList();
    private volatile boolean running;
    private Thread thread;
    volatile String status = "";

    SpotFetcher(Settings set) {
        this.set = set;
    }

    List<Spot> spots() {
        return spots;
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "spots");
        thread.start();
    }

    void stop() {
        running = false;
        Thread t = thread;
        if (t != null) t.interrupt();
        thread = null;
    }

    private void loop() {
        while (running) {
            if (set.showDx || set.showPota || set.showWwff) {
                List<Spot> all = new ArrayList<>();
                int errors = 0;
                if (set.showPota) errors += fetch(SRC_POTA, all);
                if (set.showWwff) errors += fetch(SRC_WWFF, all);
                if (set.showDx) errors += fetch(SRC_DX, all);
                spots = dedupe(all);
                status = errors == 0 ? all.size() + " spots" : "spot download problem";
                Log.i(TAG, "spots: " + spots.size() + (errors > 0 ? " (" + errors + " source errors)" : ""));
            } else {
                spots = Collections.emptyList();
            }
            for (int i = 0; i < 60 && running; i++) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    /** One spot per call per kHz; parks (POTA/WWFF) win over plain cluster spots, newer wins otherwise. */
    private static List<Spot> dedupe(List<Spot> all) {
        Map<String, Spot> best = new HashMap<>();
        for (Spot s : all) {
            String key = s.call + "@" + s.hz / 1000;
            Spot old = best.get(key);
            if (old == null || rank(s) > rank(old) || (rank(s) == rank(old) && s.timeMs > old.timeMs)) {
                best.put(key, s);
            }
        }
        return new ArrayList<>(best.values());
    }

    private static int rank(Spot s) {
        return SRC_DX.equals(s.source) ? 0 : 1;
    }

    private int fetch(String source, List<Spot> out) {
        try {
            long now = System.currentTimeMillis();
            switch (source) {
                case SRC_DX: {
                    JSONArray a = new JSONArray(get(DXSUMMIT));
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject o = a.getJSONObject(i);
                        long t = utc(o.optString("time"));
                        if (now - t > MAX_AGE_MS) continue;
                        add(out, o.optString("dx_call"), SRC_DX, o.optDouble("frequency", 0), "",
                                "", o.optString("info"), t);
                    }
                    break;
                }
                case SRC_POTA: {
                    JSONArray a = new JSONArray(get(POTA));
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject o = a.getJSONObject(i);
                        String c = o.optString("comments");
                        if (isQrt(c)) continue;
                        add(out, o.optString("activator"), SRC_POTA, parseDouble(o.optString("frequency")),
                                o.optString("mode"), o.optString("reference"), c, utc(o.optString("spotTime")));
                    }
                    break;
                }
                default: {
                    JSONArray a = new JSONArray(get(WWFF));
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject o = a.getJSONObject(i);
                        long t = o.optLong("spot_time", 0) * 1000;
                        String c = o.optString("remarks");
                        if (now - t > MAX_AGE_MS || isQrt(c)) continue;
                        add(out, o.optString("activator"), SRC_WWFF, o.optDouble("frequency_khz", 0),
                                o.optString("mode"), o.optString("reference"), c, t);
                    }
                    break;
                }
            }
            return 0;
        } catch (Exception e) {
            Log.w(TAG, source + " spots failed: " + e);
            return 1;
        }
    }

    private static void add(List<Spot> out, String call, String src, double khz, String mode, String ref,
                            String info, long t) {
        if (call == null || call.isEmpty() || khz < 1800 || khz > 54000) return;
        out.add(new Spot(call.toUpperCase(Locale.US).trim(), src, Math.round(khz * 1000), mode, ref, info, t));
    }

    private static boolean isQrt(String s) {
        return s != null && s.toUpperCase(Locale.US).matches(".*\\bQRT\\b.*");
    }

    private static double parseDouble(String s) {
        try {
            return Double.parseDouble(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private static long utc(String iso) {
        try {
            String s = iso.length() > 19 ? iso.substring(0, 19) : iso;
            return LocalDateTime.parse(s).toEpochSecond(ZoneOffset.UTC) * 1000;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setRequestProperty("User-Agent", "QMX-Panadapter-Android");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) b.write(buf, 0, r);
            return b.toString(StandardCharsets.UTF_8.name());
        } finally {
            c.disconnect();
        }
    }
}
