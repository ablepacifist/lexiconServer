package lexicon.service;

import lexicon.object.LiveStreamState;
import lexicon.object.MediaFile;
import lexicon.object.SyncDevice;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LiveStreamSyncSourceTest {

    private final LiveStreamService liveStreamService = mock(LiveStreamService.class);
    private final LiveStreamSyncSource source = new LiveStreamSyncSource(liveStreamService);

    @Test
    void knowsWhatEachStreamPlaysWithoutAskingAllTheTime() {
        MediaFile song = new MediaFile();
        song.setTitle("A song");
        LiveStreamState music = new LiveStreamState("music", 7, LocalDateTime.now().minusSeconds(30));
        music.setCurrentMedia(song);
        when(liveStreamService.getStreamState("music")).thenReturn(music);
        when(liveStreamService.getStreamState("video")).thenReturn(new LiveStreamState());

        long now = System.currentTimeMillis();
        assertEquals(30_000, source.playbackOf("stream-music", now).positionMillis(now), 500);
        assertEquals(30_500, source.playbackOf("stream-music", now + 500).positionMillis(now + 500), 500);
        verify(liveStreamService, times(1)).getStreamState("music");
        assertNull(source.playbackOf("stream-video", now));
        assertNull(source.playbackOf("phone", now));

        List<SyncDevice> devices = source.devices(now);
        assertEquals(List.of("Live stream music", "Live stream video"),
                devices.stream().map(SyncDevice::name).toList());
        assertEquals("A song", devices.get(0).playing());
        assertNull(devices.get(1).playing());

        source.playbackOf("stream-music", now + 1_500); // a skipped song shows up soon
        verify(liveStreamService, times(2)).getStreamState("music");
    }
}
