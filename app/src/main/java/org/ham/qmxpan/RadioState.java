package org.ham.qmxpan;

/** Live radio status, written by the CAT and signal threads, read by the UI. */
final class RadioState {
    volatile long dialHz = 14074000;
    /** Kenwood MD code: 1 LSB, 2 USB, 3 CW, 4 FM, 5 AM, 6 DIGI, 7 CW-R, 9 DIGI-R. */
    volatile int mode = 2;
    /** Receive VFO: 0 = A, 1 = B. */
    volatile int vfo = 0;
    /** QMX IQ mode as last read over CAT (Q9): 1 on, 0 off, -1 not known. */
    volatile int iq = -1;
    /** True while the app has the radio transmitting (FT8/FT4). */
    volatile boolean transmitting;
    /** Last transmit problem, for the UI ("" if none). */
    volatile String txError = "";
    volatile boolean catConnected;
    volatile boolean audioConnected;
    volatile boolean demo;
    /** True when left and right audio are identical (IQ mode switched off). */
    volatile boolean looksMono;
    volatile long lastDataMs;

    static String modeName(int m) {
        switch (m) {
            case 1: return "LSB";
            case 2: return "USB";
            case 3: return "CW";
            case 4: return "FM";
            case 5: return "AM";
            case 6: return "DIGI";
            case 7: return "CW-R";
            case 9: return "DIGI-R";
            default: return "MODE " + m;
        }
    }

    /** Receive passband relative to the dial, in Hz: {low, high}. */
    static int[] passband(int m) {
        switch (m) {
            case 1: return new int[]{-2700, -300};
            case 3: case 7: return new int[]{-250, 250};
            case 4: return new int[]{-6000, 6000};
            case 5: return new int[]{-4000, 4000};
            case 9: return new int[]{-2900, -200};
            default: return new int[]{200, 2900};
        }
    }

    static boolean isCw(int m) {
        return m == 3 || m == 7;
    }

    /** One FT8/FT4 transmission, for the "My QSOs" window. */
    static final class TxRecord {
        final long slotMs;
        final int hz;
        final String text;

        TxRecord(long slotMs, int hz, String text) {
            this.slotMs = slotMs;
            this.hz = hz;
            this.text = text;
        }
    }

    private final java.util.ArrayList<TxRecord> txLog = new java.util.ArrayList<>();
    /** Bumped when a transmission is added. */
    volatile int txVersion;

    void addTx(long slotMs, int hz, String text) {
        synchronized (txLog) {
            txLog.add(new TxRecord(slotMs, hz, text));
            while (txLog.size() > 100) txLog.remove(0);
        }
        txVersion++;
    }

    java.util.List<TxRecord> txSnapshot() {
        synchronized (txLog) {
            return new java.util.ArrayList<>(txLog);
        }
    }
}
