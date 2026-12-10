package org.ham.qmxpan;

import android.content.SharedPreferences;

/** User settings, shared between the UI, the signal thread and the renderer. */
final class Settings {
    static final int[] SPANS = {48000, 24000, 12000, 6000};
    static final String[] VIEW_NAMES = {"3D", "2D", "3D + Waterfall"};
    static final String[] SPEED_NAMES = {"Fast", "Medium", "Slow"};
    /** FFT frames (30 per second) averaged into one waterfall line. */
    static final int[] SPEED_DIV = {1, 2, 4};

    volatile int viewMode = 2;
    volatile int spanIdx = 0;
    volatile int contrastDb = 50;
    volatile int floorOffsetDb = 0;
    volatile int speed = 1;
    volatile int tilt = 50;
    volatile int height = 50;
    volatile int ifOffsetHz = 12000;
    volatile boolean hideSpurs = true;
    volatile boolean iqBalance = true;
    volatile boolean swapIq = false;
    volatile boolean demo = false;

    void load(SharedPreferences p) {
        viewMode = p.getInt("viewMode", viewMode);
        spanIdx = p.getInt("spanIdx", spanIdx);
        contrastDb = p.getInt("contrastDb", contrastDb);
        floorOffsetDb = p.getInt("floorOffsetDb", floorOffsetDb);
        speed = p.getInt("speed", speed);
        tilt = p.getInt("tilt", tilt);
        height = p.getInt("height", height);
        ifOffsetHz = p.getInt("ifOffsetHz", ifOffsetHz);
        hideSpurs = p.getBoolean("hideSpurs", hideSpurs);
        iqBalance = p.getBoolean("iqBalance", iqBalance);
        swapIq = p.getBoolean("swapIq", swapIq);
        demo = p.getBoolean("demo", demo);
    }

    void save(SharedPreferences p) {
        p.edit()
                .putInt("viewMode", viewMode)
                .putInt("spanIdx", spanIdx)
                .putInt("contrastDb", contrastDb)
                .putInt("floorOffsetDb", floorOffsetDb)
                .putInt("speed", speed)
                .putInt("tilt", tilt)
                .putInt("height", height)
                .putInt("ifOffsetHz", ifOffsetHz)
                .putBoolean("hideSpurs", hideSpurs)
                .putBoolean("iqBalance", iqBalance)
                .putBoolean("swapIq", swapIq)
                .putBoolean("demo", demo)
                .apply();
    }
}
