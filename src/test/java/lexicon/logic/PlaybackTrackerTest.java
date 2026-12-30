package lexicon.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlaybackTrackerTest {

    private static final int PLAYER_ID = 1;
    private final PlaybackTracker tracker = new PlaybackTracker();

    private long position(long now) {
        return tracker.current(PLAYER_ID, now).positionMillis(now);
    }

    @Test
    void countsOnBetweenReports() {
        tracker.report(PLAYER_ID, "phone", 7, 30, true, 100_000);
        assertEquals(32_500, position(102_500));
        assertNull(tracker.current(2, 102_500));
    }

    @Test
    void ignoresALateReportButFollowsAJump() {
        tracker.report(PLAYER_ID, "phone", 7, 30, true, 100_000);
        tracker.report(PLAYER_ID, "phone", 7, 40, true, 110_200);
        assertEquals(40_200, position(110_200));
        tracker.report(PLAYER_ID, "phone", 7, 90, true, 111_000);
        assertEquals(90_000, position(111_000));
        tracker.report(PLAYER_ID, "phone", 8, 0, true, 112_000);
        assertEquals(8, tracker.current(PLAYER_ID, 112_000).mediaId());
    }

    @Test
    void aPausedOrSilentDeviceStopsCountingAndAnotherOneTakesOver() {
        tracker.report(PLAYER_ID, "tab", 7, 0, true, 100_000);
        tracker.report(PLAYER_ID, "phone", 8, 0, true, 101_000);
        assertEquals(8, tracker.current(PLAYER_ID, 101_000).mediaId());
        tracker.report(PLAYER_ID, "phone", 8, 5, false, 106_000);
        assertEquals(7, tracker.current(PLAYER_ID, 106_000).mediaId());
        assertNull(tracker.current(PLAYER_ID, 131_000));
    }
}
