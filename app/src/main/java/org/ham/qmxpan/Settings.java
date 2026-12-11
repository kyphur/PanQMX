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
    /** QMX CW pitch (sidetone): in CW the radio moves its I/Q centre down by this much. */
    volatile int cwPitchHz = 600;
    volatile boolean hideSpurs = true;
    volatile boolean iqBalance = true;
    volatile boolean swapIq = false;
    volatile boolean demo = false;
    volatile boolean showPlan = true;
    volatile boolean showDigiMarks = true;
    /** Index into BandPlan.CLASS_NAMES (0 = Extra). */
    volatile int licence = 0;

    volatile boolean showDx = true;
    volatile boolean peakHold = true;
    volatile boolean showPota = true;
    volatile boolean showWwff = true;
    volatile boolean cwDecode = false;
    volatile boolean ftxDecode = false;
    /** Master switch: FT8/FT4 transmit controls only work when this is on. */
    volatile boolean allowTx = false;
    volatile String myCall = "N4IEE", myGrid = "EM64";
    /** Keep FT8/FT4 DT near zero by adjusting the timing after each slot. */
    volatile boolean ftxAutoTime = true;
    /** FT8/FT4: step through the QSO messages automatically, WSJT-X style. */
    volatile boolean ftxAutoSeq = true;
    /** Timing correction in ms (audio is this much older than its time stamp). */
    volatile int ftxTimeCorrMs = 0;
    /** Turn the QMX's IQ mode on when the app connects, and off when it closes (for WSJT-X). */
    volatile boolean autoIqOn = true, autoIqOff = true;

    void load(SharedPreferences p) {
        showDx = p.getBoolean("showDx", showDx);
        peakHold = p.getBoolean("peakHold", peakHold);
        showPota = p.getBoolean("showPota", showPota);
        showWwff = p.getBoolean("showWwff", showWwff);
        cwDecode = p.getBoolean("cwDecode", cwDecode);
        ftxDecode = p.getBoolean("ftxDecode", ftxDecode);
        allowTx = p.getBoolean("allowTx", allowTx);
        myCall = p.getString("myCall", myCall);
        myGrid = p.getString("myGrid", myGrid);
        ftxAutoTime = p.getBoolean("ftxAutoTime", ftxAutoTime);
        ftxAutoSeq = p.getBoolean("ftxAutoSeq", ftxAutoSeq);
        ftxTimeCorrMs = p.getInt("ftxTimeCorrMs", ftxTimeCorrMs);
        autoIqOn = p.getBoolean("autoIqOn", autoIqOn);
        autoIqOff = p.getBoolean("autoIqOff", autoIqOff);
        showPlan = p.getBoolean("showPlan", showPlan);
        showDigiMarks = p.getBoolean("showDigiMarks", showDigiMarks);
        licence = p.getInt("licence", licence);
        viewMode = p.getInt("viewMode", viewMode);
        spanIdx = p.getInt("spanIdx", spanIdx);
        contrastDb = p.getInt("contrastDb", contrastDb);
        floorOffsetDb = p.getInt("floorOffsetDb", floorOffsetDb);
        speed = p.getInt("speed", speed);
        tilt = p.getInt("tilt", tilt);
        height = p.getInt("height", height);
        ifOffsetHz = p.getInt("ifOffsetHz", ifOffsetHz);
        cwPitchHz = p.getInt("cwPitchHz", cwPitchHz);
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
                .putInt("cwPitchHz", cwPitchHz)
                .putBoolean("hideSpurs", hideSpurs)
                .putBoolean("iqBalance", iqBalance)
                .putBoolean("swapIq", swapIq)
                .putBoolean("demo", demo)
                .putBoolean("showPlan", showPlan)
                .putBoolean("showDx", showDx)
                .putBoolean("peakHold", peakHold)
                .putBoolean("showPota", showPota)
                .putBoolean("showWwff", showWwff)
                .putBoolean("cwDecode", cwDecode)
                .putBoolean("ftxDecode", ftxDecode)
                .putBoolean("allowTx", allowTx)
                .putString("myCall", myCall)
                .putString("myGrid", myGrid)
                .putBoolean("ftxAutoTime", ftxAutoTime)
                .putBoolean("ftxAutoSeq", ftxAutoSeq)
                .putInt("ftxTimeCorrMs", ftxTimeCorrMs)
                .putBoolean("autoIqOn", autoIqOn)
                .putBoolean("autoIqOff", autoIqOff)
                .putBoolean("showDigiMarks", showDigiMarks)
                .putInt("licence", licence)
                .apply();
    }

    /**
     * How far the dial sits above the I/Q centre, in Hz. In CW the QMX hears a
     * signal on the dial as a tone at the pitch, so its I/Q centre is lower by the pitch.
     */
    int dialRel(int mode) {
        if (mode == 3) return ifOffsetHz + cwPitchHz;
        if (mode == 7) return ifOffsetHz - cwPitchHz;
        return ifOffsetHz;
    }
}
