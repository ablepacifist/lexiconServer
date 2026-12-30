package lexicon.service;

import lexicon.object.SoundTimeline;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/** Finds the beats and the loudness of low and high notes in raw sound (mono, 16-bit little endian). */
public final class SoundAnalyzer {

    public static final int SAMPLE_RATE = 22_050;

    private static final int SAMPLES_PER_FRAME = SAMPLE_RATE / SoundTimeline.FRAMES_PER_SECOND;
    private static final int WINDOW_SIZE = 1024;
    private static final int BASS_FROM = bin(25);
    private static final int BASS_TO = bin(160);
    private static final int UPPER_TO = bin(8_000);
    /**
     * Three flashes a second at most: faster flashing can trigger seizures in people with
     * photosensitive epilepsy.
     */
    private static final int FRAMES_BETWEEN_BEATS = (int) Math.ceil(SoundTimeline.FRAMES_PER_SECOND / 3.0);
    /** A beat has to stand out from about this much sound before and after it. */
    private static final int NEARBY_FRAMES = SoundTimeline.FRAMES_PER_SECOND;
    private static final float QUIETEST_SOUND = 0.002f;

    private SoundAnalyzer() {
    }

    public static SoundTimeline analyze(InputStream sound, int longestSeconds) throws IOException {
        int longest = longestSeconds * SoundTimeline.FRAMES_PER_SECOND;
        float[] bass = new float[longest];
        float[] upper = new float[longest];
        float[] rise = new float[longest];
        float[] window = new float[WINDOW_SIZE];
        float[] previous = new float[UPPER_TO];
        byte[] incoming = new byte[SAMPLES_PER_FRAME * 2];
        int frames = 0;
        while (frames < longest && sound.readNBytes(incoming, 0, incoming.length) == incoming.length) {
            System.arraycopy(window, SAMPLES_PER_FRAME, window, 0, WINDOW_SIZE - SAMPLES_PER_FRAME);
            for (int sample = 0; sample < SAMPLES_PER_FRAME; sample++) {
                int value = (incoming[2 * sample] & 0xff) | incoming[2 * sample + 1] << 8;
                window[WINDOW_SIZE - SAMPLES_PER_FRAME + sample] = value / 32768f;
            }
            float[] strengths = strengthByFrequency(window);
            for (int bin = BASS_FROM; bin < UPPER_TO; bin++) {
                boolean isBass = bin < BASS_TO;
                float power = strengths[bin] * strengths[bin];
                if (isBass) {
                    bass[frames] += power;
                } else {
                    upper[frames] += power;
                }
                // Low notes carry the beat; the rest counts a little, for songs without a bass drum
                rise[frames] += Math.max(0, strengths[bin] - previous[bin]) * (isBass ? 1 : 0.05f);
                previous[bin] = strengths[bin];
            }
            bass[frames] = (float) Math.sqrt(bass[frames]);
            upper[frames] = (float) Math.sqrt(upper[frames]);
            frames++;
        }
        return new SoundTimeline(relativeToLoudest(Arrays.copyOf(bass, frames)),
                relativeToLoudest(Arrays.copyOf(upper, frames)), countBeats(Arrays.copyOf(rise, frames)));
    }

    /** Scales to 0..1, ignoring the few loudest frames so one bang doesn't make everything else look quiet. */
    private static float[] relativeToLoudest(float[] levels) {
        float[] sorted = levels.clone();
        Arrays.sort(sorted);
        float loud = levels.length == 0 ? 0 : sorted[(int) (levels.length * 0.95)];
        for (int frame = 0; frame < levels.length; frame++) {
            levels[frame] = loud < QUIETEST_SOUND ? 0 : Math.min(1, levels[frame] / loud);
        }
        return levels;
    }

    private static int[] countBeats(float[] rise) {
        int[] beats = new int[rise.length];
        int count = 0;
        int lastBeat = -FRAMES_BETWEEN_BEATS;
        for (int frame = 0; frame < rise.length; frame++) {
            float average = 0;
            int from = Math.max(0, frame - NEARBY_FRAMES);
            int to = Math.min(rise.length, frame + NEARBY_FRAMES);
            for (int nearby = from; nearby < to; nearby++) {
                average += rise[nearby] / (to - from);
            }
            boolean highest = (frame == 0 || rise[frame] > rise[frame - 1])
                    && (frame == rise.length - 1 || rise[frame] >= rise[frame + 1]);
            if (highest && rise[frame] > QUIETEST_SOUND && rise[frame] > 1.6f * average
                    && frame - lastBeat >= FRAMES_BETWEEN_BEATS) {
                count++;
                lastBeat = frame;
            }
            beats[frame] = count;
        }
        return beats;
    }

    private static int bin(int frequency) {
        return Math.round((float) frequency * WINDOW_SIZE / SAMPLE_RATE);
    }

    /** A fast Fourier transform of the window, with its edges faded out. */
    private static float[] strengthByFrequency(float[] window) {
        double[] real = new double[WINDOW_SIZE];
        double[] imaginary = new double[WINDOW_SIZE];
        for (int sample = 0; sample < WINDOW_SIZE; sample++) {
            double fade = 0.5 - 0.5 * Math.cos(2 * Math.PI * sample / WINDOW_SIZE);
            real[Integer.reverse(sample) >>> (32 - Integer.numberOfTrailingZeros(WINDOW_SIZE))] = window[sample] * fade;
        }
        for (int size = 2; size <= WINDOW_SIZE; size *= 2) {
            for (int offset = 0; offset < size / 2; offset++) {
                double cosine = Math.cos(-2 * Math.PI * offset / size);
                double sine = Math.sin(-2 * Math.PI * offset / size);
                for (int even = offset; even < WINDOW_SIZE; even += size) {
                    int odd = even + size / 2;
                    double oddReal = real[odd] * cosine - imaginary[odd] * sine;
                    double oddImaginary = real[odd] * sine + imaginary[odd] * cosine;
                    real[odd] = real[even] - oddReal;
                    imaginary[odd] = imaginary[even] - oddImaginary;
                    real[even] += oddReal;
                    imaginary[even] += oddImaginary;
                }
            }
        }
        float[] strengths = new float[UPPER_TO];
        for (int bin = 0; bin < UPPER_TO; bin++) {
            strengths[bin] = (float) (Math.hypot(real[bin], imaginary[bin]) * 4 / WINDOW_SIZE);
        }
        return strengths;
    }
}
