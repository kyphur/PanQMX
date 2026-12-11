package org.ham.qmxpan;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The QSO log, in ADIF (the format WSJT-X, Log4OM, N1MM, QRZ and LoTW's TQSL import).
 * The master copy lives in the app's private storage; after every QSO the whole log is
 * copied to Download/PanQMX/PanQMX_log.adi, where a file manager or a PC (USB) can see it.
 */
final class AdifLog {
    private static final String TAG = "QMXPAN";
    static final String FOLDER = Environment.DIRECTORY_DOWNLOADS + "/PanQMX";
    static final String NAME = "PanQMX_log.adi";
    private static final String HEADER = "PanQMX QSO log\n<ADIF_VER:5>3.1.4 <PROGRAMID:6>PanQMX <EOH>\n";

    private final Context ctx;
    private final SharedPreferences prefs;
    private final File master;
    private int count;

    AdifLog(Context ctx, SharedPreferences prefs) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = prefs;
        this.master = new File(this.ctx.getFilesDir(), NAME);
        try {
            if (master.exists()) {
                String all = new String(Files.readAllBytes(master.toPath()), StandardCharsets.UTF_8);
                for (int i = all.indexOf("<EOR>"); i >= 0; i = all.indexOf("<EOR>", i + 5)) count++;
            }
        } catch (IOException e) {
            Log.w(TAG, "log read failed", e);
        }
    }

    /** Number of QSOs in the log. */
    int count() {
        return count;
    }

    /** Where to find the copy, for the screen. */
    static String where() {
        return "Download/PanQMX/" + NAME;
    }

    /** One finished QSO. */
    static final class Qso {
        String call, grid = "", rstSent = "", rstRcvd = "", myCall, myGrid;
        long freqHz, onMs, offMs;
        boolean ft4;
    }

    /** Adds a QSO; returns false if it could not be saved. */
    synchronized boolean add(Qso q) {
        StringBuilder r = new StringBuilder();
        f(r, "CALL", q.call);
        f(r, "GRIDSQUARE", q.grid);
        if (q.ft4) {
            f(r, "MODE", "MFSK");
            f(r, "SUBMODE", "FT4");
        } else {
            f(r, "MODE", "FT8");
        }
        f(r, "RST_SENT", q.rstSent);
        f(r, "RST_RCVD", q.rstRcvd);
        f(r, "QSO_DATE", date(q.onMs));
        f(r, "TIME_ON", time(q.onMs));
        f(r, "QSO_DATE_OFF", date(q.offMs));
        f(r, "TIME_OFF", time(q.offMs));
        f(r, "BAND", band(q.freqHz));
        f(r, "FREQ", String.format(Locale.US, "%.6f", q.freqHz / 1e6));
        f(r, "STATION_CALLSIGN", q.myCall);
        f(r, "MY_GRIDSQUARE", q.myGrid);
        r.append("<EOR>\n");
        try {
            boolean fresh = !master.exists() || master.length() == 0;
            try (FileOutputStream os = new FileOutputStream(master, true)) {
                if (fresh) os.write(HEADER.getBytes(StandardCharsets.UTF_8));
                os.write(r.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            Log.w(TAG, "log write failed", e);
            return false;
        }
        count++;
        Log.i(TAG, "logged: " + r.toString().trim());
        copyOut();
        return true;
    }

    /** Copies the whole log to Download/PanQMX (replacing the earlier copy). */
    private void copyOut() {
        ContentResolver cr = ctx.getContentResolver();
        byte[] all;
        try {
            all = Files.readAllBytes(master.toPath());
        } catch (IOException e) {
            return;
        }
        String saved = prefs.getString("adifUri", null);
        if (saved != null) {
            try (OutputStream os = cr.openOutputStream(Uri.parse(saved), "wt")) {
                if (os != null) {
                    os.write(all);
                    return;
                }
            } catch (Exception e) {
                Log.i(TAG, "log copy gone (" + e.getMessage() + "), making a new one");
            }
        }
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, NAME);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) return;
            try (OutputStream os = cr.openOutputStream(uri, "wt")) {
                if (os != null) os.write(all);
            }
            prefs.edit().putString("adifUri", uri.toString()).apply();
        } catch (Exception e) {
            Log.w(TAG, "log copy to Download failed", e);
        }
    }

    private static void f(StringBuilder r, String name, String v) {
        if (v == null || v.isEmpty()) return;
        r.append('<').append(name).append(':').append(v.length()).append('>').append(v).append(' ');
    }

    private static Calendar utc(long ms) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(ms);
        return c;
    }

    private static String date(long ms) {
        Calendar c = utc(ms);
        return String.format(Locale.US, "%04d%02d%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1,
                c.get(Calendar.DAY_OF_MONTH));
    }

    private static String time(long ms) {
        Calendar c = utc(ms);
        return String.format(Locale.US, "%02d%02d%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE),
                c.get(Calendar.SECOND));
    }

    static String band(long hz) {
        double m = hz / 1e6;
        if (m >= 1.8 && m <= 2.0) return "160m";
        if (m >= 3.5 && m <= 4.0) return "80m";
        if (m >= 5.06 && m <= 5.45) return "60m";
        if (m >= 7.0 && m <= 7.3) return "40m";
        if (m >= 10.1 && m <= 10.15) return "30m";
        if (m >= 14.0 && m <= 14.35) return "20m";
        if (m >= 18.068 && m <= 18.168) return "17m";
        if (m >= 21.0 && m <= 21.45) return "15m";
        if (m >= 24.89 && m <= 24.99) return "12m";
        if (m >= 28.0 && m <= 29.7) return "10m";
        if (m >= 50.0 && m <= 54.0) return "6m";
        return "";
    }
}
