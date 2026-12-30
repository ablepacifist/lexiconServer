package lexicon.object;

/**
 * How a stretch of sound feels over time, ready to be looked up while it plays.
 *
 * @param bass  how strong the low notes are in each frame, 0 to 1
 * @param upper the same for everything above them
 * @param beats how many beats there have been up to and including each frame
 */
public record SoundTimeline(float[] bass, float[] upper, int[] beats) {

    public static final int FRAMES_PER_SECOND = 25;

    /** The strongest moment of {@code levels} in a window, so a short hit between two looks isn't missed. */
    public static float peak(float[] levels, long fromMillis, long toMillis) {
        float highest = 0;
        for (int frame = frameAt(fromMillis); frame <= frameAt(toMillis) && frame < levels.length; frame++) {
            highest = Math.max(highest, levels[frame]);
        }
        return highest;
    }

    public int beatsUntil(long millis) {
        return beats.length == 0 ? 0 : beats[Math.min(frameAt(millis), beats.length - 1)];
    }

    public boolean isOverAt(long millis) {
        return frameAt(millis) >= beats.length;
    }

    private static int frameAt(long millis) {
        return (int) Math.max(0, millis * FRAMES_PER_SECOND / 1000);
    }
}
