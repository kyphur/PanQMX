package org.ham.qmxpan;

import android.util.Log;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * FT8 / FT4 receive decoder (ft8_lib, native code).
 *
 * Makes the same audio WSJT-X would get from the QMX (USB, 0-3 kHz above the
 * dial) straight from the I/Q stream: mix dial+1500 Hz down to 0, low-pass and
 * drop to 12 kHz, then shift back up so it is ordinary audio. Audio is kept
 * with wall-clock times; when a time slot is complete (UTC 15 s for FT8,
 * 7.5 s for FT4) it is handed to the decoder on a background thread.
 *
 * Receive only: nothing here ever transmits.
 */
final class FtxDecoder {
    private static final String TAG = "QMXPAN";
    static final boolean LIB_OK;

    static {
        boolean ok;
        try {
            System.loadLibrary("ftx");
            ok = true;
        } catch (Throwable t) {
            Log.e(TAG, "FT8 decoder library missing", t);
            ok = false;
        }
        LIB_OK = ok;
    }

    private static native String[] decodeNative(float[] audio, boolean ft4);

    private static native byte[] encodeNative(String text, boolean ft4);

    /** Tones for a message, or null. (One native call at a time: the library keeps a callsign table.) */
    static byte[] encode(String text, boolean ft4) {
        if (!LIB_OK) return null;
        synchronized (FtxDecoder.class) {
            return encodeNative(text, ft4);
        }
    }

    /**
     * Told about each decoded slot, on the decoder thread. Each slot is decoded twice: an
     * early pass about half a second before the next slot starts (so a reply can go out
     * in that slot, as in WSJT-X), then the full pass. The full pass reports only
     * messages the early one did not find.
     */
    interface SlotListener {
        void onSlot(long slotMs, boolean ft4, List<Decode> fresh, boolean early);
    }

    volatile SlotListener listener;

    /** True if the dial is on an FT4 frequency (else FT8 is assumed). */
    static boolean isFt4Dial(long dialHz) {
        for (long f : BandPlan.FT4) if (Math.abs(dialHz - f) <= 2000) return true;
        return false;
    }

    static final class Decode {
        final long slotMs;
        final boolean ft4;
        final int snr;
        final float dt;
        final int audioHz;
        final long rfHz;
        final String text;

        Decode(long slotMs, boolean ft4, int snr, float dt, int audioHz, long rfHz, String text) {
            this.slotMs = slotMs;
            this.ft4 = ft4;
            this.snr = snr;
            this.dt = dt;
            this.audioHz = audioHz;
            this.rfHz = rfHz;
            this.text = text;
        }
    }

    // ------------------------------------------------------------------ results (any thread)

    private final ArrayDeque<Decode> decodes = new ArrayDeque<>();
    /** Bumped whenever the list changes. */
    volatile int version;
    /** Short status for the UI, e.g. "FT8 21:34:15  12 decodes". */
    volatile String status = "";
    volatile boolean ft4Now;

    List<Decode> snapshot() {
        synchronized (decodes) {
            return new ArrayList<>(decodes);
        }
    }

    void clear() {
        synchronized (decodes) {
            decodes.clear();
        }
        version++;
    }

    // ------------------------------------------------------------------ DSP (signal thread)

    private static final int FS = SpectrumEngine.FS, RATE = 12000, DEC = FS / RATE;
    private static final float[] H1 = lowPass(48, 2000.0 / FS);    // 48 kHz -> 12 kHz
    private static final float[] H2 = lowPass(181, 1500.0 / RATE); // the 3 kHz audio band
    private final float[] x1r = new float[H1.length], x1i = new float[H1.length];
    private final float[] x2r = new float[H2.length], x2i = new float[H2.length];
    private int p1, p2, decCount;
    private double mc = 1, ms = 0, mwc = 1, mws = 0;   // mixer: dial+1500 -> 0
    private double uc = 1, us = 0;                      // 0 -> +1500 at 12 kHz
    private static final double UWC = Math.cos(2 * Math.PI * 1500.0 / RATE), UWS = Math.sin(2 * Math.PI * 1500.0 / RATE);
    private int mixRel = Integer.MIN_VALUE;

    private static final int RING = RATE * 20;
    private final float[] ring = new float[RING];
    private long written;          // 12 kHz samples written so far
    private double offsetMs;       // wall ms of sample 0
    private boolean offsetInit;
    private long nextSlot;         // ms (UTC) of the slot being collected
    private long dialAtSlot;
    private boolean slotFt4;
    private boolean earlyDone;
    private final java.util.Set<String> earlyTexts = new java.util.HashSet<>();

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ftx-decode");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private volatile boolean busy;

    private static float[] lowPass(int n, double fc) {   // windowed sinc (Blackman), unity gain
        float[] h = new float[n];
        double sum = 0, m = (n - 1) / 2.0;
        for (int i = 0; i < n; i++) {
            double x = i - m;
            double s = x == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * x) / (Math.PI * x);
            double w = 0.42 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1)) + 0.08 * Math.cos(4 * Math.PI * i / (n - 1));
            h[i] = (float) (s * w);
            sum += h[i];
        }
        for (int i = 0; i < n; i++) h[i] /= sum;
        return h;
    }

    // ------------------------------------------------------------------ 3 kHz waterfall rows

    static final int WF_BINS = 512;          // 0 .. 3000 Hz in 5.86 Hz steps
    static final double WF_HZ_PER_BIN = (double) RATE / 2048;
    private final Fft wfFft = new Fft(2048);
    private final float[] wfIn = new float[2048], wfZero = new float[2048], wfPow = new float[2048];
    private final ArrayDeque<byte[]> wfRows = new ArrayDeque<>();
    private double wfFloor = Double.NaN;

    /** New waterfall rows (oldest first) since the last call. */
    void drainWaterfall(List<byte[]> out) {
        synchronized (wfRows) {
            out.addAll(wfRows);
            wfRows.clear();
        }
    }

    private void waterfallRow() {
        for (int k = 0; k < 2048; k++) wfIn[k] = ring[(int) ((written - 2048 + k + RING) % RING)];
        wfFft.powerShifted(wfIn, wfZero, wfPow);
        float[] db = new float[WF_BINS];
        for (int k = 0; k < WF_BINS; k++) db[k] = (float) (10 * Math.log10(wfPow[1024 + k] + 1e-20));
        float[] s = db.clone();
        java.util.Arrays.sort(s);
        double f = s[(int) (WF_BINS * 0.3)];
        wfFloor = Double.isNaN(wfFloor) ? f : wfFloor + (f - wfFloor) * 0.05;
        byte[] row = new byte[WF_BINS];
        for (int k = 0; k < WF_BINS; k++) {
            int v = (int) ((db[k] - (wfFloor - 4)) / 30.0 * 255);
            row[k] = (byte) Math.max(0, Math.min(255, v));
        }
        synchronized (wfRows) {
            wfRows.add(row);
            while (wfRows.size() > 100) wfRows.poll();
        }
    }

    /** Start over (decoder switched on, or audio restarted). */
    void reset() {
        written = 0;
        offsetInit = false;
        nextSlot = 0;
        decCount = 0;
    }

    /** Once per block, before {@link #feed}: dial position relative to the I/Q centre. */
    void setMix(int dialRel) {
        if (dialRel == mixRel) return;
        mixRel = dialRel;
        double w = -2 * Math.PI * (dialRel + 1500.0) / FS;
        mwc = Math.cos(w);
        mws = Math.sin(w);
    }

    /** One 48 kHz I/Q sample. */
    void feed(double i, double q) {
        double r = i * mc - q * ms;
        double m = i * ms + q * mc;
        double nc = mc * mwc - ms * mws;
        ms = mc * mws + ms * mwc;
        mc = nc;
        x1r[p1] = (float) r;
        x1i[p1] = (float) m;
        p1 = (p1 + 1) % H1.length;
        if (++decCount < DEC) return;
        decCount = 0;
        double g = Math.sqrt(mc * mc + ms * ms);
        mc /= g;
        ms /= g;

        float ar = 0, ai = 0;
        for (int k = 0, j = p1; k < H1.length; k++) {
            ar += H1[k] * x1r[j];
            ai += H1[k] * x1i[j];
            if (++j == H1.length) j = 0;
        }
        x2r[p2] = ar;
        x2i[p2] = ai;
        p2 = (p2 + 1) % H2.length;
        float br = 0, bi = 0;
        for (int k = 0, j = p2; k < H2.length; k++) {
            br += H2[k] * x2r[j];
            bi += H2[k] * x2i[j];
            if (++j == H2.length) j = 0;
        }
        // back up by 1500 Hz: the real part is the USB audio
        double nu = uc * UWC - us * UWS;
        us = uc * UWS + us * UWC;
        uc = nu;
        ring[(int) (written % RING)] = (float) (br * uc - bi * us);
        written++;
        if (written % 1200 == 0 && written >= 2048) waterfallRow();   // 10 rows a second
        if ((written & 1023) == 0) {
            double gg = Math.sqrt(uc * uc + us * us);
            uc /= gg;
            us /= gg;
        }
    }

    /** Settings: the timing correction lives there so it is remembered. */
    Settings set;

    /** After each block: keeps the clock and starts a decode when a slot is complete. */
    void endBlock(long nowMs, long dialHz) {
        if (set != null) nowMs -= set.ftxTimeCorrMs;   // audio is older than its time stamp
        if (!LIB_OK) {
            status = "FT8 decoder not available";
            return;
        }
        // wall time of sample 0, from "the newest sample is about now"
        double est = nowMs - written * 1000.0 / RATE;
        if (!offsetInit || Math.abs(est - offsetMs) > 500) {
            offsetMs = est;
            offsetInit = true;
        } else {
            offsetMs += (est - offsetMs) * 0.02;
        }
        boolean ft4 = isFt4Dial(dialHz);
        ft4Now = ft4;
        long slotLen = ft4 ? 7500 : 15000;
        double newest = offsetMs + written * 1000.0 / RATE;
        if (nextSlot == 0 || ft4 != slotFt4) {
            nextSlot = ((long) newest / slotLen + 1) * slotLen;   // the next full slot
            slotFt4 = ft4;
            dialAtSlot = dialHz;
            earlyDone = false;
            status = (ft4 ? "FT4" : "FT8") + ": waiting for the next time slot";
            return;
        }
        if (newest < nextSlot) {
            dialAtSlot = dialHz;   // slot not started yet: take the dial as it is at the start
            return;
        }
        if (dialHz != dialAtSlot) {   // tuned during the slot: this one is spoilt
            nextSlot += slotLen;
            dialAtSlot = dialHz;
            earlyDone = false;
            return;
        }
        long endMs = nextSlot + slotLen - (ft4 ? 300 : 400);
        // Early pass: the audio must be in hand ~0.45 s before the next slot starts. The
        // audio runs ftxTimeCorrMs behind the clock, so stop that much earlier - but not
        // before a signal with DT 0 has ended (FT8 13.14 s, FT4 5.54 s into the slot).
        int corr = set != null ? Math.max(0, set.ftxTimeCorrMs) : 0;
        long earlyEnd = nextSlot + Math.max(ft4 ? 5600 : 13200, slotLen - 450 - corr);
        if (!earlyDone && earlyEnd < endMs && newest >= earlyEnd && newest < endMs) {
            earlyDone = true;
            startDecode(earlyEnd, ft4, nextSlot, dialAtSlot, true);
            return;
        }
        if (newest < endMs || busy) return;   // busy: the early pass is still running - wait for it

        final long slot = nextSlot;
        final long dial = dialAtSlot;
        nextSlot += slotLen;
        dialAtSlot = dialHz;
        earlyDone = false;
        startDecode(endMs, ft4, slot, dial, false);
    }

    private void startDecode(long endMs, boolean ft4, long slot, long dial, boolean early) {
        long start = Math.round((slot - offsetMs) * RATE / 1000.0);
        int n = (int) ((endMs - slot) * RATE / 1000);
        if (start < 0 || start < written - RING || start + n > written) return;
        if (busy) {
            Log.w(TAG, "FT8 decoder still busy - skipping a pass");
            return;
        }
        float[] audio = new float[n];
        for (int k = 0; k < n; k++) audio[k] = ring[(int) ((start + k) % RING)];
        busy = true;
        worker.execute(() -> {
            try {
                runDecode(audio, ft4, slot, dial, early);
            } finally {
                busy = false;
            }
        });
    }

    /**
     * Nudges the timing so the median DT heads for zero: a constant DT means the
     * audio is older (or newer) than we think; signals then sit off-centre in
     * the slot and the late ones get cut off.
     */
    private void autoTime(List<Decode> got) {
        if (set == null || !set.ftxAutoTime || got.size() < 2) return;
        float[] dts = new float[got.size()];
        for (int i = 0; i < dts.length; i++) dts[i] = got.get(i).dt;
        java.util.Arrays.sort(dts);
        float med = dts[dts.length / 2];
        if (Math.abs(med) < 0.1f) return;
        int step = Math.round(med * 1000 * (got.size() >= 4 ? 0.7f : 0.4f));
        set.ftxTimeCorrMs = Math.max(-4000, Math.min(4000, set.ftxTimeCorrMs + step));
        Log.i(TAG, "FT timing: median DT " + med + " s -> correction " + set.ftxTimeCorrMs + " ms");
    }

    private void runDecode(float[] audio, boolean ft4, long slot, long dial, boolean early) {
        long t0 = System.currentTimeMillis();
        String[] lines;
        synchronized (FtxDecoder.class) {
            lines = decodeNative(audio, ft4);
        }
        List<Decode> got = new ArrayList<>();
        for (String l : lines) {
            String[] f = l.split(";", 4);
            if (f.length < 4) continue;
            try {
                int snr = Math.round(Float.parseFloat(f[0]));
                float dt = Float.parseFloat(f[1]);
                int hz = Math.round(Float.parseFloat(f[2]));
                got.add(new Decode(slot, ft4, snr, dt, hz, dial + hz, f[3].trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        got.sort((a, b) -> Integer.compare(a.audioHz, b.audioHz));
        List<Decode> fresh = new ArrayList<>();
        if (early) {
            earlyTexts.clear();
            for (Decode d : got) earlyTexts.add(d.text);
            fresh.addAll(got);
        } else {
            for (Decode d : got) if (!earlyTexts.contains(d.text)) fresh.add(d);
            earlyTexts.clear();
        }
        if (!fresh.isEmpty()) {
            synchronized (decodes) {
                decodes.addAll(fresh);
                while (decodes.size() > 400) decodes.poll();
            }
            version++;
        }
        SlotListener l = listener;
        if (l != null) l.onSlot(slot, ft4, fresh, early);
        if (early) {
            Log.i(TAG, (ft4 ? "FT4" : "FT8") + " early pass: " + got.size() + " ("
                    + (System.currentTimeMillis() - t0) + " ms)");
            return;
        }
        autoTime(got);
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        c.setTimeInMillis(slot);
        int corr = set != null ? set.ftxTimeCorrMs : 0;
        status = String.format(java.util.Locale.US, "%s  %02d:%02d:%02d  %d decode%s%s",
                ft4 ? "FT4" : "FT8", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE),
                c.get(java.util.Calendar.SECOND), got.size(), got.size() == 1 ? "" : "s",
                corr == 0 ? "" : String.format(java.util.Locale.US, "   timing %+.1f s", corr / 1000.0));
        Log.i(TAG, status + " (" + (System.currentTimeMillis() - t0) + " ms)");
    }
}
