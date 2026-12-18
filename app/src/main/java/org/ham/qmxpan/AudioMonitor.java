package org.ham.qmxpan;

import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.util.Log;

/**
 * Listens to the dial like a normal receiver: demodulates the QMX's I/Q
 * (USB, LSB or CW, CW with a narrow filter at the pitch) and plays it on the
 * tablet's BUILT-IN SPEAKER ONLY. The QMX's USB sound output is its transmit
 * audio, so playback must never be routed there: if Android routes it
 * anywhere else, the monitor mutes itself.
 *
 * 48 kHz I/Q -> mix the passband centre to 0 Hz -> low-pass and decimate to
 * 12 kHz -> channel filter -> mix back up to audio -> level -> speaker.
 * Runs on the signal thread (feed / endBlock).
 */
final class AudioMonitor {
    private static final String TAG = "QMXPAN";
    static final int FS = 48000, AFS = 12000, DEC = 4;

    volatile boolean on;
    /** Set when playback could not stay on the tablet speaker (it is then switched off). */
    volatile String error;

    private final AudioManager am;
    private AudioTrack track;
    private int routeCheck;

    // mixer at 48 kHz
    private double mc = 1, ms = 0, wc = 1, ws = 0;
    // decimating low-pass (48 -> 12 kHz)
    private static final float[] DEC_FIR = lowpass(63, 4500.0 / FS);
    private final float[] dr = new float[DEC_FIR.length], di = new float[DEC_FIR.length];
    private int dPos, dCount;
    // channel filter at 12 kHz
    private float[] chFir = lowpass(161, 1300.0 / AFS);
    private final float[] cr = new float[161], ci = new float[161];
    private int cPos;
    // up-mix at 12 kHz
    private double uc = 1, us = 0, uwc = 1, uws = 0;
    private boolean upper = true;
    private int lastKey = Integer.MIN_VALUE;

    private final float[] out = new float[4096];
    private int outN;
    private float gain = 1f;

    AudioMonitor(AudioManager am) {
        this.am = am;
    }

    /** Windowed-sinc low-pass; {@code fc} is the cutoff as a fraction of the sample rate. */
    private static float[] lowpass(int taps, double fc) {
        float[] h = new float[taps];
        int m = taps - 1;
        double sum = 0;
        for (int i = 0; i < taps; i++) {
            double x = i - m / 2.0;
            double s = x == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * x) / (Math.PI * x);
            double w = 0.42 - 0.5 * Math.cos(2 * Math.PI * i / m) + 0.08 * Math.cos(4 * Math.PI * i / m);
            h[i] = (float) (s * w);
            sum += h[i];
        }
        for (int i = 0; i < taps; i++) h[i] /= sum;
        return h;
    }

    /**
     * Called once per block. {@code ifOffset}: where the dial's carrier sits
     * above the I/Q centre; {@code mode}: QMX mode; {@code pitch}: CW pitch.
     */
    void setup(int ifOffset, int mode, int pitch) {
        boolean cw = mode == 3 || mode == 7;
        boolean up = mode != 1 && mode != 7;
        int centre = cw ? pitch : 1500;
        int key = ifOffset * 31 + mode * 7 + pitch;
        if (key == lastKey) return;
        lastKey = key;
        upper = up;
        // passband centre in the I/Q: above the carrier for upper sideband, below for lower
        double c = up ? ifOffset + centre : ifOffset - centre;
        double w = -2 * Math.PI * c / FS;
        wc = Math.cos(w);
        ws = Math.sin(w);
        double u = 2 * Math.PI * centre / AFS * (up ? 1 : -1);
        uwc = Math.cos(u);
        uws = Math.sin(u);
        chFir = lowpass(161, (cw ? 250.0 : 1300.0) / AFS);
    }

    /** One 48 kHz I/Q sample. */
    void feed(double i, double q) {
        if (!on) return;
        double r = i * mc - q * ms, m = i * ms + q * mc;
        double nc = mc * wc - ms * ws;
        ms = mc * ws + ms * wc;
        mc = nc;
        dr[dPos] = (float) r;
        di[dPos] = (float) m;
        dPos = (dPos + 1) % dr.length;
        if (++dCount < DEC) return;
        dCount = 0;
        double mag = Math.hypot(mc, ms);
        mc /= mag;
        ms /= mag;
        float sr = 0, si = 0;
        for (int k = 0, p = dPos; k < DEC_FIR.length; k++, p = (p + 1) % dr.length) {
            sr += DEC_FIR[k] * dr[p];
            si += DEC_FIR[k] * di[p];
        }
        cr[cPos] = sr;
        ci[cPos] = si;
        cPos = (cPos + 1) % cr.length;
        float yr = 0, yi = 0;
        float[] h = chFir;
        for (int k = 0, p = cPos; k < h.length; k++, p = (p + 1) % cr.length) {
            yr += h[k] * cr[p];
            yi += h[k] * ci[p];
        }
        // back up to audio: real part of y * e^{+-j centre t}
        float a = (float) (yr * uc - yi * us);
        double n2 = uc * uwc - us * uws;
        us = uc * uws + us * uwc;
        uc = n2;
        if (outN < out.length) out[outN++] = a;
    }

    private static AudioDeviceInfo findSpeaker(AudioManager am) {
        for (AudioDeviceInfo a : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (a.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return a;
        }
        return null;
    }

    /** Plays what this block made. {@code mute} while transmitting. */
    void endBlock(boolean mute) {
        if (!on) {
            if (track != null) close();
            outN = 0;
            return;
        }
        double mag = Math.hypot(uc, us);
        uc /= mag;
        us /= mag;
        if (track == null && !open()) {
            outN = 0;
            return;
        }
        if (routeCheck++ % 8 == 4) {
            AudioDeviceInfo r = track.getRoutedDevice();
            if (r != null && r.getType() != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                Log.w(TAG, "Speaker routed to " + r.getProductName() + ": muting");
                error = "Speaker muted: Android sent the sound to " + r.getProductName();
                on = false;
                close();
                outN = 0;
                return;
            }
        }
        int n = outN;
        outN = 0;
        if (n == 0) return;
        // level the volume: falls fast on loud audio, rises about 6 dB a second
        float pk = 1e-7f;
        for (int k = 0; k < n; k++) pk = Math.max(pk, Math.abs(out[k]));
        float want = Math.min(3000f, 0.25f / pk);
        float g0 = gain;
        gain = want < gain ? want : Math.min(want, gain * 1.07f);
        for (int k = 0; k < n; k++) {
            float g = mute ? 0 : g0 + (gain - g0) * k / n;
            float y = out[k] * g;
            out[k] = y > 0.9f ? 0.9f : (y < -0.9f ? -0.9f : y);
        }
        track.write(out, 0, n, AudioTrack.WRITE_NON_BLOCKING);
    }

    private boolean open() {
        AudioDeviceInfo spk = findSpeaker(am);
        if (spk == null) {
            error = "No tablet speaker found";
            on = false;
            return false;
        }
        try {
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(AFS)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .build())
                    .setBufferSizeInBytes(AFS / 4 * 4)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build();
        } catch (Exception e) {
            error = "Could not open the tablet speaker";
            on = false;
            return false;
        }
        track.setPreferredDevice(spk);
        track.play();
        routeCheck = 0;
        error = null;
        Log.i(TAG, "Speaker on (tablet speaker)");
        return true;
    }

    void close() {
        if (track == null) return;
        try {
            track.pause();
            track.flush();
            track.release();
        } catch (Exception ignored) {
        }
        track = null;
    }
}
