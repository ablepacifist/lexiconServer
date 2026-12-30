package lexicon.service;

import lexicon.data.IMediaDatabase;
import lexicon.object.MediaFile;
import lexicon.object.SyncDevice;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class PlaybackTrackerTest {

    private static final long HOUR = 3_600_000;
    private final IMediaDatabase mediaDatabase = mock(IMediaDatabase.class);
    private final PlaybackTracker tracker = new PlaybackTracker(mediaDatabase);

    PlaybackTrackerTest() {
        when(mediaDatabase.getMediaFile(anyInt())).thenAnswer(call -> {
            MediaFile media = new MediaFile();
            media.setTitle("Song " + call.getArgument(0));
            return media;
        });
    }

    private void report(int mediaId, double positionSeconds, long now) {
        tracker.report("phone", "Phone", mediaId, positionSeconds, true, now);
    }

    private long position(long now) {
        return tracker.playbackOf("phone", now).positionMillis(now);
    }

    private List<String> namesAt(long now) {
        return tracker.devices(now).stream().map(SyncDevice::name).toList();
    }

    @Test
    void countsOnBetweenReports() {
        report(7, 30, 100_000);
        assertEquals(32_500, position(102_500));
        assertNull(tracker.playbackOf("tablet", 102_500));
    }

    @Test
    void ignoresALateReportButFollowsAJump() {
        report(7, 30, 100_000);
        report(7, 40, 110_200);
        assertEquals(40_200, position(110_200));
        report(7, 90, 111_000);
        assertEquals(90_000, position(111_000));
        verify(mediaDatabase, times(1)).getMediaFile(7);
        report(8, 0, 112_000);
        assertEquals("Song 8", tracker.playbackOf("phone", 112_000).title());
    }

    @Test
    void aPausedOrSilentDeviceStopsPlayingButStaysOfferedForAnHour() {
        report(7, 0, 100_000);
        assertEquals("Song 7", tracker.devices(100_000).get(1).playing());
        assertNull(tracker.devices(131_000).get(1).playing());
        tracker.report("phone", "Phone", 7, 5, false, 140_000);
        assertNull(tracker.playbackOf("phone", 140_000));

        assertEquals(List.of("Lexi Pi", "Phone"), namesAt(130_000 + HOUR));
        tracker.playbackOf("phone", 140_000 + HOUR); // the lights still wait for it
        assertEquals(List.of("Lexi Pi", "Phone"), namesAt(150_000 + HOUR));
        assertEquals(List.of("Lexi Pi"), namesAt(150_000 + 2 * HOUR));
    }

    @Test
    void aDeviceCanBeChosenBeforeItPlays() {
        tracker.introduce("phone", "Phone", 100_000);
        assertEquals(List.of("Lexi Pi", "Phone"), namesAt(100_000));
        report(7, 1, 101_000);
        tracker.introduce("phone", "Phone", 102_000);
        assertEquals(2_000, position(102_000));
    }
}
