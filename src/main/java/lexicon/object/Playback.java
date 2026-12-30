package lexicon.object;

/**
 * A song or video that is playing somewhere.
 *
 * @param startedAtMillis when it would have started, had it played without a pause
 */
public record Playback(int mediaId, String title, long startedAtMillis) {

    public long positionMillis(long nowMillis) {
        return nowMillis - startedAtMillis;
    }
}
