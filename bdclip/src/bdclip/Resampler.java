/*
 * Resampler - rational-ratio polyphase resampler (Kaiser-windowed sinc).
 *
 * Used to turn 44.1 kHz audio into 48 kHz (ratio 160/147), which Blu-ray LPCM
 * requires. The state is kept between calls, so consecutive tracks fed through
 * one Resampler join without a gap or click.
 *
 * Java 1.3-level code, float arithmetic.
 *
 * Speed: for 64-tap stereo there are two ways of computing each output, with the
 * same additions in the same order, so the output is bit-identical either way. The
 * plain loop suits players with a JIT compiler; one long expression (dot64) needs
 * about a third fewer bytecodes and suits players that interpret Java (PS5, Xbox).
 * The first Resampler created times both for a fraction of a second and every
 * Resampler then uses the faster one.
 */
package bdclip;

public class Resampler {

    private final int up, down;            // output rate / input rate = up / down
    private final int taps;                // filter taps per phase (input samples per output)
    private final int channels;
    private final float[][] coef;          // [phase][tap]
    private final float[][] hist;          // per channel ring of the last 'taps' input samples
    private int histPos = 0;
    private long inCount = 0;              // input samples consumed (per channel)
    private long outCount = 0;             // output samples produced
    private final int delay;               // group delay in input samples
    private boolean useDot64;              // which bit-identical method emit() uses

    /** 0 = not yet timed, 1 = loop was faster, 2 = dot64 was faster. */
    private static int fastMode = 0;

    /**
     * @param inRate    e.g. 44100
     * @param outRate   e.g. 48000
     * @param channels  interleaved channel count
     * @param taps      taps per phase (e.g. 64; more = sharper filter, more CPU)
     */
    public Resampler(int inRate, int outRate, int channels, int taps) {
        int g = gcd(inRate, outRate);
        this.up = outRate / g;
        this.down = inRate / g;
        this.taps = taps;
        this.channels = channels;
        this.delay = taps / 2;
        this.coef = new float[up][taps];
        this.hist = new float[channels][2 * taps];

        // Prototype low-pass at the upsampled rate (inRate * up), cutoff at the lower
        // Nyquist (22.05 kHz for 44.1 -> 48). With 64 taps/phase and beta 9 the
        // transition is ~4 kHz wide: flat to ~20 kHz, >= ~90 dB from ~24 kHz, so
        // images of the 44.1 kHz spectrum cannot fold back into the audible band.
        double nyq = 0.5 * Math.min(inRate, outRate);
        double fc = nyq / ((double) inRate * up);             // normalised to upsampled rate
        int len = taps * up;
        double beta = 9.0;                                    // ~90 dB stopband
        double i0b = bessel0(beta);
        double centre = (len - 1) / 2.0;
        for (int n = 0; n < len; n++) {
            double x = n - centre;
            double sinc = (x == 0) ? 2 * fc : Math.sin(2 * Math.PI * fc * x) / (Math.PI * x);
            double r = 2.0 * n / (len - 1) - 1.0;
            double w = bessel0(beta * Math.sqrt(Math.max(0, 1 - r * r))) / i0b;
            // gain 'up' compensates for zero-stuffing; phase p uses n = p + k*up
            coef[n % up][n / up] = (float) (sinc * w * up);
        }
        for (int p = 0; p < up; p++) {                        // exact unity gain on every phase
            double sum = 0;
            for (int k = 0; k < taps; k++) sum += coef[p][k];
            for (int k = 0; k < taps; k++) coef[p][k] = (float) (coef[p][k] / sum);
        }
        if (channels == 2 && taps == 64) {
            useDot64 = (chooseMode(this) == 2);
        }
    }

    /** A copy for timing: shares the (read-only) coefficients, fresh history. */
    private Resampler(Resampler src) {
        this.up = src.up;
        this.down = src.down;
        this.taps = src.taps;
        this.channels = src.channels;
        this.delay = src.delay;
        this.coef = src.coef;
        this.hist = new float[channels][2 * taps];
    }

    private static synchronized int chooseMode(Resampler model) {
        if (fastMode == 0) {
            fastMode = timeBoth(model);
        }
        return fastMode;
    }

    /**
     * Resample noise both ways, alternating, three rounds of about 30 ms each, and
     * compare the last two rounds (the first lets a JIT compile both). About 0.2 s,
     * once per run. Uses currentTimeMillis, as System.nanoTime is not in Java 1.3; a
     * round in which the system clock is set (a jump) is measured again.
     */
    private static int timeBoth(Resampler model) {
        Resampler t = new Resampler(model);
        float[] in = new float[441 * 2];
        int seed = 12345;
        for (int i = 0; i < in.length; i++) {
            seed = seed * 1103515245 + 12345;
            in[i] = ((seed >> 8) & 0xffff) / 65536.0f * 0.2f - 0.1f;
        }
        float[] out = new float[(441 * 160 / 147 + 4) * 2];
        long loopBatches = 0, loopMs = 0, dotBatches = 0, dotMs = 0;
        int bad = 0;
        for (int round = 0; round < 3; round++) {
            for (int m = 0; m < 2; m++) {
                t.useDot64 = (m == 1);
                long start = System.currentTimeMillis();
                long now;
                while ((now = System.currentTimeMillis()) == start) { }  // start on a tick
                start = now;
                long n = 0;
                do {
                    t.process(in, 441, out);
                    n++;
                    now = System.currentTimeMillis();
                } while (now - start < 30 && now >= start);
                if (now < start || now - start > 1000) {
                    // the system clock was set during this measurement: run the round again
                    if (++bad > 5) return 2;     // keep failing: the no-JIT choice, never slow
                    round--;
                    break;
                }
                if (round > 0) {
                    if (m == 1) { dotBatches += n; dotMs += now - start; }
                    else { loopBatches += n; loopMs += now - start; }
                }
            }
        }
        // faster = more batches per millisecond (cross-multiplied to stay in integers)
        return (dotBatches * loopMs > loopBatches * dotMs) ? 2 : 1;
    }

    /** Which method the timing picked: 0 not yet timed, 1 loop, 2 one expression. */
    public static int getFastMode() { return fastMode; }

    /**
     * Feed interleaved samples (any scale) and receive interleaved output.
     *
     * @param in      interleaved input
     * @param frames  input frames in 'in'
     * @param out     output buffer; needs room for at least frames*up/down + 2 frames
     * @return output frames written
     */
    public int process(float[] in, int frames, float[] out) {
        int o = 0;
        for (int f = 0; f < frames; f++) {
            for (int c = 0; c < channels; c++) {
                float v = in[f * channels + c];
                hist[c][histPos] = v;                         // stored twice so any window of
                hist[c][histPos + taps] = v;                  // 'taps' samples is contiguous
            }
            histPos = (histPos + 1) % taps;
            inCount++;
            o = emit(out, o);
        }
        return o / channels;
    }

    /** Push 'delay' zeros through so the tail of the last track comes out. */
    public int flush(float[] out) {
        int o = 0;
        for (int f = 0; f < delay + 1; f++) {
            for (int c = 0; c < channels; c++) {
                hist[c][histPos] = 0;
                hist[c][histPos + taps] = 0;
            }
            histPos = (histPos + 1) % taps;
            inCount++;
            o = emit(out, o);
        }
        return o / channels;
    }

    /** Produce every output sample whose input position is now available. */
    private int emit(float[] out, int o) {
        // output n sits at input position n*down/up; it needs input up to that + delay
        while (true) {
            long num = outCount * down;                       // position * up
            long base = num / up;                             // integer input index
            int phase = (int) (num - base * up);
            if (base + delay >= inCount) break;
            // newest sample (index inCount-1) is at histPos-1 (+taps); the one we need,
            // base+delay, is 'back' samples older. Coefficients run newest -> oldest,
            // so walk the contiguous window backwards.
            int back = (int) (inCount - 1 - (base + delay));
            int newestPos = histPos - 1 + taps - back;        // in [0, 2*taps)
            float[] h = coef[phase];
            if (useDot64) {
                out[o++] = dot64(h, hist[0], newestPos);
                out[o++] = dot64(h, hist[1], newestPos);
            } else if (channels == 2 && (taps & 3) == 0) {
                // both channels in one pass, unrolled by 4; same additions in the same
                // order as the plain loop below, so the output is bit-identical (just
                // far fewer bytecodes per sample on players without a JIT)
                float[] xl = hist[0], xr = hist[1];
                float al = 0, ar = 0;
                int j = newestPos;
                for (int k = 0; k < taps; k += 4) {
                    float h0 = h[k], h1 = h[k + 1], h2 = h[k + 2], h3 = h[k + 3];
                    al += h0 * xl[j];
                    ar += h0 * xr[j];
                    al += h1 * xl[j - 1];
                    ar += h1 * xr[j - 1];
                    al += h2 * xl[j - 2];
                    ar += h2 * xr[j - 2];
                    al += h3 * xl[j - 3];
                    ar += h3 * xr[j - 3];
                    j -= 4;
                }
                out[o++] = al;
                out[o++] = ar;
            } else {
                for (int c = 0; c < channels; c++) {
                    float[] x = hist[c];
                    float acc = 0;
                    int j = newestPos;
                    for (int k = 0; k < taps; k++) {
                        acc += h[k] * x[j--];
                    }
                    out[o++] = acc;
                }
            }
            outCount++;
        }
        return o;
    }

    /**
     * 64-tap dot product, newest sample first, as one expression so the running sum
     * stays on the operand stack. Same additions in the same order as the loop above.
     */
    private static float dot64(float[] h, float[] x, int j) {
        return 0f
            + h[0] * x[j]
            + h[1] * x[j - 1]
            + h[2] * x[j - 2]
            + h[3] * x[j - 3]
            + h[4] * x[j - 4]
            + h[5] * x[j - 5]
            + h[6] * x[j - 6]
            + h[7] * x[j - 7]
            + h[8] * x[j - 8]
            + h[9] * x[j - 9]
            + h[10] * x[j - 10]
            + h[11] * x[j - 11]
            + h[12] * x[j - 12]
            + h[13] * x[j - 13]
            + h[14] * x[j - 14]
            + h[15] * x[j - 15]
            + h[16] * x[j - 16]
            + h[17] * x[j - 17]
            + h[18] * x[j - 18]
            + h[19] * x[j - 19]
            + h[20] * x[j - 20]
            + h[21] * x[j - 21]
            + h[22] * x[j - 22]
            + h[23] * x[j - 23]
            + h[24] * x[j - 24]
            + h[25] * x[j - 25]
            + h[26] * x[j - 26]
            + h[27] * x[j - 27]
            + h[28] * x[j - 28]
            + h[29] * x[j - 29]
            + h[30] * x[j - 30]
            + h[31] * x[j - 31]
            + h[32] * x[j - 32]
            + h[33] * x[j - 33]
            + h[34] * x[j - 34]
            + h[35] * x[j - 35]
            + h[36] * x[j - 36]
            + h[37] * x[j - 37]
            + h[38] * x[j - 38]
            + h[39] * x[j - 39]
            + h[40] * x[j - 40]
            + h[41] * x[j - 41]
            + h[42] * x[j - 42]
            + h[43] * x[j - 43]
            + h[44] * x[j - 44]
            + h[45] * x[j - 45]
            + h[46] * x[j - 46]
            + h[47] * x[j - 47]
            + h[48] * x[j - 48]
            + h[49] * x[j - 49]
            + h[50] * x[j - 50]
            + h[51] * x[j - 51]
            + h[52] * x[j - 52]
            + h[53] * x[j - 53]
            + h[54] * x[j - 54]
            + h[55] * x[j - 55]
            + h[56] * x[j - 56]
            + h[57] * x[j - 57]
            + h[58] * x[j - 58]
            + h[59] * x[j - 59]
            + h[60] * x[j - 60]
            + h[61] * x[j - 61]
            + h[62] * x[j - 62]
            + h[63] * x[j - 63];
    }

    public long getOutputFrames() { return outCount; }

    /**
     * Start in the middle of a stream: the next output sample is outIndex, and the
     * next input fed is inIndex. Output is identical to an uninterrupted run as
     * long as inIndex <= firstInputFor(outIndex).
     */
    public void startAt(long outIndex, long inIndex) {
        for (int c = 0; c < channels; c++) {
            for (int i = 0; i < hist[c].length; i++) hist[c][i] = 0;
        }
        histPos = 0;
        outCount = outIndex;
        inCount = inIndex;
    }

    /** Earliest input sample that output sample outIndex depends on. */
    public long firstInputFor(long outIndex) {
        return outIndex * down / up + delay - taps + 1;
    }

    /** Output samples produced for inFrames input samples, including flush(). */
    public static long outputLength(long inFrames, int inRate, int outRate) {
        int g = gcd(inRate, outRate);
        long up = outRate / g, down = inRate / g;
        return ((inFrames + 1) * up + down - 1) / down;
    }

    private static int gcd(int a, int b) {
        while (b != 0) { int t = a % b; a = b; b = t; }
        return a;
    }

    private static double bessel0(double x) {
        double sum = 1, term = 1, y = x * x / 4;
        for (int k = 1; k < 50; k++) {
            term *= y / (k * k);
            sum += term;
            if (term < 1e-12 * sum) break;
        }
        return sum;
    }
}
