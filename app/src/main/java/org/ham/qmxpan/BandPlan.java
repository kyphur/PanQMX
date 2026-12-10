package org.ham.qmxpan;

/**
 * US (FCC Part 97) HF + 6 m privileges by licence class, and the usual FT8/FT4 dial frequencies.
 * Classes: E = Extra, A = Advanced, G = General, T = Technician.
 */
final class BandPlan {
    static final int CW = 0, CW_DATA = 1, PHONE = 2, ALL = 3, CHANNEL = 4;
    static final String[] CLASS_NAMES = {"Extra", "Advanced", "General", "Technician"};
    static final String CLASS_LETTERS = "EAGT";

    static final class Seg {
        final long lo, hi;
        final int type;
        final String classes;

        Seg(double loMhz, double hiMhz, int type, String classes) {
            this.lo = Math.round(loMhz * 1e6);
            this.hi = Math.round(hiMhz * 1e6);
            this.type = type;
            this.classes = classes;
        }

        boolean allows(int licence) {
            return classes.indexOf(CLASS_LETTERS.charAt(licence)) >= 0;
        }
    }

    static final Seg[] SEGS = {
            new Seg(1.800, 2.000, ALL, "EAG"),

            new Seg(3.500, 3.525, CW_DATA, "E"),
            new Seg(3.525, 3.600, CW_DATA, "EAG"),
            new Seg(3.525, 3.600, CW, "T"),
            new Seg(3.600, 3.700, PHONE, "E"),
            new Seg(3.700, 3.800, PHONE, "EA"),
            new Seg(3.800, 4.000, PHONE, "EAG"),

            new Seg(5.3305, 5.3333, CHANNEL, "EAG"),
            new Seg(5.3465, 5.3493, CHANNEL, "EAG"),
            new Seg(5.3570, 5.3598, CHANNEL, "EAG"),
            new Seg(5.3715, 5.3743, CHANNEL, "EAG"),
            new Seg(5.4035, 5.4063, CHANNEL, "EAG"),

            new Seg(7.000, 7.025, CW_DATA, "E"),
            new Seg(7.025, 7.125, CW_DATA, "EAG"),
            new Seg(7.025, 7.125, CW, "T"),
            new Seg(7.125, 7.175, PHONE, "EA"),
            new Seg(7.175, 7.300, PHONE, "EAG"),

            new Seg(10.100, 10.150, CW_DATA, "EAG"),

            new Seg(14.000, 14.025, CW_DATA, "E"),
            new Seg(14.025, 14.150, CW_DATA, "EAG"),
            new Seg(14.150, 14.175, PHONE, "E"),
            new Seg(14.175, 14.225, PHONE, "EA"),
            new Seg(14.225, 14.350, PHONE, "EAG"),

            new Seg(18.068, 18.110, CW_DATA, "EAG"),
            new Seg(18.110, 18.168, PHONE, "EAG"),

            new Seg(21.000, 21.025, CW_DATA, "E"),
            new Seg(21.025, 21.200, CW_DATA, "EAG"),
            new Seg(21.025, 21.200, CW, "T"),
            new Seg(21.200, 21.225, PHONE, "E"),
            new Seg(21.225, 21.275, PHONE, "EA"),
            new Seg(21.275, 21.450, PHONE, "EAG"),

            new Seg(24.890, 24.930, CW_DATA, "EAG"),
            new Seg(24.930, 24.990, PHONE, "EAG"),

            new Seg(28.000, 28.300, CW_DATA, "EAGT"),
            new Seg(28.300, 28.500, PHONE, "EAGT"),
            new Seg(28.500, 29.700, PHONE, "EAG"),

            new Seg(50.000, 50.100, CW, "EAGT"),
            new Seg(50.100, 54.000, ALL, "EAGT"),
    };

    /** Dial frequencies (USB) of the common FT8 and FT4 watering holes. */
    static final long[] FT8 = {1_840_000, 3_573_000, 5_357_000, 7_074_000, 10_136_000, 14_074_000,
            18_100_000, 21_074_000, 24_915_000, 28_074_000, 50_313_000};
    static final long[] FT4 = {3_575_000, 7_047_500, 10_140_000, 14_080_000, 18_104_000, 21_140_000,
            24_919_000, 28_180_000, 50_318_000};

    static String typeName(int t) {
        switch (t) {
            case CW: return "CW";
            case CW_DATA: return "CW / DATA";
            case PHONE: return "PHONE";
            case CHANNEL: return "60 m CH";
            default: return "ALL MODES";
        }
    }

    /** Bright colour for a segment type (ARGB). */
    static int colour(int t) {
        switch (t) {
            case CW: return 0xFF42A5F5;
            case CW_DATA: return 0xFF26C6A6;
            case PHONE: return 0xFFFFA726;
            default: return 0xFFBA68C8;
        }
    }

    /** True if hz lies inside any band (for any class). */
    static boolean inBand(long hz) {
        for (Seg s : SEGS) if (hz >= s.lo && hz <= s.hi) return true;
        return false;
    }
}
