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
        int[] ft8 = {600, 900, 1250, 1500, 1800, 2200, 2450};
        for (int k = 0; k < ft8.length; k++) {
            emitters.add(ft8(74000 + ft8[k], 0.003 + 0.02 * rnd.nextDouble(), k));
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

    private static Emitter ft8(double f, double a, int station) {
        return new Emitter() {
            double freq(double t) {
                int sym = (int) (t / 0.16);
                long h = (sym * 2654435761L + station * 40503L) & 0xffff;
                return f + (h % 8) * 6.25;
            }
            double amp(double t) {
                double inSlot = t % 15.0;
                int slot = (int) (t / 15.0);
                boolean mine = (slot % 2) == (station % 2);
                return mine && inSlot > 0.5 && inSlot < 13.1 ? a : 0;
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
            double w = 2 * Math.PI * fb / FS;
            double cw = Math.cos(w), sw = Math.sin(w);
            double c = e.c, s = e.s;
            double amp = 0;
            for (int k = 0; k < frames; k++) {
                if (k % 48 == 0) amp = e.amp(t + (double) k / FS);   // keying in 1 ms steps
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
