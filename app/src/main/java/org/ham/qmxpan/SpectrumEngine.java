package org.ham.qmxpan;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;

/**
 * Reads I/Q from a source, cleans it up (DC removal, I/Q balance, spur hiding),
 * runs the FFT 30 times a second and hands 0..255 level rows to the renderer.
 */
final class SpectrumEngine {
    static final int N = 4096;
    static final int HOP = 1600;
    static final int FS = 48000;
    private static final int[] SPURS_HZ = {-16000, -8000, 0, 8000, 16000};

    interface Source {
        /** Blocking read of {@code frames} stereo frames (L,R interleaved). False = failed. */
        boolean read(float[] buf, int frames);

        void close();
    }

    static final class Row {
        final byte[] data;
        final long centreHz;

        Row(byte[] data, long centreHz) {
            this.data = data;
            this.centreHz = centreHz;
        }
    }

    private final Settings set;
    private final RadioState radio;
    /** Morse decoder fed from the same cleaned-up I/Q stream (when switched on). */
    final CwDecoder cw = new CwDecoder();
    private volatile Source source;
    private volatile boolean running;
    private Thread thread;

    private final Object lock = new Object();
    private final ArrayDeque<Row> rows = new ArrayDeque<>();
    private byte[] live;
    private byte[] peakBytes;
    private boolean peakNew;
    private boolean liveNew;

    SpectrumEngine(Settings set, RadioState radio) {
        this.set = set;
        this.radio = radio;
    }

    /** Changes the source; the old one is closed by the signal thread. */
    void setSource(Source s) {
        source = s;
    }

    Source getSource() {
        return source;
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "spectrum");
        thread.setPriority(Thread.MAX_PRIORITY - 1);
        thread.start();
    }

    void stop() {
        running = false;
        Thread t = thread;
        if (t != null) {
            try {
                t.join(1500);
            } catch (InterruptedException ignored) {
            }
        }
        thread = null;
        source = null;
    }

    byte[] takeLive() {
        synchronized (lock) {
            if (!liveNew) return null;
            liveNew = false;
            return live;
        }
    }

    byte[] takePeak() {
        synchronized (lock) {
            if (!peakNew) return null;
            peakNew = false;
            return peakBytes;
        }
    }

    void drainRows(List<Row> out) {
        synchronized (lock) {
            out.addAll(rows);
            rows.clear();
        }
    }

    private void loop() {
        Fft fft = new Fft(N);
        float[] ringI = new float[N], ringQ = new float[N];
        int w = 0;
        float[] hop = new float[HOP * 2];
        float[] fi = new float[N], fq = new float[N];
        float[] pow = new float[N], avg = new float[N], acc = new float[N];
        float[] db = new float[N], sorted = new float[N];
        int accCount = 0;
        boolean avgInit = false;
        double mI = 0, mQ = 0, eII = 1e-12, eQQ = 1e-12, eIQ = 0;
        double floor = -100;
        boolean floorInit = false;
        Source current = null;
        float[] peak = new float[N];
        long peakCentre = Long.MIN_VALUE;
        long cwDial = Long.MIN_VALUE;

        while (running) {
            Source want = source;
            if (current != want) {
                if (current != null) current.close();
                current = want;
                avgInit = false;
                floorInit = false;
                accCount = 0;
                Arrays.fill(acc, 0);
            }
            if (current == null) {
                sleep(50);
                continue;
            }
            if (!current.read(hop, HOP)) {
                current.close();
                if (source == current) {
                    source = null;
                    radio.audioConnected = false;
                }
                current = null;
                continue;
            }
            radio.lastDataMs = System.currentTimeMillis();

            // --- DC removal, statistics, I/Q balance correction
            boolean swap = set.swapIq;
            double corr = eIQ / Math.sqrt(eII * eQQ);
            boolean mono = Math.abs(corr) > 0.95;
            radio.looksMono = mono;
            boolean bal = set.iqBalance && !mono;
            boolean cwOn = set.cwDecode;
            long cwKey = radio.dialHz - set.dialRel(radio.mode);   // I/Q centre: moves with dial or mode
            if (cwOn && cwKey != cwDial) {
                cwDial = cwKey;
                cw.retune();
            }
            double p = eIQ / eII;
            double varQ = eQQ - eIQ * eIQ / eII;
            double g = varQ > 1e-24 ? Math.sqrt(eII / varQ) : 1;
            double sII = 0, sQQ = 0, sIQ = 0;
            for (int k = 0; k < HOP; k++) {
                double i = hop[2 * k], q = hop[2 * k + 1];
                if (swap) {
                    double t = i;
                    i = q;
                    q = t;
                }
                mI += (i - mI) * 2e-4;
                mQ += (q - mQ) * 2e-4;
                i -= mI;
                q -= mQ;
                sII += i * i;
                sQQ += q * q;
                sIQ += i * q;
                if (bal) q = (q - p * i) * g;
                if (cwOn) cw.sample(i, q);
                ringI[w] = (float) i;
                ringQ[w] = (float) q;
                w = (w + 1) % N;
            }
            double a = 0.02;
            eII += (sII / HOP - eII) * a;
            eQQ += (sQQ / HOP - eQQ) * a;
            eIQ += (sIQ / HOP - eIQ) * a;
            if (eII < 1e-12) eII = 1e-12;
            if (eQQ < 1e-12) eQQ = 1e-12;

            // --- spectrum
            for (int k = 0; k < N; k++) {
                int j = (w + k) % N;
                fi[k] = ringI[j];
                fq[k] = ringQ[j];
            }
            fft.powerShifted(fi, fq, pow);
            if (set.hideSpurs) hideSpurs(pow);
            if (!avgInit) {
                System.arraycopy(pow, 0, avg, 0, N);
                avgInit = true;
            } else {
                for (int k = 0; k < N; k++) avg[k] = avg[k] * 0.5f + pow[k] * 0.5f;
            }
            float scale = 1f / ((float) N * N);
            for (int k = 0; k < N; k++) db[k] = (float) (10 * Math.log10(avg[k] * scale + 1e-20));
            System.arraycopy(db, 0, sorted, 0, N);
            Arrays.sort(sorted);
            double f30 = sorted[(int) (N * 0.3)];
            floor = floorInit ? floor + (f30 - floor) * 0.05 : f30;
            floorInit = true;
            float base = (float) (floor - 6 + set.floorOffsetDb);
            float range = Math.max(10, set.contrastDb);

            if (cwOn) cw.track(findCwPeak(db, set.dialRel(radio.mode), floor));

            byte[] lv = new byte[N];
            toLevels(db, base, range, lv);

            // Peak hold: remembers recent highs, falling back about 8 dB per second.
            long centreNow = radio.dialHz - set.dialRel(radio.mode);
            if (centreNow != peakCentre) {
                Arrays.fill(peak, 0);
                peakCentre = centreNow;
            }
            float decay = 255f * 8f / range / (FS / (float) HOP);
            byte[] pk = new byte[N];
            for (int k = 0; k < N; k++) {
                float v = Math.max(lv[k] & 0xff, peak[k] - decay);
                peak[k] = v;
                pk[k] = (byte) (int) v;
            }

            for (int k = 0; k < N; k++) acc[k] += avg[k];
            accCount++;
            Row row = null;
            int div = Settings.SPEED_DIV[Math.max(0, Math.min(2, set.speed))];
            if (accCount >= div) {
                for (int k = 0; k < N; k++) {
                    db[k] = (float) (10 * Math.log10(acc[k] / accCount * scale + 1e-20));
                }
                byte[] rb = new byte[N];
                toLevels(db, base, range, rb);
                row = new Row(rb, radio.dialHz - set.dialRel(radio.mode));
                Arrays.fill(acc, 0);
                accCount = 0;
            }
            synchronized (lock) {
                live = lv;
                liveNew = true;
                peakBytes = pk;
                peakNew = true;
                if (row != null) {
                    rows.add(row);
                    while (rows.size() > 64) rows.poll();
                }
            }
        }
        if (current != null) current.close();
    }

    private static void toLevels(float[] db, float base, float range, byte[] out) {
        for (int k = 0; k < db.length; k++) {
            float v = (db[k] - base) / range;
            int b = (int) (v * 255);
            out[k] = (byte) (b < 0 ? 0 : Math.min(b, 255));
        }
    }

    /**
     * Strongest signal within 400 Hz of the dial (which sits {@code dialRel} Hz
     * above the I/Q centre), in Hz relative to the I/Q centre; NaN if nothing
     * stands at least 8 dB above the noise floor.
     */
    private static double findCwPeak(float[] db, int dialRel, double floor) {
        double binHz = (double) FS / N;
        int c = N / 2 + (int) Math.round(dialRel / binHz);
        int span = (int) Math.ceil(400 / binHz);
        int best = -1;
        for (int k = Math.max(1, c - span); k <= Math.min(N - 2, c + span); k++) {
            if (best < 0 || db[k] > db[best]) best = k;
        }
        if (best < 0 || db[best] < floor + 8) return Double.NaN;
        double y0 = db[best - 1], y1 = db[best], y2 = db[best + 1];
        double den = y0 - 2 * y1 + y2;
        double frac = den < 0 ? 0.5 * (y0 - y2) / den : 0;
        return (best + Math.max(-0.5, Math.min(0.5, frac)) - N / 2) * binHz;
    }

    /** Replaces the QMX's fixed internal spurs with the level around them. */
    private static void hideSpurs(float[] pow) {
        double binHz = (double) FS / N;
        for (int f : SPURS_HZ) {
            int c = N / 2 + (int) Math.round(f / binHz);
            float sum = 0;
            int cnt = 0;
            for (int d = 5; d <= 8; d++) {
                if (c - d >= 0) { sum += pow[c - d]; cnt++; }
                if (c + d < N) { sum += pow[c + d]; cnt++; }
            }
            if (cnt == 0) continue;
            float fill = sum / cnt;
            for (int d = -4; d <= 4; d++) {
                int k = c + d;
                if (k >= 0 && k < N && pow[k] > fill) pow[k] = fill;
            }
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
