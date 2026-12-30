package lexicon.logic;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

/**
 * What each player is playing, and how far along it is, from what their website tabs and phones report. A device
 * reports when something changes and every few seconds in between; the time in between is counted on from there.
 */
class PlaybackTracker {

    private static final long FORGET_AFTER_MILLIS = 30_000;
    /** Reports arrive a little late, each by a different amount; bigger differences are a real jump. */
    private static final long LATENESS_MILLIS = 300;

    /** @param startedAtMillis when the media would have started, had it played without a pause */
    record Playback(int playerId, int mediaId, long startedAtMillis, long reportedAtMillis) {
        long positionMillis(long nowMillis) {
            return nowMillis - startedAtMillis;
        }
    }

    private final Map<String, Playback> playbackByDevice = new HashMap<>();

    synchronized void report(int playerId, String device, int mediaId, double positionSeconds, boolean playing,
                             long nowMillis) {
        playbackByDevice.values().removeIf(playback -> isForgotten(playback, nowMillis));
        String key = playerId + " " + device;
        if (!playing) {
            playbackByDevice.remove(key);
            return;
        }
        long startedAt = nowMillis - Math.round(positionSeconds * 1000);
        Playback previous = playbackByDevice.get(key);
        if (previous != null && previous.mediaId() == mediaId
                && Math.abs(startedAt - previous.startedAtMillis()) < LATENESS_MILLIS) {
            startedAt = Math.min(startedAt, previous.startedAtMillis()); // the least delayed report is the truest
        }
        playbackByDevice.put(key, new Playback(playerId, mediaId, startedAt, nowMillis));
    }

    /** What the player is listening to now, or null. */
    synchronized Playback current(int playerId, long nowMillis) {
        return playbackByDevice.values().stream()
                .filter(playback -> playback.playerId() == playerId && !isForgotten(playback, nowMillis))
                .max(Comparator.comparingLong(Playback::reportedAtMillis)).orElse(null);
    }

    private static boolean isForgotten(Playback playback, long nowMillis) {
        return nowMillis - playback.reportedAtMillis() > FORGET_AFTER_MILLIS;
    }
}
