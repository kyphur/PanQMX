package org.ham.qmxpan;

import java.util.Locale;

/**
 * FT8/FT4 transmit side, WSJT-X style: the six standard messages, which one
 * goes next, on which frequency and in which time slot (first = :00/:30,
 * second = :15/:45 for FT8). Runs on the UI thread; the radio controller does
 * the actual keying.
 *
 * Safety: nothing is sent unless "Allow transmit" is on in Settings AND the
 * TX button is on; transmission stops by itself after {@link #MAX_REPEATS}
 * tries without the message being changed.
 */
final class FtxQso {
    static final int MAX_REPEATS = 8;
    /** WSJT-X names: index 0 (CQ) is Tx6. */
    static final String[] NAMES = {"Tx6", "Tx1", "Tx2", "Tx3", "Tx4", "Tx5"};
    /** Button order on screen: Tx1 .. Tx5, then Tx6 (CQ), as in WSJT-X. */
    static final int[] ORDER = {1, 2, 3, 4, 5, 0};

    private final Settings set;
    private final RadioState radio;
    private final RadioController ctl;

    String partner = "";
    int report = -10;          // what we heard them at (dB)
    int selected = 0;          // index into NAMES
    int txHz = 1500;
    int parity = 0;            // 0 = first (even) slots, 1 = second (odd)
    boolean enabled;
    int repeats;
    String note = "";          // message for the UI
    private long lastSlot = -1;

    FtxQso(Settings set, RadioState radio, RadioController ctl) {
        this.set = set;
        this.radio = radio;
        this.ctl = ctl;
    }

    String myCall() {
        return set.myCall.trim().toUpperCase(Locale.US);
    }

    String myGrid() {
        String g = set.myGrid.trim().toUpperCase(Locale.US);
        return g.length() >= 4 ? g.substring(0, 4) : g;
    }

    private String rpt(int db) {
        db = Math.max(-30, Math.min(49, db));
        return String.format(Locale.US, "%s%02d", db < 0 ? "-" : "+", Math.abs(db));
    }

    /** Text of message i (CQ, Tx1..Tx5) for the current partner; "" if not usable. */
    String message(int i) {
        String me = myCall(), p = partner;
        if (me.isEmpty()) return "";
        if (i == 0) return "CQ " + me + (myGrid().isEmpty() ? "" : " " + myGrid());
        if (p.isEmpty()) return "";
        switch (i) {
            case 1: return p + " " + me + (myGrid().isEmpty() ? "" : " " + myGrid());
            case 2: return p + " " + me + " " + rpt(report);
            case 3: return p + " " + me + " R" + rpt(report);
            case 4: return p + " " + me + " RR73";
            default: return p + " " + me + " 73";
        }
    }

    void select(int i) {
        if (i != selected) repeats = 0;
        selected = i;
    }

    /** Turns transmitting on or off (off also stops a transmission in progress). */
    void setEnabled(boolean on) {
        enabled = on;
        repeats = 0;
        lastSlot = -1;
        note = "";
        if (!on) ctl.halt();
    }

    /** "Stop" button: off now, whatever is happening. */
    void halt() {
        setEnabled(false);
        note = "Stopped";
    }

    /** The station sending a message (for waterfall labels), or "". */
    static String sender(String text) {
        String[] t = text.trim().split("\\s+");
        String c;
        if (t.length >= 2 && t[0].equals("CQ")) {
            c = t.length > 2 && !looksLikeCall(t[1]) ? t[2] : t[1];
        } else if (t.length >= 2) {
            c = t[1];
        } else {
            return "";
        }
        c = c.replace("<", "").replace(">", "");
        return looksLikeCall(c) ? c : "";
    }

    private static boolean looksLikeCall(String t) {
        return t.matches("[A-Z0-9/<>.]{3,13}") && t.matches(".*\\d.*") && t.matches(".*[A-Z].*");
    }

    /**
     * A decoded line was tapped: answer it like WSJT-X does on a double-click -
     * pick the partner, the report, the slot (the other one from theirs) and
     * the right next message. Returns false if there was nothing to answer.
     */
    boolean answer(FtxDecoder.Decode d) {
        String[] t = d.text.trim().toUpperCase(Locale.US).split("\\s+");
        if (t.length < 2) return false;
        String me = myCall();
        String other;
        int next;
        if (t[0].equals("CQ")) {
            int k = 1;
            if (t.length > 2 && !looksLikeCall(t[1])) k = 2;   // CQ DX / CQ POTA ...
            other = t[k];
            next = 1;
        } else if (!me.isEmpty() && t[0].equals(me) && t.length >= 2) {
            other = t[1];
            String x = t.length > 2 ? t[2] : "";
            if (x.matches("[A-R]{2}\\d{2}")) next = 2;                 // they answered my CQ
            else if (x.matches("[+-]\\d{2}")) next = 3;                // they sent my report
            else if (x.matches("R[+-]\\d{2}")) next = 4;               // R + report
            else if (x.equals("RRR") || x.equals("RR73")) next = 5;    // done, send 73
            else if (x.equals("73")) {
                partner = other;
                note = "QSO with " + other + " complete";
                setEnabled(false);
                return true;
            } else next = 1;
        } else {
            other = t.length >= 2 ? t[1] : t[0];   // tail-end the sender
            next = 1;
        }
        other = other.replace("<", "").replace(">", "");
        if (!looksLikeCall(other)) return false;
        partner = other;
        report = d.snr;
        txHz = Math.max(200, Math.min(2900, txHz));
        long slotLen = d.ft4 ? 7500 : 15000;
        parity = (int) (1 - (d.slotMs / slotLen) % 2);
        select(next);
        repeats = 0;
        note = "";
        return true;
    }

    /** Called every 100 ms: queues the next transmission a moment before its slot. */
    void tick() {
        if (!enabled) return;
        if (!set.allowTx) {
            setEnabled(false);
            note = "Transmit is not allowed in Settings";
            return;
        }
        String text = message(selected);
        if (text.isEmpty()) {
            setEnabled(false);
            note = myCall().isEmpty() ? "Set your callsign in Settings first" : "Tap a station to answer first";
            return;
        }
        if (radio.transmitting) return;
        boolean ft4 = FtxDecoder.isFt4Dial(radio.dialHz);
        long slotLen = ft4 ? 7500 : 15000;
        long now = System.currentTimeMillis();
        long next = (now / slotLen + 1) * slotLen;
        if ((next / slotLen) % 2 != parity) return;
        if (next - now > 1000 || next == lastSlot) return;
        if (repeats >= MAX_REPEATS) {
            setEnabled(false);
            note = "Stopped after " + MAX_REPEATS + " tries (no change)";
            return;
        }
        byte[] tones = FtxDecoder.encode(text, ft4);
        if (tones == null) {
            setEnabled(false);
            note = "Cannot encode \"" + text + "\"";
            return;
        }
        lastSlot = next;
        repeats++;
        ctl.transmit(new RadioController.TxJob(tones, ft4, txHz, next + 500, text));
    }
}
