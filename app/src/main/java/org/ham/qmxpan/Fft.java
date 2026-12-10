package org.ham.qmxpan;

/**
 * Small radix-2 complex FFT with a Hann window, used to turn the QMX's
 * stereo I/Q audio into a spectrum. Left channel = I, right channel = Q.
 */
final class Fft {
    final int n;
    private final float[] cos, sin, window;
    private final int[] rev;
    private final float[] re, im;

    Fft(int n) {
        if (Integer.bitCount(n) != 1) throw new IllegalArgumentException("n must be a power of 2");
        this.n = n;
        cos = new float[n / 2];
        sin = new float[n / 2];
        for (int i = 0; i < n / 2; i++) {
            double a = -2 * Math.PI * i / n;
            cos[i] = (float) Math.cos(a);
            sin[i] = (float) Math.sin(a);
        }
        window = new float[n];
        for (int i = 0; i < n; i++) {
            window[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (n - 1)));
        }
        rev = new int[n];
        int bits = Integer.numberOfTrailingZeros(n);
        for (int i = 0; i < n; i++) {
            rev[i] = Integer.reverse(i) >>> (32 - bits);
        }
        re = new float[n];
        im = new float[n];
    }

    /**
     * Takes n interleaved stereo frames (L,R,L,R...) and adds their power
     * spectrum into {@code acc}, already re-ordered from -fs/2 to +fs/2.
     */
    void addPowerSpectrum(float[] interleaved, float[] acc) {
        for (int i = 0; i < n; i++) {
            int j = rev[i];
            re[j] = interleaved[2 * i] * window[i];
            im[j] = interleaved[2 * i + 1] * window[i];
        }
        for (int size = 2; size <= n; size <<= 1) {
            int half = size >> 1;
            int step = n / size;
            for (int start = 0; start < n; start += size) {
                for (int k = 0; k < half; k++) {
                    float c = cos[k * step], s = sin[k * step];
                    int a = start + k, b = a + half;
                    float tr = re[b] * c - im[b] * s;
                    float ti = re[b] * s + im[b] * c;
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] += tr;
                    im[a] += ti;
                }
            }
        }
        int halfN = n / 2;
        for (int i = 0; i < n; i++) {
            int k = (i + halfN) % n;
            acc[i] += re[k] * re[k] + im[k] * im[k];
        }
    }

    /**
     * Power spectrum of separate I and Q arrays (each n long, oldest sample
     * first), written to {@code out} ordered from -fs/2 to +fs/2.
     */
    void powerShifted(float[] inI, float[] inQ, float[] out) {
        for (int i = 0; i < n; i++) {
            int j = rev[i];
            re[j] = inI[i] * window[i];
            im[j] = inQ[i] * window[i];
        }
        butterflies();
        int halfN = n / 2;
        for (int i = 0; i < n; i++) {
            int k = (i + halfN) % n;
            out[i] = re[k] * re[k] + im[k] * im[k];
        }
    }

    private void butterflies() {
        for (int size = 2; size <= n; size <<= 1) {
            int half = size >> 1;
            int step = n / size;
            for (int start = 0; start < n; start += size) {
                for (int k = 0; k < half; k++) {
                    float c = cos[k * step], s = sin[k * step];
                    int a = start + k, b = a + half;
                    float tr = re[b] * c - im[b] * s;
                    float ti = re[b] * s + im[b] * c;
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] += tr;
                    im[a] += ti;
                }
            }
        }
    }

    /** Converts accumulated power (from {@code blocks} spectra) to dB. */
    float[] toDb(float[] acc, int blocks) {
        float[] db = new float[n];
        double scale = 1.0 / ((double) n * n * Math.max(1, blocks));
        for (int i = 0; i < n; i++) {
            db[i] = (float) (10 * Math.log10(acc[i] * scale + 1e-20));
        }
        return db;
    }
}
