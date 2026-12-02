package dev.phonemic;

/**
 * Turns 16-bit little-endian mono PCM at a low rate (8 or 16 kHz, what a
 * Bluetooth headset microphone delivers) into a higher one (44.1 kHz, what the
 * PC side expects) by linear interpolation. Keeps its position between calls,
 * so the result does not depend on how the input was cut into chunks.
 */
final class Upsampler {
    private final double step; // input samples consumed per output sample, below 1
    private double frac = 0;   // position between the previous input sample and the next one
    private int prev = 0;      // last input sample of the previous call

    Upsampler(int inRate, int outRate) {
        if (inRate <= 0 || outRate <= inRate) {
            throw new IllegalArgumentException("output rate must be higher than the input rate");
        }
        step = (double) inRate / outRate;
    }

    /** A buffer size that is always large enough for process() on this many input bytes. */
    int maxOutBytes(int inBytes) {
        return 2 * ((int) ((inBytes / 2) / step) + 4);
    }

    /** Converts inBytes of input into out and returns the number of bytes written. */
    int process(byte[] in, int inBytes, byte[] out) {
        int n = inBytes / 2;
        int o = 0;
        int idx = -1; // the sequence is prev (index -1), then in[0..n-1]
        double f = frac;
        while (idx + 1 <= n - 1) {
            int a = idx < 0 ? prev : sample(in, idx);
            int b = sample(in, idx + 1);
            int v = (int) Math.round(a + (b - a) * f);
            out[o++] = (byte) v;
            out[o++] = (byte) (v >> 8);
            f += step;
            if (f >= 1.0) {
                f -= 1.0;
                idx++;
            }
        }
        frac = f;
        if (n > 0) {
            prev = sample(in, n - 1);
        }
        return o;
    }

    private static int sample(byte[] b, int i) {
        return (short) ((b[2 * i] & 0xFF) | (b[2 * i + 1] << 8));
    }
}
