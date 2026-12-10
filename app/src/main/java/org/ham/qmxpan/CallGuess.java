package org.ham.qmxpan;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Picks the likely callsign out of decoded Morse text. */
final class CallGuess {
    // optional prefix like VE3/, a prefix (W, KD, 9A, E7), one digit, 1-4 letters, optional /P etc.
    private static final Pattern CALL = Pattern.compile(
            "(?<![A-Z0-9/])((?:[A-Z0-9]{1,4}/)?(?:[A-Z]{1,2}|\\d[A-Z]|[A-Z]\\d)\\d{1,2}[A-Z]{1,4}(?:/[A-Z0-9]{1,4})?)(?![A-Z0-9/])");

    /** Result: the call, and whether we are fairly sure of it. Null if nothing likely. */
    static final class Guess {
        final String call;
        final boolean sure;

        Guess(String call, boolean sure) {
            this.call = call;
            this.sure = sure;
        }
    }

    /**
     * @param text   decoded text
     * @param spots  current spots (may be null)
     * @param hz     frequency of the signal, to compare with spots
     */
    static Guess guess(String text, List<SpotFetcher.Spot> spots, long hz) {
        if (text == null || text.length() < 3) return null;
        Map<String, Integer> score = new HashMap<>();
        Matcher m = CALL.matcher(text);
        while (m.find()) {
            String c = m.group(1);
            int s = 1;
            int st = m.start(1);
            if (st >= 3 && text.startsWith("DE ", st - 3)) s += 3;   // "DE W1AW": this station
            score.merge(c, s, Integer::sum);
        }
        if (spots != null) {
            for (SpotFetcher.Spot sp : spots) {
                if (Math.abs(sp.hz - hz) <= 500 && score.containsKey(sp.call)) {
                    score.merge(sp.call, 10, Integer::sum);   // decoded call matches a spot here
                }
            }
        }
        String best = null;
        int bs = 0;
        for (Map.Entry<String, Integer> e : score.entrySet()) {
            if (e.getValue() > bs) {
                bs = e.getValue();
                best = e.getKey();
            }
        }
        if (best == null || bs < 2) return null;   // seen once only: too likely a mis-copy
        return new Guess(best, bs >= 4);
    }
}
