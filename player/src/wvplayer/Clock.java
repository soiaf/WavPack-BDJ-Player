/*
 * Clock - milliseconds that keep going steadily when the system clock is set.
 *
 * A console that starts with a wrong date may correct its clock from the network
 * while the disc runs (an Xbox Series X jumped by about 7 years during a benchmark).
 * Timeouts and speed reports measured across such a jump would be wrong, so they
 * use this instead: a jump backwards, or forwards by more than a minute between two
 * readings, counts as no time passing. The display clock thread reads it twice a
 * second, so real time between readings is never that long.
 *
 * Java 1.3-level code.
 */
package wvplayer;

final class Clock {

    private static long last = -1;      // the last system reading
    private static long offset = 0;     // added to the system reading

    private Clock() {}

    static long now() {
        return step(System.currentTimeMillis());
    }

    /** One reading of the system clock (separate so a test can feed it jumps). */
    static synchronized long step(long raw) {
        if (last >= 0) {
            long d = raw - last;
            if (d < 0 || d > 60000) {
                offset -= d;            // the clock was set: carry on from the last reading
            }
        }
        last = raw;
        return raw + offset;
    }
}
