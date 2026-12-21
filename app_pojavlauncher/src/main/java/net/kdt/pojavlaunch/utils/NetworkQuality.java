package net.kdt.pojavlaunch.utils;

/**
 * Turns a series of latency probes into the numbers that matter for online play:
 * average ping, jitter (how much it jumps around) and packet loss. Pure logic, no Android classes.
 *
 * Average ping alone hides the real problem: a link that averages 60 ms but swings between 30 and 200 ms
 * feels worse than a steady 90 ms one. Jitter and lost probes show that.
 */
public final class NetworkQuality {
    /** How many probes the quality test sends. */
    public static final int TEST_PROBES = 20;
    /** Pause between two probes, in milliseconds. */
    public static final long TEST_INTERVAL_MS = 300;

    public enum Rating { GREAT, GOOD, OKAY, BAD }

    public static final class Summary {
        public final int sent;
        public final int lost;
        public final int min;
        public final int max;
        public final int avg;
        /** Mean change between two probes that followed each other, in ms. */
        public final int jitter;
        public final Rating rating;

        Summary(int sent, int lost, int min, int max, int avg, int jitter, Rating rating) {
            this.sent = sent;
            this.lost = lost;
            this.min = min;
            this.max = max;
            this.avg = avg;
            this.jitter = jitter;
            this.rating = rating;
        }

        /** True when not a single probe got through. */
        public boolean unreachable() {
            return sent == 0 || lost >= sent;
        }

        public int lossPercent() {
            return sent == 0 ? 100 : lost * 100 / sent;
        }
    }

    private NetworkQuality() {}

    /** @param samples one entry per probe: the time in milliseconds, or -1 when the probe failed */
    public static Summary summarize(long[] samples) {
        int sent = samples == null ? 0 : samples.length;
        int ok = 0;
        long sum = 0;
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        long jitterSum = 0;
        int jitterCount = 0;
        long previous = -1;
        for (int i = 0; i < sent; i++) {
            long value = samples[i];
            if (value < 0) continue;
            ok++;
            sum += value;
            min = Math.min(min, value);
            max = Math.max(max, value);
            if (previous >= 0) {
                jitterSum += Math.abs(value - previous);
                jitterCount++;
            }
            previous = value;
        }
        if (ok == 0) return new Summary(sent, sent, 0, 0, 0, 0, Rating.BAD);

        int avg = (int) Math.round((double) sum / ok);
        int jitter = jitterCount == 0 ? 0 : (int) Math.round((double) jitterSum / jitterCount);
        int lost = sent - ok;
        int lossPercent = lost * 100 / sent;
        return new Summary(sent, lost, (int) min, (int) max, avg, jitter, rate(avg, jitter, lossPercent));
    }

    /** True when the link is steady enough that only a high ping would be worth a tip. */
    public static boolean isUnstable(Summary summary) {
        return summary.rating == Rating.OKAY || summary.rating == Rating.BAD;
    }

    /**
     * With 20 probes one lost probe is already 5 percent, and a single timeout can be a one-off, so one
     * loss only counts as "shaky"; two or more (10 percent) is bad.
     */
    static Rating rate(int avg, int jitter, int lossPercent) {
        if (lossPercent >= 10 || avg >= 200 || jitter >= 60) return Rating.BAD;
        if (lossPercent >= 1 || avg >= 120 || jitter >= 30) return Rating.OKAY;
        if (avg >= 50 || jitter >= 12) return Rating.GOOD;
        return Rating.GREAT;
    }
}
