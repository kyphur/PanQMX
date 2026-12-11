package org.ham.qmxpan;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * FT8/FT4 transmit side, WSJT-X style: the six standard messages, which one
 * goes next, on which frequency and in which time slot (first = :00/:30,
 * second = :15/:45 for FT8). Runs on the UI thread; the radio controller does
 * the actual keying.
 *
 * Auto-sequencing (Settings.ftxAutoSeq): after each of the other station's
 * slots the next message is picked from what they sent, as in WSJT-X:
 * CQ -> caller's grid -> report -> R+report -> RR73 -> 73. The QSO is logged
 * (ADIF) when RR73 or 73 is sent or received, and transmit switches off once
 * it is over.
 *
 * Safety: nothing is sent unless "Allow transmit" is on in Settings AND the
 * TX button is on; transmission stops by itself after {@link #MAX_REPEATS}
 * tries of the same message.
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
    private final AdifLog log;

    String partner = "";
    String theirGrid = "";
    String rcvd = "";          // report they sent us, e.g. "-07"
    int report = -10;          // what we heard them at (dB)
    int selected = 0;          // index into NAMES
    int txHz = 1500;
    int parity = 0;            // 0 = first (even) slots, 1 = second (odd)
    boolean enabled;
    int repeats;
    String note = "";          // message for the UI
    private long qsoStartMs;
    private boolean logged;
    private long queuedSlot = -1;
    private String queuedText = "";
    /** RR73 or 73 has gone out: wait one of their slots before deciding we are done. */
    private boolean awaitingEnd;
    private long finalSlot = -1;

    FtxQso(Settings set, RadioState radio, RadioController ctl, AdifLog log) {
        this.set = set;
        this.radio = radio;
        this.ctl = ctl;
        this.log = log;
    }

    String myCall() {
        return set.myCall.trim().toUpperCase(Locale.US);
    }

    String myGrid() {
        String g = set.myGrid.trim().toUpperCase(Locale.US);
        return g.length() >= 4 ? g.substring(0, 4) : g;
    }

    private static String rpt(int db) {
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

    /** The operator picked a message button. */
    void select(int i) {
        if (i != selected) repeats = 0;
        selected = i;
        awaitingEnd = false;
    }

    /** Turns transmitting on or off (off also stops a transmission in progress). */
    void setEnabled(boolean on) {
        enabled = on;
        repeats = 0;
        queuedSlot = -1;
        queuedText = "";
        awaitingEnd = false;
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
        c = strip(c);
        return looksLikeCall(c) ? c : "";
    }

    private static boolean looksLikeCall(String t) {
        return t.matches("[A-Z0-9/<>.]{3,13}") && t.matches(".*\\d.*") && t.matches(".*[A-Z].*");
    }

    private static String strip(String c) {
        return c.replace("<", "").replace(">", "");
    }

    private static boolean isGrid(String x) {
        return x.matches("[A-R]{2}\\d{2}") && !x.equals("RR73");
    }

    /** A (possibly new) QSO with {@code call}; d is the message that started it. */
    private void startQso(String call, FtxDecoder.Decode d) {
        if (!call.equals(partner) || selected == 0 || logged) {
            theirGrid = "";
            rcvd = "";
            logged = false;
            qsoStartMs = System.currentTimeMillis();
        }
        partner = call;
        report = d.snr;
    }

    /**
     * A decoded line was tapped: answer it like WSJT-X does on a double-click -
     * pick the partner, the report, the slot (the other one from theirs) and
     * the right next message. Returns false if there was nothing to answer.
     */
    boolean answer(FtxDecoder.Decode d) {
        return react(d, true);
    }

    /**
     * Works out the reply to one message. Manual (a tapped line): anything goes, as in
     * WSJT-X. Automatic: only messages to us - from anyone while we call CQ, otherwise
     * only from the station we are working.
     */
    private boolean react(FtxDecoder.Decode d, boolean manual) {
        String[] t = d.text.trim().toUpperCase(Locale.US).split("\\s+");
        if (t.length < 2) return false;
        String me = myCall();
        String other;
        int next;
        if (t[0].equals("CQ")) {
            if (!manual) return false;
            int k = 1;
            if (t.length > 2 && !looksLikeCall(t[1])) k = 2;   // CQ DX / CQ POTA ...
            if (k >= t.length) return false;
            other = strip(t[k]);
            if (!looksLikeCall(other) || other.equals(me)) return false;
            startQso(other, d);
            String last = t[t.length - 1];
            if (t.length > k + 1 && isGrid(last)) theirGrid = last;
            next = 1;
        } else if (!me.isEmpty() && t[0].equals(me)) {
            other = strip(t[1]);
            if (!looksLikeCall(other) || other.equals(me)) return false;
            String x = t.length > 2 ? t[2] : "";
            boolean opening = isGrid(x) || x.isEmpty() || x.matches("[+-]\\d{2}");
            if (!manual) {
                boolean cq = selected == 0;
                if (cq && !opening) return false;          // a stray end-of-QSO message
                if (!cq && !other.equals(partner)) return false;
            }
            if (!other.equals(partner) || selected == 0) startQso(other, d);
            if (isGrid(x)) {                                  // they answered my CQ
                theirGrid = x;
                next = 2;
            } else if (x.matches("[+-]\\d{2}")) {             // they sent my report
                rcvd = x;
                next = 3;
            } else if (x.matches("R[+-]\\d{2}")) {            // R + report
                rcvd = x.substring(1);
                next = 4;
            } else if (x.equals("RRR") || x.equals("RR73")) { // done: send 73
                next = 5;
            } else if (x.equals("73")) {
                finish();
                return true;
            } else {
                next = 2;                                     // a bare call: send a report
            }
        } else {
            if (!manual) return false;
            other = strip(t[1]);                              // tail-end the sender
            if (!looksLikeCall(other) || other.equals(me)) return false;
            startQso(other, d);
            next = 1;
        }
        long slotLen = d.ft4 ? 7500 : 15000;
        parity = (int) (1 - (d.slotMs / slotLen) % 2);
        if (next != selected || manual) repeats = 0;
        selected = next;
        awaitingEnd = false;
        note = "";
        return true;
    }

    /**
     * Called (UI thread) after each decoding pass of a slot, with the messages new in it.
     * Does nothing unless auto-sequencing and TX are on.
     */
    void onSlot(long slotMs, boolean ft4, List<FtxDecoder.Decode> fresh, boolean early) {
        if (!set.ftxAutoSeq || !enabled) return;
        String me = myCall();
        if (me.isEmpty()) return;
        long slotLen = ft4 ? 7500 : 15000;
        if ((slotMs / slotLen) % 2 == parity) return;   // our own slot (we may hear ourselves)
        List<FtxDecoder.Decode> mine = new ArrayList<>();
        for (FtxDecoder.Decode d : fresh) {
            if ((d.text.trim().toUpperCase(Locale.US) + " ").startsWith(me + " ")) mine.add(d);
        }
        mine.sort((a, b) -> Integer.compare(b.snr, a.snr));   // strongest caller first
        for (FtxDecoder.Decode d : mine) {
            String[] t = d.text.trim().toUpperCase(Locale.US).split("\\s+");
            if (t.length < 2) continue;
            String x = t.length > 2 ? t[2] : "";
            if (awaitingEnd) {
                if (!strip(t[1]).equals(partner)) continue;
                if (x.equals("73") || x.equals("RR73") || x.equals("RRR")) {
                    finish();
                    return;
                }
                if (selected == 4 && x.matches("R[+-]\\d{2}")) {   // they did not get our RR73
                    awaitingEnd = false;
                    note = partner + " repeated - sending RR73 again";
                }
                continue;
            }
            if (react(d, false)) return;
        }
        // nothing back after our RR73 / 73: the QSO is over
        if (awaitingEnd && !early && slotMs >= finalSlot) finish();
    }

    /** QSO over: log it (once) and stop transmitting. */
    private void finish() {
        String who = partner;
        boolean ok = logQso();
        setEnabled(false);
        note = "QSO with " + who + " complete" + (ok ? " - logged (" + log.count() + " in log)" : "");
    }

    /** Logs the QSO if it has not been logged yet. Returns true if it is in the log. */
    private boolean logQso() {
        if (logged) return true;
        if (partner.isEmpty()) return false;
        AdifLog.Qso q = new AdifLog.Qso();
        q.call = partner;
        q.grid = theirGrid;
        q.rstSent = rpt(report);
        q.rstRcvd = rcvd;
        q.myCall = myCall();
        q.myGrid = myGrid();
        q.freqHz = radio.dialHz + txHz;
        q.ft4 = FtxDecoder.isFt4Dial(radio.dialHz);
        q.offMs = System.currentTimeMillis();
        q.onMs = qsoStartMs > 0 ? qsoStartMs : q.offMs;
        logged = log.add(q);
        return logged;
    }

    /**
     * Called every 100 ms: queues the next transmission from 1 s before its slot, and
     * re-queues it (up to 0.15 s after the slot starts, before the radio thread takes
     * it) if a decode changed the message.
     */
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
        long target = (now + 1000) / slotLen * slotLen;   // the slot boundary coming up (or just past)
        if (now < target - 1000 || now > target + 150) return;
        if ((target / slotLen) % 2 != parity) return;
        if (awaitingEnd && target != queuedSlot) return;   // waiting to hear if they got our RR73/73
        if (target == queuedSlot && text.equals(queuedText)) return;
        boolean first = target != queuedSlot;
        if (first && repeats >= MAX_REPEATS) {
            setEnabled(false);
            note = "Stopped after " + MAX_REPEATS + " tries (no reply)";
            return;
        }
        byte[] tones = FtxDecoder.encode(text, ft4);
        if (tones == null) {
            setEnabled(false);
            note = "Cannot encode \"" + text + "\"";
            return;
        }
        if (first || repeats == 0) repeats++;
        queuedSlot = target;
        queuedText = text;
        if (selected == 4 || selected == 5) {   // RR73 / 73: the QSO is complete - log it now
            awaitingEnd = set.ftxAutoSeq;
            finalSlot = target + slotLen;
            if (logQso()) note = "Logged " + partner + " (" + log.count() + " in log)";
        } else {
            awaitingEnd = false;
        }
        ctl.transmit(new RadioController.TxJob(tones, ft4, txHz, target + 500, text));
    }
}
