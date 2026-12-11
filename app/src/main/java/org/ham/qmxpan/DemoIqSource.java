package org.ham.qmxpan;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Made-up band activity for trying the display without a radio: CW stations,
 * an FT8 cluster, two SSB voices and a carrier, placed relative to the start
 * of whatever MHz the dial is in, so tuning moves them like real signals.
 */
final class DemoIqSource implements SpectrumEngine.Source {
    private static final int FS = SpectrumEngine.FS;
    private final RadioState radio;
    private final Settings set;
    private final Random rnd = new Random(7);
    private final List<Emitter> emitters = new ArrayList<>();
    private long sample;
    private long nextNs;

    private abstract static class Emitter {
        double c = 1, s = 0;

        /** Offset from the MHz base in Hz at time t, or NaN when silent. */
        abstract double freq(double t);

        abstract double amp(double t);
    }

    DemoIqSource(RadioState radio, Settings set) {
        this.radio = radio;
        this.set = set;
        emitters.add(steady(80000, 0.010));
        emitters.add(morse(70000, 0.08, 20, "CQ CQ DE W1AW W1AW K    "));
        emitters.add(morse(70420, 0.015, 16, "CQ POTA DE K1ABC K1ABC K     "));
        emitters.add(morse(69650, 0.03, 28, "W1AW DE VE3XYZ TU 5NN ON K    "));
        emitters.add(morse(65200, 0.006, 15, "TEST DE QMX QMX K      "));
        emitters.add(morse(71350, 0.02, 25, "TU 5NN    "));
        // real FT8 / FT4 signals (encoded by the decoder library), timed to the clock
        String[] ft8 = {"CQ K1ABC FN42", "W1AW K1ABC -12", "CQ DX JA1XYZ PM95", "K9ZZZ W1AW R-07",
                "VE3XYZ N0XYZ RR73", "CQ POTA KD9ABC EN61", "G4ABC W2RQ 73"};
        int[] ft8Hz = {600, 900, 1250, 1500, 1800, 2200, 2450};
        for (int k = 0; k < ft8.length; k++) {
            // SNR from about -18 dB to +2 dB (noise here: 2.3e-7 in 2500 Hz)
            double snrDb = -18 + 20.0 * k / (ft8.length - 1);
            emitters.add(ftx(74000 + ft8Hz[k], Math.sqrt(2.34e-7 * Math.pow(10, snrDb / 10)), ft8[k], false, k % 2));
        }
        emitters.add(responder(74000 + 2000, Math.sqrt(2.34e-7 * Math.pow(10, -9 / 10.0))));
        String[] ft4 = {"CQ TEST W9XYZ EN52", "W9XYZ K2ABC FN31", "CQ N5DEF EM10"};
        int[] ft4Hz = {700, 1300, 2000};
        for (int k = 0; k < ft4.length; k++) {
            emitters.add(ftx(80000 + ft4Hz[k], Math.sqrt(2.34e-7 * Math.pow(10, (-12 + 6 * k) / 10.0)), ft4[k], true, k % 2));
        }
        for (int k = 0; k < 10; k++) emitters.add(voice(50000, true, 0.012, k));
        for (int k = 0; k < 10; k++) emitters.add(voice(61000, false, 0.004, 100 + k));
    }

    private static Emitter steady(double f, double a) {
        return new Emitter() {
            double freq(double t) { return f; }
            double amp(double t) { return a; }
        };
    }

    private static final String[] MORSE = {
            ".-", "-...", "-.-.", "-..", ".", "..-.", "--.", "....", "..", ".---", "-.-", ".-..", "--",
            "-.", "---", ".--.", "--.-", ".-.", "...", "-", "..-", "...-", ".--", "-..-", "-.--", "--.."};
    private static final String[] DIGITS = {
            "-----", ".----", "..---", "...--", "....-", ".....", "-....", "--...", "---..", "----."};

    private static Emitter morse(double f, double a, int wpm, String text) {
        List<Boolean> keying = new ArrayList<>();
        for (char ch : text.toCharArray()) {
            String code = null;
            if (ch >= 'A' && ch <= 'Z') code = MORSE[ch - 'A'];
            if (ch >= '0' && ch <= '9') code = DIGITS[ch - '0'];
            if (code == null) {
                for (int i = 0; i < 4; i++) keying.add(false);
                continue;
            }
            for (char e : code.toCharArray()) {
                int on = e == '.' ? 1 : 3;
                for (int i = 0; i < on; i++) keying.add(true);
                keying.add(false);
            }
            keying.add(false);
            keying.add(false);
        }
        double dot = 1.2 / wpm;
        return new Emitter() {
            double freq(double t) { return f; }
            double amp(double t) {
                int idx = (int) (t / dot) % keying.size();
                return keying.get(idx) ? a : 0;
            }
        };
    }

    /** Wall-clock seconds (UTC) at demo sample 0, so FT8/FT4 signals sit in real time slots. */
    private final double wall0 = System.currentTimeMillis() / 1000.0;

    /** An FT8 or FT4 station sending {@code text} every other slot (parity 0 = even slots). */
    private Emitter ftx(double f, double a, String text, boolean ft4, int parity) {
        byte[] tones = FtxDecoder.encode(text, ft4);
        double slot = ft4 ? 7.5 : 15.0, sym = ft4 ? 0.048 : 0.16;
        return new Emitter() {
            double freq(double t) {
                double tw = wall0 + t;
                double in = tw % slot - 0.5;
                int idx = (int) Math.floor(in / sym);
                if (tones == null || idx < 0 || idx >= tones.length) return f;
                return f + tones[idx] / sym;
            }
            double amp(double t) {
                if (tones == null) return 0;
                double tw = wall0 + t;
                long n = (long) Math.floor(tw / slot);
                if (n % 2 != parity) return 0;
                double in = tw % slot - 0.5;
                return in >= 0 && in < tones.length * sym ? a : 0;
            }
        };
    }

    // ---------------------------------------------------------------- a station that answers

    private static final String DEMO_CALL = "K5DMO", DEMO_GRID = "EM12";
    private static volatile String lastTx = "";
    private static volatile long lastTxSlot = Long.MIN_VALUE;

    /** The app "transmitted" in demo mode (FT8): the demo station hears it. */
    static void heardTx(String text, long startWallMs) {
        lastTx = text.trim().toUpperCase(java.util.Locale.US);
        lastTxSlot = (startWallMs - 500) / 15000;
    }

    /** What the demo station sends in FT8 slot n: a reply to us, a CQ, or nothing (null). */
    private String demoReply(long n) {
        String me = set.myCall.trim().toUpperCase(java.util.Locale.US);
        if (!me.isEmpty() && lastTxSlot == n - 1) {
            String[] t = lastTx.split("\\s+");
            if (t[0].equals("CQ")) return me + " " + DEMO_CALL + " " + DEMO_GRID;
            if (t[0].equals(DEMO_CALL) && t.length >= 3) {
                String x = t[2];
                if (x.matches("[A-R]{2}\\d{2}") && !x.equals("RR73")) return me + " " + DEMO_CALL + " -09";
                if (x.matches("[+-]\\d{2}")) return me + " " + DEMO_CALL + " R-09";
                if (x.matches("R[+-]\\d{2}")) return me + " " + DEMO_CALL + " RR73";
                if (x.equals("RR73")) return me + " " + DEMO_CALL + " 73";
                return null;
            }
        }
        if (n % 2 == 1 && lastTxSlot < n - 3) return "CQ " + DEMO_CALL + " " + DEMO_GRID;   // idle: CQ
        return null;
    }

    private Emitter responder(double f, double a) {
        final double slot = 15.0, sym = 0.16;
        return new Emitter() {
            long cachedN = Long.MIN_VALUE;
            byte[] tones;

            private byte[] tonesFor(long n) {
                if (n != cachedN) {
                    cachedN = n;
                    String msg = demoReply(n);
                    tones = msg == null ? null : FtxDecoder.encode(msg, false);
                }
                return tones;
            }

            double freq(double t) {
                double tw = wall0 + t;
                byte[] tn = tonesFor((long) Math.floor(tw / slot));
                double in = tw % slot - 0.5;
                int idx = (int) Math.floor(in / sym);
                if (tn == null || idx < 0 || idx >= tn.length) return f;
                return f + tn[idx] / sym;
            }

            double amp(double t) {
                double tw = wall0 + t;
                byte[] tn = tonesFor((long) Math.floor(tw / slot));
                if (tn == null) return 0;
                double in = tw % slot - 0.5;
                return in >= 0 && in < tn.length * sym ? a : 0;
            }
        };
    }

    private static Emitter voice(double carrier, boolean usb, double a, int seed) {
        Random r = new Random(seed);
        double syl = 3 + 3 * r.nextDouble(), ph = r.nextDouble() * 6.28;
        return new Emitter() {
            double freq(double t) {
                long step = (long) (t / 0.12);
                long h = (step * 1103515245L + seed * 12345L) & 0x7fff;
                double audio = 300 + (h % 2400);
                return usb ? carrier + audio : carrier - audio;
            }
            double amp(double t) {
                double cycle = t % 9.0;
                if (cycle > 6.5) return 0;
                double env = 0.5 + 0.5 * Math.sin(2 * Math.PI * syl * t + ph);
                return a * env * env;
            }
        };
    }

    @Override
    public boolean read(float[] buf, int frames) {
        long now = System.nanoTime();
        if (nextNs == 0 || now - nextNs > 300_000_000L) nextNs = now;
        nextNs += frames * 1_000_000_000L / FS;
        long wait = nextNs - System.nanoTime();
        if (wait > 0) {
            try {
                Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
            } catch (InterruptedException ignored) {
            }
        }

        long dial = radio.dialHz;
        long base = dial / 1_000_000 * 1_000_000;
        double iqCentre = dial - set.dialRel(radio.mode);
        for (int k = 0; k < frames; k++) {
            buf[2 * k] = (float) (rnd.nextGaussian() * 0.0015);
            buf[2 * k + 1] = (float) (rnd.nextGaussian() * 0.0015);
        }
        double t = (double) sample / FS;
        for (Emitter e : emitters) {
            double f = e.freq(t);
            if (Double.isNaN(f)) continue;
            double fb = base + f - iqCentre;
            if (Math.abs(fb) > 25000) continue;
            double cw = 1, sw = 0, lastF = Double.NaN;
            double c = e.c, s = e.s;
            double amp = 0;
            for (int k = 0; k < frames; k++) {
                if (k % 48 == 0) {   // keying and tone changes in 1 ms steps
                    double tk = t + (double) k / FS;
                    amp = e.amp(tk);
                    double fk = e.freq(tk);
                    if (fk != lastF) {
                        lastF = fk;
                        double w = 2 * Math.PI * (base + fk - iqCentre) / FS;
                        cw = Math.cos(w);
                        sw = Math.sin(w);
                    }
                }
                buf[2 * k] += (float) (amp * c);
                buf[2 * k + 1] += (float) (amp * s);
                double nc = c * cw - s * sw;
                s = c * sw + s * cw;
                c = nc;
            }
            double m = Math.sqrt(c * c + s * s);
            e.c = c / m;
            e.s = s / m;
        }
        sample += frames;
        return true;
    }

    @Override
    public void close() {
    }
}
