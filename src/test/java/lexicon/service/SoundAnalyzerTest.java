package lexicon.service;

import lexicon.object.SoundTimeline;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.function.DoubleUnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class SoundAnalyzerTest {

    /** Raw sound made from a function of the time in seconds. */
    private static SoundTimeline analyze(int seconds, DoubleUnaryOperator sound) throws IOException {
        byte[] bytes = new byte[seconds * SoundAnalyzer.SAMPLE_RATE * 2];
        for (int sample = 0; sample < bytes.length / 2; sample++) {
            int value = (int) (sound.applyAsDouble((double) sample / SoundAnalyzer.SAMPLE_RATE) * 32_000);
            bytes[2 * sample] = (byte) value;
            bytes[2 * sample + 1] = (byte) (value >> 8);
        }
        return SoundAnalyzer.analyze(new ByteArrayInputStream(bytes), 300);
    }

    private static double tone(double frequency, double time) {
        return Math.sin(2 * Math.PI * frequency * time);
    }

    /** A bass drum: a low note that dies away quickly, {@code perSecond} times a second. */
    private static double drum(double perSecond, double time) {
        return 0.8 * tone(60, time) * Math.exp(-12 * (time % (1 / perSecond)));
    }

    @Test
    void findsEveryDrumHitUnderAMelody() throws IOException {
        SoundTimeline timeline = analyze(10, time -> drum(2, time) + 0.1 * tone(880, time));
        assertEquals(250, timeline.beats().length);
        assertEquals(20, timeline.beatsUntil(10_000), 1);
        assertEquals(4, timeline.beatsUntil(5_300) - timeline.beatsUntil(3_300));
        float atTheHit = SoundTimeline.peak(timeline.bass(), 3_000, 3_120);
        float beforeTheNext = SoundTimeline.peak(timeline.bass(), 3_360, 3_440);
        assertTrue(atTheHit > 0.9 && beforeTheNext < 0.3, atTheHit + " then " + beforeTheNext);
    }

    @Test
    void neverFlashesFasterThanThreeTimesASecond() throws IOException {
        SoundTimeline timeline = analyze(10, time -> drum(8, time));
        assertTrue(timeline.beatsUntil(10_000) <= 30, timeline.beatsUntil(10_000) + " beats in 10 seconds");
    }

    @Test
    void tellsLowNotesFromHighOnes() throws IOException {
        SoundTimeline timeline = analyze(4, time -> 0.5 * (time < 2 ? tone(80, time) : tone(2_000, time)));
        assertTrue(SoundTimeline.peak(timeline.bass(), 1_000, 1_500) > 0.9);
        assertTrue(SoundTimeline.peak(timeline.upper(), 1_000, 1_500) < 0.1);
        assertTrue(SoundTimeline.peak(timeline.bass(), 3_000, 3_500) < 0.1);
        assertTrue(SoundTimeline.peak(timeline.upper(), 3_000, 3_500) > 0.9);
    }

    @Test
    void silenceAndMissingSoundDoNothing() throws IOException {
        SoundTimeline silence = analyze(2, time -> 0);
        assertEquals(0, silence.beatsUntil(2_000));
        assertEquals(0, SoundTimeline.peak(silence.bass(), 0, 2_000));
        SoundTimeline nothing = analyze(0, time -> 0);
        assertEquals(0, nothing.beatsUntil(5_000));
        assertEquals(0, SoundTimeline.peak(nothing.upper(), 5_000, 5_200));
    }
}
