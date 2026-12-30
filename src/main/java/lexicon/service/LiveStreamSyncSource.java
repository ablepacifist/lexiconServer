package lexicon.service;

import lexicon.object.LightShowMode;
import lexicon.object.LiveStreamState;
import lexicon.object.Playback;
import lexicon.object.SyncDevice;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The live streams. The server itself knows what they play, whoever is listening. */
@Service
@Order(2)
public class LiveStreamSyncSource implements SyncSource {

    private static final long LOOK_AGAIN_MILLIS = 1_000;

    private enum Stream {
        MUSIC("stream-music", "Live stream music", "music"),
        VIDEO("stream-video", "Live stream video", "video");

        private final String id;
        private final String label;
        private final String channel;

        Stream(String id, String label, String channel) {
            this.id = id;
            this.label = label;
            this.channel = channel;
        }
    }

    private record Look(Playback playback, long lookedAtMillis) {
    }

    private final LiveStreamService liveStreamService;
    private final Map<Stream, Look> looks = new ConcurrentHashMap<>();

    public LiveStreamSyncSource(LiveStreamService liveStreamService) {
        this.liveStreamService = liveStreamService;
    }

    @Override
    public List<SyncDevice> devices(long nowMillis) {
        return Arrays.stream(Stream.values()).map(stream -> {
            Playback playback = playbackOf(stream, nowMillis);
            return new SyncDevice(stream.id, stream.label, LightShowMode.PLAYBACK, true,
                    playback == null ? null : playback.title());
        }).toList();
    }

    @Override
    public Playback playbackOf(String deviceId, long nowMillis) {
        for (Stream stream : Stream.values()) {
            if (stream.id.equals(deviceId)) {
                return playbackOf(stream, nowMillis);
            }
        }
        return null;
    }

    private Playback playbackOf(Stream stream, long nowMillis) {
        Look look = looks.get(stream);
        if (look == null || nowMillis - look.lookedAtMillis() >= LOOK_AGAIN_MILLIS) {
            look = new Look(read(stream, nowMillis), nowMillis);
            looks.put(stream, look);
        }
        return look.playback();
    }

    private Playback read(Stream stream, long nowMillis) {
        LiveStreamState state = liveStreamService.getStreamState(stream.channel);
        return state == null || state.getCurrentMedia() == null ? null : new Playback(state.getCurrentMediaId(),
                state.getCurrentMedia().getTitle(), nowMillis - state.calculateCurrentPosition());
    }
}
